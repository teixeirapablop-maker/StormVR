package com.stormvr

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

/**
 * Single H.264 decode surface rendered as two independently warped eye viewports.
 * SBS input is cropped per eye; mono input is duplicated without inventing depth.
 */
internal class StereoH264View(
    context: Context,
    private val videoWidth: Int,
    private val videoHeight: Int,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onSurfaceGone: () -> Unit
) : GLSurfaceView(context), SurfaceTexture.OnFrameAvailableListener {

    private val renderer = StereoRenderer()
    private val framePending = AtomicBoolean(false)
    private var decoderSurface: Surface? = null
    private var decoderTexture: SurfaceTexture? = null
    @Volatile private var configuredWidth = videoWidth
    @Volatile private var configuredHeight = videoHeight

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        setPreserveEGLContextOnPause(true)
    }

    fun setLayout(sideBySide: Boolean) { renderer.sideBySide = sideBySide }
    fun setVideoSize(width: Int, height: Int) {
        val safeWidth = width.coerceAtLeast(2)
        val safeHeight = height.coerceAtLeast(2)
        if (configuredWidth == safeWidth && configuredHeight == safeHeight) return
        configuredWidth = safeWidth
        configuredHeight = safeHeight
        queueEvent { decoderTexture?.setDefaultBufferSize(safeWidth, safeHeight) }
    }
    fun setLensStrength(value: Float) { renderer.lensStrength = value.coerceIn(0f, 0.35f) }
    fun setDistortion(k1: Float, k2: Float, p1: Float, p2: Float) {
        renderer.radialK1 = k1.coerceIn(-0.35f, 0.35f)
        renderer.radialK2 = k2.coerceIn(-0.20f, 0.20f)
        renderer.tangentialP1 = p1.coerceIn(-0.08f, 0.08f)
        renderer.tangentialP2 = p2.coerceIn(-0.08f, 0.08f)
    }
    fun setIpd(value: Float) { renderer.ipd = value.coerceIn(48f, 72f) }
    fun setCalibrationPattern(enabled: Boolean) { renderer.calibrationPattern = enabled }
    fun setLensCenters(leftX: Float, leftY: Float, rightX: Float, rightY: Float) {
        renderer.leftCenterX = leftX.coerceIn(-0.12f, 0.12f)
        renderer.leftCenterY = leftY.coerceIn(-0.12f, 0.12f)
        renderer.rightCenterX = rightX.coerceIn(-0.12f, 0.12f)
        renderer.rightCenterY = rightY.coerceIn(-0.12f, 0.12f)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        framePending.set(true)
        requestRender()
    }

    override fun onDetachedFromWindow() {
        onSurfaceGone()
        decoderSurface?.release()
        decoderSurface = null
        decoderTexture?.setOnFrameAvailableListener(null)
        decoderTexture?.release()
        decoderTexture = null
        super.onDetachedFromWindow()
    }

    private inner class StereoRenderer : GLSurfaceView.Renderer {
        @Volatile var sideBySide = false
        @Volatile var lensStrength = 0.12f
        @Volatile var radialK1 = 0.12f
        @Volatile var radialK2 = 0f
        @Volatile var tangentialP1 = 0f
        @Volatile var tangentialP2 = 0f
        @Volatile var ipd = 64f
        @Volatile var leftCenterX = 0f
        @Volatile var leftCenterY = 0f
        @Volatile var rightCenterX = 0f
        @Volatile var rightCenterY = 0f
        @Volatile var calibrationPattern = false
        private var program = 0
        private var textureId = 0
        private var surfaceTexture: SurfaceTexture? = null
        private var positionHandle = 0
        private var uvHandle = 0
        private var samplerHandle = 0
        private var eyeOffsetHandle = 0
        private var eyeScaleHandle = 0
        private var warpHandle = 0
        private var k1Handle = 0
        private var k2Handle = 0
        private var p1Handle = 0
        private var p2Handle = 0
        private var lensCenterHandle = 0
        private var calibrationPatternHandle = 0
        private var textureMatrixHandle = 0
        private var vertices: FloatBuffer? = null
        private var viewWidth = 1
        private var viewHeight = 1
        private val transform = FloatArray(16)

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            val vertex = compile(GLES20.GL_VERTEX_SHADER, """
                attribute vec2 aPosition;
                attribute vec2 aUv;
                uniform mat4 uTextureMatrix;
                varying vec2 vUv;
                void main() { vUv = (uTextureMatrix * vec4(aUv, 0.0, 1.0)).xy; gl_Position = vec4(aPosition, 0.0, 1.0); }
            """.trimIndent())
            val fragment = compile(GLES20.GL_FRAGMENT_SHADER, """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vUv;
                uniform samplerExternalOES uVideo;
                uniform float uEyeOffset;
                uniform float uEyeScale;
                uniform float uWarp;
                uniform float uK1;
                uniform float uK2;
                uniform float uP1;
                uniform float uP2;
                uniform vec2 uLensCenter;
                uniform float uCalibrationPattern;
                void main() {
                    vec2 p = (vUv - uLensCenter) * 2.0;
                    float r2 = dot(p, p);
                    float r4 = r2 * r2;
                    float radial = 1.0 + uK1 * r2 + uK2 * r4 + uWarp * r2;
                    vec2 tangential = vec2(2.0 * uP1 * p.x * p.y + uP2 * (r2 + 2.0 * p.x * p.x),
                                            uP1 * (r2 + 2.0 * p.y * p.y) + 2.0 * uP2 * p.x * p.y);
                    vec2 warped = uLensCenter + (p * radial + tangential) * 0.5;
                    if (warped.x < 0.0 || warped.x > 1.0 || warped.y < 0.0 || warped.y > 1.0) {
                        gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                    } else if (uCalibrationPattern > 0.5) {
                        float gx = 1.0 - smoothstep(0.46, 0.49, abs(fract(warped.x * 10.0) - 0.5));
                        float gy = 1.0 - smoothstep(0.46, 0.49, abs(fract(warped.y * 10.0) - 0.5));
                        float ring = 1.0 - smoothstep(0.012, 0.025, abs(length((warped - vec2(0.5)) * 2.0) - 0.55));
                        float crossX = 1.0 - smoothstep(0.006, 0.014, abs(warped.x - 0.5));
                        float crossY = 1.0 - smoothstep(0.006, 0.014, abs(warped.y - 0.5));
                        float grid = max(max(gx, gy) * 0.22, max(ring * 0.85, max(crossX, crossY)));
                        gl_FragColor = vec4(vec3(0.035 + grid * 0.9), 1.0);
                    } else {
                        vec2 sampleUv = vec2(uEyeOffset + warped.x * uEyeScale, warped.y);
                        gl_FragColor = texture2D(uVideo, sampleUv);
                    }
                }
            """.trimIndent())
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vertex)
            GLES20.glAttachShader(program, fragment)
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) { GLES20.glGetProgramInfoLog(program) }

            positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
            uvHandle = GLES20.glGetAttribLocation(program, "aUv")
            samplerHandle = GLES20.glGetUniformLocation(program, "uVideo")
            eyeOffsetHandle = GLES20.glGetUniformLocation(program, "uEyeOffset")
            eyeScaleHandle = GLES20.glGetUniformLocation(program, "uEyeScale")
            warpHandle = GLES20.glGetUniformLocation(program, "uWarp")
            k1Handle = GLES20.glGetUniformLocation(program, "uK1")
            k2Handle = GLES20.glGetUniformLocation(program, "uK2")
            p1Handle = GLES20.glGetUniformLocation(program, "uP1")
            p2Handle = GLES20.glGetUniformLocation(program, "uP2")
            lensCenterHandle = GLES20.glGetUniformLocation(program, "uLensCenter")
            calibrationPatternHandle = GLES20.glGetUniformLocation(program, "uCalibrationPattern")
            textureMatrixHandle = GLES20.glGetUniformLocation(program, "uTextureMatrix")

            val data = floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f
            )
            vertices = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().apply { put(data); position(0) }

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val oldSurface = decoderSurface
            val oldTexture = decoderTexture
            val st = SurfaceTexture(textureId)
            st.setDefaultBufferSize(videoWidth.coerceAtLeast(2), videoHeight.coerceAtLeast(2))
            st.setOnFrameAvailableListener(this@StereoH264View)
            surfaceTexture = st
            val output = Surface(st)
            decoderTexture = st
            decoderSurface = output
            post {
                if (oldSurface != null) { onSurfaceGone(); oldSurface.release() }
                oldTexture?.setOnFrameAvailableListener(null)
                oldTexture?.release()
                onSurfaceReady(output)
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewWidth = width.coerceAtLeast(2)
            viewHeight = height.coerceAtLeast(2)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (framePending.compareAndSet(true, false)) {
                try { surfaceTexture?.updateTexImage(); surfaceTexture?.getTransformMatrix(transform) }
                catch (_: RuntimeException) { }
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(samplerHandle, 0)
            GLES20.glUniform1f(warpHandle, lensStrength)
            GLES20.glUniform1f(k1Handle, radialK1)
            GLES20.glUniform1f(k2Handle, radialK2)
            GLES20.glUniform1f(p1Handle, tangentialP1)
            GLES20.glUniform1f(p2Handle, tangentialP2)
            GLES20.glUniform1f(calibrationPatternHandle, if (calibrationPattern) 1f else 0f)
            GLES20.glUniformMatrix4fv(textureMatrixHandle, 1, false, transform, 0)
            val buffer = vertices ?: return
            buffer.position(0)
            GLES20.glEnableVertexAttribArray(positionHandle)
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 16, buffer)
            buffer.position(2)
            GLES20.glEnableVertexAttribArray(uvHandle)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 16, buffer)

            val inset = (((ipd - 48f) / 24f) * viewWidth * 0.035f).roundToInt().coerceAtMost(viewWidth / 10)
            val eyeWidth = ((viewWidth - inset * 2) / 2).coerceAtLeast(1)
            val scale = if (sideBySide) 0.5f else 1f
            GLES20.glViewport(inset, 0, eyeWidth, viewHeight)
            GLES20.glUniform1f(eyeOffsetHandle, 0f)
            GLES20.glUniform1f(eyeScaleHandle, scale)
            GLES20.glUniform2f(lensCenterHandle, 0.5f + leftCenterX, 0.5f + leftCenterY)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glViewport(inset + eyeWidth, 0, eyeWidth, viewHeight)
            GLES20.glUniform1f(eyeOffsetHandle, if (sideBySide) 0.5f else 0f)
            GLES20.glUniform1f(eyeScaleHandle, scale)
            GLES20.glUniform2f(lensCenterHandle, 0.5f + rightCenterX, 0.5f + rightCenterY)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(positionHandle)
            GLES20.glDisableVertexAttribArray(uvHandle)
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) { GLES20.glGetShaderInfoLog(shader) }
            return shader
        }
    }
}

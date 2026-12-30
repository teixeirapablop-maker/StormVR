package com.stormvr

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Equirectangular 360-degree environment rendered on the inside of a sphere.
 * The camera orientation is driven by the phone's orientation sensor.
 */
class PanoramaView(context: Context) : GLSurfaceView(context) {
    private val panoramaRenderer = PanoramaRenderer()
    init {
        setEGLContextClientVersion(2)
        setRenderer(panoramaRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        setPreserveEGLContextOnPause(true)
    }
    fun setHeadOrientation(yawDegrees: Float, pitchDegrees: Float) {
        panoramaRenderer.setOrientation(yawDegrees, pitchDegrees)
    }
    fun setEnvironment(name: String) {
        panoramaRenderer.setEnvironment(name)
    }
}

private class PanoramaRenderer : GLSurfaceView.Renderer {
    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    @Volatile private var environment = "Espaço"
    private var program = 0
    private var texture = 0
    private var uploadedEnvironment = ""
    private var verticesPerStrip = 0
    private var vertexBuffer: FloatBuffer? = null
    private var vertexCount = 0
    private var positionHandle = 0
    private var uvHandle = 0
    private var matrixHandle = 0
    private var samplerHandle = 0
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)

    fun setOrientation(yawDegrees: Float, pitchDegrees: Float) {
        yaw = yawDegrees
        pitch = pitchDegrees.coerceIn(-85f, 85f)
    }
    fun setEnvironment(name: String) {
        if (environment != name) environment = name
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, """
            attribute vec3 aPosition;
            attribute vec2 aUv;
            uniform mat4 uMatrix;
            varying vec2 vUv;
            void main() { vUv = aUv; gl_Position = uMatrix * vec4(aPosition, 1.0); }
        """.trimIndent())
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTexture;
            void main() { gl_FragColor = texture2D(uTexture, vUv); }
        """.trimIndent())
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        uvHandle = GLES20.glGetAttribLocation(program, "aUv")
        matrixHandle = GLES20.glGetUniformLocation(program, "uMatrix")
        samplerHandle = GLES20.glGetUniformLocation(program, "uTexture")
        buildSphere()
        createTexture(makePanorama(environment))
        uploadedEnvironment = environment
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        Matrix.perspectiveM(projection, 0, 90f, width.toFloat() / height.coerceAtLeast(1), 0.1f, 10f)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (texture == 0 || uploadedEnvironment != environment) {\n            createTexture(makePanorama(environment))\n            uploadedEnvironment = environment\n        }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val y = Math.toRadians(yaw.toDouble()).toFloat()
        val p = Math.toRadians(pitch.toDouble()).toFloat()
        val lookX = sin(y) * cos(p)
        val lookY = sin(p)
        val lookZ = -cos(y) * cos(p)
        Matrix.setLookAtM(view, 0, 0f, 0f, 0f, lookX, lookY, lookZ, 0f, 1f, 0f)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(matrixHandle, 1, false, vp, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(samplerHandle, 0)
        val buffer = vertexBuffer ?: return
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 20, buffer)
        buffer.position(3)
        GLES20.glEnableVertexAttribArray(uvHandle)
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 20, buffer)
        for (strip in 0 until 48) {\n            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, strip * verticesPerStrip, verticesPerStrip)\n        }
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(uvHandle)
    }

    private fun buildSphere() {
        val data = ArrayList<Float>()
        val stacks = 48
        val slices = 96
        verticesPerStrip = (slices + 1) * 2
        for (stack in 0 until stacks) {
            val lat0 = Math.PI * (-0.5 + stack.toDouble() / stacks)
            val lat1 = Math.PI * (-0.5 + (stack + 1).toDouble() / stacks)
            for (slice in 0..slices) {
                val lon = 2.0 * Math.PI * slice / slices
                for (lat in doubleArrayOf(lat0, lat1)) {
                    val x = cos(lat) * sin(lon)
                    val y = sin(lat)
                    val z = cos(lat) * cos(lon)
                    data.add((x * 8.0).toFloat()); data.add((y * 8.0).toFloat()); data.add((z * 8.0).toFloat())
                    data.add((slice.toFloat() / slices)); data.add((lat / Math.PI + 0.5).toFloat())
                }
            }
        }
        val floats = data.toFloatArray()
        vertexCount = floats.size / 5
        vertexBuffer = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(floats); position(0) }
    }

    private fun createTexture(bitmap: Bitmap) {
        if (texture != 0) GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
    }

    private fun makePanorama(scene: String): Bitmap {
        val width = 1024
        val height = 512
        val pixels = IntArray(width * height)
        val random = Random(5601)
        val stars = List(220) { random.nextInt(width) to random.nextInt(height / 2) }\n        val starSet = stars.map { it.first + it.second * width }.toHashSet()
        for (y in 0 until height) {
            val v = y.toFloat() / height
            for (x in 0 until width) {
                val u = x.toFloat() / width
                val t = (y.toFloat() / height).coerceIn(0f, 1f)
                val color = when (scene) {
                    "Cinema" -> {
                        val glow = (1f - kotlin.math.abs(u - 0.5f) * 2f).coerceIn(0f, 1f)
                        if (v < 0.42f) rgb(5 + (glow * 8).toInt(), 5 + (glow * 5).toInt(), 12 + (glow * 15).toInt())
                        else rgb(10, 7, 13)
                    }
                    "Montanhas" -> {
                        val ridge = 0.55f + 0.08f * sin(u * 24f) + 0.04f * sin(u * 61f)
                        if (t < ridge) mix(rgb(23, 48, 72), rgb(91, 111, 126), (t / ridge).coerceIn(0f, 1f))
                        else mix(rgb(17, 28, 42), rgb(5, 10, 18), ((t - ridge) / (1f - ridge)).coerceIn(0f, 1f))
                    }
                    "Aurora" -> {
                        val wave = 0.28f + 0.12f * sin(u * 11f + t * 8f) + 0.05f * sin(u * 23f)
                        val base = mix(rgb(4, 15, 37), rgb(10, 49, 60), (1f - t).coerceIn(0f, 1f))
                        if (kotlin.math.abs(t - wave) < 0.12f) mix(base, rgb(31, 190, 151), (1f - kotlin.math.abs(t - wave) / 0.12f) * 0.75f) else base
                    }
                    else -> {
                        val base = mix(rgb(2, 7, 24), rgb(20, 34, 75), (1f - t).coerceIn(0f, 1f))
                        val star = starSet.contains(x + y * width)
                        if (star) rgb(210, 224, 255) else base
                    }
                }
                pixels[y * width + x] = color
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0,255) shl 16) or (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)
    private fun mix(a: Int, b: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        fun channel(shift: Int) = (((a shr shift) and 255) * (1f - t) + ((b shr shift) and 255) * t).toInt()
        return rgb(channel(16), channel(8), channel(0))
    }
    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        require(status[0] == GLES20.GL_TRUE) { GLES20.glGetShaderInfoLog(shader) }
        return shader
    }
}

using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

namespace StormVR.Desktop;

/// <summary>
/// Produces a genuine stereo pair from a small procedural 3D scene.
/// Each eye is projected from a camera offset by half the configured IPD.
/// </summary>
internal static class StereoSceneRenderer
{
    private const double IpD = 0.064;
    private const double FocalLength = 430.0;

    private static readonly Vector3[] CubeVertices =
    [
        new(-0.8, -0.8, 4.0), new(0.8, -0.8, 4.0),
        new(0.8, 0.8, 4.0), new(-0.8, 0.8, 4.0),
        new(-0.8, -0.8, 5.6), new(0.8, -0.8, 5.6),
        new(0.8, 0.8, 5.6), new(-0.8, 0.8, 5.6)
    ];

    private static readonly (int A, int B)[] CubeEdges =
    [
        (0,1),(1,2),(2,3),(3,0),(4,5),(5,6),(6,7),(7,4),
        (0,4),(1,5),(2,6),(3,7)
    ];

    public static byte[] RenderJpeg(int width, int height, double qx, double qy, double qz, double qw)
    {
        width = Math.Max(320, width & ~1);
        height = Math.Max(180, height & ~1);
        var eyeWidth = width / 2;
        using var frame = new Bitmap(width, height, PixelFormat.Format24bppRgb);
        using (var graphics = Graphics.FromImage(frame))
        {
            graphics.SmoothingMode = SmoothingMode.AntiAlias;
            graphics.Clear(Color.FromArgb(7, 10, 25));
            DrawEye(graphics, new Rectangle(0, 0, eyeWidth, height), -IpD / 2, qx, qy, qz, qw);
            DrawEye(graphics, new Rectangle(eyeWidth, 0, eyeWidth, height), IpD / 2, qx, qy, qz, qw);
            using var divider = new Pen(Color.FromArgb(70, 139, 124, 255), 1);
            graphics.DrawLine(divider, eyeWidth, 0, eyeWidth, height);
        }

        using var output = new MemoryStream();
        var codec = ImageCodecInfo.GetImageEncoders().First(c => c.MimeType == "image/jpeg");
        using var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, 72L);
        frame.Save(output, codec, parameters);
        return output.ToArray();
    }

    private static void DrawEye(Graphics graphics, Rectangle viewport, double eyeOffset,
        double qx, double qy, double qz, double qw)
    {
        var centerX = viewport.Left + viewport.Width / 2.0;
        var centerY = viewport.Top + viewport.Height / 2.0;
        var projected = CubeVertices.Select(v => Project(v, eyeOffset, centerX, centerY,
            qx, qy, qz, qw)).ToArray();

        using var gridPen = new Pen(Color.FromArgb(38, 96, 119, 190), 1);
        for (var z = 3; z <= 12; z++)
        {
            var left = Project(new Vector3(-5, -1.1, z), eyeOffset, centerX, centerY, qx, qy, qz, qw);
            var right = Project(new Vector3(5, -1.1, z), eyeOffset, centerX, centerY, qx, qy, qz, qw);
            DrawClippedLine(graphics, gridPen, left, right, viewport);
        }
        for (var x = -5; x <= 5; x++)
        {
            var near = Project(new Vector3(x, -1.1, 2.5), eyeOffset, centerX, centerY, qx, qy, qz, qw);
            var far = Project(new Vector3(x, -1.1, 12), eyeOffset, centerX, centerY, qx, qy, qz, qw);
            DrawClippedLine(graphics, gridPen, near, far, viewport);
        }

        using var cubePen = new Pen(Color.FromArgb(115, 151, 255), 2.4f);
        cubePen.LineJoin = LineJoin.Round;
        foreach (var (a, b) in CubeEdges)
            DrawClippedLine(graphics, cubePen, projected[a], projected[b], viewport);

        using var accentPen = new Pen(Color.FromArgb(70, 220, 255), 1.5f);
        var axisA = Project(new Vector3(0, 0, 3.8), eyeOffset, centerX, centerY, qx, qy, qz, qw);
        var axisB = Project(new Vector3(0, 0, 7.0), eyeOffset, centerX, centerY, qx, qy, qz, qw);
        DrawClippedLine(graphics, accentPen, axisA, axisB, viewport);

        using var labelBrush = new SolidBrush(Color.FromArgb(170, 210, 218, 255));
        using var font = new Font("Segoe UI", 8, FontStyle.Bold);
        graphics.DrawString(eyeOffset < 0 ? "LEFT EYE" : "RIGHT EYE", font, labelBrush,
            viewport.Left + 12, viewport.Top + 12);
        using var centerPen = new Pen(Color.FromArgb(90, 139, 124, 255), 1);
        graphics.DrawEllipse(centerPen, (float)centerX - 3, (float)centerY - 3, 6, 6);
    }

    private static PointF Project(Vector3 point, double eyeOffset, double centerX, double centerY,
        double qx, double qy, double qz, double qw)
    {
        // Camera is translated per eye, then the world point is rotated by inverse head pose.
        var relative = new Vector3(point.X - eyeOffset, point.Y, point.Z);
        var camera = RotateInverse(relative, qx, qy, qz, qw);
        if (camera.Z < 0.15) return new PointF(float.NaN, float.NaN);
        var x = centerX + camera.X * FocalLength / camera.Z;
        var y = centerY - camera.Y * FocalLength / camera.Z;
        return new PointF((float)x, (float)y);
    }

    private static Vector3 RotateInverse(Vector3 v, double x, double y, double z, double w)
    {
        // q^-1 * v * q, with a normalized quaternion supplied by the Android client.
        var ix = -x; var iy = -y; var iz = -z;
        var tx = 2 * (iy * v.Z - iz * v.Y);
        var ty = 2 * (iz * v.X - ix * v.Z);
        var tz = 2 * (ix * v.Y - iy * v.X);
        return new Vector3(
            v.X + w * tx + (iy * tz - iz * ty),
            v.Y + w * ty + (iz * tx - ix * tz),
            v.Z + w * tz + (ix * ty - iy * tx));
    }

    private static void DrawClippedLine(Graphics graphics, Pen pen, PointF a, PointF b, Rectangle clip)
    {
        if (!float.IsFinite(a.X) || !float.IsFinite(a.Y) || !float.IsFinite(b.X) || !float.IsFinite(b.Y))
            return;
        using var path = new GraphicsPath();
        path.AddLine(a, b);
        var state = graphics.Save();
        graphics.SetClip(clip);
        graphics.DrawPath(pen, path);
        graphics.Restore(state);
    }

    private readonly record struct Vector3(double X, double Y, double Z);
}

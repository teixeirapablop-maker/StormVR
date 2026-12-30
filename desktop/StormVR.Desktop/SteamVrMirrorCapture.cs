using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace StormVR.Desktop;

internal static class SteamVrMirrorCapture
{
    private const uint PwRenderFullContent = 0x00000002;

    private delegate bool EnumWindowsCallback(IntPtr hwnd, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern bool EnumWindows(EnumWindowsCallback callback, IntPtr lParam);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetWindowText(IntPtr hwnd, System.Text.StringBuilder text, int count);

    [DllImport("user32.dll")]
    private static extern bool IsWindowVisible(IntPtr hwnd);

    [DllImport("user32.dll")]
    private static extern bool IsIconic(IntPtr hwnd);

    [DllImport("user32.dll")]
    private static extern bool GetWindowRect(IntPtr hwnd, out RECT rect);

    [DllImport("user32.dll")]
    private static extern bool PrintWindow(IntPtr hwnd, IntPtr hdcBlt, uint flags);

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int Left, Top, Right, Bottom; }

    public static byte[] CaptureJpeg(int maxWidth, long quality)
    {
        var hwnd = FindMirrorWindow();
        if (hwnd == IntPtr.Zero)
            throw new InvalidOperationException("Janela SteamVR VR View não encontrada. Abra o espelho do SteamVR e tente novamente.");

        if (!GetWindowRect(hwnd, out var rect))
            throw new InvalidOperationException("Não foi possível obter os limites da janela VR View.");

        var sourceWidth = rect.Right - rect.Left;
        var sourceHeight = rect.Bottom - rect.Top;
        if (sourceWidth < 64 || sourceHeight < 64)
            throw new InvalidOperationException("A janela VR View está minimizada ou tem tamanho inválido.");

        using var source = new Bitmap(sourceWidth, sourceHeight, PixelFormat.Format32bppArgb);
        bool printed;
        using (var graphics = Graphics.FromImage(source))
        {
            var hdc = graphics.GetHdc();
            try { printed = PrintWindow(hwnd, hdc, PwRenderFullContent); }
            finally { graphics.ReleaseHdc(hdc); }
        }
        if (!printed)
        {
            using var graphics = Graphics.FromImage(source);
            graphics.CopyFromScreen(rect.Left, rect.Top, 0, 0, new Size(sourceWidth, sourceHeight));
        }

        var width = Math.Max(2, Math.Min(maxWidth, sourceWidth));
        var height = Math.Max(2, (int)Math.Round(sourceHeight * (width / (double)sourceWidth)));
        using var scaled = new Bitmap(width, height, PixelFormat.Format24bppRgb);
        using (var graphics = Graphics.FromImage(scaled))
        {
            graphics.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBilinear;
            graphics.DrawImage(source, 0, 0, width, height);
        }

        using var output = new MemoryStream();
        var encoder = ImageCodecInfo.GetImageEncoders().First(codec => codec.MimeType == "image/jpeg");
        using var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
        scaled.Save(output, encoder, parameters);
        return output.ToArray();
    }

    private static IntPtr FindMirrorWindow()
    {
        IntPtr preferred = IntPtr.Zero;
        IntPtr fallback = IntPtr.Zero;
        EnumWindows((hwnd, _) =>
        {
            if (!IsWindowVisible(hwnd) || IsIconic(hwnd)) return true;
            var title = new System.Text.StringBuilder(512);
            GetWindowText(hwnd, title, title.Capacity);
            var value = title.ToString();
            if (value.Contains("VR View", StringComparison.OrdinalIgnoreCase))
            {
                preferred = hwnd;
                return false;
            }
            if (fallback == IntPtr.Zero && value.Contains("SteamVR", StringComparison.OrdinalIgnoreCase))
                fallback = hwnd;
            return true;
        }, IntPtr.Zero);
        return preferred != IntPtr.Zero ? preferred : fallback;
    }
}

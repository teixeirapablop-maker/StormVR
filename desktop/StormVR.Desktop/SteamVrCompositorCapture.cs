using System.Buffers.Binary;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Net.Sockets;
using System.Runtime.InteropServices;

namespace StormVR.Desktop;

internal sealed class SteamVrCompositorCapture : IDisposable
{
    private readonly Process _process;
    private readonly TcpClient _client;
    private readonly NetworkStream _stream;

    private SteamVrCompositorCapture(Process process, TcpClient client)
    {
        _process = process;
        _client = client;
        _stream = client.GetStream();
    }

    public static async Task<SteamVrCompositorCapture> StartAsync(CancellationToken token)
    {
        var executable = Path.Combine(AppContext.BaseDirectory, "openvr-driver", "bridge", "StormVRCompositorBridge.exe");
        if (!File.Exists(executable))
            throw new FileNotFoundException("A ponte nativa do compositor SteamVR não está no pacote.", executable);

        var start = new ProcessStartInfo(executable)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            WorkingDirectory = Path.GetDirectoryName(executable)!
        };
        var process = Process.Start(start) ?? throw new InvalidOperationException("Não foi possível iniciar a ponte do compositor.");
        TcpClient? connectedClient = null;
        try
        {
            var deadline = DateTime.UtcNow.AddSeconds(20);
            while (DateTime.UtcNow < deadline)
            {
                token.ThrowIfCancellationRequested();
                if (process.HasExited)
                    throw new InvalidOperationException($"A ponte SteamVR encerrou com código {process.ExitCode}. Verifique se o SteamVR está aberto e o compositor ativo.");
                var attempt = new TcpClient { NoDelay = true };
                try
                {
                    await attempt.ConnectAsync(System.Net.IPAddress.Loopback, 8767, token);
                    connectedClient = attempt;
                    return new SteamVrCompositorCapture(process, connectedClient);
                }
                catch (SocketException)
                {
                    attempt.Dispose();
                    await Task.Delay(250, token);
                }
            }
            throw new TimeoutException("A ponte do compositor não abriu a conexão local em 20 segundos.");
        }
        catch
        {
            connectedClient?.Dispose();
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            process.Dispose();
            throw;
        }
    }

    public async Task<byte[]> ReadJpegAsync(int maxWidth, long quality, CancellationToken token)
    {
        using var frameTimeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        frameTimeout.CancelAfter(TimeSpan.FromSeconds(3));
        var frameToken = frameTimeout.Token;
        var header = new byte[16];
        try { await ReadExactlyAsync(_stream, header, frameToken); }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        {
            throw new TimeoutException("O compositor SteamVR não entregou um frame em 3 segundos.");
        }
        if (header[0] != 'S' || header[1] != 'V' || header[2] != 'R' || header[3] != '1')
            throw new InvalidDataException("Cabeçalho inválido recebido da ponte do compositor.");

        var width = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(4, 4)));
        var height = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(8, 4)));
        var payloadLength = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(12, 4)));
        if (width < 64 || height < 64 || width > 8192 || height > 8192 ||
            payloadLength != checked(width * height * 4) || payloadLength > 128 * 1024 * 1024)
            throw new InvalidDataException("Dimensões ou tamanho de frame inválidos na ponte do compositor.");

        var pixels = new byte[payloadLength];
        try { await ReadExactlyAsync(_stream, pixels, frameToken); }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        {
            throw new TimeoutException("O compositor SteamVR interrompeu a entrega de um frame.");
        }
        using var source = new Bitmap(width, height, PixelFormat.Format32bppArgb);
        var rect = new Rectangle(0, 0, width, height);
        var locked = source.LockBits(rect, ImageLockMode.WriteOnly, PixelFormat.Format32bppArgb);
        try
        {
            var rowBytes = width * 4;
            for (var y = 0; y < height; y++)
                Marshal.Copy(pixels, y * rowBytes, IntPtr.Add(locked.Scan0, y * locked.Stride), rowBytes);
        }
        finally { source.UnlockBits(locked); }

        var outputWidth = Math.Min(maxWidth, width) & ~1;
        var outputHeight = Math.Max(2, (int)Math.Round(height * (outputWidth / (double)width)));
        using var scaled = new Bitmap(outputWidth, outputHeight, PixelFormat.Format24bppRgb);
        using (var graphics = Graphics.FromImage(scaled))
        {
            graphics.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
            graphics.DrawImage(source, 0, 0, outputWidth, outputHeight);
        }

        using var output = new MemoryStream();
        var encoder = ImageCodecInfo.GetImageEncoders().First(codec => codec.MimeType == "image/jpeg");
        using var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
        scaled.Save(output, encoder, parameters);
        return output.ToArray();
    }

    private static async Task ReadExactlyAsync(NetworkStream stream, byte[] buffer, CancellationToken token)
    {
        var offset = 0;
        while (offset < buffer.Length)
        {
            var read = await stream.ReadAsync(buffer.AsMemory(offset), token);
            if (read == 0) throw new EndOfStreamException("A ponte do compositor encerrou o fluxo de vídeo.");
            offset += read;
        }
    }

    public void Dispose()
    {
        _stream.Dispose();
        _client.Dispose();
        try { if (!_process.HasExited) _process.Kill(entireProcessTree: true); } catch { }
        _process.Dispose();
    }
}

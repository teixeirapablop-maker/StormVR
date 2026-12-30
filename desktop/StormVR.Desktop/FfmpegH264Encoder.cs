using System.Diagnostics;

namespace StormVR.Desktop;

/// <summary>
/// Low-latency H.264 Annex-B encoder backed by an external FFmpeg executable.
/// FFmpeg must be available as ffmpeg.exe beside StormVR.exe or on PATH.
/// </summary>
internal sealed class FfmpegH264Encoder : IAsyncDisposable
{
    private readonly Process _process;
    private readonly Func<byte[], Task> _onAccessUnit;
    private readonly Task _readerTask;
    private readonly CancellationTokenSource _stop = new();

    private FfmpegH264Encoder(Process process, Func<byte[], Task> onAccessUnit)
    {
        _process = process;
        _onAccessUnit = onAccessUnit;
        _readerTask = ReadAccessUnits(_stop.Token);
    }

    public static FfmpegH264Encoder? TryStart(int width, int height, bool hardware, int bitrateKbps, Func<byte[], Task> onAccessUnit)
    {
        var bundled = Path.Combine(AppContext.BaseDirectory, "ffmpeg", "ffmpeg.exe");
        var root = Path.Combine(AppContext.BaseDirectory, "ffmpeg.exe");
        var executable = File.Exists(bundled) ? bundled : File.Exists(root) ? root : "ffmpeg.exe";
        var start = new ProcessStartInfo
        {
            FileName = executable,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        start.ArgumentList.Add("-hide_banner");
        start.ArgumentList.Add("-loglevel"); start.ArgumentList.Add("error");
        start.ArgumentList.Add("-f"); start.ArgumentList.Add("rawvideo");
        start.ArgumentList.Add("-pixel_format"); start.ArgumentList.Add("bgr24");
        start.ArgumentList.Add("-video_size"); start.ArgumentList.Add($"{width}x{height}");
        start.ArgumentList.Add("-framerate"); start.ArgumentList.Add("15");
        start.ArgumentList.Add("-i"); start.ArgumentList.Add("pipe:0");
        start.ArgumentList.Add("-an");
        start.ArgumentList.Add("-c:v"); start.ArgumentList.Add("h264_mf");
        start.ArgumentList.Add("-rate_control"); start.ArgumentList.Add("ld_vbr");
        start.ArgumentList.Add("-scenario"); start.ArgumentList.Add("video_conference");
        start.ArgumentList.Add("-quality"); start.ArgumentList.Add("70");
        start.ArgumentList.Add("-hw_encoding"); start.ArgumentList.Add(hardware ? "1" : "0");
        start.ArgumentList.Add("-profile:v"); start.ArgumentList.Add("baseline");
        start.ArgumentList.Add("-pix_fmt"); start.ArgumentList.Add("yuv420p");
        var bitrate = Math.Clamp(bitrateKbps, 250, 5000);
        start.ArgumentList.Add("-b:v"); start.ArgumentList.Add($"{bitrate}k");
        start.ArgumentList.Add("-maxrate"); start.ArgumentList.Add($"{bitrate}k");
        start.ArgumentList.Add("-bufsize"); start.ArgumentList.Add($"{bitrate * 2}k");
        start.ArgumentList.Add("-g"); start.ArgumentList.Add("30");
        start.ArgumentList.Add("-bf"); start.ArgumentList.Add("0");
        start.ArgumentList.Add("-bsf:v"); start.ArgumentList.Add("dump_extra=freq=keyframe,h264_metadata=aud=insert");
        start.ArgumentList.Add("-flush_packets"); start.ArgumentList.Add("1");
        start.ArgumentList.Add("-f"); start.ArgumentList.Add("h264");
        start.ArgumentList.Add("pipe:1");

        try
        {
            var process = Process.Start(start);
            if (process is null) return null;
            _ = process.StandardError.ReadToEndAsync();
            if (process.WaitForExit(250))
            {
                process.Dispose();
                return null;
            }
            return new FfmpegH264Encoder(process, onAccessUnit);
        }
        catch
        {
            return null;
        }
    }

    public async Task WriteFrameAsync(byte[] bgr24, CancellationToken token)
    {
        if (_process.HasExited) throw new IOException("FFmpeg encerrou o encoder H.264.");
        await _process.StandardInput.BaseStream.WriteAsync(bgr24, token);
        await _process.StandardInput.BaseStream.FlushAsync(token);
    }

    private async Task ReadAccessUnits(CancellationToken token)
    {
        var input = _process.StandardOutput.BaseStream;
        var chunk = new byte[32768];
        var buffer = new List<byte>(65536);
        try
        {
            while (!token.IsCancellationRequested)
            {
                var count = await input.ReadAsync(chunk, token);
                if (count == 0) break;
                for (var i = 0; i < count; i++) buffer.Add(chunk[i]);

                while (TryFindAccessUnitBoundary(buffer, out var boundary))
                {
                    if (boundary > 0)
                    {
                        var accessUnit = buffer.GetRange(0, boundary).ToArray();
                        buffer.RemoveRange(0, boundary);
                        await _onAccessUnit(accessUnit);
                    }
                    else break;
                }

                if (buffer.Count > 8 * 1024 * 1024)
                    throw new InvalidDataException("Buffer H.264 excedeu o limite de segurança.");
            }

            if (buffer.Count > 0)
                await _onAccessUnit(buffer.ToArray());
        }
        catch (OperationCanceledException) { }
        catch (IOException) { }
        catch (Exception) { }
    }

    // The encoder emits an Access Unit Delimiter (NAL type 9) before each access unit.
    // The next AUD marks the end of the previous frame.
    private static bool TryFindAccessUnitBoundary(List<byte> data, out int boundary)
    {
        boundary = 0;
        var starts = new List<int>();
        for (var i = 0; i + 3 < data.Count; i++)
        {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1)
            {
                starts.Add(i);
                i += 2;
            }
            else if (i + 4 < data.Count && data[i] == 0 && data[i + 1] == 0 &&
                     data[i + 2] == 0 && data[i + 3] == 1)
            {
                starts.Add(i);
                i += 3;
            }
        }

        for (var i = 1; i < starts.Count; i++)
        {
            var start = starts[i];
            var header = start + (data[start + 2] == 1 ? 3 : 4);
            if (header < data.Count && (data[header] & 0x1f) == 9)
            {
                boundary = start;
                return true;
            }
        }
        return false;
    }

    public async ValueTask DisposeAsync()
    {
        _stop.Cancel();
        try { _process.StandardInput.Close(); } catch { }
        try { await _readerTask; } catch { }
        try
        {
            if (!_process.HasExited)
            {
                _process.Kill(entireProcessTree: true);
                await _process.WaitForExitAsync();
            }
        }
        catch { }
        _process.Dispose();
        _stop.Dispose();
    }
}

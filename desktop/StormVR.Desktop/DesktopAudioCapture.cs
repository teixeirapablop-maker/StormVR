using System.Buffers.Binary;
using NAudio.Wave;
using NAudio.CoreAudioApi;
using System.Threading.Channels;

namespace StormVR.Desktop;

/// <summary>Captures the Windows default playback endpoint and emits SVA1 PCM16 packets.</summary>
internal sealed class DesktopAudioCapture : IDisposable
{
    private readonly WasapiLoopbackCapture _capture;
    private readonly MMDevice? _selectedDevice;
    private readonly Func<byte[], Task> _send;
    private readonly int _sampleRate;
    private readonly int _channels;
    private readonly Channel<byte[]> _packets = Channel.CreateBounded<byte[]>(new BoundedChannelOptions(8) { FullMode = BoundedChannelFullMode.DropOldest, SingleReader = true, SingleWriter = true });
    private readonly CancellationTokenSource _sendCancellation = new();
    private readonly Task _sendWorker;

    public DesktopAudioCapture(Func<byte[], Task> send, string? deviceId = null)
    {
        _send = send;
        if (!string.IsNullOrWhiteSpace(deviceId))
        {
            using var enumerator = new MMDeviceEnumerator();
            _selectedDevice = enumerator.GetDevice(deviceId);
            _capture = new WasapiLoopbackCapture(_selectedDevice);
        }
        else _capture = new WasapiLoopbackCapture();
        _sampleRate = _capture.WaveFormat.SampleRate;
        _channels = Math.Clamp(_capture.WaveFormat.Channels, 1, 2);
        _capture.DataAvailable += OnDataAvailable;
        _sendWorker = Task.Run(SendLoop);
        _capture.StartRecording();
    }

    private void OnDataAvailable(object? sender, WaveInEventArgs e)
    {
        var format = _capture.WaveFormat.AsStandardWaveFormat();
        var bytesPerSample = format.BitsPerSample / 8;
        if (bytesPerSample <= 0 || e.BytesRecorded < bytesPerSample * format.Channels) return;
        var frames = e.BytesRecorded / (bytesPerSample * format.Channels);
        var pcm = new byte[frames * _channels * 2];
        var outputOffset = 0;
        for (var frame = 0; frame < frames; frame++)
        {
            for (var channel = 0; channel < _channels; channel++)
            {
                var sourceOffset = (frame * format.Channels + channel) * bytesPerSample;
                float sample;
                if (format.Encoding == WaveFormatEncoding.IeeeFloat && format.BitsPerSample == 32)
                    sample = BitConverter.ToSingle(e.Buffer, sourceOffset);
                else if (format.Encoding == WaveFormatEncoding.Pcm && format.BitsPerSample == 16)
                    sample = BitConverter.ToInt16(e.Buffer, sourceOffset) / 32768f;
                else if (format.Encoding == WaveFormatEncoding.Pcm && format.BitsPerSample == 24)
                {
                    var value = e.Buffer[sourceOffset] | (e.Buffer[sourceOffset + 1] << 8) | (e.Buffer[sourceOffset + 2] << 16);
                    if ((value & 0x800000) != 0) value |= unchecked((int)0xFF000000);
                    sample = value / 8388608f;
                }
                else if (format.Encoding == WaveFormatEncoding.Pcm && format.BitsPerSample == 32)
                    sample = BitConverter.ToInt32(e.Buffer, sourceOffset) / 2147483648f;
                else return;
                var value16 = (short)Math.Clamp((int)MathF.Round(Math.Clamp(sample, -1f, 1f) * 32767f), short.MinValue, short.MaxValue);
                BinaryPrimitives.WriteInt16LittleEndian(pcm.AsSpan(outputOffset, 2), value16);
                outputOffset += 2;
            }
        }
        if (outputOffset == 0) return;
        var packet = new byte[20 + outputOffset];
        packet[0] = (byte)'S'; packet[1] = (byte)'V'; packet[2] = (byte)'A'; packet[3] = (byte)'1';
        BinaryPrimitives.WriteInt32LittleEndian(packet.AsSpan(4, 4), _sampleRate);
        BinaryPrimitives.WriteInt32LittleEndian(packet.AsSpan(8, 4), _channels);
        BinaryPrimitives.WriteInt64LittleEndian(packet.AsSpan(12, 8), DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        Buffer.BlockCopy(pcm, 0, packet, 20, outputOffset);
        _packets.Writer.TryWrite(packet);
    }

    private async Task SendLoop()
    {
        try
        {
            await foreach (var packet in _packets.Reader.ReadAllAsync(_sendCancellation.Token))
                await _send(packet);
        }
        catch (OperationCanceledException) { }
        catch (Exception) { }
    }

    public void Dispose()
    {
        _capture.DataAvailable -= OnDataAvailable;
        _packets.Writer.TryComplete();
        _sendCancellation.Cancel();
        try { _capture.StopRecording(); } catch { }
        _capture.Dispose();
        _selectedDevice?.Dispose();
        _sendCancellation.Dispose();
    }
}
namespace StormVR.Desktop;

internal enum StreamQuality
{
    Low,
    Medium,
    High
}

internal sealed class AdaptiveStreamSettings
{
    private readonly object _gate = new();
    private int _maxWidth = 960;
    private StreamQuality _quality = StreamQuality.High;

    public void Update(int requestedWidth, StreamQuality quality)
    {
        lock (_gate)
        {
            _maxWidth = Math.Clamp(requestedWidth, 320, 1280);
            _quality = quality;
        }
    }

    public (int MaxWidth, long JpegQuality, int FrameIntervalMs) Snapshot()
    {
        lock (_gate)
        {
            return _quality switch
            {
                StreamQuality.Low => (Math.Min(_maxWidth, 480), 42L, 160),
                StreamQuality.Medium => (Math.Min(_maxWidth, 720), 52L, 110),
                _ => (_maxWidth, 62L, 83)
            };
        }
    }
}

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

    public (int Width, int Height, int BitrateKbps, int FrameIntervalMs, StreamQuality Quality) SnapshotH264(int sourceWidth, int sourceHeight)
    {
        lock (_gate)
        {
            var tierWidth = _quality switch
            {
                StreamQuality.Low => 320,
                StreamQuality.Medium => 480,
                _ => 640
            };
            var width = Math.Min(Math.Min(_maxWidth, sourceWidth), tierWidth) & ~1;
            width = Math.Max(160, width);
            var height = Math.Max(90, (int)Math.Round(sourceHeight * (width / (double)sourceWidth)) & ~1);
            var bitrate = _quality switch
            {
                StreamQuality.Low => 450,
                StreamQuality.Medium => 900,
                _ => 1600
            };
            var interval = _quality switch
            {
                StreamQuality.Low => 160,
                StreamQuality.Medium => 110,
                _ => 83
            };
            return (width, height, bitrate, interval, _quality);
        }
    }
}

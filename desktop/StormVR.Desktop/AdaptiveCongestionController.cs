namespace StormVR.Desktop;

internal sealed class AdaptiveCongestionController
{
    private StreamQuality _current = StreamQuality.High;
    private int _degradeSamples;
    private int _upgradeSamples;

    public StreamQuality Current => _current;

    public StreamQuality Update(double fps, double rttMs, double jitterMs, double receiveMbps)
    {
        var validFps = fps > 0d;
        var severe = (validFps && fps < 7.5d) || rttMs > 250d || jitterMs > 85d ||
                     (receiveMbps > 0d && receiveMbps < 0.20d && validFps && fps < 9d);
        var moderate = severe || (validFps && fps < 10.5d) || rttMs > 145d || jitterMs > 45d ||
                       (receiveMbps > 0d && receiveMbps < 0.45d && validFps && fps < 11d);

        var desired = severe ? StreamQuality.Low : moderate ? StreamQuality.Medium : StreamQuality.High;
        if (Rank(desired) < Rank(_current))
        {
            _degradeSamples++;
            _upgradeSamples = 0;
            if (_degradeSamples >= 2)
            {
                _current = (StreamQuality)(Rank(_current) - 1);
                _degradeSamples = 0;
            }
        }
        else if (Rank(desired) > Rank(_current))
        {
            _upgradeSamples++;
            _degradeSamples = 0;
            if (_upgradeSamples >= 5)
            {
                _current = (StreamQuality)(Rank(_current) + 1);
                _upgradeSamples = 0;
            }
        }
        else
        {
            _degradeSamples = 0;
            _upgradeSamples = 0;
        }

        return _current;
    }

    private static int Rank(StreamQuality quality) => quality switch
    {
        StreamQuality.Low => 0,
        StreamQuality.Medium => 1,
        _ => 2
    };
}

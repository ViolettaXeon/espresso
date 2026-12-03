namespace Espresso.Audio;

public readonly record struct FrequencyPeaks(float Bass, float Mid, float Treble);

public sealed class FrequencyWaveform
{
    private const int BinFrames = Track.SampleRate / 200;
    private static readonly double BassPole = 1 - Math.Exp(-2 * Math.PI * 150 / Track.SampleRate);
    private static readonly double MidPole = 1 - Math.Exp(-2 * Math.PI * 2300 / Track.SampleRate);
    private readonly FrequencyPeaks[] bins;

    private FrequencyWaveform(FrequencyPeaks[] bins) => this.bins = bins;

    internal static FrequencyWaveform Analyze(float[] stereo)
    {
        var frames = stereo.Length / 2;
        var peaks = new FrequencyPeaks[(frames + BinFrames - 1) / BinFrames];
        var bass = new double[2];
        var mid = new double[2];
        for (var bin = 0; bin < peaks.Length; bin++)
        {
            float lowPeak = 0, middlePeak = 0, highPeak = 0;
            var end = Math.Min(frames, (bin + 1) * BinFrames);
            for (var frame = bin * BinFrames; frame < end; frame++)
            {
                for (var channel = 0; channel < 2; channel++)
                {
                    var sample = stereo[frame * 2 + channel];
                    bass[channel] += BassPole * (sample - bass[channel]);
                    mid[channel] += MidPole * (sample - mid[channel]);
                    lowPeak = Math.Max(lowPeak, (float)Math.Abs(bass[channel]));
                    middlePeak = Math.Max(middlePeak, (float)Math.Abs(mid[channel] - bass[channel]));
                    highPeak = Math.Max(highPeak, (float)Math.Abs(sample - mid[channel]));
                }
            }
            peaks[bin] = new FrequencyPeaks(lowPeak, middlePeak, highPeak);
        }

        return new FrequencyWaveform(peaks);
    }

    public FrequencyPeaks Peaks(double startSeconds, double endSeconds)
    {
        var start = (int)Math.Floor(startSeconds * Track.SampleRate / BinFrames);
        var end = (int)Math.Ceiling(endSeconds * Track.SampleRate / BinFrames);
        float bass = 0, mid = 0, treble = 0;
        for (var i = Math.Max(0, start); i < Math.Min(end, bins.Length); i++)
        {
            bass = Math.Max(bass, bins[i].Bass);
            mid = Math.Max(mid, bins[i].Mid);
            treble = Math.Max(treble, bins[i].Treble);
        }
        return new FrequencyPeaks(bass, mid, treble);
    }
}

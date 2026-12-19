using System.Numerics;

namespace Espresso.Audio;

public sealed record Track(string Path, float[] Stereo, double? Bpm, double BeatPhase, float[] Spectrum)
{
    public const int SampleRate = 44100;
    public int Frames => Stereo.Length / 2;
    public double Seconds => Frames / (double)SampleRate;
    public string Name => DisplayName ?? System.IO.Path.GetFileNameWithoutExtension(Path);
    public string? DisplayName { get; init; }
    public FrequencyWaveform? Waveform { get; init; }

    public TrackTiming Timing => new(Seconds, Bpm, BeatPhase);
    public double Snap(double seconds, double? limit = null) => Timing.Snap(seconds, limit);
}

public readonly record struct TrackTiming(double Seconds, double? Bpm, double BeatPhase)
{
    public double Snap(double seconds, double? limit = null)
    {
        var maximum = Math.Clamp(limit ?? Seconds, 0, Seconds);
        var target = Math.Clamp(seconds, 0, maximum);
        if (Bpm is not { } tempo)
            return target;

        var period = 60 / tempo;
        var phase = (BeatPhase % period + period) % period;
        var lastBeat = Math.Floor((maximum - phase) / period);
        if (lastBeat < 0)
            return target;

        var beat = Math.Clamp(Math.Round((target - phase) / period), 0, lastBeat);
        return Math.Clamp(phase + beat * period, 0, maximum);
    }
}

public static class TrackAnalysis
{
    private const int WindowSize = 2048;
    private const int Hop = 441;

    public static Track Analyze(string path, float[] stereo, double? knownBpm = null)
    {
        if (stereo.Length < Track.SampleRate / 5 || stereo.Length % 2 != 0)
            throw new InvalidDataException("Se necesita audio estéreo de al menos 0,1 s.");

        var frames = Math.Min(stereo.Length / 2, Track.SampleRate * 120);
        var window = Enumerable.Range(0, WindowSize)
            .Select(i => .5 - .5 * Math.Cos(2 * Math.PI * i / (WindowSize - 1))).ToArray();
        var magnitudes = new double[WindowSize / 2];
        var spectrum = new float[40];
        var flux = new double[(frames - WindowSize) / Hop + 1];
        var bins = new Complex[WindowSize];
        for (var step = 0; step < flux.Length; step++)
        {
            var start = step * Hop;
            for (var i = 0; i < WindowSize; i++)
            {
                var offset = (start + i) * 2;
                bins[i] = (stereo[offset] + stereo[offset + 1]) * .5 * window[i];
            }

            Transform(bins);
            for (var bin = 2; bin < magnitudes.Length; bin++)
            {
                var frequency = bin * (double)Track.SampleRate / WindowSize;
                if (frequency > 16000)
                    break;

                var magnitude = bins[bin].Magnitude / WindowSize;
                var band = (int)(Math.Log(frequency / 40) / Math.Log(400) * spectrum.Length);
                band = Math.Clamp(band, 0, spectrum.Length - 1);
                spectrum[band] += (float)(magnitude * magnitude);
                var compressed = Math.Log(1 + magnitude * 200);
                flux[step] += Math.Max(0, compressed - magnitudes[bin]) * (frequency < 220 ? 2 : 1);
                magnitudes[bin] = compressed;
            }
        }

        var peak = spectrum.Max();
        if (peak > 0)
            for (var i = 0; i < spectrum.Length; i++)
                spectrum[i] = MathF.Pow(spectrum[i] / peak, .25f);

        var (bpm, phase) = FindTempo(flux, knownBpm);
        return new Track(path, stereo, bpm, phase, spectrum) { Waveform = FrequencyWaveform.Analyze(stereo) };
    }

    private static (double? Bpm, double Phase) FindTempo(double[] flux, double? knownBpm)
    {
        const double hopSeconds = Hop / (double)Track.SampleRate;
        if (flux.Length < 400 && knownBpm is null)
            return (null, 0);
        if (flux.Length < 3)
            return (knownBpm, 0);

        var mean = flux.Skip(1).Average();
        flux[0] = 0;
        for (var i = 1; i < flux.Length; i++)
            flux[i] = Math.Max(0, flux[i] - mean);

        if (knownBpm is double tempo)
            return (tempo, FindPhase(flux, mean, 60 / tempo / hopSeconds));

        var scores = new double[301];
        for (var lag = 29; lag < scores.Length; lag++)
        {
            double dot = 0, left = 0, right = 0;
            for (var i = lag; i < flux.Length; i++)
            {
                var a = flux[i];
                var b = flux[i - lag];
                dot += a * b;
                left += a * a;
                right += b * b;
            }

            if (left > 0 && right > 0)
                scores[lag] = dot / Math.Sqrt(left * right) * (1 - .16 * Math.Abs(Math.Log2(50.0 / lag)));
        }

        double Strength(int lag) => scores[lag] + .45 * scores[lag * 2] + .25 * scores[lag * 3];
        var best = Enumerable.Range(33, 68).MaxBy(Strength);
        // Resolve dotted pulses only when both the straight beat and its
        // double are present. Leave genuine slow tracks at their own tempo.
        if (best >= 68)
        {
            var center = (int)Math.Round(best * 2.0 / 3);
            var straight = Enumerable.Range(center - 1, 3).MaxBy(Strength);
            if (scores[straight] > .16 && scores[2 * straight] > .12 &&
                Strength(straight) >= .72 * Strength(best)) best = straight;
        }
        if (scores[best] < .22)
            return (null, 0);

        double period = best;
        if (best > 29 && best < scores.Length - 1)
        {
            var curvature = scores[best - 1] - 2 * scores[best] + scores[best + 1];
            if (curvature < 0)
                period += Math.Clamp(.5 * (scores[best - 1] - scores[best + 1]) / curvature, -.5, .5);
        }

        return (60 / (period * hopSeconds), FindPhase(flux, mean, period));
    }

    private static double FindPhase(double[] flux, double mean, double period)
    {
        const double hopSeconds = Hop / (double)Track.SampleRate;
        // Estimate the beat phase from the strongest repeated onsets.
        double real = 0, imaginary = 0;
        for (var i = 1; i < flux.Length - 1; i++)
        {
            if (flux[i] <= mean || flux[i] < flux[i - 1] || flux[i] < flux[i + 1])
                continue;
            var angle = 2 * Math.PI * i / period;
            real += flux[i] * Math.Cos(angle);
            imaginary += flux[i] * Math.Sin(angle);
        }

        if (real == 0 && imaginary == 0)
            return 0;

        var beatSeconds = period * hopSeconds;
        var phase = Math.Atan2(imaginary, real) / (2 * Math.PI) * beatSeconds
            + WindowSize / (2.0 * Track.SampleRate);
        return Math.IEEERemainder(phase, beatSeconds);
    }

    private static void Transform(Complex[] values)
    {
        for (int i = 1, j = 0; i < values.Length; i++)
        {
            var bit = values.Length >> 1;
            while ((j & bit) != 0)
            {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if (i < j)
                (values[i], values[j]) = (values[j], values[i]);
        }

        for (var size = 2; size <= values.Length; size *= 2)
        {
            var step = Complex.FromPolarCoordinates(1, -2 * Math.PI / size);
            for (var start = 0; start < values.Length; start += size)
            {
                var rotation = Complex.One;
                for (var offset = 0; offset < size / 2; offset++)
                {
                    var a = start + offset;
                    var b = a + size / 2;
                    var rotated = rotation * values[b];
                    values[b] = values[a] - rotated;
                    values[a] += rotated;
                    rotation *= step;
                }
            }
        }
    }
}

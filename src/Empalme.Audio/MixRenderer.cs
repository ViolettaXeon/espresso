namespace Empalme.Audio;

public sealed record Preview(float[] Samples, double LeadIn, double Overlap);

public static class MixRenderer
{
    public const float MixGain = .47f;
    private const int Rate = Track.SampleRate;
    private const double BassPole = .01695; // 120 Hz crossover at 44.1 kHz.
    private const double MidPole = .2264; // 1.8 kHz crossover.
    private static readonly double[] ReverbTaps = [.029, .043, .061, .089, .127, .193, .281, .409, .593, .857, 1.22];

    public static Preview Render(Track a, Track b, Transition state, CancellationToken cancellation = default)
    {
        state = state.Fit(a, b);
        var duration = state.Duration(a, b);
        var rateB = state.Rate(a, b);
        var before = Math.Min(state.StartA, 2);
        var after = Math.Min(Math.Max(0, (b.Seconds - state.StartB) / rateB - duration), 3);
        after = Math.Max(after, EffectTail(state, a));
        return RenderRange(a, b, state, duration, before, after, true, cancellation);
    }

    internal static double EffectTail(Transition state, Track a)
    {
        var effect = GetEffect(state.Effect);
        return effect.Reverb ? 1.22 : 4 * effect.Fraction * state.Beat(a);
    }

    internal static Preview RenderRange(Track a, Track b, Transition state, double duration, double before,
        double after, bool audition, CancellationToken cancellation)
    {
        var rateB = state.Rate(a, b);
        var effect = GetEffect(state.Effect);
        var lead = (int)Math.Round(before * Rate);
        var overlap = (int)Math.Round(duration * Rate);
        var frames = lead + overlap + (int)Math.Round(after * Rate);
        var output = new float[frames * 2];
        var send = effect.Fraction > 0 || effect.Reverb ? new float[output.Length] : null;
        var low = new double[4];
        var mid = new double[4];
        var filtered = new double[4];
        var loop = Math.Min(duration, state.LoopBeats * state.Beat(a));
        var effectTime = effect.Mid ? duration * .5 : duration;
        var random = new Random(42);

        for (var frame = 0; frame < frames; frame++)
        {
            if ((frame & 2047) == 0)
                cancellation.ThrowIfCancellationRequested();

            var relative = (frame - lead) / (double)Rate;
            var inMix = frame >= lead && frame < lead + overlap;
            var x = Math.Clamp(relative / Math.Max(duration, 1.0 / Rate), 0, 1);
            var posA = state.StartA + relative;
            if (inMix && loop > 0)
                posA = state.StartA + relative % loop;

            var posB = state.StartB + relative * rateB;
            if (!audition && !inMix)
                posB = state.StartB + duration * rateB + relative - duration;
            var volumeA = inMix ? Automation.Volume(state, false, x) : frame < lead ? 1 : 0;
            var volumeB = inMix ? Automation.Volume(state, true, x) : frame < lead ? 0 : 1;
            var filterA = inMix ? Automation.Filter(state, false, x) : 0;
            var filterB = inMix ? Automation.Filter(state, true, x) : 0;
            var poleA = FilterPole(filterA);
            var poleB = FilterPole(filterB);
            var bassA = inMix ? Automation.Bass(state, false, x) : 1;
            var bassB = inMix ? Automation.Bass(state, true, x) : 1;
            var threeBands = inMix && state.Eq == EqMode.ThreeBands;

            if (effect.Mid && relative > effectTime)
                volumeA *= Math.Clamp(1 - (relative - effectTime) * 4, 0, 1);
            if (effect.Cut && inMix && relative >= Math.Max(0, effectTime - .02))
                volumeA = 0;

            var effectSend = inMix ? Automation.EffectSend(state.Effect, relative, duration) : 0;
            for (var channel = 0; channel < 2; channel++)
            {
                var dryA = Shape(Read(a, posA, channel), channel, bassA, filterA, poleA, threeBands ? x : 0, low, mid, filtered);
                var dryB = Shape(Read(b, posB, channel), channel + 2, bassB, filterB, poleB, threeBands ? 1 - x : 0, low, mid, filtered);
                if (inMix && state.Filter == FilterMode.NoiseOut)
                    dryA += (random.NextDouble() * 2 - 1) * .075 * x * x;

                if (send is not null)
                    send[frame * 2 + channel] = (float)(dryA * effectSend);

                // Fade the audition edges to avoid clicks when starting and stopping.
                var edge = audition ? Math.Min(1, Math.Min(frame, frames - frame - 1) / 220.0) : 1;
                output[frame * 2 + channel] = (float)((dryA * volumeA + dryB * volumeB) * MixGain * edge);
            }
        }

        if (send is not null)
        {
            if (effect.Reverb)
            {
                for (var i = 0; i < ReverbTaps.Length; i++)
                    AddTap(output, send, ReverbTaps[i], .15 * Math.Pow(.8, i), i % 2 != 0, cancellation);
            }
            else
            {
                var delay = effect.Fraction * state.Beat(a);
                var repeats = effect.Single ? 1 : 4;
                for (var i = 1; i <= repeats; i++)
                    AddTap(output, send, delay * i, .3 * Math.Pow(.5, i - 1), i % 2 == 0, cancellation);
            }
        }

        return new Preview(output, before, duration);
    }

    private static double Read(Track track, double seconds, int channel)
    {
        var frame = seconds * Rate;
        if (frame < 0 || frame >= track.Frames)
            return 0;
        var index = (int)frame;
        var a = track.Stereo[index * 2 + channel];
        var b = index + 1 < track.Frames ? track.Stereo[(index + 1) * 2 + channel] : a;
        return a + (b - a) * (frame - index);
    }

    private static double FilterPole(double amount)
    {
        if (amount == 0)
            return 1;
        var frequency = amount > 0 ? 18000 * Math.Pow(300.0 / 18000, amount) : 25 * Math.Pow(100, -amount);
        return 1 - Math.Exp(-2 * Math.PI * frequency / Rate);
    }

    private static double Shape(double sample, int i, double bass, double filter, double pole, double eqFade,
        double[] low, double[] mid, double[] filtered)
    {
        low[i] += BassPole * (sample - low[i]);
        mid[i] += MidPole * (sample - mid[i]);
        var equalized = low[i] * bass + (mid[i] - low[i]) * (1 - eqFade * .74)
            + (sample - mid[i]) * (1 - eqFade * .48);
        filtered[i] += pole * (equalized - filtered[i]);
        return filter switch
        {
            > 0 => filtered[i],
            < 0 => equalized + (filtered[i] * filter),
            _ => equalized
        };
    }

    private static void AddTap(float[] output, float[] send, double seconds, double gain, bool swap, CancellationToken cancellation)
    {
        var delay = (int)Math.Round(seconds * Rate) * 2;
        for (var i = delay; i < output.Length; i++)
        {
            if ((i & 4095) == 0)
                cancellation.ThrowIfCancellationRequested();
            var edge = Math.Min(1, (output.Length - i - 1) / 440.0);
            var sample = send[(i - delay) ^ (swap ? 1 : 0)];
            output[i] = Math.Clamp(output[i] + (float)(sample * gain * edge), -1, 1);
        }
    }

    private static (bool Reverb, bool Mid, bool Cut, double Fraction, bool Single) GetEffect(EffectMode effect) => effect switch
    {
        EffectMode.ReverbMid => (true, true, false, 0, false),
        EffectMode.ReverbCut => (true, false, true, 0, false),
        EffectMode.ReverbEnd => (true, false, false, 0, false),
        EffectMode.EchoHalfCut => (false, false, true, .5, false),
        EffectMode.EchoHalfEnd => (false, false, false, .5, false),
        EffectMode.EchoQuarterThreeCut => (false, false, true, .75, false),
        EffectMode.EchoQuarterThreeEnd => (false, false, false, .75, false),
        EffectMode.EchoOneCut => (false, false, true, 1, false),
        EffectMode.EchoOneEnd => (false, false, false, 1, false),
        EffectMode.DelayHalfCut => (false, false, true, .5, true),
        EffectMode.DelayQuarterThreeCut => (false, false, true, .75, true),
        _ => default
    };
}

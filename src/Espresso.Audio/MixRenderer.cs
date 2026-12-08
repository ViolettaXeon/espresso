namespace Espresso.Audio;

public sealed record Preview(float[] Samples, double LeadIn, double Overlap);

public static class MixRenderer
{
    public const float MixGain = .78f;
    private const int Rate = Track.SampleRate;
    private static readonly double BassPole = 1 - Math.Exp(-2 * Math.PI * 175 / Rate); // 175 Hz 2-pole crossover.
    private static readonly double MidPole = 1 - Math.Exp(-2 * Math.PI * 1800 / Rate); // 1.8 kHz crossover.
    private static readonly double BassSmooth = 1 - Math.Exp(-1 / (.040 * Rate)); // ~40 ms swap smoothing.
    private static readonly double VolumeSmooth = 1 - Math.Exp(-1 / (.012 * Rate)); // ~12 ms anti-click ramp.
    private const double ReverbTail = 1.22;
    private const double LoopSeam = .006;

    public static Preview Render(Track a, Track b, Transition state, CancellationToken cancellation = default)
    {
        state = state.Fit(a, b);
        var duration = state.Duration(a, b);
        var rateB = state.Rate(a, b);
        var before = Math.Min(state.StartA, ContextSeconds(duration, before: true));
        var after = Math.Min(Math.Max(0, b.Seconds - state.StartB - duration * rateB), ContextSeconds(duration));
        if (duration > 0)
            after = Math.Max(after, EffectTail(state, a));
        return RenderRange(a, b, state, duration, before, after, true, cancellation);
    }

    public static double ContextSeconds(double duration, bool before = false)
        => duration > 0 ? duration * 7 / 36 : before ? 2 : 3;

    internal static double EffectTail(Transition state, Track a)
    {
        var effect = GetEffect(state.Effect);
        return effect.Reverb ? ReverbTail : (effect.Single ? 1 : 4) * effect.Fraction * state.Beat(a);
    }

    internal static Preview RenderRange(Track a, Track b, Transition state, double duration, double before,
        double after, bool audition, CancellationToken cancellation)
    {
        var rateA = state.RateA(a);
        var rateB = state.Rate(a, b);
        var effect = GetEffect(state.Effect);
        var lead = (int)Math.Round(before * Rate);
        var overlap = (int)Math.Round(duration * Rate);
        duration = overlap / (double)Rate;
        var frames = lead + overlap + (int)Math.Round(after * Rate);
        var beat = state.Beat(a);
        var requestedLoop = state.LoopBeats * beat;
        var loopFrames = requestedLoop <= 0 ? 0 : (int)Math.Round(Math.Min(duration, requestedLoop) * Rate);
        var repeatsA = loopFrames > 0 && loopFrames < overlap;
        var seamFrames = Math.Min((int)(LoopSeam * Rate), loopFrames / 8);
        var stretchedA = Stretch(a, state.StartA, rateA, repeatsA ? loopFrames + seamFrames : overlap, cancellation);
        var stretchedB = Stretch(b, state.StartB, rateB, overlap, cancellation);
        var returnFrames = Math.Min(Rate / 100, overlap / 4);
        var endB = state.StartB + duration * rateB;
        var output = new float[frames * 2];
        var send = effect.Fraction > 0 || effect.Reverb ? new float[output.Length] : null;
        var low1 = new double[4];
        var low2 = new double[4];
        var mid = new double[4];
        var filterLp1 = new double[4];
        var filterLp2 = new double[4];
        var filterHp1 = new double[4];
        var filterHp2 = new double[4];
        var bassGainA = 1.0;
        var bassGainB = overlap > 0 ? Automation.Bass(state, true, 0) : 1;
        var volumeGainA = before > 0 || overlap == 0 ? 1.0 : Automation.Volume(state, false, 0);
        var volumeGainB = overlap > 0 ? (before > 0 ? 0.0 : Automation.Volume(state, true, 0)) : 1.0;
        var effectTime = effect.Mid ? duration * .5 : duration;
        var random = new Random(42);

        for (var frame = 0; frame < frames; frame++)
        {
            if ((frame & 2047) == 0)
                cancellation.ThrowIfCancellationRequested();

            var elapsed = frame - lead;
            var relative = elapsed / (double)Rate;
            var inMix = frame >= lead && frame < lead + overlap;
            var x = Math.Clamp(relative / Math.Max(duration, 1.0 / Rate), 0, 1);
            var loopFrame = repeatsA && inMix ? elapsed % loopFrames : elapsed;

            var remaining = overlap - elapsed;
            var posB = remaining <= 0 ? endB - remaining / (double)Rate : state.StartB + relative * rateB;
            var targetVolumeA = inMix ? Automation.Volume(state, false, x) : frame < lead ? 1 : 0;
            var targetVolumeB = inMix ? Automation.Volume(state, true, x) : frame < lead ? 0 : 1;
            var filterA = inMix ? Automation.Filter(state, false, x) : 0;
            var filterB = inMix ? Automation.Filter(state, true, x) : 0;
            var poleA = FilterPole(filterA);
            var poleB = FilterPole(filterB);
            var bassA = inMix ? Automation.Bass(state, false, x) : 1;
            var bassB = inMix ? Automation.Bass(state, true, x) : 1;
            bassGainA += BassSmooth * (bassA - bassGainA);
            bassGainB += BassSmooth * (bassB - bassGainB);
            var midA = inMix ? Automation.Mid(state, false, x) : 1;
            var midB = inMix ? Automation.Mid(state, true, x) : 1;
            var trebleA = inMix ? Automation.Treble(state, false, x) : 1;
            var trebleB = inMix ? Automation.Treble(state, true, x) : 1;

            if (effect.Mid && relative > effectTime)
                targetVolumeA *= Math.Clamp(1 - (relative - effectTime) * 4, 0, 1);
            if (effect.Cut && inMix && relative >= Math.Max(0, effectTime - .02))
                targetVolumeA = 0;

            volumeGainA += VolumeSmooth * (targetVolumeA - volumeGainA);
            volumeGainB += VolumeSmooth * (targetVolumeB - volumeGainB);
            var volumeA = volumeGainA;
            var volumeB = volumeGainB;

            var effectSend = inMix ? Automation.EffectSend(state.Effect, relative, duration) : 0;
            var edge = audition ? Math.Min(1, Math.Min(frame, frames - frame - 1) / 220.0) : 1;
            for (var channel = 0; channel < 2; channel++)
            {
                var sampleA = inMix
                    ? ReadMix(a, state.StartA, rateA, stretchedA, loopFrame, channel)
                    : Read(a, state.StartA + relative, channel);
                if (repeatsA && inMix && elapsed >= loopFrames && loopFrame < seamFrames)
                {
                    var previous = ReadMix(a, state.StartA, rateA, stretchedA, loopFrame + loopFrames, channel);
                    sampleA = previous + (sampleA - previous) * (loopFrame / (double)seamFrames);
                }
                var sampleB = inMix && stretchedB is not null
                    ? stretchedB[elapsed * 2 + channel] : Read(b, posB, channel);
                if (stretchedB is not null && inMix && remaining <= returnFrames)
                {
                    var unwarped = Read(b, endB - remaining / (double)Rate, channel);
                    sampleB = unwarped + (sampleB - unwarped) * (remaining / (double)returnFrames);
                }
                var dryA = Shape(sampleA, channel, bassGainA, midA, trebleA, filterA, poleA, low1, low2, mid, filterLp1, filterLp2, filterHp1, filterHp2);
                var dryB = Shape(sampleB, channel + 2, bassGainB, midB, trebleB, filterB, poleB, low1, low2, mid, filterLp1, filterLp2, filterHp1, filterHp2);
                if (inMix && state.Filter == FilterMode.NoiseOut)
                    dryA += (random.NextDouble() * 2 - 1) * .075 * x * x;

                if (send is not null)
                    send[frame * 2 + channel] = (float)(dryA * effectSend);

                // Fade the audition edges to avoid clicks when starting and stopping.
                output[frame * 2 + channel] = (float)(SoftLimit((dryA * volumeA + dryB * volumeB) * MixGain) * edge);
            }
        }

        if (send is not null)
        {
            if (effect.Reverb)
                AddReverb(output, send, cancellation);
            else
            {
                var delay = effect.Fraction * beat;
                var repeats = effect.Single ? 1 : 4;
                for (var i = 1; i <= repeats; i++)
                    AddTap(output, send, delay * i, .3 * Math.Pow(.5, i - 1), i % 2 == 0, cancellation);
            }
        }

        return new Preview(output, before, duration);
    }

    private static float[]? Stretch(Track track, double start, double rate, int frames, CancellationToken cancellation)
        => frames > 0 && Math.Abs(rate - 1) > .0001
            ? TimeStretch.Render(track, start, rate, frames, cancellation) : null;

    private static double ReadMix(Track track, double start, double rate, float[]? stretched, int frame, int channel)
        => stretched is null ? Read(track, start + frame / (double)Rate * rate, channel) : stretched[frame * 2 + channel];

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
        var frequency = amount > 0 ? 18000 * Math.Pow(150.0 / 18000, amount) : 25 * Math.Pow(100, -amount);
        return 1 - Math.Exp(-2 * Math.PI * frequency / Rate);
    }

    private static double Shape(double sample, int i, double bass, double mids, double treble, double filter, double pole,
        double[] low1, double[] low2, double[] mid, double[] lp1, double[] lp2, double[] hp1, double[] hp2)
    {
        low1[i] += BassPole * (sample - low1[i]);
        low2[i] += BassPole * (low1[i] - low2[i]);
        mid[i] += MidPole * (sample - mid[i]);
        var equalized = low2[i] * bass + (mid[i] - low2[i]) * mids + (sample - mid[i]) * treble;
        if (filter == 0)
        {
            lp1[i] = lp2[i] = equalized;
            hp1[i] = equalized;
            hp2[i] = 0;
            return equalized;
        }
        if (filter > 0)
        {
            lp1[i] += pole * (equalized - lp1[i]);
            lp2[i] += pole * (lp1[i] - lp2[i]);
            hp1[i] = equalized;
            hp2[i] = 0;
            return equalized + (lp2[i] - equalized) * Math.Min(1, filter * 12);
        }
        hp1[i] += pole * (equalized - hp1[i]);
        var first = equalized - hp1[i];
        hp2[i] += pole * (first - hp2[i]);
        var wet = first - hp2[i];
        lp1[i] = lp2[i] = equalized;
        return equalized + (wet - equalized) * Math.Min(1, -filter * 12);
    }

    private static double SoftLimit(double sample)
    {
        const double threshold = .88;
        var magnitude = Math.Abs(sample);
        if (magnitude <= threshold)
            return sample;
        const double headroom = 1 - threshold;
        var excess = (magnitude - threshold) / headroom;
        return Math.Sign(sample) * (threshold + headroom * Math.Tanh(excess));
    }

    private static void AddReverb(float[] output, float[] send, CancellationToken cancellation)
    {
        // Uneven reflections give the tail some diffusion without a rhythmic echo.
        var random = new Random(81);
        for (var tap = 0; tap < 48; tap++)
        {
            var delay = .018 + (ReverbTail - .018) * (tap + random.NextDouble()) / 48;
            var gain = .095 * Math.Exp(-5 * delay) * (random.Next(2) == 0 ? -1 : 1);
            AddTap(output, send, delay, gain, tap % 2 != 0, cancellation);
        }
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

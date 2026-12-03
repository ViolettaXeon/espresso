namespace Espresso.Audio;

public sealed record Preview(float[] Samples, double LeadIn, double Overlap);

public static class MixRenderer
{
    public const float MixGain = .47f;
    private const int Rate = Track.SampleRate;
    private const double BassPole = .01695; // 120 Hz crossover at 44.1 kHz.
    private const double MidPole = .2264; // 1.8 kHz crossover.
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
        var low = new double[4];
        var mid = new double[4];
        var filter1 = new double[4];
        var filter2 = new double[4];
        var bassGainA = 1.0;
        var bassGainB = overlap > 0 ? Automation.Bass(state, true, 0) : 1;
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
            var volumeA = inMix ? Automation.Volume(state, false, x) : frame < lead ? 1 : 0;
            var volumeB = inMix ? Automation.Volume(state, true, x) : frame < lead ? 0 : 1;
            var filterA = inMix ? Automation.Filter(state, false, x) : 0;
            var filterB = inMix ? Automation.Filter(state, true, x) : 0;
            var poleA = FilterPole(filterA);
            var poleB = FilterPole(filterB);
            var bassA = inMix ? Automation.Bass(state, false, x) : 1;
            var bassB = inMix ? Automation.Bass(state, true, x) : 1;
            bassGainA += .016 * (bassA - bassGainA);
            bassGainB += .016 * (bassB - bassGainB);
            var midA = inMix ? Automation.Mid(state, false, x) : 1;
            var midB = inMix ? Automation.Mid(state, true, x) : 1;
            var trebleA = inMix ? Automation.Treble(state, false, x) : 1;
            var trebleB = inMix ? Automation.Treble(state, true, x) : 1;

            if (effect.Mid && relative > effectTime)
                volumeA *= Math.Clamp(1 - (relative - effectTime) * 4, 0, 1);
            if (effect.Cut && inMix && relative >= Math.Max(0, effectTime - .02))
                volumeA = 0;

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
                var dryA = Shape(sampleA, channel, bassGainA, midA, trebleA, filterA, poleA, low, mid, filter1, filter2);
                var dryB = Shape(sampleB, channel + 2, bassGainB, midB, trebleB, filterB, poleB, low, mid, filter1, filter2);
                if (inMix && state.Filter == FilterMode.NoiseOut)
                    dryA += (random.NextDouble() * 2 - 1) * .075 * x * x;

                if (send is not null)
                    send[frame * 2 + channel] = (float)(dryA * effectSend);

                // Fade the audition edges to avoid clicks when starting and stopping.
                output[frame * 2 + channel] = (float)((dryA * volumeA + dryB * volumeB) * MixGain * edge);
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
        var frequency = amount > 0 ? 18000 * Math.Pow(240.0 / 18000, amount) : 25 * Math.Pow(100, -amount);
        return 1 - Math.Exp(-2 * Math.PI * frequency / Rate);
    }

    private static double Shape(double sample, int i, double bass, double mids, double treble, double filter, double pole,
        double[] low, double[] mid, double[] filter1, double[] filter2)
    {
        low[i] += BassPole * (sample - low[i]);
        mid[i] += MidPole * (sample - mid[i]);
        var equalized = low[i] * bass + (mid[i] - low[i]) * mids + (sample - mid[i]) * treble;
        if (filter == 0)
        {
            filter1[i] = filter2[i] = equalized;
            return equalized;
        }
        filter1[i] += pole * (equalized - filter1[i]);
        var first = filter > 0 ? filter1[i] : equalized - filter1[i];
        filter2[i] += pole * (first - filter2[i]);
        var wet = filter > 0 ? filter2[i] : first - filter2[i];
        return equalized + (wet - equalized) * Math.Min(1, Math.Abs(filter) * 12);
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

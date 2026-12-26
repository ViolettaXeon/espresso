namespace Espresso.Audio;

public sealed record Preview(float[] Samples, double LeadIn, double Overlap);

public static class MixRenderer
{
    public const float MixGain = .78f;
    private const int Rate = Track.SampleRate;
    private static readonly double BassPole = 1 - Math.Exp(-2 * Math.PI * 175 / Rate); // 175 Hz 2-pole crossover.
    private static readonly double MidPole = 1 - Math.Exp(-2 * Math.PI * 1800 / Rate); // 1.8 kHz crossover.
    private static readonly double BassSmooth = 1 - Math.Exp(-1 / (.002 * Rate)); // Settle just before the kick.
    private static readonly double VolumeSmooth = 1 - Math.Exp(-1 / (.012 * Rate)); // ~12 ms anti-click ramp.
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
        return effect.Reverb ? state.ReverbSeconds : (effect.Single ? 1 : state.EchoRepeats) * effect.Fraction * state.Beat(a);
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
        var loopPeriod = Math.Min(duration, requestedLoop) * Rate;
        var loopFrames = (int)Math.Round(loopPeriod);
        var repeatsA = loopFrames > 0 && loopFrames < overlap;
        var seamFrames = Math.Min((int)(LoopSeam * Rate), loopFrames / 8);
        // Keep a short pickup before the first attack outside the repeated section.
        var pickup = repeatsA ? Pickup(a, state.StartA, rateA, loopFrames) : 0;
        var stretchedA = Stretch(a, state.StartA, rateA, repeatsA ? pickup + loopFrames + 1 : overlap, cancellation);
        var balance = state.MatchLevels && overlap > 0 && state.Volume is VolumeMode.Smooth or VolumeMode.Overlap
            ? Balance(Level(a, state.StartA, repeatsA ? requestedLoop * rateA : duration * rateA),
                      Level(b, state.StartB, duration * rateB)) : 0;
        var swap = duration / 2;
        if (state.Sync && duration >= beat * 2)
            swap = Math.Clamp(Math.Round(swap / beat) * beat, beat, duration - beat);
        var loopStart = 0;
        var cycle = 1;
        var nextLoop = pickup + loopFrames;
        var stretchedB = Stretch(b, state.StartB, rateB, overlap, cancellation);
        var returnFrames = Math.Min(Rate / 100, overlap / 4);
        var endB = state.StartB + duration * rateB;
        var output = new float[frames * 2];
        var send = effect.Fraction > 0 || effect.Reverb ? new float[output.Length] : null;
        var bassCut = state.Eq is EqMode.BassStart or EqMode.BassCenter or EqMode.BassEnd
            ? new BassHighPass[4] : null;
        var low1 = new double[4];
        var low2 = new double[4];
        var mid = new double[4];
        var filterLp1 = new double[4];
        var filterLp2 = new double[4];
        var filterHp1 = new double[4];
        var filterHp2 = new double[4];
        var bassGainA = 1.0;
        var bassGainB = overlap > 0 ? 0.0 : 1.0;
        var volumeGainA = before > 0 || overlap == 0 ? 1.0 : Automation.Volume(state, false, 0);
        var volumeGainB = overlap > 0 ? 0.0 : 1.0;
        var release = state.Volume == VolumeMode.Overlap ? Math.Min(.12, beat / 5) : .005;
        var edgeFrames = Math.Min((int)Math.Round(release * Rate), overlap / 4);
        var sendLow = new double[2];
        var loopLow = new double[2];
        var loopPole = 1 - Math.Exp(-2 * Math.PI * 320 / Rate);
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
            // Round absolute beat positions so fractional sample periods cannot accumulate drift.
            if (repeatsA && inMix && elapsed == nextLoop)
            {
                loopStart = nextLoop - pickup;
                nextLoop = pickup + (int)Math.Round(++cycle * loopPeriod);
            }
            var loopFrame = elapsed - loopStart;

            var remaining = overlap - elapsed;
            var posB = remaining <= 0 ? endB - remaining / (double)Rate : state.StartB + relative * rateB;
            var targetVolumeA = inMix ? Automation.Volume(state, false, x) : frame < lead ? 1 : 0;
            var targetVolumeB = inMix ? Automation.Volume(state, true, x) : frame < lead ? 0 : 1;
            var filterA = inMix ? Automation.Filter(state, false, x) : 0;
            var filterB = inMix ? Automation.Filter(state, true, x) : 0;
            var poleA = FilterPole(filterA);
            var poleB = FilterPole(filterB);
            var central = state.Eq is EqMode.BassCenter or EqMode.ThreeBands;
            var bassPhase = central ? (relative >= swap - .006 ? 1.0 : 0.0)
                : state.Eq == EqMode.BassEnd ? (remaining <= .006 * Rate ? 1.0 : 0.0) : x;
            var bassA = inMix ? Automation.Bass(state, false, bassPhase) : 1;
            var bassB = inMix ? Automation.Bass(state, true, bassPhase) : frame < lead ? 0 : 1;
            if (inMix && central && state.Volume == VolumeMode.Smooth)
            {
                // Only one kick is audible. Undo its share of the volume fade.
                bassA /= Math.Max(.5, targetVolumeA);
                bassB /= Math.Max(.5, targetVolumeB);
            }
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
            // End the outgoing signal before its source position or filter state jumps.
            var volumeA = elapsed >= overlap ? 0 : volumeGainA;
            if (inMix && remaining <= edgeFrames)
                volumeA *= .5 - .5 * Math.Cos(Math.PI * (remaining - 1) / edgeFrames);
            var volumeB = volumeGainB;
            if (inMix && balance != 0)
            {
                var trim = Math.Exp(balance * Math.Sin(Math.PI * x));
                // Recover part of the louder deck's attenuation without changing the gain ratio.
                var makeup = Math.Pow(Math.Max(trim, 1 / trim), .4);
                volumeA *= trim * makeup;
                volumeB *= makeup / trim;
            }

            // Thin the body of repeated syllables progressively without moving their attacks.
            var loopDepth = repeatsA && inMix ? .7 * Math.Clamp((elapsed - pickup - loopPeriod) /
                Math.Max(1, overlap - pickup - loopPeriod), 0, 1) : 0;
            var effectSend = inMix ? Automation.EffectSend(state.Effect, relative, duration, beat) : 0;
            for (var channel = 0; channel < 2; channel++)
            {
                var sampleA = inMix
                    ? ReadMix(a, state.StartA, rateA, stretchedA, loopFrame, channel)
                    : Read(a, state.StartA + relative, channel);
                // Join before the beat, leaving the transient at the loop head intact.
                if (repeatsA && inMix && nextLoop < overlap && nextLoop - elapsed <= seamFrames)
                {
                    var distance = nextLoop - elapsed;
                    var preRoll = Read(a, state.StartA + (pickup - distance) * rateA / Rate, channel);
                    var fade = .5 + .5 * Math.Cos(Math.PI * distance / seamFrames);
                    sampleA += (preRoll - sampleA) * fade;
                }
                var sampleB = inMix && stretchedB is not null
                    ? stretchedB[elapsed * 2 + channel] : Read(b, posB, channel);
                if (stretchedB is not null && inMix && remaining <= returnFrames)
                {
                    var unwarped = Read(b, endB - remaining / (double)Rate, channel);
                    sampleB = unwarped + (sampleB - unwarped) * (remaining / (double)returnFrames);
                }
                if (repeatsA)
                {
                    loopLow[channel] += loopPole * (sampleA - loopLow[channel]);
                    sampleA -= loopDepth * loopLow[channel];
                }
                var dryA = Shape(sampleA, channel, bassGainA, midA, trebleA, filterA, poleA, bassCut, low1, low2, mid, filterLp1, filterLp2, filterHp1, filterHp2);
                var dryB = Shape(sampleB, channel + 2, bassGainB, midB, trebleB, filterB, poleB, bassCut, low1, low2, mid, filterLp1, filterLp2, filterHp1, filterHp2);
                if (inMix && state.Filter == FilterMode.NoiseOut)
                    dryA += (random.NextDouble() * 2 - 1) * .075 * x * x;

                if (send is not null)
                {
                    // Feed the vocal before the outgoing EQ closes, keeping kick energy out of the tail.
                    var signal = sampleA - sendLow[channel];
                    sendLow[channel] += BassPole * signal;
                    send[frame * 2 + channel] = (float)(signal * effectSend);
                }

                output[frame * 2 + channel] = (float)((dryA * volumeA + dryB * volumeB) * MixGain);
            }
        }

        if (send is not null)
        {
            if (effect.Reverb)
                AddReverb(output, send, state, cancellation);
            else
            {
                var delay = effect.Fraction * beat;
                var repeats = effect.Single ? 1 : state.EchoRepeats;
                for (var i = 1; i <= repeats; i++)
                    AddTap(output, send, delay * i, state.EffectLevel * .01 * Math.Pow(state.EchoFeedback * .01, i - 1), i, cancellation);
            }
        }

        // Limit once after summing all reflections, independent of tap order.
        for (var i = 0; i < output.Length; i++)
        {
            if ((i & 8191) == 0) cancellation.ThrowIfCancellationRequested();
            var frame = i / 2;
            var edge = audition ? Math.Min(1, Math.Min(frame / 882.0, (frames - frame - 1) / 4410.0)) : 1;
            output[i] = (float)(SoftLimit(output[i]) * edge);
        }
        return new Preview(output, before, duration);
    }

    private static int Pickup(Track track, double start, double rate, int period)
    {
        var first = (int)Math.Round(start * Rate);
        var count = Math.Min(track.Frames - first, Math.Min((int)(Rate * .08), period / 4));
        for (var i = 0; i < count; i++)
        {
            var p = (first + i) * 2;
            if (Math.Max(Math.Abs(track.Stereo[p]), Math.Abs(track.Stereo[p + 1])) > .035)
                return Math.Max(0, (int)Math.Round((i - .003 * Rate) / rate));
        }
        return 0;
    }

    // The upper quartile ignores short silences. Limit each correction to 3 dB.
    private static double Level(Track track, double start, double seconds)
    {
        var first = (int)(start * Rate);
        var end = Math.Min(track.Frames, first + (int)(seconds * Rate));
        var blocks = new List<double>();
        for (var i = first; i + Rate / 100 <= end; i += Rate / 100)
        {
            double power = 0;
            for (var j = i * 2; j < (i + Rate / 100) * 2; j++)
                power += track.Stereo[j] * track.Stereo[j];
            if (power > .001) blocks.Add(Math.Sqrt(power / (2 * (Rate / 100))));
        }
        blocks.Sort();
        return blocks.Count < 5 ? 0 : blocks[blocks.Count * 3 / 4];
    }

    private static double Balance(double a, double b) =>
        Math.Min(a, b) < .005 ? 0 : Math.Clamp(.5 * Math.Log(b / a), -.345, .345);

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

    // Match ArchiveTune's two cascaded 230 Hz Butterworth sections.
    private struct BassHighPass
    {
        private const double Omega = 2 * Math.PI * 230 / Rate;
        private static readonly double Scale = 1 / (1 + Math.Sin(Omega) / Math.Sqrt(2));
        private static readonly double B0 = (1 + Math.Cos(Omega)) * .5 * Scale;
        private static readonly double A1 = -2 * Math.Cos(Omega) * Scale;
        private static readonly double A2 = 2 * Scale - 1;
        private double x1, x2, y1, y2;

        public double Process(double sample) =>
            Section(Section(sample, ref x1, ref x2), ref y1, ref y2);

        private static double Section(double sample, ref double first, ref double second)
        {
            var output = B0 * sample + first;
            first = -2 * B0 * sample - A1 * output + second;
            second = B0 * sample - A2 * output;
            return output;
        }
    }

    private static double Shape(double sample, int i, double bass, double mids, double treble, double filter, double pole,
        BassHighPass[]? bassCut, double[] low1, double[] low2, double[] mid, double[] lp1, double[] lp2, double[] hp1, double[] hp2)
    {
        double upper;
        if (bassCut != null)
            upper = bassCut[i].Process(sample);
        else
        {
            low1[i] += BassPole * (sample - low1[i]);
            upper = sample - low1[i];
            low2[i] += BassPole * (upper - low2[i]);
            upper -= low2[i];
        }
        mid[i] += MidPole * (upper - mid[i]);
        var equalized = (sample - upper) * bass + mid[i] * mids + (upper - mid[i]) * treble;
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

    private static void AddReverb(float[] output, float[] send, Transition state, CancellationToken cancellation)
    {
        // Parallel damped combs feed two all-pass diffusers per channel.
        for (var channel = 0; channel < 2; channel++)
        {
            var room = new Room(channel, state.ReverbSeconds);
            for (var i = channel; i < output.Length; i += 2)
            {
                if ((i & 8190) == 0) cancellation.ThrowIfCancellationRequested();
                var wet = room.Process(.85 * send[i] + .15 * send[i ^ 1]);
                output[i] += (float)(wet * state.EffectLevel * .01 * Math.Min(1, (output.Length - i) / 440.0));
            }
        }
    }

    private sealed class Room
    {
        private readonly double[][] lines;
        private readonly int[] positions = new int[6];
        private readonly double[] feedback;
        private readonly double[] damped = new double[4];

        public Room(int channel, double decay)
        {
            int[] lengths = [1307, 1559, 1789, 1999, 241, 79];
            lines = lengths.Select(n => new double[n + 23 * channel]).ToArray();
            feedback = lines.Select(line => Math.Pow(.001, line.Length / (Rate * decay))).ToArray();
        }

        public double Process(double input)
        {
            double sum = 0;
            for (var i = 0; i < lines.Length; i++)
            {
                var line = lines[i];
                var p = positions[i];
                var delayed = line[p];
                if (i < 4)
                {
                    damped[i] += .62 * (delayed - damped[i]);
                    line[p] = input + damped[i] * feedback[i];
                    sum += delayed * .32;
                }
                else
                {
                    line[p] = sum + .55 * delayed;
                    sum = delayed - .55 * line[p];
                }
                positions[i] = p + 1 == line.Length ? 0 : p + 1;
            }
            return sum;
        }
    }

    private static void AddTap(float[] output, float[] send, double seconds, double gain, int tap, CancellationToken cancellation)
    {
        var delay = (int)Math.Round(seconds * Rate) * 2;
        var swap = tap % 2 == 0;
        var damping = Math.Min(.65, .14 * (tap - 1));
        var previous = new double[2];
        for (var i = delay; i < output.Length; i++)
        {
            if ((i & 4095) == 0)
                cancellation.ThrowIfCancellationRequested();
            var edge = Math.Min(1, (output.Length - i - 1) / 440.0);
            var sample = send[(i - delay) ^ (swap ? 1 : 0)];
            previous[i & 1] += (1 - damping) * (sample - previous[i & 1]);
            output[i] += (float)(previous[i & 1] * gain * edge);
        }
    }

    internal static (bool Reverb, bool Mid, bool Cut, double Fraction, bool Single) GetEffect(EffectMode effect) => effect switch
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

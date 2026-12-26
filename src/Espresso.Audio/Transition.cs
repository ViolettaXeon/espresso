namespace Espresso.Audio;

public enum VolumeMode { Smooth, Overlap, FadeInOut, CutFadeOut, CutFadeIn, CenterCut, Custom, RampCut }
public enum EqMode { None, BassCenter, BassEnd, BassStart, ThreeBands, BassFast, BassLong, Custom }
public enum FilterMode { None, LowOut, LowIn, LowBoth, LowInHighOut, HighOut, HighIn, HighBoth, HighInLowOut, HighMidOut, NoiseOut, Custom }
public enum EffectMode { None, ReverbMid, ReverbCut, ReverbEnd, EchoHalfCut, EchoHalfEnd, EchoQuarterThreeCut, EchoQuarterThreeEnd, EchoOneCut, EchoOneEnd, DelayHalfCut, DelayQuarterThreeCut }
public enum Preset
{
    Auto, Custom, Fade, Crescendo, Fusion, BassWave, Gradual, Cut, Dissolve, Impact, WarmEcho, None,
    StartBass, OverlapHighPass, ShortLowPass, ShortSplitFilter, LoopEcho, LoopReverb, Mashup
}

public sealed record Envelope(double Start, double Middle, double End)
{
    public double At(double x) => x < .5
        ? Start + (Middle - Start) * x * 2
        : Middle + (End - Middle) * (x * 2 - 1);

    public bool IsValid => Valid(Start) && Valid(Middle) && Valid(End);
    private static bool Valid(double value) => double.IsFinite(value) && value is >= 0 and <= 1;
}

public sealed record Curves(Envelope A, Envelope B)
{
    public static Curves Crossfade { get; } = new(new(1, .7, 0), new(0, .7, 1));
    public static Curves Bass { get; } = new(new(1, .6, 0), new(0, .6, 1));
    public static Curves Filter { get; } = new(new(1, 1, .25), new(.25, 1, 1));
    public bool IsValid => A is { IsValid: true } && B is { IsValid: true };
}

public sealed record Transition
{
    public const double MinimumSeconds = .1;
    public const double MaximumSeconds = 60;
    public const double MinimumTargetBpm = 40;
    public const double MaximumTargetBpm = 179;

    public Preset Preset { get; init; } = Preset.Auto;
    public VolumeMode Volume { get; init; } = VolumeMode.Overlap;
    public EqMode Eq { get; init; } = EqMode.BassCenter;
    public FilterMode Filter { get; init; } = FilterMode.LowIn;
    public EffectMode Effect { get; init; }
    public int EffectLevel { get; init; } = 30;
    public int EchoFeedback { get; init; } = 50;
    public int EchoRepeats { get; init; } = 4;
    public double ReverbSeconds { get; init; } = 1.6;
    public bool MatchLevels { get; init; } = true;
    public int LoopBeats { get; init; }
    public bool Sync { get; init; } = true;
    public int Bars { get; init; } = 8;
    public double? OverlapLimit { get; init; }
    public double? MixSeconds { get; init; }
    public double? TargetBpm { get; init; }
    public double StartA { get; init; }
    public double StartB { get; init; }
    public Curves VolumeCurve { get; init; } = Curves.Crossfade;
    public Curves EqCurve { get; init; } = Curves.Bass;
    public Curves FilterCurve { get; init; } = Curves.Filter;

    public Transition WithPreset(Preset preset)
    {
        if (preset == Preset.Custom)
            return this with { Preset = preset };

        var modes = preset switch
        {
            Preset.Fade => (VolumeMode.Smooth, EqMode.BassCenter, FilterMode.None, EffectMode.None),
            Preset.Crescendo => (VolumeMode.Overlap, EqMode.BassEnd, FilterMode.LowInHighOut, EffectMode.None),
            Preset.Fusion => (VolumeMode.Overlap, EqMode.ThreeBands, FilterMode.None, EffectMode.None),
            Preset.BassWave => (VolumeMode.Overlap, EqMode.BassCenter, FilterMode.LowBoth, EffectMode.None),
            Preset.Gradual => (VolumeMode.FadeInOut, EqMode.BassCenter, FilterMode.HighBoth, EffectMode.None),
            Preset.Cut => (VolumeMode.CenterCut, EqMode.None, FilterMode.None, EffectMode.None),
            Preset.Dissolve => (VolumeMode.CutFadeIn, EqMode.BassEnd, FilterMode.HighMidOut, EffectMode.EchoHalfEnd),
            Preset.Impact => (VolumeMode.CutFadeIn, EqMode.BassEnd, FilterMode.HighMidOut, EffectMode.ReverbEnd),
            Preset.WarmEcho => (VolumeMode.Smooth, EqMode.BassCenter, FilterMode.None, EffectMode.ReverbMid),
            Preset.None => (VolumeMode.CenterCut, EqMode.None, FilterMode.None, EffectMode.None),
            Preset.StartBass => (VolumeMode.Overlap, EqMode.BassStart, FilterMode.None, EffectMode.None),
            Preset.OverlapHighPass => (VolumeMode.Overlap, EqMode.BassCenter, FilterMode.HighBoth, EffectMode.None),
            Preset.ShortLowPass => (VolumeMode.Smooth, EqMode.BassCenter, FilterMode.LowBoth, EffectMode.None),
            Preset.ShortSplitFilter => (VolumeMode.Smooth, EqMode.BassCenter, FilterMode.LowInHighOut, EffectMode.None),
            Preset.LoopEcho => (VolumeMode.Overlap, EqMode.ThreeBands, FilterMode.HighIn, EffectMode.EchoHalfEnd),
            Preset.LoopReverb => (VolumeMode.Smooth, EqMode.BassCenter, FilterMode.LowInHighOut, EffectMode.ReverbEnd),
            Preset.Mashup => (VolumeMode.RampCut, EqMode.BassCenter, FilterMode.LowIn, EffectMode.None),
            _ => (VolumeMode.Overlap, EqMode.BassCenter, FilterMode.LowIn, EffectMode.None)
        };

        var next = this with { Preset = preset, Volume = modes.Item1, Eq = modes.Item2,
            Filter = modes.Item3, Effect = modes.Item4, LoopBeats = 0 };
        return preset switch
        {
            Preset.Auto => next with { MixSeconds = null, TargetBpm = null },
            Preset.StartBass => next with { Bars = 8, MixSeconds = null, OverlapLimit = null },
            Preset.OverlapHighPass => next with { Bars = 4, MixSeconds = null, OverlapLimit = null },
            Preset.ShortLowPass or Preset.ShortSplitFilter => next with { MixSeconds = 5 },
            Preset.LoopEcho => next with { Bars = 4, MixSeconds = null, OverlapLimit = null, LoopBeats = 4 },
            Preset.LoopReverb => next with { Bars = 2, MixSeconds = null, OverlapLimit = null, LoopBeats = 1 },
            Preset.Mashup => next with { Bars = 4, MixSeconds = null, OverlapLimit = null },
            _ => next
        };
    }

    public Transition Align(Track a, Track b)
    {
        if (!CanSync || a.Bpm is null || b.Bpm is null)
            return Fit(a, b);
        var duration = Duration(a, b);
        return this with
        {
            StartA = SnapToGrid(a.Timing, StartA, a.Seconds - duration * RateA(a)),
            StartB = SnapToGrid(b.Timing, StartB, b.Seconds - duration * Rate(a, b))
        };
    }

    public bool IsValid => Enum.IsDefined(Preset) && Enum.IsDefined(Volume) && Enum.IsDefined(Eq)
        && Enum.IsDefined(Filter) && Enum.IsDefined(Effect)
        && EffectLevel is >= 0 and <= 100 && EchoFeedback is >= 0 and <= 85
        && EchoRepeats is >= 1 and <= 8 && ReverbSeconds is >= .4 and <= 3
        && LoopBeats is 0 or 1 or 2 or 4 or 8 or 16 && Bars is 1 or 2 or 4 or 8 or 16
        && (OverlapLimit is null || (double.IsFinite(OverlapLimit.Value) && OverlapLimit.Value > 0))
        && (MixSeconds is null or >= MinimumSeconds and <= MaximumSeconds)
        && (TargetBpm is null or >= MinimumTargetBpm and <= MaximumTargetBpm)
        && double.IsFinite(StartA) && double.IsFinite(StartB)
        && VolumeCurve is { IsValid: true } && EqCurve is { IsValid: true } && FilterCurve is { IsValid: true };

    public double Beat(Track? a) => BeatAt(a?.Bpm);

    public double MixBpm(Track? a) => 60 / Beat(a);

    private bool CanSync => Sync && Preset != Preset.None;

    private double BeatAt(double? a) => GridBeat(CanSync ? TargetBpm ?? a : a);

    public static double GridBeat(double? bpm) => 60 / (GridTempo(bpm) ?? 120);

    private static double? GridTempo(double? bpm)
    {
        if (bpm is not double value || !double.IsFinite(value) || value <= 0)
            return null;
        while (value >= 180)
            value /= 2;
        return value;
    }

    public static double? TempoRatio(double? a, double? b)
    {
        if (GridTempo(a) is not double oldTempo || GridTempo(b) is not double newTempo)
            return null;
        var ratio = oldTempo / newTempo;
        return ratio / Math.Pow(2, Math.Round(Math.Log2(ratio)));
    }

    public static double SnapToGrid(TrackTiming track, double seconds, double max)
        => (track with { Bpm = GridTempo(track.Bpm) }).Snap(seconds, max);

    public double Rate(Track? a, Track? b) => RateFor(a?.Bpm, b?.Bpm);

    public double RateA(Track? a) => RateAFor(a?.Bpm);

    private double RateAFor(double? a) => CanSync && TargetBpm is double target
        ? TempoRatio(target, a) ?? 1 : 1;

    private double RateFor(double? a, double? b) => CanSync
        ? TempoRatio(TargetBpm ?? a, b) ?? 1 : 1;

    public double Duration(Track a, Track b)
        => Duration(a.Timing, b.Timing);

    private double Duration(TrackTiming a, TrackTiming b) => Preset == Preset.None ? 0
        : Math.Min(MixSeconds ?? Math.Min(Bars * 4 * BeatAt(a.Bpm), OverlapLimit ?? double.PositiveInfinity),
            Math.Min(a.Seconds / RateAFor(a.Bpm), b.Seconds / RateFor(a.Bpm, b.Bpm)));

    public Transition Fit(Track a, Track b)
    {
        var duration = Duration(a, b);
        var maxA = Math.Max(0, a.Seconds - duration * RateA(a));
        var maxB = Math.Max(0, b.Seconds - duration * Rate(a, b));
        return this with { StartA = Math.Clamp(StartA, 0, maxA), StartB = Math.Clamp(StartB, 0, maxB) };
    }

    public Transition Suggest(Track a, Track b)
    {
        var plan = Suggest(a.Timing, b.Timing);
        if (!CanSync || a.Bpm is null || b.Bpm is null)
            return plan;

        var duration = Duration(a, b);
        return plan with
        {
            StartA = FindAccent(a, plan.StartA, a.Seconds - duration * RateA(a), -1),
            StartB = FindAccent(b, plan.StartB, b.Seconds - duration * Rate(a, b), 1)
        };
    }

    // Search up to two bars near each cue. Prefer an audible attack over silence
    // and keep the original beat when the evidence is weak.
    private static double FindAccent(Track track, double cue, double limit, int direction)
    {
        var beat = GridBeat(track.Bpm);
        var best = cue;
        var bestScore = 0.0;
        for (var n = 0; n <= 8; n++)
        {
            var time = cue + direction * n * beat;
            if (time < 0 || time > limit) break;
            var frame = (int)Math.Round(time * Track.SampleRate);
            var window = Track.SampleRate / 10;
            var attack = Energy(frame, frame + window);
            var prior = Energy(frame - window, frame);
            var score = (attack + Math.Max(0, attack - prior)) / (1 + .15 * n);
            if (score <= bestScore) continue;
            bestScore = score;
            best = time;
        }
        return best;

        double Energy(int start, int end)
        {
            double sum = 0;
            for (var i = Math.Max(0, start) * 2; i < Math.Min(track.Frames, end) * 2; i++)
                sum += track.Stereo[i] * track.Stereo[i];
            return sum;
        }
    }

    public Transition Suggest(TrackTiming a, TrackTiming b)
    {
        var duration = Duration(a, b);
        var maxA = Math.Max(0, a.Seconds - duration * RateAFor(a.Bpm));
        var maxB = Math.Max(0, b.Seconds - duration * RateFor(a.Bpm, b.Bpm));
        var target = Math.Max(0, maxA - 2);
        var followBeat = CanSync;
        return this with { StartA = followBeat ? SnapToGrid(a, target, maxA) : target, StartB = followBeat ? SnapToGrid(b, 0, maxB) : 0 };
    }
}

public static class Automation
{
    private const double Center = .5;
    private const double VolumeCutEnd = .995;

    public static double Volume(Transition state, bool incoming, double x)
    {
        return state.Volume switch
        {
            VolumeMode.Overlap => 1,
            VolumeMode.FadeInOut => incoming ? Math.Min(1, x * 2) : Math.Min(1, (1 - x) * 2),
            VolumeMode.CutFadeOut => incoming ? Step(x, Center) : Math.Min(1, (1 - x) * 2),
            VolumeMode.CutFadeIn => incoming ? Math.Min(1, x * 2) : 1 - Step(x, VolumeCutEnd),
            VolumeMode.CenterCut => incoming ? Step(x, Center) : 1 - Step(x, Center),
            VolumeMode.Custom => (incoming ? state.VolumeCurve.B : state.VolumeCurve.A).At(x),
            VolumeMode.RampCut => incoming ? x : 1 - Step(x, VolumeCutEnd),
            _ => Power(incoming ? x : 1 - x)
        };
    }

    private static double Power(double phase) => Math.Sin(Math.PI * phase / 2);
    private static double Ease(double t) => t * t * (3 - 2 * t);

    public static double? VolumeSwitch(VolumeMode mode, bool incoming) => mode switch
    {
        VolumeMode.CenterCut => Center,
        VolumeMode.CutFadeOut when incoming => Center,
        VolumeMode.CutFadeIn or VolumeMode.RampCut when !incoming => VolumeCutEnd,
        _ => null
    };

    public static double? BassSwitch(EqMode mode) => mode switch
    {
        EqMode.BassStart => 0,
        EqMode.BassCenter or EqMode.ThreeBands => Center,
        EqMode.BassEnd => 1,
        _ => null
    };

    public static double Bass(Transition state, bool incoming, double x)
    {
        var split = state.Eq switch
        {
            EqMode.BassFast => Math.Clamp((x - .35) * 5, 0, 1),
            EqMode.BassLong => x,
            _ => BassSwitch(state.Eq) is double change ? Step(x, change) : 0
        };
        return state.Eq switch
        {
            EqMode.None => 1,
            EqMode.Custom => (incoming ? state.EqCurve.B : state.EqCurve.A).At(x),
            _ => incoming ? split : 1 - split
        };
    }

    // Apply the power curve once, whether the volume or the EQ carries it.
    // A filtered deck masks less of its partner. Ease off the overlap trim
    // first in the highs on low-pass sweeps, first in the mids on high-pass.
    private static double Masking(Transition state, bool incoming, double x, bool highs)
    {
        var other = Filter(state, !incoming, x);
        var attenuation = other > 0 ? (highs ? 1.5 : .9) : (highs ? .25 : .85);
        return Math.Sin(Math.PI * x) * Math.Max(0, 1 - attenuation * Math.Abs(other));
    }

    public static double Mid(Transition state, bool incoming, double x)
    {
        if (state.Eq == EqMode.ThreeBands)
            return state.Volume == VolumeMode.Smooth ? 1 : Power(incoming ? x : 1 - x);
        if (state.Volume == VolumeMode.Overlap && state.Eq is EqMode.BassCenter or EqMode.BassStart or EqMode.BassEnd)
            return 1 - (incoming ? .29 : .34) * Masking(state, incoming, x, false);
        return 1;
    }

    public static double Treble(Transition state, bool incoming, double x)
    {
        if (state.Volume == VolumeMode.Overlap && state.Eq is EqMode.BassCenter or EqMode.BassStart or EqMode.BassEnd)
            return 1 - (incoming ? .18 : .26) * Masking(state, incoming, x, true);
        if (state.Eq != EqMode.ThreeBands) return 1;
        var phase = incoming ? x : 1 - x;
        var gain = Power(phase + .065 * Math.Sin(2 * Math.PI * phase));
        return state.Volume == VolumeMode.Smooth ? gain / Math.Max(1e-6, Power(phase)) : gain;
    }

    // Signed intensity: positive removes treble, negative removes bass.
    public static double Filter(Transition state, bool incoming, double x)
    {
        if (state.Filter == FilterMode.Custom)
            return 1 - (incoming ? state.FilterCurve.B : state.FilterCurve.A).At(x);

        if (incoming)
        {
            return state.Filter switch
            {
                FilterMode.LowIn or FilterMode.LowBoth or FilterMode.LowInHighOut => .86 * Ease(Math.Max(0, 1 - x / .55)),
                FilterMode.HighIn or FilterMode.HighBoth or FilterMode.HighInLowOut => -Ease(Math.Max(0, 1 - x * 2)),
                _ => 0
            };
        }

        var phase = Math.Max(0, x * 2 - 1);
        var sweep = Ease(phase * (.65 + .35 * phase));
        return state.Filter switch
        {
            FilterMode.LowOut or FilterMode.LowBoth or FilterMode.HighInLowOut => sweep,
            FilterMode.HighOut or FilterMode.HighBoth or FilterMode.LowInHighOut => -sweep,
            FilterMode.HighMidOut => -Ease(Math.Min(1, x * 2)),
            FilterMode.NoiseOut => -sweep,
            _ => 0
        };
    }

    // Capture one rhythmic fragment. The room builds over two beats and
    // stops taking new input when the dry deck leaves.
    public static double EffectSend(EffectMode mode, double elapsed, double duration, double beat)
    {
        if (mode == EffectMode.None || duration <= 0) return 0;
        var effect = MixRenderer.GetEffect(mode);
        var end = effect.Mid ? duration * .5 : duration;
        var width = Math.Min(end, effect.Cut ? Math.Min(.18, effect.Reverb ? beat : effect.Fraction * beat)
            : effect.Reverb ? 2 * beat : effect.Fraction * beat);
        var left = end - elapsed;
        if (left <= 0 || left >= width) return 0;
        var attack = effect.Reverb && !effect.Cut ? width * .85 : Math.Min(.018, width * .2);
        return Ease(Math.Min(1, (width - left) / attack)) * Ease(Math.Min(1, left / Math.Min(.008, width * .2)));
    }

    private static int Step(double x, double point) => x >= point ? 1 : 0;
}

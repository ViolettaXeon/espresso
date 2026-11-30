namespace Empalme.Audio;

public sealed record AudioSlice(float[] Samples, int Offset, int Count, float Gain);

public static class PlaylistMix
{
    public static Transition Suggest(TrackTiming a, TrackTiming b)
    {
        var rate = Transition.TempoRatio(a.Bpm, b.Bpm);
        var sync = rate is >= .9 and <= 1.1;
        var relativeLength = Math.Min(a.Seconds, b.Seconds) * .25;
        var barLength = 4 * Transition.GridBeat(a.Bpm);
        var useOverlap = rate is >= .94 and <= 1.06 && relativeLength >= 8 * barLength;
        var nearlySame = rate is >= .98 and <= 1.02;
        var bars = useOverlap ? 8
            : relativeLength >= 4 * barLength && sync ? 4
            : relativeLength >= 2 * barLength ? 2 : 1;
        return new Transition
        {
            Bars = bars, Sync = sync, OverlapLimit = relativeLength,
            Volume = useOverlap ? VolumeMode.Overlap : VolumeMode.Smooth,
            Eq = !sync ? EqMode.None : useOverlap && !nearlySame ? EqMode.BassStart : EqMode.BassCenter,
            Filter = useOverlap && nearlySame ? FilterMode.LowIn : FilterMode.None
        }.Suggest(a, b);
    }

    // Yield each dry section and overlap separately to avoid buffering a complete playlist.
    public static IEnumerable<AudioSlice> Render(int trackCount, Func<int, Track> load,
        IReadOnlyList<Transition> transitions, CancellationToken cancellation = default)
    {
        if (trackCount < 1)
            yield break;

        var a = load(0);
        var cursor = 0;
        for (var i = 0; i < trackCount - 1; i++)
        {
            cancellation.ThrowIfCancellationRequested();
            var b = load(i + 1);
            var state = transitions[i].Fit(a, b);
            var rate = state.Rate(a, b);
            var duration = Math.Min(state.Duration(a, b), (a.Frames - cursor) / (double)Track.SampleRate);
            var overlap = Math.Min(a.Frames - cursor, Frames(duration));
            var start = Math.Clamp(Frames(state.StartA), cursor, a.Frames - overlap);
            duration = overlap / (double)Track.SampleRate;
            if (start > cursor)
                yield return Dry(a, cursor, start);

            var consumed = Math.Min(b.Frames, Frames(state.StartB + duration * rate));
            var tail = Math.Min(b.Frames - consumed, Frames(overlap > 0 ? MixRenderer.EffectTail(state, a) : 0));
            if (overlap + tail > 0)
            {
                var mix = MixRenderer.RenderRange(a, b, state with { StartA = start / (double)Track.SampleRate },
                    duration, 0, tail / (double)Track.SampleRate, false, cancellation);
                yield return new AudioSlice(mix.Samples, 0, mix.Samples.Length, 1);
            }

            a = b;
            cursor = consumed + tail;
        }

        if (cursor < a.Frames)
            yield return Dry(a, cursor, a.Frames);
    }

    private static int Frames(double seconds) => (int)Math.Round(seconds * Track.SampleRate);

    private static AudioSlice Dry(Track track, int from, int to) =>
        new(track.Stereo, from * 2, (to - from) * 2, MixRenderer.MixGain);
}

namespace Espresso.Audio;

internal static class TimeStretch
{
    private const int Hop = Track.SampleRate / 50;
    private const int Radius = Hop / 2;

    // Match overlapping grains in both channels. The source advances at the new tempo
    // while samples within each grain still advance at the original sample rate.
    public static float[] Render(Track track, double start, double rate, int frames, CancellationToken cancellation)
    {
        var output = new float[frames * 2];
        var source = (int)Math.Round(start * Track.SampleRate);
        var first = Math.Min(Math.Min(frames, Hop * 2), Math.Max(0, track.Frames - source));
        track.Stereo.AsSpan(source * 2, first * 2).CopyTo(output);

        for (var target = Hop; target < frames; target += Hop)
        {
            cancellation.ThrowIfCancellationRequested();
            var expected = source + (int)Math.Round(target * rate);
            if (expected >= track.Frames)
                break;

            var overlap = Math.Min(Hop, frames - target);
            var minimum = Math.Max(source, expected - Radius);
            var maximum = Math.Min(track.Frames - 1, expected + Radius);
            var selected = expected;
            var best = Score(track.Stereo, output, target, expected, expected, overlap);
            for (var candidate = minimum; candidate <= maximum; candidate += 8)
            {
                var score = Score(track.Stereo, output, target, candidate, expected, overlap);
                if (score > best)
                {
                    best = score;
                    selected = candidate;
                }
            }
            var coarse = selected;
            for (var candidate = Math.Max(minimum, coarse - 7); candidate <= Math.Min(maximum, coarse + 7); candidate++)
            {
                var score = Score(track.Stereo, output, target, candidate, expected, overlap);
                if (score > best)
                {
                    best = score;
                    selected = candidate;
                }
            }

            var available = Math.Min(Math.Min(Hop * 2, frames - target), track.Frames - selected);
            for (var i = 0; i < available; i++)
            {
                var offset = (target + i) * 2;
                var from = (selected + i) * 2;
                var blend = Math.Min(1f, i / (float)Hop);
                output[offset] += blend * (track.Stereo[from] - output[offset]);
                output[offset + 1] += blend * (track.Stereo[from + 1] - output[offset + 1]);
            }
        }

        return output;
    }

    private static double Score(float[] input, float[] output, int target, int candidate, int expected, int overlap)
    {
        double dot = 0, a = 0, b = 0;
        var end = Math.Min(overlap, input.Length / 2 - candidate);
        for (var i = 0; i < end; i += 4)
        {
            var ai = (target + i) * 2;
            var bi = (candidate + i) * 2;
            var leftA = output[ai];
            var rightA = output[ai + 1];
            var leftB = input[bi];
            var rightB = input[bi + 1];
            dot += leftA * leftB + rightA * rightB;
            a += leftA * leftA + rightA * rightA;
            b += leftB * leftB + rightB * rightB;
        }
        return dot / Math.Sqrt(Math.Max(1e-12, a * b)) - .045 * Math.Abs(candidate - expected) / Radius;
    }
}

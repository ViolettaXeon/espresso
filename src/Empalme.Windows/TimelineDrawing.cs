using Empalme.Audio;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Windows.Foundation;
using Windows.UI;

namespace Empalme.Windows;

internal static class TimelineDrawing
{
    internal static readonly SolidColorBrush TrackA = Brush(255, 81, 214, 222);
    internal static readonly SolidColorBrush TrackB = Brush(255, 180, 157, 255);
    internal static readonly SolidColorBrush Volume = Brush(255, 88, 178, 255);
    internal static readonly SolidColorBrush Bass = Brush(255, 255, 220, 87);
    internal static readonly SolidColorBrush Filter = Brush(255, 250, 140, 206);
    internal static readonly SolidColorBrush Effect = Brush(255, 158, 229, 124);
    private static readonly SolidColorBrush OtherBands = Brush(135, 255, 220, 87);
    private static readonly SolidColorBrush GridLine = Brush(30, 212, 226, 255);
    private static readonly SolidColorBrush GridBar = Brush(82, 212, 226, 255);
    private static readonly SolidColorBrush Overlap = Brush(32, 117, 150, 255);

    public static void Timeline(Canvas canvas, double width, double height, Track? a, Track? b, Transition state)
    {
        canvas.Children.Clear();
        if (width < 2 || height < 2)
            return;

        var centerA = height * .27;
        var centerB = height * .73;
        Line(canvas, 0, centerA, width, centerA, GridLine);
        Line(canvas, 0, centerB, width, centerB, GridLine);
        Line(canvas, 0, height * .5, width, height * .5, GridBar);

        if (a is null || b is null)
        {
            if (a is not null)
                Wave(canvas, a, centerA, height * .18, width, position => position / width * a.Seconds, TrackA);
            if (b is not null)
                Wave(canvas, b, centerB, height * .18, width, position => position / width * b.Seconds, TrackB);
            return;
        }

        var duration = state.Duration(a, b);
        var left = X(width, 0, duration);
        var right = X(width, duration, duration);
        var mixWidth = right - left;
        if (mixWidth > 0)
        {
            Rect(canvas, left, 0, mixWidth, height, Overlap);
            var count = Math.Max(1, Math.Min(state.Bars * 4, (int)Math.Ceiling(duration / state.Beat(a))));
            for (var beat = 0; beat < count; beat++)
            {
                var x = Math.Min(right, X(width, beat * state.Beat(a), duration));
                Line(canvas, x, 0, x, height, beat % 4 == 0 ? GridBar : GridLine);
            }
        }
        Line(canvas, left, 0, left, height, GridBar);
        Line(canvas, right, 0, right, height, GridBar);

        var warp = state.Rate(a, b);
        double Relative(double x) => TimeAt(width, x, duration);
        var loop = Math.Min(duration, state.LoopBeats * state.Beat(a));

        Wave(canvas, a, centerA, height * .18, right,
            x =>
            {
                var seconds = Relative(x);
                return state.StartA + (seconds >= 0 && loop > 0 ? seconds % loop : seconds);
            }, TrackA);
        Wave(canvas, b, centerB, height * .18, width,
            x =>
            {
                var seconds = Relative(x);
                return state.StartB + (seconds <= duration ? seconds * warp : duration * warp + seconds - duration);
            }, TrackB, left);
        Wave(canvas, a, centerA, height * .18, width, x => state.StartA + Relative(x), TrackA, right, .18);
        Wave(canvas, b, centerB, height * .18, left, x => state.StartB + Relative(x) * warp, TrackB, opacity: .18);

        if (mixWidth <= 0)
            return;

        if (loop > 0 && loop < duration)
            for (var repeat = loop; repeat < duration; repeat += loop)
                Line(canvas, X(width, repeat, duration), 0, X(width, repeat, duration), height * .5, TrackA);

        for (var lane = 0; lane < 2; lane++)
        {
            var incoming = lane == 1;
            var top = height * (.09 + .46 * lane);
            var span = height * .35;
            Curve(canvas, left, mixWidth, top, span, x => Automation.Volume(state, incoming, x), Volume);
            if (state.Volume == VolumeMode.Overlap)
            {
                var edge = incoming ? left : right;
                Line(canvas, edge, top, edge, top + span, Volume, 2);
            }

            double FilterAmount(double x) => Automation.Filter(state, incoming, x);
            if (FilterAmount(0) != 0 || FilterAmount(.5) != 0 || FilterAmount(1) != 0)
                Curve(canvas, left, mixWidth, top, span, x => .5 - .5 * FilterAmount(x), Filter);
            if (state.Eq == EqMode.ThreeBands)
            {
                Curve(canvas, left, mixWidth, top, span, x => .15 + .5 * Automation.Mid(state, incoming, x), OtherBands);
                Curve(canvas, left, mixWidth, top, span, x => .3 + .5 * Automation.Treble(state, incoming, x), OtherBands);
            }
            if (state.Eq != EqMode.None)
                Curve(canvas, left, mixWidth, top, span, x => .5 * Automation.Bass(state, incoming, x), Bass);
            if (state.Eq == EqMode.BassStart)
                Line(canvas, left, top + span * .5, left, top + span, Bass, 2);
            if (!incoming && state.Effect != EffectMode.None)
                Curve(canvas, left, mixWidth, top, span, x => Automation.EffectSend(state.Effect, x * duration, duration), Effect);
        }
    }

    public static double X(double width, double seconds, double duration)
    {
        var left = width * (duration > 0 ? .14 : .5);
        var right = width * (duration > 0 ? .86 : .5);
        if (seconds < 0)
            return left * Math.Clamp(1 + seconds / MixRenderer.ContextSeconds(duration, before: true), 0, 1);
        if (seconds > duration)
            return right + (width - right) * Math.Clamp((seconds - duration) / MixRenderer.ContextSeconds(duration), 0, 1);
        return duration > 0 ? left + (right - left) * seconds / duration : left;
    }

    public static double TimeAt(double width, double x, double duration)
    {
        var left = X(width, 0, duration);
        var right = X(width, duration, duration);
        if (x < left)
            return (x - left) / Math.Max(1, left) * MixRenderer.ContextSeconds(duration, before: true);
        if (x > right)
            return duration + (x - right) / Math.Max(1, width - right) * MixRenderer.ContextSeconds(duration);
        return (x - left) / Math.Max(1, right - left) * duration;
    }

    public static void Spectrum(Canvas canvas, double width, double height, Track? a, Track? b,
        double origin, double span)
    {
        canvas.Children.Clear();
        Draw(a, 0, TrackA);
        Draw(b, .5, TrackB);

        void Draw(Track? track, double offset, SolidColorBrush brush)
        {
            if (track is null || width < 2)
                return;
            var step = width / (track.Spectrum.Length * span);
            var shift = origin / span * width;
            for (var i = 0; i < track.Spectrum.Length; i++)
            {
                var bar = Math.Max(1, height * track.Spectrum[i]);
                var start = (i + offset) * step - shift;
                var end = start + Math.Max(.5, step * .5 - 1);
                var visibleStart = Math.Max(0, start);
                var visibleEnd = Math.Min(width, end);
                if (visibleEnd > visibleStart)
                    Rect(canvas, visibleStart, height - bar, visibleEnd - visibleStart, bar, brush);
            }
        }
    }

    private static void Wave(Canvas canvas, Track track, double center, double height, double right,
        Func<double, double> time, SolidColorBrush color, double left = 0, double opacity = .55)
    {
        var count = Math.Max(1, Math.Min(900, (int)(right - left)));
        var step = (right - left) / count;
        var bright = new Polyline { Stroke = color, StrokeThickness = 1, Opacity = opacity };
        for (var i = 0; i < count; i++)
        {
            var x = left + step * i;
            var start = Math.Clamp((int)(time(x) * Track.SampleRate), 0, track.Frames);
            var end = Math.Clamp((int)(time(x + step) * Track.SampleRate), 0, track.Frames);
            var peak = 0f;
            for (var frame = start; frame < end; frame += Math.Max(1, (end - start) / 64))
            {
                var sample = frame * 2;
                peak = Math.Max(peak, Math.Max(Math.Abs(track.Stereo[sample]), Math.Abs(track.Stereo[sample + 1])));
            }
            var amplitude = Math.Min(1, Math.Sqrt(peak)) * height;
            bright.Points.Add(new Point(x, center));
            bright.Points.Add(new Point(x, center - amplitude));
            bright.Points.Add(new Point(x, center + amplitude));
            bright.Points.Add(new Point(x, center));
        }
        canvas.Children.Add(bright);
    }

    private static void Curve(Canvas canvas, double left, double width, double top, double span,
        Func<double, double> value, SolidColorBrush stroke)
    {
        var curve = new Polyline { Stroke = stroke, StrokeThickness = 2 };
        for (var i = 0; i <= 200; i++)
        {
            var x = i / 200.0;
            curve.Points.Add(new Point(left + x * width, top + (1 - value(x)) * span));
        }
        canvas.Children.Add(curve);
    }

    private static void Line(Canvas canvas, double x1, double y1, double x2, double y2, SolidColorBrush color, double thickness = 1)
        => canvas.Children.Add(new Line { X1 = x1, Y1 = y1, X2 = x2, Y2 = y2, Stroke = color, StrokeThickness = thickness });

    private static void Rect(Canvas canvas, double x, double y, double width, double height, SolidColorBrush color)
    {
        var box = new Rectangle { Fill = color, Width = width, Height = height };
        Canvas.SetLeft(box, x);
        Canvas.SetTop(box, y);
        canvas.Children.Add(box);
    }

    private static SolidColorBrush Brush(byte alpha, byte r, byte g, byte b) => new(Color.FromArgb(alpha, r, g, b));
}

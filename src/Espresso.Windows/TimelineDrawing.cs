using Espresso.Audio;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Windows.Foundation;
using Windows.UI;

namespace Espresso.Windows;

internal static class TimelineDrawing
{
    internal static readonly SolidColorBrush TrackA = Brush(255, 81, 214, 222);
    internal static readonly SolidColorBrush TrackB = Brush(255, 180, 157, 255);
    internal static readonly SolidColorBrush Volume = Brush(255, 88, 178, 255);
    internal static readonly SolidColorBrush Bass = Brush(255, 255, 220, 87);
    internal static readonly SolidColorBrush Filter = Brush(255, 250, 140, 206);
    internal static readonly SolidColorBrush Effect = Brush(255, 158, 229, 124);
    private static readonly SolidColorBrush OtherBands = Brush(135, 255, 220, 87);
    private static readonly SolidColorBrush MidA = Brush(255, 86, 171, 181);
    private static readonly SolidColorBrush MidB = Brush(255, 211, 145, 169);
    private static readonly SolidColorBrush Treble = Brush(255, 250, 236, 211);
    private static readonly SolidColorBrush GridLine = Brush(30, 212, 226, 255);
    private static readonly SolidColorBrush GridBar = Brush(82, 212, 226, 255);
    private static readonly SolidColorBrush Overlap = Brush(32, 117, 150, 255);
    private static readonly SolidColorBrush LoopRegion = Brush(46, 163, 117, 239);
    private static readonly SolidColorBrush LoopBoundary = Brush(160, 180, 157, 255);

    public static void Timeline(Canvas canvas, double width, double height, Track? a, Track? b, Transition state)
    {
        canvas.Children.Clear();
        if (width < 2 || height < 2)
            return;

        var centerA = height * .25;
        var centerB = height * .75;
        var amplitude = height * .19;
        Line(canvas, 0, centerA, width, centerA, GridLine);
        Line(canvas, 0, centerB, width, centerB, GridLine);
        Line(canvas, 0, height * .5, width, height * .5, GridBar);

        if (a is null || b is null)
        {
            if (a is not null)
                Wave(canvas, a, centerA, amplitude, 0, width, x => x / width * a.Seconds, TrackA, MidA);
            if (b is not null)
                Wave(canvas, b, centerB, amplitude, 0, width, x => x / width * b.Seconds, TrackB, MidB);
            return;
        }

        var duration = state.Duration(a, b);
        var left = X(width, 0, duration);
        var right = X(width, duration, duration);
        var mixWidth = right - left;
        var beatLength = state.Beat(a);
        var loop = Math.Min(duration, state.LoopBeats * beatLength);
        if (mixWidth > 0)
        {
            Rect(canvas, left, 0, mixWidth, height, Overlap);
            if (loop > 0 && loop < duration)
                Rect(canvas, left, 0, X(width, loop, duration) - left, height * .5, LoopRegion);
            var count = (int)Math.Ceiling(duration / beatLength);
            for (var beat = 0; beat < count; beat++)
            {
                var x = Math.Min(right, X(width, beat * beatLength, duration));
                Line(canvas, x, 0, x, height, beat % 4 == 0 ? GridBar : GridLine);
            }
        }
        Line(canvas, left, 0, left, height, GridBar);
        Line(canvas, right, 0, right, height, GridBar);

        double Relative(double x) => TimeAt(width, x, duration);
        var rateA = state.RateA(a);
        var rateB = state.Rate(a, b);
        Wave(canvas, a, centerA, amplitude, 0, left, x => state.StartA + Relative(x), TrackA, MidA);
        Wave(canvas, b, centerB, amplitude, 0, left, x => state.StartB + Relative(x), TrackB, MidB, .22);
        Wave(canvas, a, centerA, amplitude, right, width, x => state.StartA + SourceOffset(Relative(x), duration, rateA), TrackA, MidA, .22);
        Wave(canvas, b, centerB, amplitude, left, width, x => state.StartB + SourceOffset(Relative(x), duration, rateB), TrackB, MidB);

        if (mixWidth <= 0)
            return;

        var segment = loop > 0 ? loop : duration;
        for (var start = 0.0; start < duration - 1e-9; start += segment)
        {
            var offset = start;
            var from = X(width, start, duration);
            var to = X(width, Math.Min(duration, start + segment), duration);
            Wave(canvas, a, centerA, amplitude, from, to, x => state.StartA + (Relative(x) - offset) * rateA, TrackA, MidA);
            if (start > 0)
                Line(canvas, from, 0, from, height * .5, LoopBoundary);
        }

        for (var lane = 0; lane < 2; lane++)
        {
            var incoming = lane == 1;
            var top = height * (.055 + .5 * lane);
            var span = height * .39;
            Curve(canvas, left, mixWidth, top, span, x => Automation.Volume(state, incoming, x), Volume,
                jump: Automation.VolumeSwitch(state.Volume, incoming));
            if (state.Volume == VolumeMode.Overlap)
            {
                var edge = incoming ? left : right;
                Line(canvas, edge, top, edge, top + span, Volume, 2);
            }

            if (state.Eq == EqMode.ThreeBands)
            {
                Curve(canvas, left, mixWidth, top, span, x => .5 * Automation.Mid(state, incoming, x), OtherBands);
                Curve(canvas, left, mixWidth, top, span, x => .5 * Automation.Treble(state, incoming, x), OtherBands);
            }
            if (state.Eq != EqMode.None)
                Curve(canvas, left, mixWidth, top, span, x => .5 * Automation.Bass(state, incoming, x), Bass,
                    jump: Automation.BassSwitch(state.Eq));
            double FilterAmount(double x) => Automation.Filter(state, incoming, x);
            if (FilterAmount(0) != 0 || FilterAmount(.5) != 0 || FilterAmount(1) != 0)
                Curve(canvas, left, mixWidth, top, span, x => .5 - .5 * FilterAmount(x), Filter);
            if (!incoming && state.Effect != EffectMode.None)
                Curve(canvas, left, mixWidth, top, span, x => .5 * Automation.EffectSend(state.Effect, x * duration, duration),
                    Effect, jump: Automation.EffectSwitch(state.Effect, duration),
                    start: Automation.EffectStart(state.Effect, duration));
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

    public static double SourceTimeAt(double width, double x, double duration, Transition state, Track a, Track b,
        bool incoming) => SourceOffset(TimeAt(width, x, duration), duration, incoming ? state.Rate(a, b) : state.RateA(a));

    private static double SourceOffset(double seconds, double duration, double rate)
        => seconds < 0 ? seconds : seconds + Math.Min(seconds, duration) * (rate - 1);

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

    private static void Wave(Canvas canvas, Track track, double center, double height, double left, double right,
        Func<double, double> time, SolidColorBrush lowColor, SolidColorBrush midColor, double opacity = .85)
    {
        if (right <= left || track.Waveform is not { } waveform)
            return;

        var count = Math.Min(1600, (int)Math.Ceiling(right - left));
        var step = (right - left) / count;
        var low = new double[count];
        var mid = new double[count];
        var high = new double[count];
        for (var i = 0; i < count; i++)
        {
            var x = left + step * i;
            var peaks = waveform.Peaks(time(x), time(x + step));
            low[i] = height * Math.Sqrt(Math.Min(1, peaks.Bass + .65 * peaks.Mid + .4 * peaks.Treble));
            mid[i] = height * .84 * Math.Sqrt(Math.Min(1, peaks.Mid + .65 * peaks.Treble));
            high[i] = height * .58 * Math.Sqrt(Math.Min(1, peaks.Treble));
        }

        Band(low, lowColor);
        Band(mid, midColor);
        Band(high, Treble);

        void Band(double[] magnitudes, SolidColorBrush color)
        {
            var area = new Polygon { Fill = color, Opacity = opacity };
            area.Points.Add(new Point(left, center));
            for (var i = 0; i < count; i++)
                area.Points.Add(new Point(left + step * (i + .5), center - magnitudes[i]));
            area.Points.Add(new Point(right, center));
            for (var i = count - 1; i >= 0; i--)
                area.Points.Add(new Point(left + step * (i + .5), center + magnitudes[i]));
            canvas.Children.Add(area);
        }
    }

    private static void Curve(Canvas canvas, double left, double width, double top, double span,
        Func<double, double> value, SolidColorBrush stroke, double? jump = null, double start = 0)
    {
        var curve = new Polyline { Stroke = stroke, StrokeThickness = 2 };
        var jumpDrawn = false;
        for (var i = 0; i <= 200; i++)
        {
            var x = start + (1 - start) * i / 200;
            if (!jumpDrawn && jump is double pivot && pivot <= x)
            {
                PointAt(pivot, value(pivot - 1e-9));
                PointAt(pivot, value(Math.Min(1, pivot + 1e-9)));
                jumpDrawn = true;
            }
            PointAt(x, value(x));
        }
        canvas.Children.Add(curve);

        void PointAt(double x, double y) => curve.Points.Add(new Point(left + x * width, top + (1 - y) * span));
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

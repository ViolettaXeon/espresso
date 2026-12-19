using Espresso.Audio;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Input;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private (uint PointerId, double StartX, bool IsTrackB, Transition Original)? timelineDrag;
    private Transition? draggedSettings;
    private (uint PointerId, double StartX, double Origin)? spectrumDrag;
    private double spectrumOrigin;
    private double spectrumSpan = 1;

    private void PlotPressed(object sender, PointerRoutedEventArgs e)
    {
        var point = e.GetCurrentPoint(Plot);
        if (busy || timelineDrag is not null || trackA is null || trackB is null ||
            !point.Properties.IsLeftButtonPressed || !Plot.CapturePointer(e.Pointer))
            return;

        timelineDrag = (e.Pointer.PointerId, point.Position.X, point.Position.Y >= Plot.ActualHeight / 2, settings);
        e.Handled = true;
    }

    private void PlotMoved(object sender, PointerRoutedEventArgs e)
    {
        if (timelineDrag is not { } drag || drag.PointerId != e.Pointer.PointerId ||
            settings != drag.Original || trackA is not { } a || trackB is not { } b)
            return;

        var width = Plot.ActualWidth;
        var duration = drag.Original.Duration(a, b);
        var x = e.GetCurrentPoint(Plot).Position.X;
        // The waveform follows the pointer, so dragging right moves the source point earlier.
        var delta = TimelineDrawing.SourceTimeAt(width, drag.StartX, duration, drag.Original, a, b, drag.IsTrackB)
            - TimelineDrawing.SourceTimeAt(width, x, duration, drag.Original, a, b, drag.IsTrackB);
        var candidate = (drag.IsTrackB
            ? drag.Original with { StartB = drag.Original.StartB + delta }
            : drag.Original with { StartA = drag.Original.StartA + delta }).Fit(a, b);

        if (candidate.Sync)
        {
            var aligned = candidate.Align(a, b);
            candidate = drag.IsTrackB ? candidate with { StartB = aligned.StartB }
                                      : candidate with { StartA = aligned.StartA };
        }
        if (candidate != (draggedSettings ?? settings))
        {
            if (draggedSettings is null)
                StopPreview();
            draggedSettings = candidate;

            refreshing = true;
            StartA.Value = candidate.StartA;
            StartB.Value = candidate.StartB;
            refreshing = false;
            DrawTimeline();
        }
        e.Handled = true;
    }

    private void PlotReleased(object sender, PointerRoutedEventArgs e)
    {
        if (timelineDrag is not { } drag || drag.PointerId != e.Pointer.PointerId)
            return;

        PlotMoved(sender, e);
        var next = draggedSettings;
        timelineDrag = null;
        draggedSettings = null;
        Plot.ReleasePointerCapture(e.Pointer);
        if (next is not null && settings == drag.Original)
        {
            Apply(next);
            if (next != drag.Original)
                Status.Text = drag.IsTrackB ? "Entrada de la pista B ajustada." : "Salida de la pista A ajustada.";
        }
        else
        {
            Refresh();
        }
        e.Handled = true;
    }

    private void PlotCaptureLost(object sender, PointerRoutedEventArgs e)
    {
        if (timelineDrag is not { } drag || drag.PointerId != e.Pointer.PointerId)
            return;

        timelineDrag = null;
        draggedSettings = null;
        Refresh();
    }

    private void SpectrumWheel(object sender, PointerRoutedEventArgs e)
    {
        if ((trackA is null && trackB is null) || SpectrumArea.ActualWidth <= 0)
            return;

        var point = e.GetCurrentPoint(SpectrumArea);
        var fraction = Math.Clamp(point.Position.X / SpectrumArea.ActualWidth, 0, 1);
        var anchor = spectrumOrigin + fraction * spectrumSpan;
        spectrumSpan = Math.Clamp(spectrumSpan * Math.Pow(.8, point.Properties.MouseWheelDelta / 120.0), .1, 1);
        spectrumOrigin = Math.Clamp(anchor - fraction * spectrumSpan, 0, 1 - spectrumSpan);
        if (spectrumDrag is { } drag)
            spectrumDrag = (drag.PointerId, point.Position.X, spectrumOrigin);
        DrawSpectrum();
        e.Handled = true;
    }

    private void SpectrumPressed(object sender, PointerRoutedEventArgs e)
    {
        var point = e.GetCurrentPoint(SpectrumArea);
        if (spectrumDrag is not null || spectrumSpan >= 1 ||
            !point.Properties.IsLeftButtonPressed || !SpectrumArea.CapturePointer(e.Pointer))
            return;

        spectrumDrag = (e.Pointer.PointerId, point.Position.X, spectrumOrigin);
        e.Handled = true;
    }

    private void SpectrumMoved(object sender, PointerRoutedEventArgs e)
    {
        if (spectrumDrag is not { } drag || drag.PointerId != e.Pointer.PointerId || SpectrumArea.ActualWidth <= 0)
            return;

        var x = e.GetCurrentPoint(SpectrumArea).Position.X;
        spectrumOrigin = Math.Clamp(drag.Origin + (drag.StartX - x) / SpectrumArea.ActualWidth * spectrumSpan,
            0, 1 - spectrumSpan);
        DrawSpectrum();
        e.Handled = true;
    }

    private void SpectrumReleased(object sender, PointerRoutedEventArgs e)
    {
        if (spectrumDrag is not { } drag || drag.PointerId != e.Pointer.PointerId)
            return;

        SpectrumMoved(sender, e);
        spectrumDrag = null;
        SpectrumArea.ReleasePointerCapture(e.Pointer);
    }

    private void SpectrumCaptureLost(object sender, PointerRoutedEventArgs e)
    {
        if (spectrumDrag is { } drag && drag.PointerId == e.Pointer.PointerId)
            spectrumDrag = null;
    }

    private void ResetSpectrumClick(object sender, RoutedEventArgs e)
    {
        spectrumOrigin = 0;
        spectrumSpan = 1;
        DrawSpectrum();
    }

    private void DrawTimeline() => TimelineDrawing.Timeline(Timeline, Plot.ActualWidth, Plot.ActualHeight,
        trackA, trackB, draggedSettings ?? settings);

    private void DrawSpectrum()
    {
        TimelineDrawing.Spectrum(Spectrum, SpectrumArea.ActualWidth, SpectrumArea.ActualHeight, trackA, trackB,
            spectrumOrigin, spectrumSpan);
        SpectrumMin.Text = FrequencyLabel(spectrumOrigin);
        SpectrumMax.Text = FrequencyLabel(spectrumOrigin + spectrumSpan);
    }

    private static string FrequencyLabel(double position)
    {
        var frequency = 40 * Math.Pow(400, position);
        return frequency >= 1000 ? $"{frequency / 1000:0.##} kHz" : $"{frequency:0} Hz";
    }
}

using System.Text.Json;
using Espresso.Audio;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using NAudio.Wave;
using Windows.Graphics;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace Espresso.Windows;

public sealed partial class MainWindow : Window
{
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };
    private readonly Stack<Transition> undo = new();
    private readonly Stack<Transition> redo = new();
    private readonly DispatcherTimer playbackTimer = new() { Interval = TimeSpan.FromMilliseconds(33) };
    private Transition settings = new();
    private string? savedProject;
    private Track? trackA;
    private Track? trackB;
    private string? projectPath;
    private CancellationTokenSource? previewTask;
    private WaveOutEvent? player;
    private Preview? audition;
    private bool refreshing = true;
    private bool busy;
    private bool closeAllowed;

    public MainWindow()
    {
        InitializeComponent();
        Title = $"Espresso {App.Version}";
        if (AppWindowTitleBar.IsCustomizationSupported())
        {
            ExtendsContentIntoTitleBar = true;
            SetTitleBar(EspressoTitleBar);
            AppWindow.TitleBar.ButtonBackgroundColor = Microsoft.UI.Colors.Transparent;
            AppWindow.TitleBar.ButtonInactiveBackgroundColor = Microsoft.UI.Colors.Transparent;
            AppWindow.TitleBar.ButtonForegroundColor = Microsoft.UI.Colors.White;
            AppWindow.TitleBar.ButtonInactiveForegroundColor = Microsoft.UI.Colors.LightGray;
        }
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "Espresso.ico"));
        AppWindow.Resize(new SizeInt32(1140, 850));
        AppWindow.Closing += WindowClosing;
        Closed += (_, _) => { updateCancellation.Cancel(); updateTimer?.Stop(); StopCanvas(); StopPreview(); };
        playbackTimer.Tick += (_, _) => { UpdatePlayhead(); UpdatePlayerPosition(); };

        Presets.ItemsSource = Options.Presets;
        Volume.ItemsSource = Options.Volumes;
        Eq.ItemsSource = Options.Equalizers;
        Filter.ItemsSource = Options.Filters;
        Effect.ItemsSource = Options.Effects;
        Loop.ItemsSource = Options.Beats.Select(n => n == 0 ? "Ninguno" : n == 1 ? "Bucle de 1 beat" : $"Bucle de {n} beats").ToArray();
        Bars.ItemsSource = Options.Bars.Select(n => n == 1 ? "1 compás" : $"{n} compases").Append("Segundos").ToArray();
        MixSeconds.Minimum = Transition.MinimumSeconds;
        MixSeconds.Maximum = Transition.MaximumSeconds;
        TargetBpm.Minimum = Transition.MinimumTargetBpm;
        TargetBpm.Maximum = Transition.MaximumTargetBpm;
        Legend.Inlines.Add(new Run { Text = "● Pista A    ", Foreground = TimelineDrawing.TrackA });
        Legend.Inlines.Add(new Run { Text = "● Pista B    ", Foreground = TimelineDrawing.TrackB });
        Legend.Inlines.Add(new Run { Text = "━ Volumen    ", Foreground = TimelineDrawing.Volume });
        Legend.Inlines.Add(new Run { Text = "━ Ecualizador    ", Foreground = TimelineDrawing.Bass });
        Legend.Inlines.Add(new Run { Text = "━ Filtro    ", Foreground = TimelineDrawing.Filter });
        Legend.Inlines.Add(new Run { Text = "━ Efecto", Foreground = TimelineDrawing.Effect });
        fillingSearch = true;
        SearchFilters.ItemsSource = new[] { "Todo", "Canciones", "Videos", "Playlists", "Álbumes", "Artistas" };
        SearchFilters.SelectedIndex = 0;
        fillingSearch = false;
        foreach (var mood in new[] { "Relax", "Dormir", "Triste", "Amor", "Energía", "Sentirse bien", "Fiesta", "Entrenamiento", "Concentración" })
        {
            var chip = new Button { Content = mood, Tag = mood, Style = (Style)Root.Resources["FilterPillButton"] };
            chip.Click += MoodClick;
            MoodFilters.Children.Add(chip);
        }
        LocalPlaylistOrder.SelectedIndex = 0;
        ConfigureShelfScroll(MoodScroller, MoodFilters);
        LoadMusicLibrary();
        ShowPlaylist();
        ShowHome();
        savedProject = SerializeProject();
        Status.Text = "Agrega archivos locales para preparar tu playlist.";
        LoadWindowSettings();
        if (AutoUpdateSetting.IsOn) _ = CheckUpdateAsync();
    }

    private void Refresh()
    {
        refreshing = true;
        Presets.SelectedIndex = (int)settings.Preset;
        Volume.SelectedIndex = (int)settings.Volume;
        Eq.SelectedIndex = (int)settings.Eq;
        Filter.SelectedIndex = (int)settings.Filter;
        Effect.SelectedIndex = (int)settings.Effect;
        WetLevel.Value = settings.EffectLevel;
        FeedbackAmount.Value = settings.EchoFeedback;
        RepeatCount.Value = settings.EchoRepeats;
        RoomTime.Value = settings.ReverbSeconds;
        LevelMatch.IsOn = settings.MatchLevels;
        WetLevel.Visibility = settings.Effect == EffectMode.None ? Visibility.Collapsed : Visibility.Visible;
        RoomTime.Visibility = settings.Effect is EffectMode.ReverbMid or EffectMode.ReverbCut or EffectMode.ReverbEnd
            ? Visibility.Visible : Visibility.Collapsed;
        FeedbackAmount.Visibility = RepeatCount.Visibility = settings.Effect is
            EffectMode.EchoHalfCut or EffectMode.EchoHalfEnd or EffectMode.EchoQuarterThreeCut or
            EffectMode.EchoQuarterThreeEnd or EffectMode.EchoOneCut or EffectMode.EchoOneEnd
            ? Visibility.Visible : Visibility.Collapsed;
        Loop.SelectedIndex = Array.IndexOf(Options.Beats, settings.LoopBeats);
        Bars.SelectedIndex = settings.MixSeconds.HasValue ? Options.Bars.Length : Array.IndexOf(Options.Bars, settings.Bars);
        MixSeconds.Visibility = settings.MixSeconds.HasValue ? Visibility.Visible : Visibility.Collapsed;
        MixSeconds.Value = settings.MixSeconds ?? double.NaN;
        Sync.IsOn = settings.Sync && settings.Preset != Preset.None;
        Sync.IsEnabled = settings.Preset != Preset.None;
        TargetBpm.Value = settings.TargetBpm ?? double.NaN;

        TrackAInfo.Text = TrackLabel(trackA);
        TrackBInfo.Text = TrackLabel(trackB);
        var ready = trackA is not null && trackB is not null;
        var duration = ready ? settings.Duration(trackA!, trackB!) : 0;
        var rateA = settings.RateA(trackA);
        var rateB = settings.Rate(trackA, trackB);
        Bars.IsEnabled = MixSeconds.IsEnabled = settings.Preset != Preset.None && !busy;
        StartA.IsEnabled = ready;
        StartB.IsEnabled = ready;
        StartA.Minimum = 0;
        StartB.Minimum = 0;
        StartA.Maximum = Math.Max(0, (trackA?.Seconds ?? 0) - duration * rateA);
        StartB.Maximum = Math.Max(0, (trackB?.Seconds ?? 0) - duration * rateB);
        StartA.Value = settings.StartA;
        StartB.Value = settings.StartB;

        var hasTempo = trackA?.Bpm is not null && trackB?.Bpm is not null;
        TargetBpm.IsEnabled = Sync.IsOn && hasTempo && !busy;
        SyncInfo.Text = settings.Preset == Preset.None ? "Corte directo de A a B."
            : !hasTempo ? "La sincronización requiere un BPM estimado en ambas pistas."
            : settings.Sync ? $"{settings.MixBpm(trackA):0.#} BPM · A {rateA:P0} · B {rateB:P0}. Se conserva el tono."
            : "Ambas pistas conservan su velocidad.";
        if (settings.MixSeconds is double requested && ready && duration < requested - .005)
            SyncInfo.Text += $" El audio disponible limita la mezcla a {duration:0.##} s.";
        PlotHint.Visibility = ready ? Visibility.Collapsed : Visibility.Visible;
        var editorVisible = Workspace.Visibility == Visibility.Visible;
        UndoButton.IsEnabled = editorVisible && undo.Count > 0 && !busy;
        RedoButton.IsEnabled = editorVisible && redo.Count > 0 && !busy;
        PlayButton.IsEnabled = ready && !busy && previewTask is null && player is null;
        StopButton.IsEnabled = previewTask is not null || player is not null;
        LoadAButton.IsEnabled = LoadBButton.IsEnabled = activeMix is null && !busy;
        EditorTitle.Text = activeMix is not null ? "Personalizar transición" : "Editor de transición";
        UpdatePlaylistButtons();
        SyncShell();
        refreshing = false;

        DrawTimeline();
        DrawSpectrum();
    }

    private static string TrackLabel(Track? track) => track is null ? "Sin audio"
        : $"{track.Name}   ·   {TimeSpan.FromSeconds(track.Seconds):m\\:ss}   ·   {(track.Bpm is double bpm ? $"{bpm:0.#} BPM" : "BPM indeterminado")}";

    private void Apply(Transition next)
    {
        if (trackA is not null && trackB is not null)
            next = next.Fit(trackA, trackB);

        if (settings != next)
        {
            StopPreview();
            undo.Push(settings);
            redo.Clear();
            settings = next;
            RememberMix();
        }
        Refresh();
    }

    private void UndoClick(object sender, RoutedEventArgs e) => RestoreHistory(undo, redo);
    private void RedoClick(object sender, RoutedEventArgs e) => RestoreHistory(redo, undo);

    private void RestoreHistory(Stack<Transition> source, Stack<Transition> destination)
    {
        if (busy || !source.TryPop(out var next))
            return;
        StopPreview();
        destination.Push(settings);
        settings = next;
        RememberMix();
        Refresh();
    }

    private void PresetChanged(object sender, SelectionChangedEventArgs e)
    {
        if (refreshing || Presets.SelectedIndex < 0)
            return;
        var preset = (Preset)Presets.SelectedIndex;
        var next = settings.WithPreset(preset);
        if (trackA is not null && trackB is not null)
        {
            if (preset == Preset.Auto)
            {
                next = PlaylistMix.Suggest(trackA.Timing, trackB.Timing);
                if (activeMix is null) next = next.Suggest(trackA, trackB);
            }
            else if (settings.Preset == Preset.None)
                next = next.Suggest(trackA, trackB);
            else if (next.Sync && preset != Preset.None && preset != Preset.Custom)
                next = next.Align(trackA, trackB);
            else if (preset == Preset.None)
                next = next with { StartA = Math.Min(trackA.Seconds, settings.StartA + settings.Duration(trackA, trackB) / 2) };
        }
        Apply(next);
    }

    private async void SettingChanged(object sender, SelectionChangedEventArgs e)
    {
        if (refreshing || busy || sender is not ComboBox { SelectedIndex: >= 0 } box)
            return;
        var index = box.SelectedIndex;
        var original = settings;
        var next = (box.Name switch
        {
            nameof(Volume) => settings with { Volume = (VolumeMode)index },
            nameof(Eq) => settings with { Eq = (EqMode)index },
            nameof(Filter) => settings with { Filter = (FilterMode)index },
            nameof(Effect) => settings with { Effect = (EffectMode)index },
            _ => settings with { LoopBeats = Options.Beats[index] }
        }) with { Preset = Preset.Custom };

        var isCustom = (box == Volume && next.Volume == VolumeMode.Custom)
            || (box == Eq && next.Eq == EqMode.Custom) || (box == Filter && next.Filter == FilterMode.Custom);
        if (isCustom)
        {
            var curve = box == Volume ? next.VolumeCurve : box == Eq ? next.EqCurve : next.FilterCurve;
            var edited = await EditCurveAsync(box.Header?.ToString() ?? "Curva", curve);
            if (edited is null || settings != original)
            {
                Refresh();
                return;
            }
            next = box == Volume ? next with { VolumeCurve = edited }
                : box == Eq ? next with { EqCurve = edited } : next with { FilterCurve = edited };
        }
        Apply(next);
    }

    private async Task<Curves?> EditCurveAsync(string title, Curves curves)
    {
        busy = true;
        StopPreview();
        Refresh();
        var panel = new StackPanel { Spacing = 8 };
        var values = new[]
        {
            curves.A.Start, curves.A.Middle, curves.A.End,
            curves.B.Start, curves.B.Middle, curves.B.End
        };
        var headers = new[] { "A · Inicio", "A · Centro", "A · Final", "B · Inicio", "B · Centro", "B · Final" };
        var sliders = new Slider[values.Length];
        for (var i = 0; i < values.Length; i++)
        {
            sliders[i] = new Slider { Header = headers[i], Value = values[i] * 100, Maximum = 100, MinWidth = 240 };
            panel.Children.Add(sliders[i]);
        }

        var dialog = new ContentDialog
        {
            Title = $"Personalizar · {title}", Content = new ScrollViewer { Content = panel, MaxHeight = 440 },
            XamlRoot = Root.XamlRoot, PrimaryButtonText = "Aplicar", CloseButtonText = "Cancelar"
        };
        try
        {
            if (await dialog.ShowAsync() != ContentDialogResult.Primary)
                return null;
            var points = sliders.Select(s => s.Value / 100).ToArray();
            return new Curves(new(points[0], points[1], points[2]), new(points[3], points[4], points[5]));
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async void EditSelectedCurveClick(object sender, RoutedEventArgs e)
    {
        if (busy || sender is not Button { Tag: string target })
            return;
        var current = settings;
        var (title, curve) = target switch
        {
            "Volume" => ("Volumen", current.VolumeCurve),
            "Eq" => ("Ecualizador", current.EqCurve),
            _ => ("Filtrar", current.FilterCurve)
        };
        var edited = await EditCurveAsync(title, curve);
        if (edited is null || settings != current)
            return;
        Apply((target switch
        {
            "Volume" => current with { Volume = VolumeMode.Custom, VolumeCurve = edited },
            "Eq" => current with { Eq = EqMode.Custom, EqCurve = edited },
            _ => current with { Filter = FilterMode.Custom, FilterCurve = edited }
        }) with { Preset = Preset.Custom });
    }

    private void BarsChanged(object sender, SelectionChangedEventArgs e)
    {
        if (refreshing || Bars.SelectedIndex < 0)
            return;
        if (Bars.SelectedIndex == Options.Bars.Length)
        {
            var duration = trackA is not null && trackB is not null ? settings.Duration(trackA, trackB) : 5;
            Apply(settings with { MixSeconds = Math.Clamp(Math.Round(duration, 2), Transition.MinimumSeconds, Transition.MaximumSeconds) });
        }
        else
        {
            Apply(settings with { Bars = Options.Bars[Bars.SelectedIndex], MixSeconds = null, OverlapLimit = null });
        }
    }

    private void MixSecondsChanged(NumberBox sender, NumberBoxValueChangedEventArgs args)
    {
        if (!refreshing && settings.MixSeconds.HasValue)
            Apply(settings with { MixSeconds = double.IsFinite(args.NewValue) ? args.NewValue : settings.MixSeconds });
    }

    private void LevelMatchChanged(object sender, RoutedEventArgs args)
    {
        if (!refreshing) Apply(settings with { MatchLevels = LevelMatch.IsOn });
    }

    private void TreatmentChanged(NumberBox sender, NumberBoxValueChangedEventArgs args)
    {
        if (refreshing || !double.IsFinite(args.NewValue)) return;
        var value = (int)Math.Round(args.NewValue);
        Apply(sender == WetLevel ? settings with { EffectLevel = value }
            : sender == FeedbackAmount ? settings with { EchoFeedback = value }
            : sender == RepeatCount ? settings with { EchoRepeats = value }
            : settings with { ReverbSeconds = Math.Round(args.NewValue, 2) });
    }

    private void TargetBpmChanged(NumberBox sender, NumberBoxValueChangedEventArgs args)
    {
        if (!refreshing)
            Apply(settings with { TargetBpm = double.IsFinite(args.NewValue) ? args.NewValue : null });
    }

    private void StartChanged(NumberBox sender, NumberBoxValueChangedEventArgs args)
    {
        if (refreshing || !double.IsFinite(args.NewValue))
            return;
        Apply(sender == StartA ? settings with { StartA = args.NewValue } : settings with { StartB = args.NewValue });
    }

    private void SyncChanged(object sender, RoutedEventArgs e)
    {
        if (refreshing)
            return;
        var next = settings with { Sync = Sync.IsOn };
        if (next.Sync && trackA is not null && trackB is not null)
            next = next.Align(trackA, trackB);
        Apply(next);
    }

    private void SuggestClick(object sender, RoutedEventArgs e)
    {
        if (trackA is null || trackB is null)
            return;
        Apply(settings.Suggest(trackA, trackB));
        Status.Text = "Puntos de mezcla sugeridos.";
    }

    private async void LoadAClick(object sender, RoutedEventArgs e) => await LoadTrackAsync(false);
    private async void LoadBClick(object sender, RoutedEventArgs e) => await LoadTrackAsync(true);

    private async Task LoadTrackAsync(bool incoming)
    {
        if (busy)
            return;
        busy = true;
        try
        {
            var picker = AudioPicker();
            var file = await picker.PickSingleFileAsync();
            if (file is null)
                return;

            StopPreview();
            Status.Text = $"Analizando {file.Name}…";
            Refresh();
            var track = await Task.Run(() => AudioFiles.Load(file.Path));
            if (incoming)
                trackB = track;
            else
                trackA = track;
            if (trackA is not null && trackB is not null)
            {
                if (settings.Preset == Preset.Auto)
                    settings = PlaylistMix.Suggest(trackA.Timing, trackB.Timing);
                settings = settings.Suggest(trackA, trackB);
            }
            undo.Clear();
            redo.Clear();
            Status.Text = trackA is not null && trackB is not null
                ? "Transición preparada. Pulsa Escuchar para probarla."
                : "Pista analizada. Carga la otra para empezar a mezclar.";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo abrir el audio. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async void PlayClick(object sender, RoutedEventArgs e)
    {
        if (busy || trackA is not { } a || trackB is not { } b)
            return;

        StopPreview();
        using var operation = new CancellationTokenSource();
        previewTask = operation;
        var snapshot = settings;
        Status.Text = "Preparando el audio…";
        Refresh();
        var stage = "Renderizar la vista previa";
        try
        {
            var rendered = await Task.Run(() => MixRenderer.Render(a, b, snapshot, operation.Token));
            if (operation.IsCancellationRequested || previewTask != operation)
                return;

            stage = "Abrir la salida WaveOut";
            var output = new WaveOutEvent();
            player = output;
            NowPlayingTitle.Text = "Vista previa de la transición";
            audition = rendered;
            output.Init(new PreviewSource(rendered.Samples));
            output.Volume = (float)(MasterVolume.Value / 100);
            output.PlaybackStopped += (_, args) =>
            {
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (player != output)
                        return;
                    StopPreview();
                    Refresh();
                    if (args.Exception is { } failure)
                        ReportPlaybackError("Enviar muestras a WaveOut", failure);
                    else
                        Status.Text = "Vista previa terminada.";
                });
            };
            output.Play();
            playbackTimer.Start();
            Status.Text = "Reproduciendo la transición…";
        }
        catch (OperationCanceledException) { }
        catch (Exception error)
        {
            if (previewTask == operation)
            {
                StopPreview();
                Refresh();
                ReportPlaybackError(stage, error);
            }
        }
        finally
        {
            if (previewTask == operation)
                previewTask = null;
            if (!operation.IsCancellationRequested)
                Refresh();
        }
    }

    private void ReportPlaybackError(string stage, Exception error)
    {
        var log = App.WriteError("playback.log", stage, error);
        var details = log is null ? "" : " Detalles en %LOCALAPPDATA%\\Espresso\\playback.log.";
        Status.Text = $"Espresso {App.Version} · {stage}. {error.Message}{details}";
    }

    private void StopClick(object sender, RoutedEventArgs e)
    {
        StopPreview();
        Refresh();
        Status.Text = "Reproducción detenida.";
    }

    private void StopPreview()
    {
        previewTask?.Cancel();
        previewTask = null;
        var playlistOperation = playlistPlayback;
        playlistPlayback = null;
        playlistOperation?.Cancel();
        playbackTimer.Stop();
        var previous = player;
        player = null;
        audition = null;
        SurfaceTrack = null;
        UpdatePlayerPosition();
        Playhead.Visibility = Visibility.Collapsed;
        try { previous?.Dispose(); }
        finally { playlistOperation?.Dispose(); }
    }

    private async void SaveClick(object sender, RoutedEventArgs e) => await SaveAsync(false);
    private async void SaveAsClick(object sender, RoutedEventArgs e) => await SaveAsync(true);

    private async Task SaveAsync(bool choose)
    {
        if (busy)
            return;
        busy = true;
        try
        {
            var path = projectPath;
            if (choose || path is null || !Path.GetExtension(path).Equals(".latte", StringComparison.OrdinalIgnoreCase))
            {
                var picker = new FileSavePicker { SuggestedFileName = playlistName };
                picker.FileTypeChoices.Add("Proyecto Espresso", [".latte"]);
                InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
                var selected = await picker.PickSaveFileAsync();
                if (selected is null)
                    return;
                path = selected.Path;
            }

            var project = SerializeProject();
            var pending = $"{path}.{Guid.NewGuid():N}.tmp";
            try
            {
                await File.WriteAllTextAsync(pending, project);
                File.Move(pending, path, true);
            }
            finally
            {
                if (File.Exists(pending))
                    File.Delete(pending);
            }
            projectPath = path;
            savedProject = project;
            Status.Text = $"Proyecto guardado en {Path.GetFileName(path)}.";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo guardar el proyecto. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async void OpenClick(object sender, RoutedEventArgs e)
    {
        if (busy)
            return;
        busy = true;
        try
        {
            if (!await ConfirmDiscardAsync())
                return;
            var picker = new FileOpenPicker();
            picker.FileTypeFilter.Add(".latte");
            picker.FileTypeFilter.Add(".empalme");
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var selected = await picker.PickSingleFileAsync();
            if (selected is null)
                return;
            var project = JsonSerializer.Deserialize<Project>(await File.ReadAllTextAsync(selected.Path), JsonOptions);
            if (project is not { Version: 1 or 2 or 3, Settings.IsValid: true })
                throw new InvalidDataException("El proyecto tiene un formato inválido o una versión incompatible.");

            StopPreview();
            Status.Text = $"Abriendo {selected.Name}…";
            await LoadProjectAsync(project);
            projectPath = selected.Path;
            savedProject = SerializeProject();
            Status.Text = $"Proyecto abierto: {selected.Name}.";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo abrir el proyecto. Verifica que sus pistas sigan en la ubicación original. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async void NewClick(object sender, RoutedEventArgs e)
    {
        if (busy)
            return;
        busy = true;
        try
        {
            if (!await ConfirmDiscardAsync())
                return;
            StopPreview();
            ResetPlaylist();
            projectPath = null;
            ShowPlaylist();
            savedProject = SerializeProject();
            Status.Text = "Agrega archivos locales para preparar tu playlist.";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async void WindowClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (closeAllowed)
            return;
        if (busy)
        {
            args.Cancel = true;
            return;
        }
        if (SerializeProject() == savedProject)
            return;
        args.Cancel = true;
        busy = true;
        try
        {
            if (await ConfirmDiscardAsync())
            {
                closeAllowed = true;
                Close();
            }
        }
        finally
        {
            busy = false;
        }
    }

    private async Task<bool> ConfirmDiscardAsync()
    {
        if (SerializeProject() == savedProject)
            return true;

        var dialog = new ContentDialog
        {
            XamlRoot = Root.XamlRoot, Title = "¿Descartar cambios?",
            Content = "Hay cambios en este proyecto que todavía no se han guardado.",
            PrimaryButtonText = "Descartar", CloseButtonText = "Seguir editando", DefaultButton = ContentDialogButton.Close
        };
        return await dialog.ShowAsync() == ContentDialogResult.Primary;
    }

    private void WorkspaceSizeChanged(object sender, SizeChangedEventArgs e)
    {
        var compact = e.NewSize.Width < 850;
        InspectorColumn.Width = compact ? new GridLength(0) : new GridLength(340);
        Grid.SetColumn(Inspector, compact ? 0 : 1);
        Grid.SetRow(Inspector, compact ? 1 : 0);
        Layout.ColumnSpacing = compact ? 0 : 18;
    }

    private void PlotSizeChanged(object sender, SizeChangedEventArgs e) => DrawTimeline();
    private void SpectrumSizeChanged(object sender, SizeChangedEventArgs e) => DrawSpectrum();

    private void UpdatePlayhead()
    {
        if (player is null || audition is null)
            return;

        var seconds = player.GetPosition() / (double)(Track.SampleRate * sizeof(float) * 2);
        Playhead.Height = Plot.ActualHeight;
        Canvas.SetLeft(Playhead, TimelineDrawing.X(Plot.ActualWidth, seconds - audition.LeadIn, audition.Overlap));
        Playhead.Visibility = Visibility.Visible;
    }
}

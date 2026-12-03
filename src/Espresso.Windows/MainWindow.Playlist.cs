using System.Text.Json;
using Espresso.Audio;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using NAudio.Wave;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private readonly List<PlaylistItem> playlist = [];
    private readonly Dictionary<(Guid From, Guid To), Transition> customMixes = [];
    private (Guid From, Guid To)? activeMix;
    private string playlistName = "Mi playlist";
    private CancellationTokenSource? playlistPlayback;

    private string SerializeProject()
    {
        var document = new PlaylistProject(playlistName,
            playlist.Select(item => new PlaylistFile(item.Id, item.Online is null ? item.Path : null, item.Online)).ToArray(),
            customMixes.Select(pair => new SavedMix(pair.Key.From, pair.Key.To, pair.Value)).ToArray());
        var project = playlist.Count == 0
            ? new Project(2, trackA?.Path, trackB?.Path, settings, document)
            : new Project(playlist.Any(item => item.Online is not null) ? 3 : 2, null, null, new Transition(), document);
        return JsonSerializer.Serialize(project, JsonOptions);
    }

    private async Task LoadProjectAsync(Project project)
    {
        var document = project.Playlist;
        if (document is { } list)
        {
            if (string.IsNullOrWhiteSpace(list.Name) || list.Tracks is null || list.Mixes is null ||
                list.Tracks.Any(item => item is null || item.Id == Guid.Empty || (item.Online is { } online
                    ? !online.IsSong || string.IsNullOrWhiteSpace(online.Title)
                    : string.IsNullOrWhiteSpace(item.Path))))
                throw new InvalidDataException("La playlist del proyecto contiene datos inválidos.");

            var ids = list.Tracks.Select(item => item.Id).ToHashSet();
            if (ids.Count != list.Tracks.Length || list.Mixes.Any(mix => mix is null ||
                mix.Settings is not { IsValid: true } || mix.From == mix.To ||
                !ids.Contains(mix.From) || !ids.Contains(mix.To)) ||
                list.Mixes.Select(mix => (mix.From, mix.To)).Distinct().Count() != list.Mixes.Length)
                throw new InvalidDataException("Las transiciones de la playlist contienen datos inválidos.");
        }

        var entries = await Task.Run(() => (document?.Tracks ?? [])
            .Select(item => item.Online is { } online ? new PlaylistItem(item.Id, "", default, online) :
                new PlaylistItem(item.Id, item.Path!, AudioFiles.Load(item.Path!).Timing)).ToArray());
        var (a, b) = entries.Length == 0
            ? await Task.Run(() => (project.TrackA is { } pathA ? AudioFiles.Load(pathA) : null,
                project.TrackB is { } pathB ? AudioFiles.Load(pathB) : null))
            : (null, null);

        ResetPlaylist();
        playlistName = document?.Name ?? "Mi playlist";
        playlist.AddRange(entries);
        foreach (var mix in document?.Mixes ?? [])
            customMixes.Add((mix.From, mix.To), mix.Settings);

        trackA = a;
        trackB = b;
        settings = a is not null && b is not null ? project.Settings.Fit(a, b) : project.Settings;
        if (a is not null || b is not null)
            ShowEditor();
        else
            ShowPlaylist();
    }

    private void ResetPlaylist()
    {
        playlist.Clear();
        customMixes.Clear();
        playlistName = "Mi playlist";
        LocalPlaylistSearch.Text = "";
        LocalPlaylistOrder.SelectedIndex = 0;
        ClearPairEditor();
    }

    private FileOpenPicker AudioPicker()
    {
        var picker = new FileOpenPicker();
        foreach (var extension in new[] { ".mp3", ".wav", ".flac", ".m4a", ".aac", ".wma" })
            picker.FileTypeFilter.Add(extension);
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
        return picker;
    }

    private void PlaylistClick(object sender, RoutedEventArgs e)
    {
        if (busy)
            return;
        ShowPlaylist();
    }

    private void ManualClick(object sender, RoutedEventArgs e)
    {
        if (!busy && playlist.Count == 0)
            ShowEditor();
    }

    private void ShowEditor()
    {
        HidePages();
        PlaylistView.Visibility = Visibility.Collapsed;
        Workspace.Visibility = Visibility.Visible;
        Workspace.ChangeView(null, 0, null, true);
        Refresh();
    }

    private void ShowPlaylist()
    {
        HidePages();
        Workspace.Visibility = Visibility.Collapsed;
        PlaylistView.Visibility = Visibility.Visible;
        PlaylistName.Text = playlistName;
        FillPlaylist(SelectedPlaylistIndex);
        Refresh();
    }

    private void PlaylistNameChanged(object sender, TextChangedEventArgs e)
    {
        if (sender is TextBox box)
            playlistName = string.IsNullOrWhiteSpace(box.Text) ? "Mi playlist" : box.Text.Trim();
    }

    private void PlaylistSelectionChanged(object sender, SelectionChangedEventArgs e) => UpdatePlaylistButtons();

    private int SelectedPlaylistIndex => PlaylistList.SelectedItem is FrameworkElement { Tag: int index } ? index : -1;

    private void SelectPlaylistIndex(int index) =>
        PlaylistList.SelectedItem = PlaylistList.Items.OfType<FrameworkElement>().FirstOrDefault(row => Equals(row.Tag, index));

    private void LocalPlaylistSearchChanged(object sender, TextChangedEventArgs args) => RefreshPlaylistFilter();

    private void LocalPlaylistOrderChanged(object sender, SelectionChangedEventArgs args) => RefreshPlaylistFilter();

    private void RefreshPlaylistFilter()
    {
        if (PlaylistList is not null && LocalPlaylistOrder is not null && LocalPlaylistSearch is not null)
            FillPlaylist(SelectedPlaylistIndex);
    }

    private void FillPlaylist(int selection = -1)
    {
        PlaylistList.Items.Clear();
        if (PlaylistView.Visibility == Visibility.Visible)
        {
            var cover = playlist.FirstOrDefault(item => item.Online is not null)?.Online;
            var artwork = cover is null ? PlaybackArtwork(244) : Cover(cover, 244);
            artwork.Height = 145;
            PlaylistArtwork.Content = artwork;
        }
        var query = LocalPlaylistSearch.Text.Trim();
        var indices = OrderPlaylist(Enumerable.Range(0, playlist.Count)
            .Where(index => PlaylistMatches(query, playlist[index].Name, playlist[index].Online?.Subtitle)),
            LocalPlaylistOrder.SelectedIndex, index => playlist[index].Name);
        foreach (var i in indices)
        {
            var item = playlist[i];
            var row = new Grid { Tag = i, ColumnSpacing = 14, Padding = new Thickness(8, 9, 8, 9) };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(48) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var details = new StackPanel { Spacing = 3 };
            details.Children.Add(new TextBlock { Text = item.Name, TextTrimming = TextTrimming.CharacterEllipsis });
            var tempo = item.Timing.Bpm is double bpm ? $"{bpm:0.#} BPM" : "BPM indeterminado";
            details.Children.Add(new TextBlock
            {
                Text = item.Path.Length == 0 ? "YouTube Music  ·  BPM pendiente de análisis" :
                    $"{TimeSpan.FromSeconds(item.Timing.Seconds):m\\:ss}  ·  {tempo}",
                FontSize = 12
            });
            Grid.SetColumn(details, 1);
            row.Children.Add(details);
            var artwork = new Border
            {
                Width = 48, Height = 48, CornerRadius = new CornerRadius(8),
                Background = new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 53, 48, 60)),
                Child = new SymbolIcon(Symbol.Audio)
            };
            if (item.Online is { } online)
            {
                var cover = new Image { Stretch = Microsoft.UI.Xaml.Media.Stretch.UniformToFill };
                cover.ImageFailed += (_, _) => artwork.Child = new SymbolIcon(Symbol.Audio);
                cover.Source = new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri($"https://i.ytimg.com/vi/{online.Id}/mqdefault.jpg"));
                artwork.Child = cover;
            }
            row.Children.Add(artwork);

            var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };

            if (i < playlist.Count - 1)
            {
                var next = playlist[i + 1];
                var label = customMixes.ContainsKey((item.Id, next.Id)) ? "Mezcla personalizada" : "Mezcla automática";
                var edit = new Button { Content = "Mixear", Tag = i, VerticalAlignment = VerticalAlignment.Center };
                edit.Click += EditPlaylistMixClick;
                ToolTipService.SetToolTip(edit, $"{label} hacia {next.Name}");
                actions.Children.Add(edit);
            }
            Grid.SetColumn(actions, 2);
            row.Children.Add(actions);
            PlaylistList.Items.Add(row);
        }
        SelectPlaylistIndex(selection);
        LocalPlaylistEmpty.Visibility = query.Length > 0 && PlaylistList.Items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        PlaylistInfo.Text = playlist.Count == 0
            ? "Agrega canciones para analizar el BPM y preparar mixes entre pistas consecutivas."
            : $"{playlist.Count} canciones · {Math.Max(0, playlist.Count - 1)} transiciones";
        UpdatePlaylistButtons();
    }

    private void UpdatePlaylistButtons()
    {
        if (PlaylistList is null || MoveUpButton is null)
            return;
        var selected = SelectedPlaylistIndex;
        var editable = !busy && playlistPlayback is null;
        PlaylistName.IsEnabled = editable;
        AddSongsButton.IsEnabled = editable;
        DownloadSongButton.IsEnabled = editable;
        CatalogButton.IsEnabled = editable;
        PlaySelectedButton.IsEnabled = editable && selected >= 0;
        PlaylistList.IsEnabled = editable;
        ManualButton.Visibility = playlist.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ManualButton.IsEnabled = editable;
        MoveUpButton.IsEnabled = editable && selected > 0;
        MoveDownButton.IsEnabled = editable && selected >= 0 && selected < playlist.Count - 1;
        RemoveSongButton.IsEnabled = editable && selected >= 0;
        PlaylistPlayButton.IsEnabled = editable && playlist.Count > 0;
    }

    private async void AddSongsClick(object sender, RoutedEventArgs e)
    {
        if (busy || playlistPlayback is not null)
            return;
        busy = true;
        Refresh();
        try
        {
            var files = await AudioPicker().PickMultipleFilesAsync();
            if (files.Count == 0)
                return;

            var tracks = new List<PlaylistItem>();
            var failures = new List<string>();
            foreach (var file in files)
            {
                Status.Text = $"Analizando {file.Name}…";
                try
                {
                    var timing = await Task.Run(() => AudioFiles.Load(file.Path).Timing);
                    tracks.Add(new PlaylistItem(Guid.NewGuid(), file.Path, timing));
                }
                catch (Exception error)
                {
                    failures.Add($"{file.Name}: {error.Message}");
                }
            }

            if (tracks.Count > 0)
                AddPlaylistTracks(tracks);

            Status.Text = failures.Count == 0 ? $"Análisis terminado. {tracks.Count} canciones agregadas."
                : $"Agregadas: {tracks.Count}. No se pudieron abrir {failures.Count}: {failures[0]}";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo importar la playlist. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private void AddPlaylistTracks(IEnumerable<PlaylistItem> tracks, bool selectFirst = false)
    {
        if (playlist.Count == 0)
        {
            if (trackA is not null)
                playlist.Add(new PlaylistItem(Guid.NewGuid(), trackA.Path, trackA.Timing));
            if (trackB is not null)
                playlist.Add(new PlaylistItem(Guid.NewGuid(), trackB.Path, trackB.Timing));
            if (playlist.Count == 2)
                customMixes.Add((playlist[0].Id, playlist[1].Id), settings);
            ClearPairEditor();
        }
        var first = playlist.Count;
        playlist.AddRange(tracks);
        ShowPlaylist();
        FillPlaylist(selectFirst && first < playlist.Count ? first : -1);
    }

    private async void DownloadSongClick(object sender, RoutedEventArgs e)
    {
        if (busy || playlistPlayback is not null)
            return;

        busy = true;
        Refresh();
        try
        {
            var link = new TextBox { Header = "Enlace de la canción", PlaceholderText = "https://music.youtube.com/watch?v=…" };
            var dialog = new ContentDialog
            {
                XamlRoot = Root.XamlRoot,
                Title = "Descargar de YouTube",
                Content = link,
                PrimaryButtonText = "Descargar y agregar",
                CloseButtonText = "Cancelar",
                IsPrimaryButtonEnabled = false
            };
            link.TextChanged += (_, _) => dialog.IsPrimaryButtonEnabled = YouTubeDownload.VideoId(link.Text) is not null;
            if (await dialog.ShowAsync() != ContentDialogResult.Primary || YouTubeDownload.VideoId(link.Text) is not { } id)
                return;

            Status.Text = "Descargando y analizando la canción…";
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(3));
            var track = await YouTubeDownload.ImportAsync(id, timeout.Token);
            AddPlaylistTracks([new PlaylistItem(Guid.NewGuid(), track.Path, track.Timing)]);
            Status.Text = $"Canción descargada y agregada. {Path.GetFileName(track.Path)}";
        }
        catch (OperationCanceledException)
        {
            Status.Text = "La descarga tardó demasiado. Inténtalo de nuevo.";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo agregar la canción. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private void ClearPairEditor()
    {
        trackA = trackB = null;
        activeMix = null;
        settings = new Transition();
        undo.Clear();
        redo.Clear();
    }

    private async void EditPlaylistMixClick(object sender, RoutedEventArgs e)
    {
        if (busy || playlistPlayback is not null || sender is not Button { Tag: int index } ||
            index < 0 || index >= playlist.Count - 1)
            return;
        busy = true;
        Refresh();
        try
        {
            Status.Text = $"Preparando la transición hacia {playlist[index + 1].Name}…";
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(6));
            var from = await ResolveTrackAsync(playlist[index], timeout.Token);
            playlist[index] = from;
            var to = await ResolveTrackAsync(playlist[index + 1], timeout.Token);
            playlist[index + 1] = to;
            var (a, b) = await Task.Run(() => (AudioFiles.Load(from.Path) with { DisplayName = from.Online?.Label },
                AudioFiles.Load(to.Path) with { DisplayName = to.Online?.Label }));
            trackA = a;
            trackB = b;
            activeMix = (from.Id, to.Id);
            settings = TransitionFor(from, to).Fit(a, b);
            undo.Clear();
            redo.Clear();
            ShowEditor();
            Status.Text = $"{from.Name} → {to.Name}. Los cambios se guardan en la playlist.";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo abrir la transición. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private Transition TransitionFor(PlaylistItem from, PlaylistItem to) =>
        customMixes.TryGetValue((from.Id, to.Id), out var custom) ? custom : PlaylistMix.Suggest(from.Timing, to.Timing);

    private void RememberMix()
    {
        if (activeMix is not { } pair || trackA is not { } a || trackB is not { } b)
            return;
        if (settings == PlaylistMix.Suggest(a.Timing, b.Timing).Fit(a, b))
            customMixes.Remove(pair);
        else
            customMixes[pair] = settings;
    }

    private void MoveUpClick(object sender, RoutedEventArgs e) => MoveSong(-1);
    private void MoveDownClick(object sender, RoutedEventArgs e) => MoveSong(1);

    private void MoveSong(int direction)
    {
        var index = SelectedPlaylistIndex;
        var target = index + direction;
        if (busy || playlistPlayback is not null || index < 0 || target < 0 || target >= playlist.Count)
            return;
        (playlist[index], playlist[target]) = (playlist[target], playlist[index]);
        ClearPairEditor();
        FillPlaylist(target);
        Refresh();
    }

    private void RemoveSongClick(object sender, RoutedEventArgs e)
    {
        var index = SelectedPlaylistIndex;
        if (busy || playlistPlayback is not null || index < 0)
            return;
        var id = playlist[index].Id;
        playlist.RemoveAt(index);
        foreach (var pair in customMixes.Keys.Where(pair => pair.From == id || pair.To == id).ToArray())
            customMixes.Remove(pair);
        ClearPairEditor();
        FillPlaylist(Math.Min(index, playlist.Count - 1));
        Refresh();
    }

    private void PlaylistPlayClick(object sender, RoutedEventArgs e) => StartPlaylistPlayback(singleTrack: false);
    private void PlaySelectedClick(object sender, RoutedEventArgs e) => StartPlaylistPlayback(singleTrack: true);

    private void StartPlaylistPlayback(bool singleTrack, int? trackIndex = null)
    {
        var selected = trackIndex ?? SelectedPlaylistIndex;
        if (busy || playlist.Count == 0 || playlistPlayback is not null || (singleTrack && (selected < 0 || selected >= playlist.Count)))
            return;

        var entries = singleTrack ? new[] { playlist[selected] } : playlist.ToArray();
        PlayEntries(entries, singleTrack, selected);
    }

    private void PlayEntries(PlaylistItem[] entries, bool singleTrack, int selected = -1)
    {
        if (busy || entries.Length == 0) return;
        StopPreview();
        try
        {
            playlistPlayback = new CancellationTokenSource();
            var token = playlistPlayback.Token;
            var transitions = Enumerable.Range(0, entries.Length - 1)
                .Select(i => customMixes.GetValueOrDefault((entries[i].Id, entries[i + 1].Id))).ToArray();
            var output = new WaveOutEvent();
            player = output;
            SurfaceTrack = singleTrack ? entries[0] : null;
            NowPlayingTitle.Text = SurfaceTrack?.Online?.Title ?? (singleTrack ? entries[0].Name : playlistName);
            output.Init(new PlaylistSource(entries.Length, Load,
                (i, a, b) => transitions[i] ?? PlaylistMix.Suggest(a.Timing, b.Timing), token));
            output.Volume = (float)(MasterVolume.Value / 100);
            output.PlaybackStopped += (_, args) => DispatcherQueue.TryEnqueue(() =>
            {
                if (player != output)
                    return;
                StopPreview();
                Refresh();
                if (args.Exception is { } error)
                    ReportPlaybackError("Reproducir la playlist", error);
                else if (PlayerRepeat.IsChecked == true || (selected >= 0 && singleTrack && PlayerShuffle.IsChecked == true))
                {
                    if (selected < 0) { PlayEntries(entries, singleTrack); return; }
                    if (singleTrack && PlayerShuffle.IsChecked == true && playlist.Count > 1)
                        selected = (selected + Random.Shared.Next(1, playlist.Count)) % playlist.Count;
                    StartPlaylistPlayback(singleTrack, selected);
                }
                else Status.Text = "Reproducción de la playlist terminada.";
            });
            output.Play();
            playbackTimer.Start();
            Status.Text = singleTrack ? $"Escuchando {entries[0].Name}…" : "Reproduciendo la playlist con sus transiciones…";

            Track Load(int index)
            {
                var item = entries[index];
                if (item.Online is not null)
                {
                    using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
                    timeout.CancelAfter(TimeSpan.FromMinutes(3));
                    item = ResolveTrackAsync(item, timeout.Token).GetAwaiter().GetResult();
                    var ready = item;
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        if (player != output)
                            return;
                        var row = playlist.FindIndex(entry => entry.Id == ready.Id);
                        if (SurfaceTrack?.Id == ready.Id) SurfaceTrack = ready;
                        if (row < 0 || playlist[row] == ready)
                            return;
                        playlist[row] = ready;
                        FillPlaylist(SelectedPlaylistIndex);
                    });
                }
                var loaded = AudioFiles.Load(item.Path, item.Timing.Seconds > 0 ? item.Timing : null);
                if (item.Timing.Seconds <= 0)
                {
                    var ready = item with { Timing = loaded.Timing };
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        if (player == output && SurfaceTrack?.Id == ready.Id) SurfaceTrack = ready;
                    });
                }
                return loaded;
            }
        }
        catch (Exception error)
        {
            StopPreview();
            ReportPlaybackError("Abrir la salida de la playlist", error);
        }
        Refresh();
    }
}

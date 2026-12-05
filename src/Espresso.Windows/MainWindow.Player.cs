using Espresso.Audio;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using global::Windows.ApplicationModel.DataTransfer;
using global::Windows.System;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private PlaylistItem? SurfaceTrack { get; set; }
    private Guid? artworkTrackId;
    private bool fullPlayer;
    private AppWindowPresenterKind previousPresenter;

    private void SyncPlayerSurface()
    {
        var track = SurfaceTrack?.Online;
        ShareTrackButton.IsEnabled = LikeTrackButton.IsEnabled = track is not null;
        PlayerVideo.Visibility = track?.Kind == "video" ? Visibility.Visible : Visibility.Collapsed;
        PreviousTrackButton.IsEnabled = NextTrackButton.IsEnabled = !busy && playlist.Count > 0;
        if (artworkTrackId != SurfaceTrack?.Id || PlayerArtwork.Content is null)
        {
            artworkTrackId = SurfaceTrack?.Id;
            PlayerArtwork.Content = PlaybackArtwork(42);
            if (fullPlayer) FullPlayerArtwork.Content = PlaybackArtwork(300);
        }
        SyncCanvas();
        UpdatePlayerPosition();
    }

    private Border PlaybackArtwork(double size)
    {
        if (SurfaceTrack?.Online is { } track) return Cover(track, size);
        return new Border
        {
            Width = size, Height = size, CornerRadius = new CornerRadius(12),
            Background = new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 72, 49, 65)),
            Child = new SymbolIcon(Symbol.Audio)
        };
    }

    private void UpdatePlayerPosition()
    {
        var duration = SurfaceTrack?.Timing.Seconds ?? (audition?.Samples.Length / (Track.SampleRate * 2.0) ?? 0);
        var elapsed = player is null ? 0 : player.GetPosition() / (double)(Track.SampleRate * sizeof(float) * 2);
        PlayerElapsed.Text = FormatPlaybackTime(elapsed);
        PlayerDuration.Text = duration > 0 ? FormatPlaybackTime(duration) : "—";
        PlayerProgress.Value = duration > 0 ? Math.Clamp(elapsed / duration, 0, 1) : 0;
    }

    private static string FormatPlaybackTime(double seconds)
    {
        var time = TimeSpan.FromSeconds(Math.Max(0, seconds));
        return $"{(int)time.TotalMinutes}:{time.Seconds:00}";
    }

    private void FullPlayerClick(object sender, RoutedEventArgs args) => SetFullPlayer(!fullPlayer);

    private void ExitFullPlayer(Microsoft.UI.Xaml.Input.KeyboardAccelerator sender, Microsoft.UI.Xaml.Input.KeyboardAcceleratorInvokedEventArgs args)
    {
        if (!fullPlayer) return;
        SetFullPlayer(false);
        args.Handled = true;
    }

    private void SetFullPlayer(bool enabled)
    {
        if (enabled)
        {
            previousPresenter = AppWindow.Presenter.Kind;
            AppWindow.SetPresenter(AppWindowPresenterKind.FullScreen);
        }
        else
        {
            AppWindow.SetPresenter(previousPresenter);
            ApplyTitleBarStyle();
        }

        fullPlayer = enabled;
        if (enabled)
        {
            CompactPlayerHost.Content = null;
            FullPlayerHost.Content = PlayerControls;
            FullPlayerArtwork.Content = PlaybackArtwork(300);
        }
        else
        {
            FullPlayerHost.Content = null;
            CompactPlayerHost.Content = PlayerControls;
            FullPlayerArtwork.Content = null;
        }
        MiniPlayer.Visibility = PlayerStatusBar.Visibility = PlayerArtwork.Visibility = enabled ? Visibility.Collapsed : Visibility.Visible;
        FullPlayerView.Visibility = enabled ? Visibility.Visible : Visibility.Collapsed;
        FullPlayerIcon.Symbol = enabled ? Symbol.BackToWindow : Symbol.FullScreen;
        Grid.SetRow(PlayerIdentity, enabled ? 0 : 1);
        Grid.SetColumnSpan(PlayerIdentity, enabled ? 3 : 1);
        Grid.SetRow(PlayerPosition, enabled ? 1 : 0);
        Grid.SetRow(PlayerTransport, enabled ? 2 : 1);
        Grid.SetColumn(PlayerTransport, enabled ? 0 : 1);
        Grid.SetColumnSpan(PlayerTransport, enabled ? 3 : 1);
        NowPlayingTitle.FontSize = enabled ? 23 : 14;
        Grid.SetRow(PlayerActions, enabled ? 3 : 1);
        Grid.SetColumn(PlayerActions, enabled ? 0 : 2);
        Grid.SetColumnSpan(PlayerActions, enabled ? 3 : 1);
        PlayerActions.HorizontalAlignment = enabled ? HorizontalAlignment.Center : HorizontalAlignment.Right;
        SyncCanvas();
        TransportPlay.Focus(FocusState.Programmatic);
    }

    private void SkipTrackClick(object sender, RoutedEventArgs args)
    {
        if (busy || playlist.Count == 0) return;
        var index = SurfaceTrack is { } track ? playlist.FindIndex(item => item.Id == track.Id) : SelectedPlaylistIndex;
        var next = sender is Button { Tag: "next" };
        if (index < 0) index = next ? -1 : 0;
        var step = next ? 1 : -1;
        if (next && PlayerShuffle.IsChecked == true && playlist.Count > 1)
            step = Random.Shared.Next(1, playlist.Count);
        var target = (index + step + playlist.Count) % playlist.Count;
        StopPreview();
        SelectPlaylistIndex(target);
        StartPlaylistPlayback(true, target);
    }

    private async void QueueClick(object sender, RoutedEventArgs args)
    {
        var list = new ListView { MaxHeight = 320, ItemsSource = playlist.Select(item => item.Name).ToArray() };
        list.SelectedIndex = SurfaceTrack is { } track ? playlist.FindIndex(item => item.Id == track.Id) : SelectedPlaylistIndex;
        var dialog = new ContentDialog
        {
            XamlRoot = Root.XamlRoot, Title = "Cola", Content = playlist.Count == 0 ? "La cola está vacía." : list,
            PrimaryButtonText = playlist.Count == 0 ? "" : "Escuchar pista", CloseButtonText = "Cerrar",
            IsPrimaryButtonEnabled = list.SelectedIndex >= 0 && !busy
        };
        list.SelectionChanged += (_, _) => dialog.IsPrimaryButtonEnabled = list.SelectedIndex >= 0 && !busy;
        if (await dialog.ShowAsync() != ContentDialogResult.Primary || busy) return;
        StopPreview();
        SelectPlaylistIndex(list.SelectedIndex);
        StartPlaylistPlayback(true, list.SelectedIndex);
    }

    private void ShareTrackClick(object sender, RoutedEventArgs args)
    {
        if (SurfaceTrack?.Online is not { } track) return;
        var data = new DataPackage();
        data.SetText($"https://music.youtube.com/watch?v={track.Id}");
        Clipboard.SetContent(data);
        Microsoft.UI.Xaml.Controls.ToolTipService.SetToolTip(ShareTrackButton, "Enlace copiado");
        Status.Text = "Enlace copiado.";
    }

    private async void LikeTrackClick(object sender, RoutedEventArgs args)
    {
        if (SurfaceTrack?.Online is { } track)
            await Launcher.LaunchUriAsync(new Uri($"https://music.youtube.com/watch?v={track.Id}"));
    }

    private async void VideoTrackClick(object sender, RoutedEventArgs args)
    {
        if (SurfaceTrack?.Online is not { Kind: "video" } track) return;
        if (player?.PlaybackState == NAudio.Wave.PlaybackState.Playing)
        {
            player.Pause();
            SyncShell();
        }
        await Launcher.LaunchUriAsync(new Uri($"https://www.youtube.com/watch?v={track.Id}"));
    }

    private async void TrackDetailsClick(object sender, RoutedEventArgs args)
    {
        await new ContentDialog
        {
            XamlRoot = Root.XamlRoot, Title = NowPlayingTitle.Text,
            Content = new TextBlock { Text = $"{NowPlayingDetail.Text}\nDuración: {PlayerDuration.Text}", TextWrapping = TextWrapping.Wrap },
            CloseButtonText = "Cerrar"
        }.ShowAsync();
    }

    private async void DownloadCurrentClick(object sender, RoutedEventArgs args)
    {
        if (SurfaceTrack?.Online is { } track) await DownloadOnlineAsync(track);
        else Status.Text = "Selecciona una pista de YouTube Music para descargar.";
    }
}

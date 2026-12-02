using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using NAudio.Wave;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private void ShellItemInvoked(NavigationView sender, NavigationViewItemInvokedEventArgs args)
    {
        if (busy || args.InvokedItemContainer is not NavigationViewItem item) return;
        switch (item.Tag as string)
        {
            case "home": ShowHome(); break;
            case "library": ShowMusicLibrary(); break;
            case "account": AccountClick(sender, new RoutedEventArgs()); break;
            case "downloads": ShowLocalLibrary(false); break;
            case "cache": ShowLocalLibrary(true); break;
            case "mix":
                if (playlistPlayback is not null) { Status.Text = "Detén la reproducción para editar una transición."; break; }
                if (playlist.Count >= 2)
                    EditPlaylistMixClick(new Button { Tag = Math.Clamp(PlaylistList.SelectedIndex, 0, playlist.Count - 2) }, new RoutedEventArgs());
                else if (playlist.Count == 0) ShowEditor();
                else Status.Text = "Agrega otra canción para preparar una transición.";
                break;
            case "search": OpenCatalogClick(sender, new RoutedEventArgs()); break;
            case "download": DownloadSongClick(sender, new RoutedEventArgs()); break;
            case "open": OpenClick(sender, new RoutedEventArgs()); break;
            case "settings": ConfigureSonovaultClick(sender, new RoutedEventArgs()); break;
        }
        SyncShell();
    }

    private void LibraryHomeClick(object sender, RoutedEventArgs args) => ShowPlaylist();

    private void ShowHome()
    {
        HidePages();
        HomeView.Visibility = Visibility.Visible;
        Refresh();
        if (!chartsLoaded) _ = LoadChartsAsync();
    }

    private void SyncShell()
    {
        if (Shell is null || HomePlaylistTitle is null || TransportPlay is null) return;
        Shell.SelectedItem = OnlineView.Visibility == Visibility.Visible && onlineMode == "search" ? SearchNav : HomeView.Visibility == Visibility.Visible ? HomeNav :
            Workspace.Visibility == Visibility.Visible || PlaylistView.Visibility == Visibility.Visible ? MixNav : LibraryNav;
        Shell.IsEnabled = !busy;
        GlobalSearch.IsEnabled = !busy;
        OnlineAddAll.Visibility = onlineMode is "search" or "collection" && onlineEntries.Any(x => x.IsSong) ? Visibility.Visible : Visibility.Collapsed;
        OnlineAddAll.IsEnabled = !busy && playlistPlayback is null;
        UndoButton.Visibility = RedoButton.Visibility = Workspace.Visibility == Visibility.Visible ? Visibility.Visible : Visibility.Collapsed;
        HomePlaylistTitle.Text = playlistName;
        HomePlaylistInfo.Text = playlist.Count == 0 ? "Prepara tu primera mezcla con canciones locales o de YouTube Music." :
            $"{playlist.Count} canciones · {Math.Max(0, playlist.Count - 1)} transiciones";
        TransportIcon.Symbol = player?.PlaybackState == PlaybackState.Playing ? Symbol.Pause : Symbol.Play;
        TransportLabel.Text = player?.PlaybackState == PlaybackState.Playing ? "Pausar" : "Reproducir";
        TransportPlay.IsEnabled = !busy && previewTask is null && (player is not null || playlist.Count > 0 || (trackA is not null && trackB is not null));
        PlaylistStopButton.IsEnabled = player is not null || previewTask is not null;
        if (player is null)
        {
            NowPlayingTitle.Text = playlistName;
            NowPlayingDetail.Text = "Elige una canción o reproduce la mezcla";
        }
        else
        {
            NowPlayingDetail.Text = player.PlaybackState == PlaybackState.Paused ? "En pausa" :
                playlistPlayback is not null ? "Reproduciendo desde tu playlist" : "Vista previa de la transición";
        }
    }

    private void TransportPlayClick(object sender, RoutedEventArgs args)
    {
        if (busy) return;
        if (player is not null)
        {
            if (player.PlaybackState == PlaybackState.Playing) player.Pause();
            else player.Play();
            SyncShell();
        }
        else if (Workspace.Visibility == Visibility.Visible && trackA is not null && trackB is not null) PlayClick(sender, args);
        else StartPlaylistPlayback(singleTrack: PlaylistList.SelectedIndex >= 0);
    }

    private void MasterVolumeChanged(object sender, RangeBaseValueChangedEventArgs args)
    {
        if (player is not null) player.Volume = (float)(args.NewValue / 100);
    }
}

using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Espresso.Windows;

public sealed partial class MainWindow
{

    private static async Task<PlaylistItem> ResolveTrackAsync(PlaylistItem item, CancellationToken token)
    {
        if (item.Online is not { } online || File.Exists(item.Path))
            return item;
        var resolved = await YouTubeDownload.ImportAsync(online.Id, token, cache: true).ConfigureAwait(false);
        return item with { Path = resolved.Path, Timing = resolved.Timing };
    }

    private async void OpenCatalogClick(object sender, RoutedEventArgs e)
    {
        if (busy || !await ConfirmLeavePlaylistAsync()) return;
        onlineMode = "search";
        FillOnline([]);
        ShowOnline("Buscar música", "Canciones, videos, playlists, álbumes y artistas de YouTube Music.", true);
        GlobalSearch.Focus(FocusState.Programmatic);
    }

}

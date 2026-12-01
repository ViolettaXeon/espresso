using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private readonly YouTubeAccount youtubeAccount = new();

    private static async Task<PlaylistItem> ResolveTrackAsync(PlaylistItem item, CancellationToken token)
    {
        if (item.Online is not { } online || File.Exists(item.Path))
            return item;
        var resolved = await YouTubeDownload.ImportAsync(online.Id, token, cache: true).ConfigureAwait(false);
        return item with { Path = resolved.Path, Timing = resolved.Timing };
    }

    private void OpenCatalogClick(object sender, RoutedEventArgs e)
    {
        if (busy) return;
        onlineMode = "search";
        FillOnline([]);
        ShowOnline("Buscar música", "Canciones, videos, playlists, álbumes y artistas de YouTube Music.", true);
        GlobalSearch.Focus(FocusState.Programmatic);
    }

    private async Task OpenAccountLibraryAsync()
    {
        var library = new ContentDialog
        {
            XamlRoot = Root.XamlRoot,
            Title = "Biblioteca privada",
            Content = new TextBlock
            {
                Text = youtubeAccount.Connected ? "Consulta tus playlists y videos marcados con Me gusta." :
                    "Selecciona un cliente OAuth de escritorio (JSON) de un proyecto de Google con YouTube Data API habilitada. Después autoriza la lectura en tu navegador.",
                TextWrapping = TextWrapping.Wrap
            },
            PrimaryButtonText = youtubeAccount.Connected ? "Abrir biblioteca" : "Seleccionar JSON",
            SecondaryButtonText = youtubeAccount.Connected ? "Desconectar" : "",
            CloseButtonText = "Cancelar"
        };
        var answer = await library.ShowAsync();
        if (answer == ContentDialogResult.Secondary)
        {
            youtubeAccount.Disconnect();
            Status.Text = "Cuenta de Google desconectada de Espresso.";
        }
        if (answer != ContentDialogResult.Primary)
            return;

        if (!youtubeAccount.Connected)
        {
            var picker = new FileOpenPicker();
            picker.FileTypeFilter.Add(".json");
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var file = await picker.PickSingleFileAsync();
            if (file is null)
                return;
            using var signInTimeout = new CancellationTokenSource(TimeSpan.FromMinutes(3));
            Status.Text = "Autoriza la lectura en Google y vuelve a Espresso…";
            await youtubeAccount.ConnectAsync(file.Path, signInTimeout.Token);
        }

        Status.Text = "Cargando tu biblioteca de YouTube…";
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
        var collections = await youtubeAccount.LibraryAsync(timeout.Token);
        var choice = await SelectCatalogEntriesAsync(collections, "Tu biblioteca", songs: false);
        if (choice.FirstOrDefault() is not { } collection)
            return;
        using var trackTimeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
        var tracks = await youtubeAccount.TracksAsync(collection, trackTimeout.Token);
        if (tracks.Length == 0)
        {
            Status.Text = "La selección de tu biblioteca no contiene canciones disponibles.";
            return;
        }
        var selected = await SelectCatalogEntriesAsync(tracks, collection.Title, songs: true, allowAll: true);
        if (selected.Length > 0)
        {
            AddPlaylistTracks(selected.Select(track => new PlaylistItem(Guid.NewGuid(), "", default, track)), selectFirst: true);
            Status.Text = $"Canciones añadidas desde tu biblioteca: {selected.Length}.";
        }
    }

    private async Task<YouTubeCatalogEntry[]> SelectCollectionAsync(string browseId, string title, CancellationToken token)
    {
        Status.Text = $"Abriendo {title}…";
        var tracks = await YouTubeDownload.CatalogAsync(browseId, "song", browse: true, token);
        if (tracks.Length == 0)
        {
            Status.Text = "La colección está vacía o sus canciones no están disponibles.";
            return [];
        }
        if (browseId.StartsWith("UC", StringComparison.Ordinal))
        {
            var choice = await SelectCatalogEntriesAsync(tracks, title + " · Canciones y álbumes", songs: false);
            if (choice.FirstOrDefault() is not { } item) return [];
            if (item.IsSong) return choice;
            using var albumTimeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
            return await SelectCollectionAsync(item.Id, item.Title, albumTimeout.Token);
        }
        return await SelectCatalogEntriesAsync(tracks, title, songs: true, allowAll: true);
    }

    private async Task<YouTubeCatalogEntry[]> SelectCatalogEntriesAsync(
        YouTubeCatalogEntry[] entries, string title, bool songs, bool allowAll = false)
    {
        var list = new ListView
        {
            ItemsSource = entries,
            DisplayMemberPath = nameof(YouTubeCatalogEntry.Label),
            SelectionMode = songs ? ListViewSelectionMode.Multiple : ListViewSelectionMode.Single,
            MaxHeight = 420,
            MinHeight = 100
        };
        var dialog = new ContentDialog
        {
            XamlRoot = Root.XamlRoot,
            Title = title,
            Content = list,
            PrimaryButtonText = songs ? "Agregar selección" : "Abrir resultado",
            SecondaryButtonText = allowAll ? "Agregar todo" : "",
            CloseButtonText = "Cancelar",
            IsPrimaryButtonEnabled = false
        };
        list.SelectionChanged += (_, _) => dialog.IsPrimaryButtonEnabled = list.SelectedItems.Count > 0;
        return await dialog.ShowAsync() switch
        {
            ContentDialogResult.Primary => entries.Where(list.SelectedItems.Contains).ToArray(),
            ContentDialogResult.Secondary => entries,
            _ => []
        };
    }
}

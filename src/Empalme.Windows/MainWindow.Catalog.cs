using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private readonly YouTubeAccount youtubeAccount = new();
    private string lastSearchQuery = "";
    private int lastSearchCategory;

    private static async Task<PlaylistItem> ResolveTrackAsync(PlaylistItem item, CancellationToken token)
    {
        if (item.Online is not { } online || File.Exists(item.Path))
            return item;
        var resolved = await YouTubeDownload.ImportAsync(online.Id, token, cache: true).ConfigureAwait(false);
        return item with { Path = resolved.Path, Timing = resolved.Timing };
    }

    private async void OpenCatalogClick(object sender, RoutedEventArgs e)
    {
        if (busy || playlistPlayback is not null)
            return;

        busy = true;
        Refresh();
        try
        {
            var query = new TextBox
            {
                Header = "Busca por nombre o pega un enlace",
                PlaceholderText = "Canción, video, playlist, álbum o artista",
                Text = lastSearchQuery,
                MaxLength = 200
            };
            var categories = new ComboBox
            {
                Header = "Tipo de resultado",
                ItemsSource = new[] { "Canciones", "Videos", "Playlists", "Álbumes", "Artistas" },
                SelectedIndex = lastSearchCategory
            };
            var content = new StackPanel { Spacing = 12 };
            content.Children.Add(query);
            content.Children.Add(categories);
            content.Children.Add(new TextBlock
            {
                Text = "Filtra los resultados por tipo. Los videos se agregan como audio para escuchar y mezclar.",
                TextWrapping = TextWrapping.Wrap,
                FontSize = 12
            });
            var dialog = new ContentDialog
            {
                XamlRoot = Root.XamlRoot,
                Title = "YouTube Music",
                Content = content,
                PrimaryButtonText = "Buscar o abrir enlace",
                SecondaryButtonText = "Biblioteca privada",
                CloseButtonText = "Cerrar",
                IsPrimaryButtonEnabled = !string.IsNullOrWhiteSpace(query.Text)
            };
            query.TextChanged += (_, _) => dialog.IsPrimaryButtonEnabled = !string.IsNullOrWhiteSpace(query.Text);
            var action = await dialog.ShowAsync();
            if (action == ContentDialogResult.Secondary)
            {
                await OpenAccountLibraryAsync();
                return;
            }
            if (action != ContentDialogResult.Primary)
                return;

            var input = query.Text.Trim();
            lastSearchQuery = input;
            lastSearchCategory = categories.SelectedIndex;
            var kind = categories.SelectedIndex switch { 1 => "video", 2 => "playlist", 3 => "album", 4 => "artist", _ => "song" };
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
            YouTubeCatalogEntry[] selected;
            if (YouTubeDownload.VideoId(input) is { } video)
            {
                selected = [new YouTubeCatalogEntry(video, $"YouTube · {video}", "", "song")];
            }
            else if (YouTubeDownload.CollectionId(input) is { } collection)
            {
                selected = await SelectCollectionAsync(collection, "Canciones de la colección", timeout.Token);
            }
            else
            {
                Status.Text = "Buscando en YouTube Music…";
                var results = await YouTubeDownload.CatalogAsync(input, kind, browse: false, timeout.Token);
                if (results.Length == 0)
                {
                    Status.Text = "YouTube Music no devolvió resultados para esta búsqueda.";
                    return;
                }

                selected = await SelectCatalogEntriesAsync(results, "Resultados de YouTube Music", kind is "song" or "video");
                if (selected.FirstOrDefault() is { IsSong: false } group)
                {
                    using var browseTimeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
                    selected = await SelectCollectionAsync(group.Id, group.Title, browseTimeout.Token);
                }
            }

            if (selected.Length == 0)
                return;
            AddPlaylistTracks(selected.Select(row => new PlaylistItem(Guid.NewGuid(), "", default, row)), selectFirst: true);
            Status.Text = $"Canciones añadidas desde YouTube Music: {selected.Length}.";
        }
        catch (OperationCanceledException)
        {
            Status.Text = "La consulta de YouTube Music tardó demasiado.";
        }
        catch (Exception error)
        {
            Status.Text = $"No se pudo abrir YouTube Music. {error.Message}";
        }
        finally
        {
            busy = false;
            Refresh();
        }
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

using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media.Imaging;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private readonly string[] searchKinds = ["all", "song", "video", "playlist", "album", "artist"];
    private string onlineMode = "search";
    private bool fillingSearch;
    private YouTubeCatalogEntry[] onlineEntries = [];
    private Action? returnFromOnlineCollection;

    private static bool PlaylistMatches(string query, string title, string? subtitle) =>
        System.Globalization.CultureInfo.CurrentCulture.CompareInfo.IndexOf($"{title} {subtitle}", query,
            System.Globalization.CompareOptions.IgnoreCase | System.Globalization.CompareOptions.IgnoreNonSpace) >= 0;

    private static IEnumerable<T> OrderPlaylist<T>(IEnumerable<T> items, int order, Func<T, string> title) =>
        order switch
        {
            1 => items.Reverse(),
            2 => items.OrderBy(title, StringComparer.CurrentCultureIgnoreCase),
            _ => items
        };

    private void OnlinePlaylistSearchChanged(object sender, TextChangedEventArgs args) => RefreshOnlinePlaylist();

    private void OnlinePlaylistOrderChanged(object sender, SelectionChangedEventArgs args) => RefreshOnlinePlaylist();

    private void RefreshOnlinePlaylist()
    {
        if (OnlinePlaylistTools?.Visibility != Visibility.Visible || OnlinePlaylistSearch is null || OnlinePlaylistOrder is null)
            return;
        var query = OnlinePlaylistSearch.Text.Trim();
        var tracks = OrderPlaylist(onlineEntries.Where(item => PlaylistMatches(query, item.Title, item.Subtitle)),
            OnlinePlaylistOrder.SelectedIndex, item => item.Title).ToArray();
        RenderOnline(tracks);
        OnlinePlaylistEmpty.Visibility = tracks.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void HidePages()
    {
        HomeView.Visibility = PlaylistView.Visibility = Workspace.Visibility = OnlineView.Visibility = SettingsView.Visibility = LibraryView.Visibility = Visibility.Collapsed;
    }

    private void ShowOnline(string title, string subtitle, bool search)
    {
        HidePages();
        OnlineView.Visibility = Visibility.Visible;
        LibraryBack.Visibility = onlineMode is "local" or "collection-loading" or "collection" ? Visibility.Visible : Visibility.Collapsed;
        OnlinePlaylistSummary.Visibility = OnlinePlaylistTools.Visibility = OnlinePlaylistEmpty.Visibility = Visibility.Collapsed;
        OnlineTitle.Visibility = OnlineDescription.Visibility = Visibility.Visible;
        OnlineTitle.Text = title;
        OnlineDescription.Text = subtitle;
        SearchFilters.Visibility = search ? Visibility.Visible : Visibility.Collapsed;
        Refresh();
    }

    private void ShowMusicLibrary()
    {
        onlineMode = "library";
        HidePages();
        LibraryView.Visibility = Visibility.Visible;
        RenderLibrary();
        Refresh();
    }

    private async void GlobalSearchSubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args) => await SearchOnlineAsync();

    private async void SearchFilterChanged(object sender, SelectionChangedEventArgs args)
    {
        if (!fillingSearch && !busy && OnlineView?.Visibility == Visibility.Visible && !string.IsNullOrWhiteSpace(GlobalSearch.Text))
            await SearchOnlineAsync();
    }

    private async Task SearchOnlineAsync()
    {
        if (busy || string.IsNullOrWhiteSpace(GlobalSearch.Text) || !await ConfirmLeavePlaylistAsync()) return;
        busy = true;
        onlineMode = "search";
        ShowOnline("Resultados", "Buscando en YouTube Music…", true);
        OnlineResults.Items.Clear();
        onlineEntries = [];
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
            var query = GlobalSearch.Text.Trim();
            if (query.Length > 200) throw new InvalidOperationException("Usa una búsqueda de hasta 200 caracteres.");
            YouTubeCatalogEntry[] results;
            if (YouTubeDownload.VideoId(query) is { } video)
                results = [new(video, "YouTube · " + video, "Enlace de video", "video")];
            else if (YouTubeDownload.CollectionId(query) is { } id)
                results = await YouTubeDownload.CatalogAsync(id, "song", true, timeout.Token);
            else
                results = await YouTubeDownload.CatalogAsync(query, searchKinds[Math.Clamp(SearchFilters.SelectedIndex, 0, searchKinds.Length - 1)], false, timeout.Token);
            FillOnline(results);
            if (results.Length > 0 && SearchFilters.SelectedIndex == 0) OnlineTitle.Text = "Mejores resultados";
            OnlineDescription.Text = results.Length == 0 ? "No se encontraron resultados para esta búsqueda." : $"{results.Length} resultados · {query}";
        }
        catch (Exception error) { OnlineDescription.Text = error is OperationCanceledException ? "La búsqueda tardó demasiado. Vuelve a intentarlo." : error.Message; }
        finally { busy = false; Refresh(); }
    }

    private void FillOnline(IEnumerable<YouTubeCatalogEntry> entries)
    {
        onlineEntries = entries.ToArray();
        RenderOnline(onlineEntries);
    }

    private void RenderOnline(IEnumerable<YouTubeCatalogEntry> entries)
    {
        OnlineResults.Items.Clear();
        foreach (var item in entries)
        {
            var row = new Grid { Padding = new Thickness(8), ColumnSpacing = 14 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(56) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            if (OnlinePlaylistTools.Visibility == Visibility.Visible)
            {
                row.Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 35, 25, 31));
                row.CornerRadius = new CornerRadius(8);
            }
            row.Children.Add(Cover(item, 48));
            var text = new StackPanel { Spacing = 4, VerticalAlignment = VerticalAlignment.Center };
            text.Children.Add(new TextBlock { Text = item.Title, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(new TextBlock { Text = item.Subtitle.Length > 0 ? item.Subtitle : item.Kind switch { "album" => "Álbum", "artist" => "Artista", "video" => "Video", "song" => "Canción", _ => "Playlist" }, FontSize = 12, TextTrimming = TextTrimming.CharacterEllipsis, Opacity = .7 });
            Grid.SetColumn(text, 1);
            row.Children.Add(text);
            var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, VerticalAlignment = VerticalAlignment.Center };
            var open = new Button { Content = item.IsSong ? "Escuchar" : "Abrir", Tag = item };
            open.Click += OpenOnlineClick;
            actions.Children.Add(open);
            if (item.IsSong)
            {
                var more = new Button { Content = new SymbolIcon(Symbol.More) };
                var menu = new MenuFlyout();
                var add = new MenuFlyoutItem { Text = "Agregar a la mezcla", Tag = item };
                add.Click += (_, _) => AddOnline(item);
                var download = new MenuFlyoutItem { Text = "Descargar audio", Tag = item };
                download.Click += async (_, _) => await DownloadOnlineAsync(item);
                menu.Items.Add(add); menu.Items.Add(download); more.Flyout = menu;
                actions.Children.Add(more);
            }
            Grid.SetColumn(actions, 2); row.Children.Add(actions);
            OnlineResults.Items.Add(row);
        }
        SyncShell();
    }

    private static Border Cover(YouTubeCatalogEntry item, double size)
    {
        var border = new Border { Width = size, Height = size, CornerRadius = new CornerRadius(10),
            Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 79, 52, 65)), Child = new SymbolIcon(Symbol.Audio) };
        if (item.Artwork is { } url)
        {
            var image = new Image { Stretch = Stretch.UniformToFill };
            image.ImageFailed += (_, _) => border.Child = new SymbolIcon(Symbol.Audio);
            image.Source = new BitmapImage(new Uri(url));
            border.Child = image;
        }
        return border;
    }

    private async void OpenOnlineClick(object sender, RoutedEventArgs args)
    {
        if (sender is Button { Tag: YouTubeCatalogEntry item }) await OpenOnlineAsync(item);
    }

    private async Task OpenOnlineAsync(YouTubeCatalogEntry item)
    {
        if (busy) return;
        if (item.IsSong)
        {
            PlayEntries([new PlaylistItem(Guid.NewGuid(), "", default, item)], singleTrack: true);
            return;
        }
        if (HomeView.Visibility == Visibility.Visible)
            returnFromOnlineCollection = ShowHome;
        else if (OnlineView.Visibility == Visibility.Visible && SearchFilters.Visibility == Visibility.Visible)
        {
            var previousEntries = onlineEntries;
            var title = OnlineTitle.Text;
            var description = OnlineDescription.Text;
            returnFromOnlineCollection = () =>
            {
                onlineMode = "search";
                ShowOnline(title, description, true);
                FillOnline(previousEntries);
            };
        }
        else
            returnFromOnlineCollection = ShowMusicLibrary;

        busy = true;
        onlineMode = "collection-loading";
        ShowOnline(item.Title, "Cargando canciones…", false);
        OnlineResults.Items.Clear();
        onlineEntries = [];
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(3));
            var results = item.Kind == "accountPlaylist" ? await YouTubeSession.TracksAsync(item.Id, timeout.Token) :
                await YouTubeDownload.CatalogAsync(item.Id, "song", true, timeout.Token);
            onlineMode = "collection";
            if (item.Kind is "playlist" or "accountPlaylist")
            {
                var cover = Cover(item, 320);
                cover.Height = 190;
                OnlinePlaylistCover.Content = cover;
                OnlinePlaylistName.Text = item.Title;
                OnlinePlaylistInfo.Text = string.IsNullOrWhiteSpace(item.Subtitle)
                    ? $"{results.Length} canciones" : $"{item.Subtitle} · {results.Length} canciones";
                OnlinePlaylistOrder.SelectedIndex = 0;
                OnlinePlaylistSearch.Text = "";
                OnlinePlaylistSummary.Visibility = OnlinePlaylistTools.Visibility = Visibility.Visible;
                OnlineTitle.Visibility = OnlineDescription.Visibility = Visibility.Collapsed;
            }
            FillOnline(results);
            OnlineDescription.Text = results.Length == 0 ? "No hay contenido disponible." : $"{results.Length} resultados · Añade las canciones que quieras a tu mezcla.";
        }
        catch (Exception error) { OnlineDescription.Text = error is OperationCanceledException ? "La consulta tardó demasiado." : error.Message; }
        finally { busy = false; Refresh(); }
    }

    private void PlayOnlineCollectionClick(object sender, RoutedEventArgs args)
    {
        IEnumerable<YouTubeCatalogEntry> tracks = onlineEntries.Where(item => item.IsSong);
        if (sender is Button { Tag: "shuffle" }) tracks = tracks.OrderBy(_ => Random.Shared.Next());
        else tracks = OrderPlaylist(tracks, OnlinePlaylistOrder.SelectedIndex, item => item.Title);
        PlayEntries(tracks.Select(item => new PlaylistItem(Guid.NewGuid(), "", default, item)).ToArray(), singleTrack: false);
    }

    private void ImportOnlineCollectionClick(object sender, RoutedEventArgs args)
    {
        if (busy || playlistPlayback is not null) return;
        var tracks = onlineEntries.Where(item => item.IsSong).Select(item => new PlaylistItem(Guid.NewGuid(), "", default, item)).ToArray();
        if (tracks.Length > 0) AddPlaylistTracks(tracks, true);
    }

    private void AddOnline(YouTubeCatalogEntry item)
    {
        if (busy || playlistPlayback is not null || !item.IsSong) return;
        var stay = OnlineView.Visibility == Visibility.Visible;
        var isPlaylist = OnlinePlaylistSummary.Visibility == Visibility.Visible;
        var title = OnlineTitle.Text;
        var description = OnlineDescription.Text;
        var search = SearchFilters.Visibility == Visibility.Visible;
        AddPlaylistTracks([new PlaylistItem(Guid.NewGuid(), "", default, item)], true);
        if (stay)
        {
            ShowOnline(title, description, search);
            if (isPlaylist)
            {
                OnlineTitle.Visibility = OnlineDescription.Visibility = Visibility.Collapsed;
                OnlinePlaylistSummary.Visibility = OnlinePlaylistTools.Visibility = Visibility.Visible;
                RefreshOnlinePlaylist();
            }
        }
        Status.Text = $"{item.Title} agregada a la mezcla.";
    }

    private void AddAllOnlineClick(object sender, RoutedEventArgs args)
    {
        if (busy || playlistPlayback is not null) return;
        var tracks = onlineEntries.Where(x => x.IsSong).ToArray();
        if (tracks.Length == 0) return;
        var title = OnlineTitle.Text;
        var description = OnlineDescription.Text;
        var search = SearchFilters.Visibility == Visibility.Visible;
        AddPlaylistTracks(tracks.Select(x => new PlaylistItem(Guid.NewGuid(), "", default, x)), true);
        ShowOnline(title, description, search);
        Status.Text = $"{tracks.Length} canciones agregadas a la mezcla.";
    }

    private async Task DownloadOnlineAsync(YouTubeCatalogEntry item)
    {
        if (busy || !item.IsSong) return;
        busy = true; Refresh();
        try
        {
            Status.Text = $"Descargando {item.Title}…";
            using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(5));
            var imported = await YouTubeDownload.ImportAsync(item.Id, timeout.Token);
            Status.Text = $"Descarga terminada · {Path.GetFileName(imported.Path)}. Disponible en Descargado.";
        }
        catch (Exception error) { Status.Text = error is OperationCanceledException ? "La descarga tardó demasiado." : error.Message; }
        finally { busy = false; Refresh(); }
    }

    private async void MoodClick(object sender, RoutedEventArgs args)
    {
        if (busy || sender is not Button { Tag: string query }) return;
        fillingSearch = true;
        GlobalSearch.Text = query;
        SearchFilters.SelectedIndex = Array.IndexOf(searchKinds, "playlist");
        fillingSearch = false;
        await SearchOnlineAsync();
    }

    private void FocusSearch(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        GlobalSearch.Focus(FocusState.Programmatic); args.Handled = true;
    }
}

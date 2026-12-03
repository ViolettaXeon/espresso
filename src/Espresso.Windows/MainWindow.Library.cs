using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private sealed record LibraryEntry(string Title, string Detail, Symbol Icon, global::Windows.UI.Color Color, Action Open, YouTubeCatalogEntry? Track = null);

    private void LibraryOrderChanged(object sender, SelectionChangedEventArgs args) => RenderLibrary();
    private void LibrarySearchChanged(object sender, TextChangedEventArgs args) => RenderLibrary();
    private void LibraryGridChanged(object sender, RoutedEventArgs args) => RenderLibrary();

    private void RenderLibrary()
    {
        if (LibraryTiles is null || LibraryGridMode is null || LibrarySearch is null || LibraryOrder is null) return;

        var favorites = musicLibrary?.Items.FirstOrDefault(item => item.Id == "VLLM");
        var entries = new List<LibraryEntry>
        {
            new(playlistName, "Playlist del proyecto de Espresso", Symbol.Library,
                global::Windows.UI.Color.FromArgb(255, 112, 68, 92), ShowPlaylist),
            new("Me gusta", "Canciones favoritas", Symbol.Favorite, global::Windows.UI.Color.FromArgb(255, 154, 48, 100),
                () => { if (favorites is null) AccountClick(this, new RoutedEventArgs()); else _ = OpenOnlineAsync(favorites); }),
            new("Descargado", "Canciones sin conexión", Symbol.Download, global::Windows.UI.Color.FromArgb(255, 144, 91, 50),
                () => ShowLocalLibrary(false)),
            new("En caché", "Audio preparado para escuchar o mezclar", Symbol.Folder, global::Windows.UI.Color.FromArgb(255, 57, 102, 112),
                () => ShowLocalLibrary(true))
        };
        foreach (var item in musicLibrary?.Items ?? [])
            if (item.Id != "VLLM")
                entries.Add(new(item.Title, string.IsNullOrWhiteSpace(item.Subtitle) ? "Playlist de YouTube Music" : item.Subtitle,
                    Symbol.Audio, default, () => _ = OpenOnlineAsync(item), item));

        var query = LibrarySearch.Text.Trim();
        var results = entries.Where(entry => entry.Title.Contains(query, StringComparison.CurrentCultureIgnoreCase)).ToArray();
        if (LibraryOrder.SelectedIndex == 1)
            results = results.OrderBy(entry => entry.Title, StringComparer.CurrentCultureIgnoreCase).ToArray();

        var gridMode = LibraryGridMode.IsChecked == true;
        LibraryRows.Children.Clear();
        LibraryTiles.Items.Clear();
        LibraryRows.Visibility = gridMode ? Visibility.Collapsed : Visibility.Visible;
        LibraryTiles.Visibility = gridMode ? Visibility.Visible : Visibility.Collapsed;
        LibraryEmpty.Visibility = results.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        foreach (var entry in results)
        {
            var size = gridMode ? 126 : 46;
            var content = new StackPanel { Orientation = gridMode ? Orientation.Vertical : Orientation.Horizontal, Spacing = 10 };
            content.Children.Add(entry.Track is { } track ? Cover(track, size) : new Border
            {
                Width = size, Height = size, CornerRadius = new CornerRadius(8),
                Background = new SolidColorBrush(entry.Color), Child = new SymbolIcon(entry.Icon)
            });
            var labels = new StackPanel { Spacing = 3, VerticalAlignment = VerticalAlignment.Center, MaxWidth = gridMode ? 126 : 440 };
            labels.Children.Add(new TextBlock { Text = entry.Title, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
            labels.Children.Add(new TextBlock { Text = entry.Detail, FontSize = 12, Opacity = .75, TextTrimming = TextTrimming.CharacterEllipsis });
            content.Children.Add(labels);
            var button = new Button
            {
                Content = content, Padding = new Thickness(6, 3, 6, 3), CornerRadius = new CornerRadius(10),
                HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left,
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent), BorderThickness = new Thickness(0)
            };
            button.Click += (_, _) => { if (!busy) entry.Open(); };
            if (gridMode) LibraryTiles.Items.Add(button);
            else LibraryRows.Children.Add(button);
        }
    }
}

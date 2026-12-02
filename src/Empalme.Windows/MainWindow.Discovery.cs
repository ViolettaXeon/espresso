using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private async void LoadDiscoveryClick(object sender, RoutedEventArgs args)
    {
        LoadDiscoveryButton.IsEnabled = false;
        DiscoveryStatus.Text = "Cargando música de YouTube Music…";
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(updateCancellation.Token);
            timeout.CancelAfter(TimeSpan.FromSeconds(45));
            var sections = await Task.WhenAll(
                DiscoverAsync("Mezclas y playlists", "mix musical", "playlist", timeout.Token),
                DiscoverAsync("Videos musicales", "videos musicales", "video", timeout.Token),
                DiscoverAsync("Ánimo y géneros", "playlist música energía relax", "playlist", timeout.Token));

            if (updateCancellation.IsCancellationRequested) return;
            var available = sections.Where(section => section.Items.Length > 0).ToArray();
            if (available.Length > 0)
            {
                DiscoveryShelves.Children.Clear();
                foreach (var section in available)
                    DiscoveryShelves.Children.Add(BuildDiscoveryShelf(section.Title, section.Items));
                LoadDiscoveryButton.Content = "Actualizar descubrimiento";
            }
            DiscoveryStatus.Text = available.Length == 0
                ? "No se pudo cargar música. Comprueba tu conexión y vuelve a intentarlo."
                : available.Length < sections.Length ? "Algunas secciones no están disponibles." : "";
        }
        finally
        {
            if (!updateCancellation.IsCancellationRequested) LoadDiscoveryButton.IsEnabled = true;
        }
    }

    private static async Task<(string Title, YouTubeCatalogEntry[] Items)> DiscoverAsync(
        string title, string query, string kind, CancellationToken token)
    {
        try
        {
            var items = await YouTubeDownload.CatalogAsync(query, kind, false, token);
            return (title, items.Take(10).ToArray());
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            return (title, []);
        }
    }

    private StackPanel BuildDiscoveryShelf(string title, IEnumerable<YouTubeCatalogEntry> items)
    {
        var shelf = new StackPanel { Spacing = 10 };
        shelf.Children.Add(new TextBlock { Text = title, FontSize = 20, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12 };
        foreach (var item in items)
        {
            var content = new StackPanel { Width = 144, Spacing = 6 };
            content.Children.Add(Cover(item, 144));
            content.Children.Add(new TextBlock { Text = item.Title, TextTrimming = TextTrimming.CharacterEllipsis });
            var card = new Button { Content = content, Tag = item, Padding = new Thickness(4), CornerRadius = new CornerRadius(12) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(card, item.Title);
            card.Click += OpenOnlineClick;
            row.Children.Add(card);
        }
        shelf.Children.Add(new ScrollViewer
        {
            Content = row,
            HorizontalScrollMode = ScrollMode.Enabled,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
            VerticalScrollMode = ScrollMode.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Disabled
        });
        return shelf;
    }
}

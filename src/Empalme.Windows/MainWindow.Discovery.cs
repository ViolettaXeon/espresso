using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private bool loadingCharts;
    private bool chartsLoaded;

    private async void LoadDiscoveryClick(object sender, RoutedEventArgs args) => await LoadChartsAsync();

    private async Task LoadChartsAsync()
    {
        if (loadingCharts) return;
        loadingCharts = true;
        LoadDiscoveryButton.IsEnabled = false;
        DiscoveryStatus.Text = "Cargando tendencias de YouTube Music…";
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(updateCancellation.Token);
            timeout.CancelAfter(TimeSpan.FromSeconds(45));
            var items = await YouTubeDownload.ChartsAsync(timeout.Token);
            if (updateCancellation.IsCancellationRequested) return;

            var charts = items.Where(item => item.Kind == "playlist").ToArray();
            var tracks = items.Where(item => item.IsSong).ToArray();
            if (items.Length > 0)
            {
                DiscoveryShelves.Children.Clear();
                if (charts.Length > 0) DiscoveryShelves.Children.Add(BuildDiscoveryShelf("Listas de popularidad", charts));
                if (tracks.Length > 0) DiscoveryShelves.Children.Add(BuildDiscoveryShelf("Música en tendencia", tracks));
                chartsLoaded = true;
            }
            DiscoveryStatus.Text = items.Length == 0 ? "YouTube Music no devolvió tendencias disponibles." : "";
        }
        catch (OperationCanceledException) when (updateCancellation.IsCancellationRequested) { }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            DiscoveryStatus.Text = "No se pudieron cargar las tendencias. Puedes volver a intentarlo.";
        }
        finally
        {
            loadingCharts = false;
            if (!updateCancellation.IsCancellationRequested) LoadDiscoveryButton.IsEnabled = true;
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

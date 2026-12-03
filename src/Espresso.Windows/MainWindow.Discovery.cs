using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private DispatcherTimer? discoveryTimer;
    private bool loadingDiscovery;
    private YouTubeCatalogEntry[] trendingTracks = [];

    private void StartDiscovery()
    {
        discoveryTimer = new DispatcherTimer { Interval = TimeSpan.FromHours(2) };
        discoveryTimer.Tick += (_, _) => _ = LoadDiscoveryAsync();
        discoveryTimer.Start();
        Closed += (_, _) => discoveryTimer.Stop();
        _ = LoadDiscoveryAsync();
    }

    private async Task LoadDiscoveryAsync()
    {
        if (loadingDiscovery) return;
        loadingDiscovery = true;
        if (DiscoveryShelves.Children.Count == 0) DiscoveryStatus.Text = "Cargando música…";
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(updateCancellation.Token);
            timeout.CancelAfter(TimeSpan.FromSeconds(90));
            var feed = await YouTubeDownload.DiscoveryAsync(timeout.Token);
            if (updateCancellation.IsCancellationRequested) return;

            if (feed.Failures is { Length: > 0 })
                App.WriteError("discovery.log", "Consultar catálogo público", new IOException(string.Join("; ", feed.Failures)));

            if (feed.Quick.Length + feed.Mixes.Length + feed.Community.Length + feed.Trending.Length + feed.NewVideos.Length == 0)
            {
                discoveryTimer!.Interval = TimeSpan.FromMinutes(5);
                DiscoveryStatus.Text = feed.Failures is { Length: > 0 }
                    ? "Falló la consulta a YouTube Music. Volveremos a intentarlo en cinco minutos."
                    : "YouTube Music respondió sin contenido disponible. Volveremos a consultar en cinco minutos.";
                return;
            }

            trendingTracks = feed.Trending.Where(item => item.IsSong).DistinctBy(item => item.Id).ToArray();
            DiscoveryShelves.Children.Clear();
            AddDiscoveryShelf("Accesos rápidos", feed.Quick, dice: true);
            AddDiscoveryShelf("Mixes de canciones", feed.Mixes, compact: true);
            AddDiscoveryShelf("Listas de reproducción de la comunidad populares", feed.Community);
            AddDiscoveryShelf("Tendencias mundiales", trendingTracks, compact: true);
            AddDiscoveryShelf("Videos musicales nuevos", feed.NewVideos, wide: true);
            var partial = feed.Failures is { Length: > 0 };
            discoveryTimer!.Interval = partial ? TimeSpan.FromMinutes(5) : TimeSpan.FromHours(2);
            DiscoveryStatus.Text = partial ? "Algunas secciones de YouTube Music no están disponibles." : "";
        }
        catch (OperationCanceledException) when (updateCancellation.IsCancellationRequested) { }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            App.WriteError("discovery.log", "Cargar Inicio", error);
            discoveryTimer!.Interval = TimeSpan.FromMinutes(5);
            DiscoveryStatus.Text = "No se pudo actualizar Inicio. Volveremos a intentarlo en cinco minutos.";
        }
        finally { loadingDiscovery = false; }
    }

    private void AddDiscoveryShelf(string title, YouTubeCatalogEntry[] items, bool compact = false, bool dice = false, bool wide = false)
    {
        if (items.Length == 0 && !dice) return;
        var shelf = new StackPanel { Spacing = 10 };
        shelf.Children.Add(new TextBlock { Text = title, FontSize = 23, Foreground = new Microsoft.UI.Xaml.Media.SolidColorBrush(
            global::Windows.UI.Color.FromArgb(255, 240, 181, 207)), FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
        Button? diceTile = null;
        if (dice)
        {
            var dots = new Canvas { Width = 112, Height = 112 };
            var dotBrush = new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 226, 188, 208));
            foreach (var (x, y) in new[] { (16, 16), (76, 16), (46, 46), (16, 76), (76, 76) })
            {
                var dot = new Microsoft.UI.Xaml.Shapes.Ellipse { Width = 20, Height = 20, Fill = dotBrush };
                Canvas.SetLeft(dot, x);
                Canvas.SetTop(dot, y);
                dots.Children.Add(dot);
            }
            var random = new Button
            {
                Content = dots, Width = 144, Height = 144, CornerRadius = new CornerRadius(14),
                HorizontalContentAlignment = HorizontalAlignment.Center, VerticalContentAlignment = VerticalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Top, HorizontalAlignment = HorizontalAlignment.Center,
                Padding = new Thickness(0), BorderThickness = new Thickness(0),
                Background = new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 77, 51, 66)),
                IsEnabled = trendingTracks.Length > 0
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(random, "Reproducir una canción en tendencia al azar");
            random.Click += async (_, _) =>
            {
                if (trendingTracks.Length > 0)
                    await OpenOnlineAsync(trendingTracks[Random.Shared.Next(trendingTracks.Length)]);
            };
            diceTile = random;
        }

        var groups = dice ? new[] { items.Take(2).ToArray() }.Concat(items.Skip(2).Chunk(3))
            : items.Chunk(compact ? 4 : 1);
        foreach (var group in groups)
        {
            var column = new StackPanel { Spacing = 4, VerticalAlignment = VerticalAlignment.Top };
            if (diceTile is not null)
            {
                var firstCell = new Grid { Width = 152, Height = 178, Padding = new Thickness(4, 4, 4, 0) };
                firstCell.Children.Add(diceTile);
                column.Children.Add(firstCell);
                diceTile = null;
            }
            foreach (var item in group)
            {
                var width = compact ? 300 : wide ? 256 : 144;
                var content = new StackPanel { Width = width, Spacing = 8,
                    Orientation = compact ? Orientation.Horizontal : Orientation.Vertical };
                var artwork = Cover(item, compact ? 44 : 144);
                if (wide) artwork.Width = width;
                content.Children.Add(artwork);
                var details = new StackPanel { MaxWidth = compact ? 238 : width, VerticalAlignment = VerticalAlignment.Center };
                details.Children.Add(new TextBlock { Text = item.Title, TextTrimming = TextTrimming.CharacterEllipsis,
                    FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
                if (compact && !string.IsNullOrWhiteSpace(item.Subtitle))
                    details.Children.Add(new TextBlock { Text = item.Subtitle, FontSize = 12, Opacity = .75, TextTrimming = TextTrimming.CharacterEllipsis });
                content.Children.Add(details);
                var card = new Button { Content = content, Tag = item, Padding = new Thickness(4),
                    CornerRadius = new CornerRadius(12), Background = new Microsoft.UI.Xaml.Media.SolidColorBrush(Microsoft.UI.Colors.Transparent) };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(card, item.Title);
                if (dice)
                {
                    card.Height = 178;
                    card.VerticalContentAlignment = VerticalAlignment.Top;
                }
                card.Click += OpenOnlineClick;
                column.Children.Add(card);
            }
            row.Children.Add(column);
        }
        var scroller = new ScrollViewer { Content = row, HorizontalScrollMode = ScrollMode.Enabled,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Hidden, VerticalScrollMode = ScrollMode.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Disabled };
        ConfigureShelfScroll(scroller, row);
        shelf.Children.Add(scroller);
        DiscoveryShelves.Children.Add(shelf);
    }

    private void ConfigureShelfScroll(ScrollViewer scroller, FrameworkElement items)
    {
        uint? pointerId = null;
        double origin = 0;
        double originOffset = 0;
        var dragging = false;
        Button? pressedButton = null;

        items.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, args) =>
        {
            var properties = args.GetCurrentPoint(scroller).Properties;
            if (properties.IsHorizontalMouseWheel)
                scroller.ChangeView(Math.Clamp(scroller.HorizontalOffset + properties.MouseWheelDelta / 120d * 72, 0, scroller.ScrollableWidth), null, null, true);
            else
                HomeView.ChangeView(null, Math.Clamp(HomeView.VerticalOffset - properties.MouseWheelDelta / 120d * 72, 0, HomeView.ScrollableHeight), null, true);
            args.Handled = true;
        }), true);

        items.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, args) =>
        {
            var point = args.GetCurrentPoint(scroller);
            if (args.Pointer.PointerDeviceType != Microsoft.UI.Input.PointerDeviceType.Mouse ||
                !point.Properties.IsLeftButtonPressed) return;
            pressedButton = null;
            for (var source = args.OriginalSource as DependencyObject; source is not null && source != items;
                source = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(source))
            {
                if (source is not Button button) continue;
                pressedButton = button;
                break;
            }
            pointerId = args.Pointer.PointerId;
            origin = point.Position.X;
            originOffset = scroller.HorizontalOffset;
            dragging = false;
        }), true);

        items.AddHandler(UIElement.PointerMovedEvent, new PointerEventHandler((_, args) =>
        {
            if (pointerId != args.Pointer.PointerId) return;
            var point = args.GetCurrentPoint(scroller);
            if (!point.Properties.IsLeftButtonPressed)
            {
                pointerId = null;
                dragging = false;
                return;
            }
            var distance = point.Position.X - origin;
            if (!dragging && Math.Abs(distance) >= 8 && scroller.ScrollableWidth > 0)
            {
                pressedButton?.ReleasePointerCapture(args.Pointer);
                dragging = items.CapturePointer(args.Pointer);
            }
            if (!dragging) return;
            scroller.ChangeView(Math.Clamp(originOffset - distance, 0, scroller.ScrollableWidth), null, null, true);
            args.Handled = true;
        }), true);

        items.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler((_, args) =>
        {
            if (pointerId != args.Pointer.PointerId) return;
            args.Handled |= dragging;
            pointerId = null;
            dragging = false;
            items.ReleasePointerCapture(args.Pointer);
        }), true);

        items.AddHandler(UIElement.PointerCaptureLostEvent, new PointerEventHandler((_, args) =>
        {
            if (args.OriginalSource != items || pointerId != args.Pointer.PointerId) return;
            pointerId = null;
            dragging = false;
        }), true);
    }
}

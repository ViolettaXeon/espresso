using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private void AccountFlyoutOpening(object sender, object args)
    {
        AccountPanelTitle.Text = YouTubeSession.Connected ? "Administrar sesión" : "Iniciar sesión";
        AccountPanelVersion.Text = $"Espresso {App.Version}";
    }

    private void AccountPanelLoginClick(object sender, RoutedEventArgs args)
    {
        AccountFlyout.Hide();
        AccountClick(sender, args);
    }

    private void OpenSettingsClick(object sender, RoutedEventArgs args)
    {
        AccountFlyout.Hide();
        if (!busy) ShowSettings();
    }

    private void ShowSettings()
    {
        HidePages();
        SettingsView.Visibility = Visibility.Visible;
        Refresh();
    }

    private void LibraryBackClick(object sender, RoutedEventArgs args) => ShowMusicLibrary();

    private Button LibrarySection(string title, string description, Symbol symbol, bool cache)
    {
        var background = cache ? global::Windows.UI.Color.FromArgb(255, 65, 99, 101)
            : global::Windows.UI.Color.FromArgb(255, 128, 82, 48);
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12 };
        row.Children.Add(new Border
        {
            Width = 44,
            Height = 44,
            CornerRadius = new CornerRadius(10),
            Background = new SolidColorBrush(background),
            Child = new SymbolIcon(symbol)
        });
        var labels = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 3 };
        labels.Children.Add(new TextBlock { Text = title, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        labels.Children.Add(new TextBlock { Text = description, FontSize = 12, Opacity = .75 });
        row.Children.Add(labels);
        var button = new Button
        {
            Content = row,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Left,
            Padding = new Thickness(8),
            CornerRadius = new CornerRadius(12)
        };
        button.Click += (_, _) => { if (!busy) ShowLocalLibrary(cache); };
        return button;
    }
}

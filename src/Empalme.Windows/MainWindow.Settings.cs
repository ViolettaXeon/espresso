using Microsoft.UI.Xaml;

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

}

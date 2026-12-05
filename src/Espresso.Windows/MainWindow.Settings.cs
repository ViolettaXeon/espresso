using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using System.Text.Json;

namespace Espresso.Windows;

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

    private async void OpenSettingsClick(object sender, RoutedEventArgs args)
    {
        AccountFlyout.Hide();
        if (!busy && await ConfirmLeavePlaylistAsync()) ShowSettings();
    }

    private void ShowSettings()
    {
        HidePages();
        SettingsView.Visibility = Visibility.Visible;
        if (SettingsSections.SelectedItem is null) SettingsSections.SelectedIndex = 1;
        Refresh();
    }

    private void LibraryBackClick(object sender, RoutedEventArgs args)
    {
        if (busy) return;
        if (onlineMode == "collection" && returnFromOnlineCollection is { } goBack)
            goBack();
        else
            ShowMusicLibrary();
    }


    private sealed record WindowSettings(bool Acrylic = true, bool Compact = true, bool AutoUpdate = true, bool? Midnightly = null, DateTimeOffset? LastCheck = null, bool UpdateNotices = true, bool MacTitleBar = false,
        bool CanvasEnabled = false, bool CanvasWifiOnly = true, int CanvasSize = 256);
    private bool settingsReady;
    private static string WindowSettingsPath => Path.Combine(YouTubeSession.DataFolder, "window-settings.json");

    private void LoadWindowSettings()
    {
        var preferences = new WindowSettings();
        try
        {
            if (File.Exists(WindowSettingsPath))
                preferences = JsonSerializer.Deserialize<WindowSettings>(File.ReadAllText(WindowSettingsPath)) ?? preferences;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException)
        {
            App.WriteError("settings.log", "Cargar configuración", error);
        }
        MacTitleBarSetting.IsEnabled = Microsoft.UI.Windowing.AppWindowTitleBar.IsCustomizationSupported();
        MacTitleBarSetting.IsOn = preferences.MacTitleBar;
        ApplyTitleBarStyle();
        AcrylicSetting.IsOn = preferences.Acrylic;
        CompactSetting.IsOn = preferences.Compact;
        AutoUpdateSetting.IsOn = preferences.AutoUpdate;
        UpdateNoticeSetting.IsOn = preferences.UpdateNotices;
        UpdateChannelSetting.SelectedIndex = (preferences.Midnightly ?? UpdateBuild is not null) ? 1 : 0;
        CanvasEnabledSetting.IsOn = preferences.CanvasEnabled;
        CanvasWifiSetting.IsOn = preferences.CanvasWifiOnly;
        CanvasSizeSetting.SelectedIndex = preferences.CanvasSize switch { 64 => 0, 128 => 1, 512 => 3, _ => 2 };
        lastUpdateCheck = preferences.LastCheck;
        if (lastUpdateCheck is { } date) UpdateLastCheck.Text = date.ToLocalTime().ToString("g");
        SetRailExpanded(!preferences.Compact, animate: false);
        ApplyAcrylic();
        SettingsBuild.Text = $"Espresso {App.Version} · Canal {UpdateBuild ?? "estable"}";
        SettingsSections.SelectedIndex = 1;
        settingsReady = true;
    }

    private void ApplyAcrylic() => SystemBackdrop = AcrylicSetting.IsOn ? new DesktopAcrylicBackdrop() : null;

    private void AppearanceSettingChanged(object sender, RoutedEventArgs args)
    {
        if (!settingsReady) return;
        if (ReferenceEquals(sender, AcrylicSetting)) ApplyAcrylic();
        if (ReferenceEquals(sender, MacTitleBarSetting)) ApplyTitleBarStyle();
        SaveWindowSettings();
    }

    private void SaveWindowSettings()
    {
        try
        {
            Directory.CreateDirectory(YouTubeSession.DataFolder);
            var temporary = WindowSettingsPath + ".tmp";
            File.WriteAllText(temporary, JsonSerializer.Serialize(new WindowSettings(
                AcrylicSetting.IsOn, CompactSetting.IsOn, AutoUpdateSetting.IsOn, UpdateChannelSetting.SelectedIndex == 1, lastUpdateCheck, UpdateNoticeSetting.IsOn, MacTitleBarSetting.IsOn,
                CanvasEnabledSetting.IsOn, CanvasWifiSetting.IsOn, CanvasCacheSize)));
            File.Move(temporary, WindowSettingsPath, overwrite: true);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            App.WriteError("settings.log", "Guardar configuración", error);
            Status.Text = "No se pudo guardar la configuración.";
        }
    }

    private void SettingsSearchChanged(object sender, TextChangedEventArgs args)
    {
        if (SettingsSections is null) return;
        var query = SettingsSearch.Text.Trim();
        foreach (var item in SettingsSections.Items.OfType<ListBoxItem>())
        {
            var title = item.Content switch
            {
                Border { Child: Grid row } => row.Children.OfType<StackPanel>()
                    .SelectMany(panel => panel.Children.OfType<TextBlock>()).FirstOrDefault()?.Text ?? "",
                _ => ""
            };
            item.Visibility = query.Length == 0 || title.Contains(query, StringComparison.CurrentCultureIgnoreCase)
                ? Visibility.Visible : Visibility.Collapsed;
        }
    }

    private void SettingsSectionChanged(object sender, SelectionChangedEventArgs args)
    {
        if (AppearanceSettings is null || UpdateSettings is null || CanvasSettings is null ||
            SettingsSections.SelectedItem is not ListBoxItem item) return;
        var updates = item.Tag as string == "updates";
        var canvas = item.Tag as string == "canvas";
        SettingsTitle.Text = canvas ? "Canvas" : updates ? "Actualizaciones" : "Apariencia";
        AppearanceSettings.Visibility = updates || canvas ? Visibility.Collapsed : Visibility.Visible;
        CanvasSettings.Visibility = canvas ? Visibility.Visible : Visibility.Collapsed;
        if (canvas && settingsReady) _ = UpdateCanvasUsageAsync(CanvasCacheSize * CanvasClips.MiB);
        UpdateSettings.Visibility = updates ? Visibility.Visible : Visibility.Collapsed;
    }

    private void CloseSettingsClick(object sender, RoutedEventArgs args) => ShowHome();

    private async void UpdateChannelChanged(object sender, SelectionChangedEventArgs args)
    {
        if (!settingsReady) return;
        if (UpdateChannelSetting.SelectedIndex < 0) return;
        UpdateLatest.Text = "Última disponible: pendiente de consulta";
        updateTimer?.Stop();
        updateTimer = null;
        SaveWindowSettings();
        await CheckUpdateAsync(true);
    }
}

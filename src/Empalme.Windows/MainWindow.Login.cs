using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Web.WebView2.Core;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private MusicLibrary? musicLibrary;
    private static string LibraryCachePath => Path.Combine(YouTubeSession.DataFolder, "youtube-library.json");
    private CoreWebView2Environment? loginEnvironment;

    private async Task<CoreWebView2Environment> LoginEnvironmentAsync() => loginEnvironment ??=
        await CoreWebView2Environment.CreateWithOptionsAsync("", Path.Combine(YouTubeSession.DataFolder, "WebView2"), new CoreWebView2EnvironmentOptions());

    private async void AccountClick(object sender, RoutedEventArgs args)
    {
        if (busy) return;
        busy = true;
        Refresh();
        try
        {
            if (YouTubeSession.Connected)
            {
                var dialog = new ContentDialog
                {
                    XamlRoot = Root.XamlRoot, Title = musicLibrary?.Account ?? "Cuenta de YouTube Music",
                    Content = "Actualiza las playlists y Me gusta de tu cuenta. Los cambios que hagas en las mezclas de Espresso permanecen locales.",
                    PrimaryButtonText = "Sincronizar", SecondaryButtonText = "Cerrar sesión", CloseButtonText = "Cancelar"
                };
                var answer = await dialog.ShowAsync();
                if (answer == ContentDialogResult.Primary) await SyncMusicLibraryAsync();
                else if (answer == ContentDialogResult.Secondary)
                {
                    YouTubeSession.Disconnect();
                    musicLibrary = null;
                    File.Delete(LibraryCachePath);
                    var web = new WebView2 { Width = 1, Height = 1, Opacity = 0, IsHitTestVisible = false };
                    Root.Children.Add(web);
                    try
                    {
                        await web.EnsureCoreWebView2Async(await LoginEnvironmentAsync());
                        await web.CoreWebView2.Profile.ClearBrowsingDataAsync();
                    }
                    finally { web.Close(); Root.Children.Remove(web); }
                    RenderHomeCards();
                    ShowHome();
                    Status.Text = "Sesión desconectada y datos de acceso borrados de este equipo.";
                }
            }
            else await LoginWithGoogleAsync();
        }
        catch (Exception) { Status.Text = "No se pudo completar el acceso. Comprueba la conexión y que Microsoft Edge WebView2 Runtime esté instalado. Google puede rechazar navegadores integrados."; }
        finally { busy = false; Refresh(); }
    }

    private async Task LoginWithGoogleAsync()
    {
        var web = new WebView2 { Height = 470, MinWidth = 620 };
        var help = new TextBlock { Text = "Inicia sesión en Google. Cuando regreses a YouTube Music, elige Usar esta cuenta. Puedes cambiar de cuenta dentro de YouTube Music antes de continuar.", TextWrapping = TextWrapping.Wrap };
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(help);
        panel.Children.Add(web);
        var dialog = new ContentDialog
        {
            XamlRoot = Root.XamlRoot, Title = "Iniciar sesión en YouTube Music", Content = panel,
            PrimaryButtonText = "Usar esta cuenta", CloseButtonText = "Cancelar", IsPrimaryButtonEnabled = false
        };
        dialog.Resources["ContentDialogMaxWidth"] = 900d;
        dialog.Opened += async (_, _) =>
        {
            try
            {
                await web.EnsureCoreWebView2Async(await LoginEnvironmentAsync());
                web.CoreWebView2.Settings.AreDevToolsEnabled = false;
                web.CoreWebView2.Settings.AreDefaultContextMenusEnabled = false;
                web.CoreWebView2.NewWindowRequested += (_, e) => e.Handled = true;
                web.CoreWebView2.NavigationStarting += (_, e) =>
                {
                    if (!Uri.TryCreate(e.Uri, UriKind.Absolute, out var uri) || uri.Scheme != "https" ||
                        uri.Host is not ("music.youtube.com" or "www.youtube.com" or "accounts.google.com" or "consent.google.com" or "consent.youtube.com")) e.Cancel = true;
                };
                web.CoreWebView2.NavigationCompleted += (_, _) => dialog.IsPrimaryButtonEnabled =
                    Uri.TryCreate(web.CoreWebView2.Source, UriKind.Absolute, out var uri) && uri.Scheme == "https" && uri.Host == "music.youtube.com";
                web.Source = new Uri("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F");
            }
            catch (Exception) { help.Text = "No se pudo abrir WebView2. Instala Microsoft Edge WebView2 Runtime y vuelve a intentarlo."; }
        };
        dialog.PrimaryButtonClick += async (_, e) =>
        {
            var deferral = e.GetDeferral();
            e.Cancel = true;
            dialog.IsPrimaryButtonEnabled = false;
            try
            {
                var core = web.CoreWebView2;
                if (!Uri.TryCreate(core.Source, UriKind.Absolute, out var uri) || uri.Scheme != "https" || uri.Host != "music.youtube.com") return;
                var cookies = await core.CookieManager.GetCookiesAsync("https://music.youtube.com/");
                if (!cookies.Any(c => c.Name is "SAPISID" or "__Secure-3PAPISID" or "__Secure-1PAPISID"))
                    throw new InvalidOperationException();
                var script = "JSON.stringify({VisitorData:globalThis.ytcfg?.get?.('VISITOR_DATA')||'',DataSyncId:globalThis.ytcfg?.get?.('DATASYNC_ID')||'',AuthUser:String(globalThis.ytcfg?.get?.('SESSION_INDEX')||'0')})";
                var encoded = await core.ExecuteScriptAsync(script);
                using var data = JsonDocument.Parse(JsonSerializer.Deserialize<string>(encoded) ?? "{}");
                var session = new MusicSession(string.Join("; ", cookies.Select(c => $"{c.Name}={c.Value}")),
                    data.RootElement.GetProperty("VisitorData").GetString() ?? "", data.RootElement.GetProperty("DataSyncId").GetString() ?? "",
                    data.RootElement.GetProperty("AuthUser").GetString() ?? "0");
                help.Text = "Comprobando la cuenta y sincronizando playlists…";
                using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
                var library = await YouTubeSession.LibraryAsync(timeout.Token, session);
                YouTubeSession.Save(session);
                SaveMusicLibrary(library);
                e.Cancel = false;
            }
            catch (Exception) { help.Text = "No se pudo verificar la cuenta. Comprueba que YouTube Music haya terminado de iniciar sesión y vuelve a intentarlo. No se guardó una sesión nueva."; }
            finally { dialog.IsPrimaryButtonEnabled = true; deferral.Complete(); }
        };
        try
        {
            if (await dialog.ShowAsync() == ContentDialogResult.Primary)
            {
                ShowMusicLibrary();
                Status.Text = "Cuenta conectada. Biblioteca sincronizada desde YouTube Music.";
            }
        }
        finally { web.Close(); }
    }

    private void SaveMusicLibrary(MusicLibrary library)
    {
        Directory.CreateDirectory(YouTubeSession.DataFolder);
        var pending = LibraryCachePath + ".tmp";
        File.WriteAllText(pending, JsonSerializer.Serialize(library));
        File.Move(pending, LibraryCachePath, true);
        musicLibrary = library;
        RenderHomeCards();
    }

    private async Task SyncMusicLibraryAsync()
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(2));
        Status.Text = "Sincronizando la biblioteca de YouTube Music…";
        var library = await YouTubeSession.LibraryAsync(timeout.Token);
        SaveMusicLibrary(library);
        ShowMusicLibrary();
        Status.Text = $"Biblioteca actualizada · {DateTime.Now:t}.";
    }

    private async void RefreshLibraryClick(object sender, RoutedEventArgs args)
    {
        if (busy) return;
        if (!YouTubeSession.Connected) { AccountClick(sender, args); return; }
        busy = true;
        Refresh();
        try { await SyncMusicLibraryAsync(); }
        catch (Exception error) { Status.Text = error is OperationCanceledException ? "La sincronización tardó demasiado." : "No se pudo sincronizar. Comprueba tu conexión o vuelve a iniciar sesión desde Cuenta."; }
        finally { busy = false; Refresh(); }
    }

    private void LoadMusicLibrary()
    {
        try
        {
            if (YouTubeSession.Connected && File.Exists(LibraryCachePath))
                musicLibrary = JsonSerializer.Deserialize<MusicLibrary>(File.ReadAllText(LibraryCachePath));
        }
        catch (Exception error) when (error is IOException or JsonException or UnauthorizedAccessException) { }
        RenderHomeCards();
    }
}

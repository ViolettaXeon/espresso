using System.Reflection;
using System.Diagnostics;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private readonly CancellationTokenSource updateCancellation = new();
    private DispatcherTimer? updateTimer;

    private static string? UpdateBuild { get; } = typeof(App).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
        .SingleOrDefault(attribute => attribute.Key == "MidnightlyBuild") is { } metadata ? $"midnightly-{metadata.Value}" : null;

    private bool checkingUpdate;
    private DateTimeOffset? lastUpdateCheck;

    private async void CheckForUpdatesClick(object sender, RoutedEventArgs args) => await CheckUpdateAsync(true);

    private async Task CheckUpdateAsync(bool manual = false)
    {
        if (checkingUpdate || updateTimer is not null)
        {
            if (manual) Status.Text = updateTimer is not null ? "Hay una actualización preparada. Guarda los cambios y detén la reproducción para instalarla." : "Ya se está comprobando o descargando una actualización.";
            return;
        }
        Window? downloadWindow = null;
        checkingUpdate = true;
        UpdateChannelSetting.IsEnabled = false;
        UpdateCheckState.Text = "Buscando actualizaciones…";
        if (manual) Status.Text = "Buscando actualizaciones en GitHub…";
        try
        {
            using var http = new HttpClient { Timeout = TimeSpan.FromMinutes(15) };
            http.DefaultRequestHeaders.UserAgent.ParseAdd("Espresso/" + App.Version);
            var token = updateCancellation.Token;
            var build = UpdateBuild is { } channel ? channel["midnightly-".Length..] : null;
            var midnightly = UpdateChannelSetting.SelectedIndex == 1;
            if (build is not null && !int.TryParse(build, out _))
                throw new InvalidDataException("Identificador midnightly inválido.");

            var endpoint = midnightly ? "releases?per_page=100" : "releases/latest";
            using var response = await http.GetAsync("https://api.github.com/repos/ViolettaXeon/espresso/" + endpoint, token);
            response.EnsureSuccessStatusCode();
            using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));
            lastUpdateCheck = DateTimeOffset.Now;
            UpdateLastCheck.Text = lastUpdateCheck.Value.ToLocalTime().ToString("g");
            SaveWindowSettings();
            var release = midnightly
                ? json.RootElement.EnumerateArray()
                    .Where(candidate => !candidate.GetProperty("draft").GetBoolean() && candidate.GetProperty("prerelease").GetBoolean())
                    .Where(candidate => MidnightlyNumber(candidate) > 0)
                    .OrderByDescending(MidnightlyNumber).FirstOrDefault()
                : json.RootElement;
            if (release.ValueKind == JsonValueKind.Undefined)
            {
                UpdateLatest.Text = "Última disponible: sin publicaciones en este canal";
                UpdateCheckState.Text = "No hay compilaciones Midnightly disponibles.";
                if (manual) Status.Text = UpdateCheckState.Text;
                return;
            }
            var tag = release.GetProperty("tag_name").GetString()!;
            UpdateLatest.Text = $"Última disponible: {tag}";
            if (midnightly && build is not null && MidnightlyNumber(release) <= int.Parse(build))
            {
                UpdateCheckState.Text = "Espresso está actualizado";
                if (manual) Status.Text = UpdateCheckState.Text;
                return;
            }
            if (!midnightly && (release.GetProperty("draft").GetBoolean() || release.GetProperty("prerelease").GetBoolean() ||
                !tag.StartsWith('v') || !Version.TryParse(tag[1..], out var stable) || (build is null && stable <= Version.Parse(App.Version))))
            {
                UpdateCheckState.Text = "Espresso está actualizado";
                if (manual) Status.Text = "Ya tienes la última versión estable de Espresso.";
                return;
            }
            UpdateCheckState.Text = $"Descargando {tag}…";
            var name = $"Espresso-{tag}-win-x64.zip";
            var asset = release.GetProperty("assets").EnumerateArray().First(a => a.GetProperty("name").GetString() == name);
            var url = asset.GetProperty("browser_download_url").GetString();
            if (url != $"https://github.com/ViolettaXeon/espresso/releases/download/{tag}/{name}") return;
            var digest = asset.GetProperty("digest").GetString();
            if (digest is null || !digest.StartsWith("sha256:") || digest.Length != 71 || !digest[7..].All(Uri.IsHexDigit)) return;
            var expectedSize = asset.GetProperty("size").GetInt64();
            if (expectedSize is <= 0 or > 1024L * 1024 * 1024) return;
            var installId = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(AppContext.BaseDirectory.ToUpperInvariant())))[..16];
            var cache = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Espresso", "Updates", installId);
            Directory.CreateDirectory(cache);
            var attempt = Path.Combine(cache, "attempt.txt");
            if (!manual && File.Exists(attempt) && File.ReadAllText(attempt) == tag) return;
            var stage = Path.Combine(cache, Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(stage);
            var zip = Path.Combine(stage, name);
            var details = new TextBlock { Text = "Conectando con GitHub…", TextWrapping = TextWrapping.Wrap };
            var progress = new ProgressBar { Maximum = 100, IsIndeterminate = true };
            if (manual || UpdateNoticeSetting.IsOn)
            {
                var panel = new StackPanel { Padding = new Thickness(20), Spacing = 12 };
                panel.Children.Add(new TextBlock
                {
                    Text = "Actualización de Espresso", FontSize = 20,
                    FontWeight = Microsoft.UI.Text.FontWeights.SemiBold
                });
                panel.Children.Add(new TextBlock { Text = $"Descargando {tag}", TextWrapping = TextWrapping.Wrap });
                panel.Children.Add(progress);
                panel.Children.Add(details);

                var hide = new Button { Content = "Ocultar", HorizontalAlignment = HorizontalAlignment.Right, MinWidth = 85 };
                hide.Click += (_, _) => downloadWindow?.Close();
                var systemBackground = new global::Windows.UI.ViewManagement.UISettings()
                    .GetColorValue(global::Windows.UI.ViewManagement.UIColorType.Background);
                var dark = systemBackground.R + systemBackground.G + systemBackground.B < 384;
                Microsoft.UI.Xaml.Media.SolidColorBrush Neutral(byte shade) =>
                    new(global::Windows.UI.Color.FromArgb(255, shade, shade, shade));
                var footer = new Border
                {
                    Padding = new Thickness(16, 10, 16, 10), Child = hide,
                    BorderThickness = new Thickness(0, 1, 0, 0),
                    BorderBrush = Neutral(dark ? (byte)75 : (byte)215),
                    Background = Neutral(dark ? (byte)32 : (byte)235)
                };
                var content = new Grid
                {
                    RequestedTheme = dark ? ElementTheme.Dark : ElementTheme.Light,
                    Background = Neutral(dark ? (byte)51 : (byte)248)
                };
                content.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
                content.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
                content.Children.Add(panel);
                Grid.SetRow(footer, 1);
                content.Children.Add(footer);
                downloadWindow = new Window { Title = "Actualización de Espresso", Content = content };
                downloadWindow.AppWindow.Resize(new global::Windows.Graphics.SizeInt32(520, 260));
                downloadWindow.Closed += (_, _) => downloadWindow = null;
                downloadWindow.Activate();
            }
            var lastReport = Stopwatch.StartNew();
            using (var download = await http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, token))
            {
                download.EnsureSuccessStatusCode();
                await using var input = await download.Content.ReadAsStreamAsync(token);
                await using var output = File.Create(zip);
                var buffer = new byte[81920];
                long total = 0;
                int count;
                while ((count = await input.ReadAsync(buffer, token)) != 0)
                {
                    total += count;
                    if (total > expectedSize) throw new InvalidDataException("Tamaño de actualización incorrecto.");
                    await output.WriteAsync(buffer.AsMemory(0, count), token);
                    if (downloadWindow is not null && (lastReport.ElapsedMilliseconds >= 125 || total == expectedSize))
                    {
                        progress.IsIndeterminate = false;
                        progress.Value = 100.0 * total / expectedSize;
                        details.Text = $"{progress.Value:0}% · {total / 1048576.0:0.0} de {expectedSize / 1048576.0:0.0} MiB";
                        lastReport.Restart();
                    }
                }
                if (total != expectedSize) throw new InvalidDataException("Actualización incompleta.");
            }
            if (downloadWindow is not null) { progress.IsIndeterminate = true; details.Text = "Verificando SHA-256…"; }
            await using (var file = File.OpenRead(zip))
                if (!Convert.ToHexString(await SHA256.HashDataAsync(file, token)).Equals(digest[7..], StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException("SHA-256 de actualización incorrecto.");
            var helper = Path.Combine(stage, "Espresso.Updater.exe");
            File.Copy(Path.Combine(AppContext.BaseDirectory, "Espresso.Updater.exe"), helper);
            updateTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
            updateTimer.Tick += (_, _) =>
            {
                if (busy || player is not null || previewTask is not null || playlistPlayback is not null || timelineDrag is not null ||
                    Microsoft.UI.Xaml.Media.VisualTreeHelper.GetOpenPopupsForXamlRoot(Root.XamlRoot).Count != 0 ||
                    SerializeProject() != savedProject) return;
                updateTimer.Stop();
                try
                {
                    var start = new ProcessStartInfo(helper) { UseShellExecute = false, CreateNoWindow = true };
                    foreach (var arg in new[] { Environment.ProcessId.ToString(), Path.TrimEndingDirectorySeparator(AppContext.BaseDirectory), zip, digest[7..], tag }) start.ArgumentList.Add(arg);
                    File.WriteAllText(attempt, tag);
                    using var updater = Process.Start(start) ?? throw new IOException("No se pudo iniciar el actualizador.");
                    closeAllowed = true;
                    Close();
                }
                catch (Exception error) { App.WriteError("update.log", "Instalar actualización", error); }
            };
            updateTimer.Start();
            UpdateCheckState.Text = $"Listo para instalar {tag}";
            if ((manual || UpdateNoticeSetting.IsOn) && !busy && player is null) Status.Text = $"Espresso {tag} está listo. Se actualizará al estar en reposo y sin cambios pendientes de guardar.";
        }
        catch (OperationCanceledException) { }
        catch (Exception error) { App.WriteError("update.log", "Comprobar actualización", error); if (manual) Status.Text = "No se pudo comprobar la actualización. Intenta más tarde."; }
        finally
        {
            downloadWindow?.Close();
            checkingUpdate = false;
            UpdateChannelSetting.IsEnabled = true;
            if (updateTimer is null && (UpdateCheckState.Text.StartsWith("Descargando") || UpdateCheckState.Text == "Buscando actualizaciones…"))
                UpdateCheckState.Text = "Buscar actualizaciones";
        }
    }

    private static int MidnightlyNumber(JsonElement release)
    {
        var tag = release.GetProperty("tag_name").GetString();
        const string prefix = "midnightly-";
        if (tag is null || !tag.StartsWith(prefix, StringComparison.Ordinal) ||
            !int.TryParse(tag.AsSpan(prefix.Length), System.Globalization.NumberStyles.None,
                System.Globalization.CultureInfo.InvariantCulture, out var number))
            return 0;
        return tag == prefix + number.ToString(System.Globalization.CultureInfo.InvariantCulture) ? number : 0;
    }
}

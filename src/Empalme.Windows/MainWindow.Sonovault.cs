using Empalme.Audio;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Empalme.Windows;

public sealed partial class MainWindow
{
    private static readonly HttpClient CatalogHttp = new(new HttpClientHandler { AllowAutoRedirect = false })
    {
        Timeout = TimeSpan.FromSeconds(15)
    };

    private readonly Dictionary<Guid, (TrackTiming Timing, DateTimeOffset Expires)> catalogTempos = [];
    private readonly Sonovault sonovault = new(CatalogHttp);

    private TrackTiming? CatalogTiming(PlaylistItem item) =>
        catalogTempos.TryGetValue(item.Id, out var value) && value.Expires > DateTimeOffset.UtcNow ? value.Timing : null;

    private static Track LoadEditorTrack(PlaylistItem item, TrackTiming? timing)
    {
        var track = AudioFiles.Load(item.Path) with { DisplayName = item.Online?.Label };
        return timing is { } catalog ? track with { Bpm = catalog.Bpm, BeatPhase = catalog.BeatPhase } : track;
    }

    private async void ConfigureSonovaultClick(object sender, RoutedEventArgs e)
    {
        if (busy || playlistPlayback is not null)
            return;

        busy = true;
        Refresh();
        try { await ConfigureSonovaultAsync(); }
        catch (Exception) { Status.Text = "No se pudo actualizar la clave local de Sonovault."; }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async Task ConfigureSonovaultAsync()
    {
        var password = new PasswordBox { Header = "Nueva clave de API", MaxLength = 512 };
        var message = new TextBlock
        {
            Text = "Pega tu clave nueva. Windows la protege para esta cuenta.",
            TextWrapping = TextWrapping.Wrap
        };
        var content = new StackPanel { Spacing = 8 };
        content.Children.Add(message);
        content.Children.Add(password);
        content.Children.Add(new HyperlinkButton
        {
            Content = "Obtener una clave de Sonovault",
            NavigateUri = new Uri("https://sonovault.now/dashboard/keys")
        });

        var dialog = new ContentDialog
        {
            XamlRoot = Root.XamlRoot, Title = "Configurar Sonovault", Content = content,
            PrimaryButtonText = "Guardar clave", SecondaryButtonText = "Quitar clave local", CloseButtonText = "Cancelar"
        };
        dialog.IsPrimaryButtonEnabled = false;
        password.PasswordChanged += (_, _) =>
        {
            var value = password.Password.Trim();
            dialog.IsPrimaryButtonEnabled = value.Length > 0 && value.All(c => c is >= '!' and <= '~');
        };

        var result = await dialog.ShowAsync();
        if (result == ContentDialogResult.Primary)
        {
            SonovaultKey.Save(password.Password.Trim());
            Status.Text = "Clave de Sonovault guardada para esta cuenta de Windows.";
        }
        else if (result == ContentDialogResult.Secondary)
        {
            SonovaultKey.Remove();
            catalogTempos.Clear();
            if (activeMix is not null)
            {
                StopPreview();
                ClearPairEditor();
                ShowPlaylist();
            }
            else
                FillPlaylist(PlaylistList.SelectedIndex);
            Status.Text = "Clave local eliminada.";
        }
        password.Password = "";
    }

    private async void LookupBpmClick(object sender, RoutedEventArgs e)
    {
        if (busy || playlistPlayback is not null || sender is not Button { Tag: int index } ||
            index < 0 || index >= playlist.Count)
            return;

        busy = true;
        Refresh();
        try
        {
            var key = SonovaultKey.Read();
            if (string.IsNullOrWhiteSpace(key))
            {
                await ConfigureSonovaultAsync();
                key = SonovaultKey.Read();
                if (string.IsNullOrWhiteSpace(key))
                    return;
            }

            var item = playlist[index];
            var (action, result) = await LookupBpmAsync(item, key);
            if (action == ContentDialogResult.Primary && result is { Bpm: double bpm })
            {
                Status.Text = "Alineando los pulsos con el archivo local…";
                var timing = await Task.Run(() => AudioFiles.Load(item.Path, knownBpm: bpm).Timing);
                catalogTempos[item.Id] = (timing, DateTimeOffset.UtcNow.AddDays(30));
                ClearPairEditor();
                FillPlaylist(index);
                Status.Text = $"{item.Name} usará {bpm:0.##} BPM de Sonovault en esta sesión.";
            }
            else if (action == ContentDialogResult.Secondary)
            {
                catalogTempos.Remove(item.Id);
                ClearPairEditor();
                FillPlaylist(index);
                Status.Text = $"{item.Name} vuelve a usar el análisis local.";
            }
        }
        catch (Exception) { Status.Text = "No se pudo consultar el BPM. Comprueba la clave y el archivo local."; }
        finally
        {
            busy = false;
            Refresh();
        }
    }

    private async Task<(ContentDialogResult Action, CatalogTrack? Track)> LookupBpmAsync(PlaylistItem item, string key)
    {
        var parts = item.Name.Split(" - ", 2, StringSplitOptions.TrimEntries);
        var artist = new TextBox { Header = "Artista", Text = parts.Length == 2 ? parts[0] : "", MaxLength = 200 };
        var title = new TextBox { Header = "Título", Text = parts[^1], MaxLength = 200 };
        var search = new Button { Content = "Buscar en Sonovault" };
        var results = new ComboBox { Header = "Grabación", HorizontalAlignment = HorizontalAlignment.Stretch };
        var local = item.Timing.Bpm is double bpm ? $"Análisis local: {bpm:0.##} BPM." : "Análisis local: BPM indeterminado.";
        var status = new TextBlock
        {
            Text = "Compara el título, la versión y la duración antes de aplicar el BPM.",
            TextWrapping = TextWrapping.Wrap
        };
        var content = new StackPanel { Spacing = 8 };
        content.Children.Add(new TextBlock { Text = local });
        content.Children.Add(artist);
        content.Children.Add(title);
        content.Children.Add(search);
        content.Children.Add(results);
        content.Children.Add(status);

        using var cancellation = new CancellationTokenSource();
        var token = cancellation.Token;
        var dialog = new ContentDialog
        {
            XamlRoot = Root.XamlRoot, Title = $"Consultar BPM · {item.Name}", Content = content,
            PrimaryButtonText = "Usar BPM de Sonovault", CloseButtonText = "Cancelar",
            SecondaryButtonText = CatalogTiming(item) is not null ? "Volver al BPM local" : "",
            IsPrimaryButtonEnabled = false
        };
        results.SelectionChanged += (_, _) =>
            dialog.IsPrimaryButtonEnabled = results.SelectedItem is CatalogTrack { HasBpm: true };

        search.Click += async (_, _) =>
        {
            var artistName = artist.Text.Trim();
            var songTitle = title.Text.Trim();
            if (artistName.Length == 0 || songTitle.Length == 0)
            {
                status.Text = "Completa el artista y el título.";
                return;
            }

            search.IsEnabled = artist.IsEnabled = title.IsEnabled = false;
            results.ItemsSource = null;
            status.Text = "Buscando…";
            try
            {
                var matches = await sonovault.SearchAsync(key, artistName, songTitle, token);
                if (token.IsCancellationRequested)
                    return;
                results.ItemsSource = matches;
                status.Text = matches.Length == 0 ? "Sonovault no encontró coincidencias."
                    : "Selecciona la grabación. Las pistas sin BPM conservan el análisis local.";
            }
            catch (Exception error)
            {
                if (!token.IsCancellationRequested)
                    status.Text = error is HttpRequestException { StatusCode: not null }
                        ? error.Message : "No se pudo completar la búsqueda.";
            }
            finally
            {
                if (!token.IsCancellationRequested)
                    search.IsEnabled = artist.IsEnabled = title.IsEnabled = true;
            }
        };

        try
        {
            var action = await dialog.ShowAsync();
            return (action, results.SelectedItem as CatalogTrack);
        }
        finally { cancellation.Cancel(); }
    }
}

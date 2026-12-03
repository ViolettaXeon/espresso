using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private void ShowLocalLibrary(bool cache)
    {
        onlineMode = "local";
        ShowOnline(cache ? "En caché" : "Descargado", "Audio local disponible para escuchar y mezclar.", false);
        OnlineResults.Items.Clear();
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var music = Environment.GetFolderPath(Environment.SpecialFolder.MyMusic);
        var directory = cache ? Path.Combine(local, "Espresso", "YouTubeCache") :
            Path.Combine(string.IsNullOrEmpty(music) ? local : music, "Espresso", "Descargas");
        try
        {
            foreach (var path in Directory.Exists(directory) ? Directory.EnumerateFiles(directory).OrderBy(Path.GetFileName) : Enumerable.Empty<string>())
            {
                if (Path.GetExtension(path).ToLowerInvariant() is not (".wav" or ".m4a" or ".webm" or ".mp3" or ".flac")) continue;
                var button = new Button { Content = Path.GetFileNameWithoutExtension(path), Tag = path, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left };
                button.Click += LocalSongClick;
                OnlineResults.Items.Add(button);
            }
            if (OnlineResults.Items.Count == 0) OnlineDescription.Text = cache ? "Todavía no hay canciones en caché." : "Todavía no hay descargas. Busca una canción y elige Descargar audio en su menú.";
        }
        catch (IOException) { OnlineDescription.Text = "No se pudo leer la carpeta de audio local."; }
    }

    private void LocalSongClick(object sender, RoutedEventArgs args)
    {
        if (sender is Button { Tag: string path })
            PlayEntries([new PlaylistItem(Guid.NewGuid(), path, default)], singleTrack: true);
    }
}

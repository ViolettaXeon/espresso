using System.Net.Http;
using System.Text.Json;
using Microsoft.UI.Xaml;
using global::Windows.Media.Core;
using global::Windows.Media.Playback;
using global::Windows.Networking.Connectivity;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private readonly CanvasClips canvasClips = new(Path.Combine(YouTubeSession.DataFolder, "Canvas"));
    private CancellationTokenSource? canvasLookup;
    private MediaPlayer? canvasPlayer;
    private Guid? canvasTrack;
    private bool clearingCanvas;

    private int CanvasCacheSize => CanvasSizeSetting.SelectedItem is Microsoft.UI.Xaml.Controls.ComboBoxItem { Tag: string value } &&
        int.TryParse(value, out var size) ? size : 256;

    private void CanvasSizeChanged(object sender, Microsoft.UI.Xaml.Controls.SelectionChangedEventArgs args) =>
        CanvasSettingChanged(sender, args);

    private async void CanvasSettingChanged(object sender, RoutedEventArgs args)
    {
        if (!settingsReady) return;
        SaveWindowSettings();
        StopCanvas();
        SyncCanvas();
        await UpdateCanvasUsageAsync(CanvasCacheSize * CanvasClips.MiB);
    }

    private async void ClearCanvasClick(object sender, RoutedEventArgs args)
    {
        if (clearingCanvas) return;
        clearingCanvas = true;
        StopCanvas();
        try { await UpdateCanvasUsageAsync(0); }
        finally { clearingCanvas = false; }
    }

    private async Task UpdateCanvasUsageAsync(long limit)
    {
        try
        {
            var bytes = await Task.Run(() => canvasClips.TrimAsync(limit));
            CanvasUsage.Text = $"{bytes / (double)CanvasClips.MiB:0.##} MB usados";
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            CanvasUsage.Text = "No se pudo consultar la caché.";
            App.WriteError("canvas.log", "Caché de Canvas", error);
        }
    }

    private void SyncCanvas()
    {
        if (!fullPlayer || !CanvasEnabledSetting.IsOn || clearingCanvas ||
            SurfaceTrack is not { } item)
        {
            StopCanvas();
            return;
        }
        if (canvasTrack != item.Id)
        {
            StopCanvas();
            canvasTrack = item.Id;
            var wifiOnly = CanvasWifiSetting.IsOn;
            var size = CanvasCacheSize;
            canvasLookup = new CancellationTokenSource();
            _ = ShowCanvasAsync(item, wifiOnly, size, canvasLookup.Token);
        }
        if (canvasPlayer is { } video)
        {
            if (player?.PlaybackState == NAudio.Wave.PlaybackState.Playing) video.Play();
            else video.Pause();
        }
    }

    private async Task ShowCanvasAsync(PlaylistItem item, bool wifiOnly, int size, CancellationToken token)
    {
        try
        {
            string title;
            string artist;
            if (item.Online is { } track)
            {
                title = track.Title;
                artist = track.Subtitle.Split('•')[0].Trim();
            }
            else
            {
                var audio = await global::Windows.Storage.StorageFile.GetFileFromPathAsync(item.Path);
                var metadata = await audio.Properties.GetMusicPropertiesAsync();
                title = metadata.Title;
                artist = metadata.Artist;
            }
            token.ThrowIfCancellationRequested();
            var path = await Task.Run(() => canvasClips.FindAsync(title, artist, size * CanvasClips.MiB,
                () => !wifiOnly || NetworkInformation.GetInternetConnectionProfile()?.IsWlanConnectionProfile == true, token), token);
            if (path is null || token.IsCancellationRequested) return;
            var file = await global::Windows.Storage.StorageFile.GetFileFromPathAsync(path);
            if (token.IsCancellationRequested) return;
            var video = new MediaPlayer { IsMuted = true, IsLoopingEnabled = true };
            canvasPlayer = video;
            video.MediaOpened += (_, _) => DispatcherQueue.TryEnqueue(() =>
            {
                if (canvasPlayer != video) return;
                CanvasVideo.Opacity = 1;
                if (player?.PlaybackState == NAudio.Wave.PlaybackState.Playing) video.Play();
            });
            video.MediaFailed += (_, _) => DispatcherQueue.TryEnqueue(() =>
            {
                if (canvasPlayer != video) return;
                var track = canvasTrack;
                StopCanvas();
                canvasTrack = track;
            });
            CanvasVideo.SetMediaPlayer(video);
            video.Source = MediaSource.CreateFromStorageFile(file);
            await UpdateCanvasUsageAsync(size * CanvasClips.MiB);
        }
        catch (OperationCanceledException) { }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or HttpRequestException or
            JsonException or System.Runtime.InteropServices.COMException)
        {
            App.WriteError("canvas.log", "Cargar Canvas", error);
        }
    }

    private void StopCanvas()
    {
        canvasLookup?.Cancel();
        canvasLookup?.Dispose();
        canvasLookup = null;
        canvasTrack = null;
        if (canvasPlayer is not { } video) return;
        canvasPlayer = null;
        CanvasVideo.Opacity = 0;
        CanvasVideo.SetMediaPlayer(null);
        video.Dispose();
    }
}

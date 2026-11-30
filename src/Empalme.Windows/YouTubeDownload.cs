using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Empalme.Windows;

internal static partial class YouTubeDownload
{
    private sealed record TrackMetadata(string Extension, string Title, string Artist);

    public static string? VideoId(string input)
    {
        if (!Uri.TryCreate(input.Trim(), UriKind.Absolute, out var uri) ||
            uri.Scheme != Uri.UriSchemeHttps || !uri.IsDefaultPort || uri.UserInfo.Length != 0)
            return null;

        var parts = uri.AbsolutePath.Split('/', StringSplitOptions.RemoveEmptyEntries);
        string? id = null;
        if (uri.Host.Equals("youtu.be", StringComparison.OrdinalIgnoreCase) && parts.Length == 1)
            id = parts[0];
        else if (uri.Host is "youtube.com" or "www.youtube.com" or "m.youtube.com" or "music.youtube.com")
        {
            if (parts is ["watch"])
                id = uri.Query.TrimStart('?').Split('&').FirstOrDefault(p => p.StartsWith("v=", StringComparison.Ordinal))?[2..];
            else if (parts is ["shorts", _])
                id = parts[1];
        }
        return id is not null && IdPattern().IsMatch(id) ? id : null;
    }

    public static async Task<(string Path, Empalme.Audio.TrackTiming Timing)> ImportAsync(
        string id, CancellationToken cancellationToken)
    {
        var helper = Path.Combine(AppContext.BaseDirectory, "YouTubeDownloader");
        var jar = Path.Combine(helper, "espresso-youtube.jar");
        if (!File.Exists(jar))
            throw new InvalidOperationException("Esta compilación no incluye el descargador de YouTube.");

        var music = Environment.GetFolderPath(Environment.SpecialFolder.MyMusic);
        if (string.IsNullOrEmpty(music))
            music = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var directory = Path.Combine(music, "Espresso", "Descargas");
        Directory.CreateDirectory(directory);
        var staging = Directory.CreateTempSubdirectory("espresso-download-");
        try
        {
            var javaHome = Environment.GetEnvironmentVariable("JAVA_HOME");
            var java = Path.Combine(helper, "runtime", "bin", "java.exe");
            if (!File.Exists(java))
                java = string.IsNullOrWhiteSpace(javaHome) ? "java.exe" : Path.Combine(javaHome, "bin", "java.exe");
            var classPath = string.Join(Path.PathSeparator, jar, Path.Combine(helper, "lib", "*"));
            var output = await RunAsync(java, ["-Dfile.encoding=UTF-8", "-cp", classPath, "espresso.youtube.DownloadKt", id, staging.FullName],
                "Instala Java 21 y agrégalo al PATH o configura JAVA_HOME.",
                "YouTube no entregó un archivo de audio directo completo para esta pista.", cancellationToken);
            var metadata = JsonSerializer.Deserialize<TrackMetadata>(output,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
            if (metadata is null || metadata.Extension is not ("m4a" or "webm"))
                throw new InvalidDataException("El descargador devolvió un formato inesperado.");

            var downloaded = Path.Combine(staging.FullName, "audio." + metadata.Extension);
            Empalme.Audio.TrackTiming timing;
            try
            {
                timing = await Task.Run(() => AudioFiles.Load(downloaded).Timing, cancellationToken);
            }
            catch (Exception error) when (metadata.Extension == "webm" &&
                error is not (OperationCanceledException or OutOfMemoryException))
            {
                var wav = Path.Combine(staging.FullName, "audio.wav");
                await RunAsync("ffmpeg.exe", ["-nostdin", "-v", "error", "-i", downloaded, "-vn", "-c:a", "pcm_s16le", wav],
                    "YouTube entregó audio WebM. Instala FFmpeg y agrégalo al PATH para convertirlo a WAV.",
                    "FFmpeg no pudo convertir el audio descargado.", cancellationToken);
                downloaded = wav;
                timing = await Task.Run(() => AudioFiles.Load(downloaded).Timing, cancellationToken);
            }
            cancellationToken.ThrowIfCancellationRequested();

            var title = string.Join(" - ", new[] { metadata.Artist, metadata.Title }.Where(s => !string.IsNullOrWhiteSpace(s)));
            var invalid = Path.GetInvalidFileNameChars();
            var safeTitle = string.Concat(title.Take(100).Select(c => invalid.Contains(c) ? '_' : c)).Trim(' ', '.');
            var name = string.IsNullOrEmpty(safeTitle) ? id : $"{safeTitle} [{id}]";
            var path = Path.Combine(directory, name + Path.GetExtension(downloaded));
            try
            {
                File.Move(downloaded, path, overwrite: false);
            }
            catch (IOException) when (File.Exists(path))
            {
                timing = await Task.Run(() => AudioFiles.Load(path).Timing, cancellationToken);
            }
            return (path, timing);
        }
        finally
        {
            staging.Delete(recursive: true);
        }
    }

    private static async Task<string> RunAsync(string executable, string[] arguments,
        string missing, string failed, CancellationToken cancellationToken)
    {
        var start = new ProcessStartInfo(executable)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = System.Text.Encoding.UTF8
        };
        foreach (var arg in arguments)
            start.ArgumentList.Add(arg);

        Process? process;
        try
        {
            process = Process.Start(start);
        }
        catch (Win32Exception error)
        {
            throw new InvalidOperationException(missing, error);
        }

        using var active = process ?? throw new InvalidOperationException(missing);
        var output = active.StandardOutput.ReadToEndAsync();
        var diagnostics = active.StandardError.ReadToEndAsync();
        try
        {
            await active.WaitForExitAsync(cancellationToken);
        }
        catch (OperationCanceledException)
        {
            if (!active.HasExited)
            {
                active.Kill(entireProcessTree: true);
                await active.WaitForExitAsync();
            }
            throw;
        }
        await diagnostics;
        if (active.ExitCode != 0)
            throw new InvalidOperationException(failed);
        return await output;
    }

    [GeneratedRegex(@"\A[A-Za-z0-9_-]{11}\z", RegexOptions.CultureInvariant)]
    private static partial Regex IdPattern();
}

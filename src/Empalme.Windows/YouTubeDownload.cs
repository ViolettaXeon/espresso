using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Empalme.Windows;

internal sealed record YouTubeCatalogEntry(string Id, string Title, string Subtitle, string Kind)
{
    [JsonIgnore]
    public string Label => string.IsNullOrWhiteSpace(Subtitle) ? Title : $"{Title}  ·  {Subtitle}";
    [JsonIgnore]
    public bool IsSong => Kind == "song" && YouTubeDownload.IsVideoId(Id);
}

internal static partial class YouTubeDownload
{
    private sealed record TrackMetadata(string Extension, string Title, string Artist);
    private static readonly JsonSerializerOptions JsonOptions = new() { PropertyNameCaseInsensitive = true };

    public static bool IsVideoId(string? id) => id is not null && IdPattern().IsMatch(id);

    public static string? CollectionId(string input)
    {
        if (!Uri.TryCreate(input.Trim(), UriKind.Absolute, out var uri) || uri.Scheme != Uri.UriSchemeHttps ||
            !uri.IsDefaultPort || uri.UserInfo.Length != 0 ||
            uri.Host is not ("music.youtube.com" or "www.youtube.com" or "youtube.com" or "m.youtube.com"))
            return null;
        var parts = uri.AbsolutePath.Split('/', StringSplitOptions.RemoveEmptyEntries);
        var id = parts is ["browse", var browse] ? browse :
            parts is ["playlist"] ? Parameter(uri, "list") is { } list ? "VL" + list : null : null;
        return id is not null && CollectionPattern().IsMatch(id) ? id : null;
    }

    private static string? Parameter(Uri uri, string key) =>
        uri.Query.TrimStart('?').Split('&').FirstOrDefault(p => p.StartsWith(key + "=", StringComparison.Ordinal))?[(key.Length + 1)..];

    public static async Task<YouTubeCatalogEntry[]> CatalogAsync(
        string request, string kind, bool browse, CancellationToken token)
    {
        var output = await RunHelperAsync(browse ? ["--browse", request] : ["--search", kind, request],
            "No se pudo consultar el catálogo público de YouTube Music.", token);
        return (JsonSerializer.Deserialize<YouTubeCatalogEntry[]>(output, JsonOptions) ?? [])
            .Where(row => row is not null && !string.IsNullOrWhiteSpace(row.Title) &&
                (row.IsSong || row.Id is not null && row.Kind is ("album" or "playlist") && CollectionPattern().IsMatch(row.Id)))
            .ToArray();
    }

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
                id = Parameter(uri, "v");
            else if (parts is ["shorts", _])
                id = parts[1];
        }
        return IsVideoId(id) ? id : null;
    }

    public static async Task<(string Path, Empalme.Audio.TrackTiming Timing)> ImportAsync(
        string id, CancellationToken cancellationToken, bool cache = false)
    {
        if (!IsVideoId(id))
            throw new ArgumentException("El identificador de YouTube es inválido.", nameof(id));

        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var music = Environment.GetFolderPath(Environment.SpecialFolder.MyMusic);
        var directory = cache ? Path.Combine(local, "Espresso", "YouTubeCache") :
            Path.Combine(string.IsNullOrEmpty(music) ? local : music, "Espresso", "Descargas");
        if (cache)
        {
            var existing = new[] { ".m4a", ".wav", ".webm" }.Select(ext => Path.Combine(directory, id + ext))
                .FirstOrDefault(File.Exists);
            if (existing is not null)
            {
                try { return (existing, await Task.Run(() => AudioFiles.Load(existing).Timing, cancellationToken)); }
                catch (Exception error) when (error is not (OperationCanceledException or OutOfMemoryException))
                {
                    // A cached file can be removed or become unreadable between sessions.
                    File.Delete(existing);
                }
            }
        }
        Directory.CreateDirectory(directory);
        var staging = Directory.CreateTempSubdirectory("espresso-download-");
        try
        {
            var output = await RunHelperAsync([id, staging.FullName],
                "YouTube no entregó un archivo de audio directo completo para esta pista.", cancellationToken);
            var metadata = JsonSerializer.Deserialize<TrackMetadata>(output, JsonOptions);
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
            var name = cache || string.IsNullOrEmpty(safeTitle) ? id : $"{safeTitle} [{id}]";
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

    private static Task<string> RunHelperAsync(string[] arguments, string failure, CancellationToken token)
    {
        var helper = Path.Combine(AppContext.BaseDirectory, "YouTubeDownloader");
        var jar = Path.Combine(helper, "espresso-youtube.jar");
        if (!File.Exists(jar))
            throw new InvalidOperationException("Esta compilación no incluye la integración de YouTube Music.");

        var java = Path.Combine(helper, "runtime", "bin", "java.exe");
        var javaHome = Environment.GetEnvironmentVariable("JAVA_HOME");
        if (!File.Exists(java))
            java = string.IsNullOrWhiteSpace(javaHome) ? "java.exe" : Path.Combine(javaHome, "bin", "java.exe");
        var classPath = string.Join(Path.PathSeparator, jar, Path.Combine(helper, "lib", "*"));
        return RunAsync(java, ["-Dfile.encoding=UTF-8", "-cp", classPath, "espresso.youtube.DownloadKt", ..arguments],
            "Instala Java 21 y agrégalo al PATH o configura JAVA_HOME.", failure, token);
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

    [GeneratedRegex(@"\A(?:VL|MPRE)[A-Za-z0-9_-]{2,128}\z", RegexOptions.CultureInvariant)]
    private static partial Regex CollectionPattern();
}

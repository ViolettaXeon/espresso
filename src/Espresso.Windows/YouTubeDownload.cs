using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Espresso.Windows;

internal sealed record YouTubeCatalogEntry(string Id, string Title, string Subtitle, string Kind, string Thumbnail = "")
{
    [JsonIgnore]
    public string Label => $"{Kind switch { "video" => "Video", "artist" => "Artista", "album" => "Álbum", "playlist" => "Playlist", _ => "Canción" }} · {Title}" +
        (string.IsNullOrWhiteSpace(Subtitle) ? "" : $"  ·  {Subtitle}");
    [JsonIgnore]
    public string? Artwork => Uri.TryCreate(Thumbnail, UriKind.Absolute, out var uri) && uri.Scheme == "https" &&
        (uri.Host == "i.ytimg.com" || uri.Host.EndsWith(".googleusercontent.com", StringComparison.Ordinal) || uri.Host.EndsWith(".ggpht.com", StringComparison.Ordinal))
        ? Thumbnail : IsSong ? $"https://i.ytimg.com/vi/{Id}/mqdefault.jpg" : null;
    [JsonIgnore]
    public bool IsSong => Kind is ("song" or "video") && YouTubeDownload.IsVideoId(Id);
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
            parts is ["channel", var channel] ? channel :
            parts is ["playlist"] ? Parameter(uri, "list") is { } list ? "VL" + list : null : null;
        return id is not null && (CollectionPattern().IsMatch(id) || ArtistPattern().IsMatch(id)) ? id : null;
    }

    private static string? Parameter(Uri uri, string key) =>
        uri.Query.TrimStart('?').Split('&').FirstOrDefault(p => p.StartsWith(key + "=", StringComparison.Ordinal))?[(key.Length + 1)..];

    public static async Task<YouTubeCatalogEntry[]> CatalogAsync(
        string request, string kind, bool browse, CancellationToken token)
    {
        var output = await RunHelperAsync(browse ? [ArtistPattern().IsMatch(request) ? "--artist" : "--browse", request] : ["--search", kind, request],
            "No se pudo consultar el catálogo público de YouTube Music.", token);
        return (JsonSerializer.Deserialize<YouTubeCatalogEntry[]>(output, JsonOptions) ?? [])
            .Where(row => row is not null && !string.IsNullOrWhiteSpace(row.Title) &&
                (row.IsSong || row.Id is not null &&
                    (row.Kind is ("album" or "playlist") && CollectionPattern().IsMatch(row.Id) ||
                     row.Kind == "artist" && ArtistPattern().IsMatch(row.Id))))
            .ToArray();
    }

    internal sealed record Discovery(YouTubeCatalogEntry[] Quick, YouTubeCatalogEntry[] Mixes,
        YouTubeCatalogEntry[] Community, YouTubeCatalogEntry[] Trending, YouTubeCatalogEntry[] NewVideos, string[]? Failures = null);

    internal static async Task<Discovery> DiscoveryAsync(CancellationToken token)
    {
        var output = await RunHelperAsync(["--home"], "No se pudo cargar el inicio público.", token);
        return JsonSerializer.Deserialize<Discovery>(output, JsonOptions) ?? throw new InvalidDataException("Inicio vacío.");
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

    public static async Task<(string Path, Espresso.Audio.TrackTiming Timing)> ImportAsync(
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
            Espresso.Audio.TrackTiming timing;
            try
            {
                timing = await Task.Run(() => AudioFiles.Load(downloaded).Timing, cancellationToken);
            }
            catch (Exception error) when (error is not (OperationCanceledException or OutOfMemoryException))
            {
                var wav = Path.Combine(staging.FullName, "audio.wav");
                var ffmpeg = Path.Combine(AppContext.BaseDirectory, "YouTubeDownloader", "ffmpeg", "ffmpeg.exe");
                await RunAsync(ffmpeg, ["-nostdin", "-v", "error", "-protocol_whitelist", "file", "-i", downloaded, "-vn", "-ac", "2", "-ar", "44100", "-c:a", "pcm_s16le", wav],
                    "Falta el decodificador FFmpeg. Extrae el paquete completo de Espresso.",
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

    internal static Task<string> RunHelperAsync(string[] arguments, string failure, CancellationToken token, string? input = null)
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
            "Instala Java 21 y agrégalo al PATH o configura JAVA_HOME.", failure, token, input);
    }

    private static async Task<string> RunAsync(string executable, string[] arguments,
        string missing, string failed, CancellationToken cancellationToken, string? input = null)
    {
        var start = new ProcessStartInfo(executable)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = input is not null,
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
            if (input is not null)
            {
                await active.StandardInput.WriteAsync(input.AsMemory(), cancellationToken);
                active.StandardInput.Close();
            }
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
        var diagnosticText = await diagnostics;
        if (active.ExitCode != 0)
        {
            var category = diagnosticText.Split('\n').Select(line => line.Trim())
                .FirstOrDefault(line => line.StartsWith("ESPRESSO_MEDIA:", StringComparison.Ordinal));
            var detail = category switch
            {
                "ESPRESSO_MEDIA:HTTP_403" => "YouTube rechazó el acceso al audio (403).",
                "ESPRESSO_MEDIA:HTTP_429" => "YouTube limitó las solicitudes. Intenta más tarde.",
                "ESPRESSO_MEDIA:NETWORK" => "No se pudo completar la conexión de audio con YouTube.",
                "ESPRESSO_MEDIA:UNAVAILABLE" => "La canción no está disponible para este acceso.",
                "ESPRESSO_MEDIA:AGE_RESTRICTED" => "La canción tiene una restricción de edad.",
                "ESPRESSO_MEDIA:INCOMPLETE" or "ESPRESSO_MEDIA:RANGE" => "YouTube entregó audio incompleto. Vuelve a intentarlo.",
                "ESPRESSO_MEDIA:LIVE" => "Las emisiones en directo no se pueden preparar para mezclar.",
                _ => failed
            };
            throw new InvalidOperationException(detail);
        }
        return await output;
    }

    [GeneratedRegex(@"\A[A-Za-z0-9_-]{11}\z", RegexOptions.CultureInvariant)]
    private static partial Regex IdPattern();

    [GeneratedRegex(@"\AUC[A-Za-z0-9_-]{22}\z", RegexOptions.CultureInvariant)]
    private static partial Regex ArtistPattern();

    [GeneratedRegex(@"\A(?:VL|MPRE)[A-Za-z0-9_-]{2,128}\z", RegexOptions.CultureInvariant)]
    private static partial Regex CollectionPattern();
}

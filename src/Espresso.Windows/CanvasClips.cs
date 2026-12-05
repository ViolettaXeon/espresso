using System.Globalization;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Espresso.Windows;

internal sealed class CanvasClips(string folder)
{
    public const long MiB = 1024L * 1024;
    private static readonly HttpClient Http = new(new HttpClientHandler { AllowAutoRedirect = false })
    {
        Timeout = TimeSpan.FromSeconds(30)
    };
    private readonly SemaphoreSlim cacheLock = new(1);

    public async Task<string?> FindAsync(string title, string artist, long cacheLimit, Func<bool> canDownload,
        CancellationToken token)
    {
        var normalizedTitle = Normalize(title);
        var normalizedArtist = Normalize(artist);
        if (normalizedTitle.Length == 0 || normalizedArtist.Length == 0) return null;
        var key = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes($"{normalizedTitle}\n{normalizedArtist}")));
        var file = Path.Combine(folder, key + ".mp4");

        await cacheLock.WaitAsync(token).ConfigureAwait(false);
        try
        {
            if (File.Exists(file))
            {
                File.SetLastWriteTimeUtc(file, DateTime.UtcNow);
                return file;
            }
            if (!canDownload()) return null;
            var query = $"https://artwork.boidu.dev/?s={Uri.EscapeDataString(title)}&a={Uri.EscapeDataString(artist)}&storefront=us";
            using var lookup = await Http.GetAsync(query, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
            if (!lookup.IsSuccessStatusCode) return null;
            var payload = new byte[128 * 1024 + 1];
            await using var metadataStream = await lookup.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
            using var metadataTimeout = CancellationTokenSource.CreateLinkedTokenSource(token);
            metadataTimeout.CancelAfter(TimeSpan.FromSeconds(15));
            var length = await metadataStream.ReadAtLeastAsync(payload, payload.Length, throwIfEndOfStream: false,
                cancellationToken: metadataTimeout.Token).ConfigureAwait(false);
            if (length == payload.Length) return null;
            using var json = JsonDocument.Parse(payload.AsMemory(0, length));
            var metadata = json.RootElement;
            string Field(string name) => metadata.ValueKind == JsonValueKind.Object &&
                metadata.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
                ? value.GetString() ?? "" : "";
            if (Normalize(Field("name")) != normalizedTitle || Normalize(Field("artist")) != normalizedArtist ||
                !Uri.TryCreate(Field("videoUrl"), UriKind.Absolute, out var clip) ||
                clip.Scheme != Uri.UriSchemeHttps || clip.Host != "mvod.itunes.apple.com" ||
                !clip.AbsolutePath.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase) || !canDownload()) return null;

            var limit = Math.Min(80 * MiB, cacheLimit);
            using var transfer = CancellationTokenSource.CreateLinkedTokenSource(token);
            transfer.CancelAfter(TimeSpan.FromSeconds(60));
            var downloadToken = transfer.Token;
            using var response = await Http.GetAsync(clip, HttpCompletionOption.ResponseHeadersRead, downloadToken).ConfigureAwait(false);
            if (response.StatusCode != System.Net.HttpStatusCode.OK || response.Content.Headers.ContentLength > limit)
                return null;

            Directory.CreateDirectory(folder);
            var temporary = file + "." + Guid.NewGuid().ToString("N") + ".part";
            try
            {
                long written = 0;
                await using (var input = await response.Content.ReadAsStreamAsync(downloadToken).ConfigureAwait(false))
                await using (var output = File.Create(temporary))
                {
                    var buffer = new byte[65536];
                    int read;
                    while ((read = await input.ReadAsync(buffer, downloadToken).ConfigureAwait(false)) != 0)
                    {
                        written += read;
                        if (written > limit || !canDownload()) return null;
                        await output.WriteAsync(buffer.AsMemory(0, read), downloadToken).ConfigureAwait(false);
                    }
                }
                if (written == 0 || (response.Content.Headers.ContentLength is long expected && written != expected)) return null;
                downloadToken.ThrowIfCancellationRequested();
                File.Move(temporary, file, overwrite: true);
                Trim(cacheLimit, file);
                return file;
            }
            finally { File.Delete(temporary); }
        }
        finally { cacheLock.Release(); }
    }

    public async Task<long> TrimAsync(long limit)
    {
        await cacheLock.WaitAsync().ConfigureAwait(false);
        try { return Trim(limit); }
        finally { cacheLock.Release(); }
    }

    private long Trim(long limit, string? keep = null)
    {
        if (!Directory.Exists(folder)) return 0;
        var files = new DirectoryInfo(folder).GetFiles("*.mp4").OrderBy(file => file.LastWriteTimeUtc).ToArray();
        var total = files.Sum(file => file.Length);
        foreach (var file in files)
        {
            if (total <= limit) break;
            if (StringComparer.OrdinalIgnoreCase.Equals(keep, file.FullName)) continue;
            var size = file.Length;
            try { file.Delete(); }
            catch (IOException) { continue; }
            total -= size;
        }
        return total;
    }

    private static string Normalize(string value)
    {
        var text = new StringBuilder();
        var separator = false;
        foreach (var rune in value.ToLowerInvariant().Normalize(NormalizationForm.FormD).EnumerateRunes())
        {
            if (Rune.GetUnicodeCategory(rune) == UnicodeCategory.NonSpacingMark) continue;
            if (!Rune.IsLetterOrDigit(rune)) { separator = text.Length != 0; continue; }
            if (separator) text.Append(' ');
            text.Append(rune.ToString());
            separator = false;
        }
        return text.ToString();
    }
}

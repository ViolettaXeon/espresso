using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Espresso.Windows;

internal sealed record MusicSession(string Cookie, string VisitorData, string DataSyncId, string AuthUser);
internal sealed record MusicLibrary(string Account, YouTubeCatalogEntry[] Items);

internal static class YouTubeSession
{
    internal static string DataFolder => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Espresso");
    private static string Location => Path.Combine(DataFolder, "youtube-session.bin");
    private static readonly JsonSerializerOptions Options = new() { PropertyNameCaseInsensitive = true };
    private static readonly SessionVault Vault = new(Location);
    public static bool Connected => Vault.Exists;
    internal static void Save(MusicSession session) => Vault.Save(JsonSerializer.Serialize(session));
    internal static string Read() => Vault.Exists ? Vault.Read() : throw new InvalidOperationException("Inicia sesión con Google para sincronizar tu biblioteca.");
    internal static void Disconnect() => Vault.Remove();

    internal static async Task<MusicLibrary> LibraryAsync(CancellationToken token, MusicSession? candidate = null)
    {
        var input = candidate is null ? Read() : JsonSerializer.Serialize(candidate);
        var output = await YouTubeDownload.RunHelperAsync(["--library"],
            "YouTube Music no permitió sincronizar la cuenta. Comprueba tu conexión o vuelve a iniciar sesión.", token, input);
        var library = JsonSerializer.Deserialize<MusicLibrary>(output, Options) ?? throw new InvalidDataException("Biblioteca no válida.");
        return library with { Items = new[] { new YouTubeCatalogEntry("VLLM", "Me gusta", "Canciones favoritas", "accountPlaylist") }
            .Concat(library.Items.Where(x => x is not null && x.Kind == "playlist").Select(x => x with { Kind = "accountPlaylist" }))
            .DistinctBy(x => x.Id).ToArray() };
    }

    internal static async Task<YouTubeCatalogEntry[]> TracksAsync(string id, CancellationToken token)
    {
        if (!System.Text.RegularExpressions.Regex.IsMatch(id, @"\AVL[A-Za-z0-9_-]{2,128}\z"))
            throw new InvalidDataException("Playlist no válida.");
        var output = await YouTubeDownload.RunHelperAsync(["--private-browse", id],
            "No se pudo leer la playlist de tu cuenta. Vuelve a sincronizar o inicia sesión nuevamente.", token, Read());
        return (JsonSerializer.Deserialize<YouTubeCatalogEntry[]>(output, Options) ?? []).Where(x => x.IsSong).ToArray();
    }
}

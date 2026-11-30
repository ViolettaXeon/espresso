using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Serialization;

namespace Empalme.Windows;

internal sealed record CatalogArtist([property: JsonPropertyName("name")] string Name);

internal sealed record CatalogTrack(
    [property: JsonPropertyName("title")] string Title,
    [property: JsonPropertyName("artists")] CatalogArtist[]? Artists,
    [property: JsonPropertyName("duration")] int? Duration,
    [property: JsonPropertyName("bpm")] double? Bpm,
    [property: JsonPropertyName("isrc")] string? Isrc)
{
    public override string ToString()
    {
        var artist = string.Join(", ", (Artists ?? []).Select(x => x.Name));
        var duration = Duration is >= 0 ? $" · {TimeSpan.FromSeconds(Duration.Value):m\\:ss}" : "";
        var tempo = Bpm is double bpm ? $"{bpm:0.##} BPM" : "Sin BPM";
        var isrc = string.IsNullOrWhiteSpace(Isrc) ? "" : $" · {Isrc}";
        return $"{Title} — {artist} · {tempo}{duration}{isrc}";
    }

    public bool HasBpm => Bpm is >= 1 and <= 1000;
}

internal sealed class Sonovault(HttpClient http)
{
    public async Task<CatalogTrack[]> SearchAsync(string key, string artist, string title, CancellationToken cancellation)
    {
        var url = "https://api.sonovault.now/v1/tracks/search?limit=10"
            + $"&artist={Uri.EscapeDataString(artist)}&title={Uri.EscapeDataString(title)}";
        using var request = new HttpRequestMessage(HttpMethod.Get, url);
        request.Headers.Add("x-api-key", key);
        using var response = await http.SendAsync(request, cancellation);
        if (!response.IsSuccessStatusCode)
        {
            var message = response.StatusCode switch
            {
                HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden => "Sonovault rechazó la clave. Comprueba la configuración.",
                HttpStatusCode.TooManyRequests => "Sonovault alcanzó el límite de consultas. Vuelve a intentarlo más tarde.",
                _ => $"Sonovault devolvió el error HTTP {(int)response.StatusCode}."
            };
            throw new HttpRequestException(message, null, response.StatusCode);
        }

        var result = await response.Content.ReadFromJsonAsync<SearchResponse>(cancellationToken: cancellation);
        return result?.Results ?? [];
    }

    private sealed record SearchResponse([property: JsonPropertyName("results")] CatalogTrack[]? Results);
}

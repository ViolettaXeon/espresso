using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Espresso.Windows;

internal sealed class YouTubeAccount
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(30) };
    private const string Api = "https://www.googleapis.com/youtube/v3/";
    private const string Scope = "https://www.googleapis.com/auth/youtube.readonly";
    private string? accessToken;
    private DateTimeOffset expires;

    public bool Connected => accessToken is not null && expires > DateTimeOffset.UtcNow;

    public async Task ConnectAsync(string credentialsPath, CancellationToken token)
    {
        using var credentials = JsonDocument.Parse(await File.ReadAllTextAsync(credentialsPath, token));
        if (!credentials.RootElement.TryGetProperty("installed", out var client))
            throw new InvalidDataException("Selecciona un JSON de OAuth para aplicación de escritorio.");
        var id = Text(client, "client_id");
        var secret = Text(client, "client_secret");
        if (string.IsNullOrWhiteSpace(id) || !id.EndsWith(".apps.googleusercontent.com", StringComparison.Ordinal) ||
            string.IsNullOrWhiteSpace(secret))
            throw new InvalidDataException("El archivo OAuth no contiene un cliente de escritorio válido.");

        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        var redirect = $"http://127.0.0.1:{port}/";
        var state = Base64Url(RandomNumberGenerator.GetBytes(32));
        var verifier = Base64Url(RandomNumberGenerator.GetBytes(32));
        var challenge = Base64Url(SHA256.HashData(Encoding.ASCII.GetBytes(verifier)));
        var auth = "https://accounts.google.com/o/oauth2/v2/auth?" + Query(
            ("client_id", id), ("redirect_uri", redirect), ("response_type", "code"), ("scope", Scope),
            ("state", state), ("code_challenge", challenge), ("code_challenge_method", "S256"));

        using (Process.Start(new ProcessStartInfo(auth) { UseShellExecute = true })) { }
        var code = await ReadCallbackAsync(listener, redirect, state, token);
        using var form = new FormUrlEncodedContent(new Dictionary<string, string>
        {
            ["client_id"] = id, ["client_secret"] = secret, ["code"] = code,
            ["code_verifier"] = verifier, ["grant_type"] = "authorization_code", ["redirect_uri"] = redirect
        });
        using var response = await Http.PostAsync("https://oauth2.googleapis.com/token", form, token);
        if (!response.IsSuccessStatusCode)
            throw new InvalidOperationException("Google no completó la autorización de la biblioteca.");
        using var result = JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));
        accessToken = Text(result.RootElement, "access_token");
        var lifetime = result.RootElement.TryGetProperty("expires_in", out var value) && value.TryGetInt32(out var seconds)
            ? seconds : 0;
        expires = DateTimeOffset.UtcNow.AddSeconds(lifetime - 15);
        if (!Connected)
            throw new InvalidOperationException("Google no devolvió una sesión válida.");
    }

    public void Disconnect()
    {
        accessToken = null;
        expires = default;
    }

    public async Task<YouTubeCatalogEntry[]> LibraryAsync(CancellationToken token)
    {
        var playlists = await ListAsync("playlists", [("part", "snippet"), ("mine", "true")], token);
        return [new YouTubeCatalogEntry("", "Me gusta", "Videos marcados con Me gusta", "likes"),
            ..playlists.Select(row => new YouTubeCatalogEntry(Text(row, "id"),
                Text(row.GetProperty("snippet"), "title"), "", "accountPlaylist"))];
    }

    public async Task<YouTubeCatalogEntry[]> TracksAsync(YouTubeCatalogEntry collection, CancellationToken token)
    {
        var likes = collection.Kind == "likes";
        var rows = likes
            ? await ListAsync("videos", [("part", "snippet"), ("myRating", "like")], token)
            : await ListAsync("playlistItems", [("part", "snippet,contentDetails"), ("playlistId", collection.Id)], token);
        return rows.Select(row =>
        {
            var snippet = row.GetProperty("snippet");
            var id = likes ? Text(row, "id") : Text(row.GetProperty("contentDetails"), "videoId");
            var artist = Text(snippet, likes ? "channelTitle" : "videoOwnerChannelTitle");
            return new YouTubeCatalogEntry(id, Text(snippet, "title"), artist, "song");
        }).Where(item => item.IsSong && !string.IsNullOrWhiteSpace(item.Title)).ToArray();
    }

    private async Task<List<JsonElement>> ListAsync(string collection, (string, string)[] filter, CancellationToken token)
    {
        if (!Connected)
            throw new InvalidOperationException("La sesión de Google venció. Conecta tu cuenta nuevamente.");
        var result = new List<JsonElement>();
        var seen = new HashSet<string>();
        var page = "";
        do
        {
            var query = Query([..filter, ("maxResults", "50")]);
            if (page.Length > 0)
                query += "&" + Query(("pageToken", page));
            using var request = new HttpRequestMessage(HttpMethod.Get, Api + collection + "?" + query);
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", accessToken);
            using var response = await Http.SendAsync(request, token);
            if (response.StatusCode == HttpStatusCode.Unauthorized)
                Disconnect();
            if (!response.IsSuccessStatusCode)
                throw new InvalidOperationException($"Google no permitió leer la biblioteca ({(int)response.StatusCode}).");
            using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));
            foreach (var row in document.RootElement.GetProperty("items").EnumerateArray())
                result.Add(row.Clone());
            page = Text(document.RootElement, "nextPageToken");
        } while (!string.IsNullOrEmpty(page) && seen.Add(page));

        return result;
    }

    private static async Task<string> ReadCallbackAsync(TcpListener listener, string redirect, string state, CancellationToken token)
    {
        while (true)
        {
            using var connection = await listener.AcceptTcpClientAsync(token);
            using var stream = connection.GetStream();
            using var reader = new StreamReader(stream, Encoding.ASCII, leaveOpen: true);
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
            deadline.CancelAfter(TimeSpan.FromSeconds(5));
            string? requestLine;
            try { requestLine = await reader.ReadLineAsync(deadline.Token); }
            catch (OperationCanceledException) when (!token.IsCancellationRequested) { continue; }

            var request = requestLine?.Split(' ');
            if (request is not ["GET", var target, _] || !target.StartsWith("/?", StringComparison.Ordinal) ||
                !Uri.TryCreate(redirect + target[1..], UriKind.Absolute, out var uri))
                continue;

            var parameters = System.Web.HttpUtility.ParseQueryString(uri.Query);
            if (parameters["state"] != state)
                continue;
            try
            {
                for (var remaining = 0; remaining < 100; remaining++)
                    if (string.IsNullOrEmpty(await reader.ReadLineAsync(deadline.Token)))
                        break;
            }
            catch (OperationCanceledException) when (!token.IsCancellationRequested) { continue; }
            var code = parameters["code"];
            var message = string.IsNullOrEmpty(code) ? "Autorización cancelada. Vuelve a Espresso." :
                "Respuesta recibida. Vuelve a Espresso para continuar.";
            var body = Encoding.UTF8.GetBytes(message);
            var header = Encoding.ASCII.GetBytes(
                $"HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: {body.Length}\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(header, token);
            await stream.WriteAsync(body, token);
            if (string.IsNullOrEmpty(code))
                throw new InvalidOperationException("No se autorizó el acceso a la biblioteca.");
            return code;
        }
    }

    private static string Query(params (string Key, string Value)[] items) =>
        string.Join("&", items.Select(part => $"{Uri.EscapeDataString(part.Key)}={Uri.EscapeDataString(part.Value)}"));

    private static string Text(JsonElement element, string key) =>
        element.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() ?? "" : "";

    private static string Base64Url(byte[] bytes) => Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');
}

using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ShelfWatchCompanion.Services;

/// <summary>Direkter Zugriff auf Audiobookshelf vom PC aus (Bibliothek durchsuchen).</summary>
public class AbsClient : IAbsClient
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        NumberHandling = JsonNumberHandling.AllowReadingFromString,
    };

    /// <summary>Unveränderlich, damit laufende Anfragen nie Server und Token verschiedener Anmeldungen mischen.</summary>
    private sealed record Session(string Server, string User, string Password, string Token);

    private readonly HttpClient _http = new() { Timeout = TimeSpan.FromSeconds(20) };
    private Session? _session;

    public string Server => _session?.Server ?? "";
    public bool IsLoggedIn => _session != null;

    /// <summary>Meldet an; ergänzt bei fehlendem Schema https bzw. http. Liefert die verwendete URL.</summary>
    public async Task<string> LoginAsync(string serverInput, string user, string password, CancellationToken ct = default)
    {
        var s = serverInput.Trim().TrimEnd('/');
        var candidates = s.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
                         s.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
            ? new[] { s }
            : new[] { $"https://{s}", $"http://{s}" };

        Exception? last = null;
        foreach (var c in candidates)
        {
            try
            {
                _session = await DoLogin(c, user, password, ct);
                return c;
            }
            catch (AbsException) { throw; }
            catch (Exception e) when (!ct.IsCancellationRequested) { last = e; }
        }
        throw new AbsException(L.ServerUnreachable(last?.Message));
    }

    private async Task<Session> DoLogin(string server, string user, string password, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{server}/login")
        {
            Content = JsonContent.Create(new { username = user, password }),
        };
        req.Headers.Add("x-return-tokens", "true");
        using var resp = await _http.SendAsync(req, ct);
        if (resp.StatusCode == HttpStatusCode.Unauthorized) throw new AbsException(L.BadCredentials);
        if (!resp.IsSuccessStatusCode) throw new AbsException(L.SignInFailed((int)resp.StatusCode));
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var u = doc.RootElement.GetProperty("user");
        string? token = null;
        if (u.TryGetProperty("accessToken", out var at) && at.ValueKind == JsonValueKind.String) token = at.GetString();
        if (token == null && u.TryGetProperty("token", out var t) && t.ValueKind == JsonValueKind.String) token = t.GetString();
        if (token == null) throw new AbsException(L.NoToken);
        return new Session(server, user, password, token);
    }

    private async Task<JsonDocument> Get(string path, CancellationToken ct)
    {
        var session = _session ?? throw new AbsException(L.NotSignedInAbs);
        try
        {
            var resp = await Request(session, path, ct);
            if (resp.StatusCode == HttpStatusCode.Unauthorized && session.Password != "")
            {
                // Access-Token abgelaufen → neu anmelden
                resp.Dispose();
                var renewed = await DoLogin(session.Server, session.User, session.Password, ct);
                if (ReferenceEquals(_session, session)) _session = renewed;
                resp = await Request(renewed, path, ct);
            }
            using (resp)
            {
                if (!resp.IsSuccessStatusCode) throw new AbsException($"HTTP {(int)resp.StatusCode}: {path}");
                return JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            }
        }
        catch (Exception e) when (e is HttpRequestException or OperationCanceledException && !ct.IsCancellationRequested)
        {
            throw new AbsException(L.ServerUnreachable(e.Message));
        }
    }

    private async Task<HttpResponseMessage> Request(Session session, string path, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, session.Server + path);
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.Token);
        return await _http.SendAsync(req, ct);
    }

    public async Task<List<AbsLibrary>> LibrariesAsync(CancellationToken ct = default)
    {
        using var doc = await Get("/api/libraries", ct);
        return doc.RootElement.GetProperty("libraries").Deserialize<List<AbsLibrary>>(Json)!
            .Where(l => l.MediaType == "book").ToList();
    }

    public async Task<(List<AbsItem> items, int total)> ItemsAsync(string libraryId, int page, int limit = 50, CancellationToken ct = default)
    {
        using var doc = await Get($"/api/libraries/{libraryId}/items?limit={limit}&page={page}&sort=media.metadata.title&minified=1", ct);
        var items = doc.RootElement.GetProperty("results").Deserialize<List<AbsItem>>(Json)!;
        var total = doc.RootElement.TryGetProperty("total", out var t) ? t.GetInt32() : items.Count;
        return (items, total);
    }

    public async Task<List<AbsItem>> SearchAsync(string libraryId, string query, CancellationToken ct = default)
    {
        using var doc = await Get($"/api/libraries/{libraryId}/search?q={Uri.EscapeDataString(query)}&limit=50", ct);
        var result = new List<AbsItem>();
        if (doc.RootElement.TryGetProperty("book", out var books))
            foreach (var b in books.EnumerateArray())
                if (b.TryGetProperty("libraryItem", out var li))
                    result.Add(li.Deserialize<AbsItem>(Json)!);
        return result;
    }
}

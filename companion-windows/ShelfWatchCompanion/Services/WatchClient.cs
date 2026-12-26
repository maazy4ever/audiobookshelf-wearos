using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace ShelfWatchCompanion.Services;

/// <summary>Spricht mit der Companion-API der ShelfWatch-App auf der Uhr (TCP 8765, UDP 8766).</summary>
public sealed class WatchClient : IWatchClient
{
    public const int DiscoveryPort = 8766;
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private static readonly TimeSpan RequestTimeout = TimeSpan.FromSeconds(10);
    /// <summary>Die Uhr meldet sich dabei selbst beim Server an, das dauert länger.</summary>
    private static readonly TimeSpan LoginTimeout = TimeSpan.FromSeconds(40);
    /// <summary>So lange darf ein Upload ohne jeden Fortschritt hängen.</summary>
    private static readonly TimeSpan UploadStallTimeout = TimeSpan.FromSeconds(60);

    private readonly HttpClient _http;
    private volatile bool _disposed;

    public WatchClient(string ip, int port, string pin)
    {
        var baseUri = new Uri($"http://{ip}:{port}/");
        var handler = new SocketsHttpHandler
        {
            UseProxy = false, // Uhr steht im Heimnetz
            ConnectTimeout = RequestTimeout,
            // Ältere Uhr-Versionen schicken nie „100 Continue“ – dann nach kurzer Zeit trotzdem senden
            Expect100ContinueTimeout = TimeSpan.FromSeconds(1.5),
        };
        // Zeitlimits gelten pro Anfrage, weil Uploads lange dauern dürfen
        _http = new HttpClient(handler) { BaseAddress = baseUri, Timeout = Timeout.InfiniteTimeSpan };
        _http.DefaultRequestHeaders.Add("X-ShelfWatch-Pin", pin);
    }

    public Task<WatchHello> HelloAsync(CancellationToken ct = default) =>
        Send<WatchHello>(HttpMethod.Get, "api/hello", ct);
    public Task<WatchStatus> StatusAsync(CancellationToken ct = default) =>
        Send<WatchStatus>(HttpMethod.Get, "api/status", ct);
    public Task<List<WatchDownload>> DownloadsAsync(CancellationToken ct = default) =>
        Send<List<WatchDownload>>(HttpMethod.Get, "api/downloads", ct);
    public Task EnqueueAsync(string itemId, CancellationToken ct = default) =>
        Send<WatchResult>(HttpMethod.Post, "api/downloads", ct, new { itemId });
    public Task RemoveAsync(string itemId, CancellationToken ct = default) =>
        Send<WatchResult>(HttpMethod.Delete, $"api/downloads/{Uri.EscapeDataString(itemId)}", ct);
    public Task LoginAsync(string server, string username, string password, CancellationToken ct = default) =>
        Send<WatchResult>(HttpMethod.Post, "api/login", ct, new { server, username, password }, LoginTimeout);
    public Task<List<WatchLocalFile>> LocalFilesAsync(CancellationToken ct = default) =>
        Send<List<WatchLocalFile>>(HttpMethod.Get, "api/local", ct);
    public Task DeleteLocalAsync(string name, CancellationToken ct = default) =>
        Send<WatchResult>(HttpMethod.Delete, $"api/local/{Uri.EscapeDataString(name)}", ct);

    /// <summary>
    /// Lädt eine MP3/Opus-Datei auf die Uhr. Rohdaten mit Content-Length, damit die Uhr sie direkt speichern kann.
    /// „Expect: 100-continue“ gibt der Uhr Gelegenheit, vor dem Dateiinhalt abzulehnen.
    /// </summary>
    public async Task UploadLocalAsync(string filePath, IProgress<int>? progress = null, CancellationToken ct = default)
    {
        var name = Path.GetFileName(filePath);
        await using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, 4096, useAsync: true);
        using var stall = CancellationTokenSource.CreateLinkedTokenSource(ct);
        stall.CancelAfter(UploadStallTimeout);
        var total = fs.Length;
        var lastPercent = -1;
        using var content = new ProgressFileContent(fs, sent =>
        {
            stall.CancelAfter(UploadStallTimeout);
            var percent = total == 0 ? 100 : (int)(sent * 100 / total);
            if (percent == lastPercent) return;
            lastPercent = percent;
            progress?.Report(percent);
        });
        using var req = new HttpRequestMessage(HttpMethod.Post, $"api/local?name={Uri.EscapeDataString(name)}")
        {
            Content = content,
        };
        req.Headers.ExpectContinue = true;
        await Exchange(req, stall.Token, ct);
    }

    public void Dispose()
    {
        _disposed = true;
        _http.Dispose();
    }

    private async Task<T> Send<T>(HttpMethod method, string path, CancellationToken ct, object? body = null, TimeSpan? timeout = null)
    {
        using var req = new HttpRequestMessage(method, path);
        // StringContent statt JsonContent: sendet Content-Length (JsonContent würde "chunked" senden)
        if (body != null)
            req.Content = new StringContent(JsonSerializer.Serialize(body, Json), Encoding.UTF8, "application/json");
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(ct);
        limit.CancelAfter(timeout ?? RequestTimeout);
        var text = await Exchange(req, limit.Token, ct);
        try
        {
            return JsonSerializer.Deserialize<T>(text, Json) ?? throw new WatchException(L.WatchBadReply);
        }
        catch (JsonException)
        {
            throw new WatchException(L.WatchBadReply);
        }
    }

    /// <summary>
    /// Sendet und liefert den Antworttext. <paramref name="limit"/> enthält das Zeitlimit,
    /// <paramref name="ct"/> nur den Abbruch durch den Aufrufer.
    /// </summary>
    private async Task<string> Exchange(HttpRequestMessage req, CancellationToken limit, CancellationToken ct)
    {
        try
        {
            using var resp = await _http.SendAsync(req, limit);
            var text = await resp.Content.ReadAsStringAsync(limit);
            if (resp.IsSuccessStatusCode) return text;
            string? err = null;
            try { err = JsonSerializer.Deserialize<WatchResult>(text, Json)?.Error; } catch (JsonException) { }
            throw new WatchException(err ?? $"HTTP {(int)resp.StatusCode}", (int)resp.StatusCode);
        }
        catch (Exception e) when (e is not WatchException && (_disposed || ct.IsCancellationRequested))
        {
            throw new OperationCanceledException(e.Message, e, ct);
        }
        catch (OperationCanceledException)
        {
            throw new WatchException(L.WatchNoResponse);
        }
        catch (Exception e) when (e is HttpRequestException or IOException)
        {
            throw new WatchException(L.WatchUnreachable(e.Message));
        }
    }

    /// <summary>Sucht Uhren per UDP-Broadcast an alle lokalen IPv4-Netze.</summary>
    public static async Task<List<DiscoveredWatch>> DiscoverAsync(TimeSpan timeout)
    {
        var found = new Dictionary<string, DiscoveredWatch>();
        using var udp = new UdpClient(AddressFamily.InterNetwork) { EnableBroadcast = true };
        udp.Client.Bind(new IPEndPoint(IPAddress.Any, 0));
        var payload = Encoding.UTF8.GetBytes("SHELFWATCH_DISCOVER");

        var targets = new HashSet<IPAddress> { IPAddress.Broadcast };
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up) continue;
            foreach (var ua in nic.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null) continue;
                var ip = ua.Address.GetAddressBytes();
                var mask = ua.IPv4Mask.GetAddressBytes();
                var bc = new byte[4];
                for (var i = 0; i < 4; i++) bc[i] = (byte)(ip[i] | ~mask[i]);
                targets.Add(new IPAddress(bc));
            }
        }

        // mehrfach senden – WLAN-Broadcasts gehen gelegentlich verloren
        for (var round = 0; round < 3; round++)
            foreach (var t in targets)
                try { await udp.SendAsync(payload, payload.Length, new IPEndPoint(t, DiscoveryPort)); } catch { }

        using var cts = new CancellationTokenSource(timeout);
        try
        {
            while (!cts.IsCancellationRequested)
            {
                UdpReceiveResult result;
                try { result = await udp.ReceiveAsync(cts.Token); }
                catch (SocketException) { continue; } // z. B. ICMP „Port nicht erreichbar“ eines anderen Geräts
                try
                {
                    var w = JsonSerializer.Deserialize<DiscoveredWatch>(Encoding.UTF8.GetString(result.Buffer), Json);
                    if (w != null && w.App == "ShelfWatch") found[w.Ip] = w;
                }
                catch { }
            }
        }
        catch (OperationCanceledException) { }
        return found.Values.ToList();
    }
}

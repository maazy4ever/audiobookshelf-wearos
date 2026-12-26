using System.Net;
using System.Net.Sockets;
using System.Text;

namespace ShelfWatchCompanion.Tests;

/// <summary>Kleiner HTTP-Server nach dem Vorbild der Uhr (eine Anfrage je Verbindung, „Connection: close“), nur auf 127.0.0.1.</summary>
internal sealed class TestServer : IDisposable
{
    private readonly TcpListener _listener = new(IPAddress.Loopback, 0);
    /// <summary>true: „100 Continue“ senden. false: Expect ignorieren wie die alte Uhr-App.</summary>
    public bool SendContinue;
    /// <summary>Sofort nach den Kopfzeilen antworten, ohne den Inhalt zu lesen.</summary>
    public bool RejectEarly;
    /// <summary>Inhalt lesen, bis die Gegenseite schließt, und nie antworten (Abbruch-Test).</summary>
    public bool NeverReply;
    public (int code, string body) Reply = (200, """{"ok":true}""");
    public string RequestLine = "";
    public Dictionary<string, string> Headers = new(StringComparer.OrdinalIgnoreCase);
    public byte[] Body = [];
    public TaskCompletionSource GotHeaders = new(TaskCreationOptions.RunContinuationsAsynchronously);
    public TaskCompletionSource ClientGone = new(TaskCreationOptions.RunContinuationsAsynchronously);

    public TestServer()
    {
        _listener.Start();
        _ = Task.Run(async () =>
        {
            try { while (true) await Handle(await _listener.AcceptTcpClientAsync()); }
            catch (Exception e) when (e is SocketException or ObjectDisposedException or InvalidOperationException) { }
        });
    }

    public int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;
    public void Dispose() => _listener.Stop();

    private async Task Handle(TcpClient tcp)
    {
        using var _ = tcp;
        var s = tcp.GetStream();
        RequestLine = await ReadLine(s);
        while (await ReadLine(s) is { Length: > 0 } line)
        {
            var i = line.IndexOf(':');
            Headers[line[..i]] = line[(i + 1)..].Trim();
        }
        GotHeaders.TrySetResult();

        if (SendContinue) await s.WriteAsync("HTTP/1.1 100 Continue\r\n\r\n"u8.ToArray());
        if (NeverReply)
        {
            try { while (await s.ReadAsync(new byte[64 * 1024]) > 0) { } }
            catch (IOException) { }
            ClientGone.TrySetResult();
            return;
        }
        if (!RejectEarly)
        {
            Body = new byte[Headers.TryGetValue("Content-Length", out var l) ? int.Parse(l) : 0];
            await s.ReadExactlyAsync(Body);
        }
        var bytes = Encoding.UTF8.GetBytes(Reply.body);
        await s.WriteAsync(Encoding.ASCII.GetBytes(
            $"HTTP/1.1 {Reply.code} X\r\nContent-Type: application/json\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n"));
        await s.WriteAsync(bytes);
    }

    private static async Task<string> ReadLine(Stream s)
    {
        var sb = new StringBuilder();
        var b = new byte[1];
        while (await s.ReadAsync(b) > 0 && b[0] != '\n') sb.Append((char)b[0]);
        return sb.ToString().TrimEnd('\r');
    }
}

public class WatchClientTests : IDisposable
{
    private readonly TestServer _server = new();
    private readonly WatchClient _client;

    public WatchClientTests() => _client = new WatchClient("127.0.0.1", _server.Port, "123456");

    public void Dispose()
    {
        _client.Dispose();
        _server.Dispose();
    }

    private sealed class Percent : IProgress<int>
    {
        public List<int> Values = new();
        public void Report(int value) => Values.Add(value);
    }

    private static string MakeFile(int size)
    {
        var path = new TempDir().File("Lied ä&1.mp3");
        var data = new byte[size];
        new Random(1).NextBytes(data);
        File.WriteAllBytes(path, data);
        return path;
    }

    [Theory]
    [InlineData(true)]  // neue Uhr-App
    [InlineData(false)] // alte Uhr-App ohne „100 Continue“
    public async Task Upload_kommt_vollstaendig_mit_ContentLength_an(bool sendContinue)
    {
        _server.SendContinue = sendContinue;
        var file = MakeFile(300_000);
        var percent = new Percent();
        await _client.UploadLocalAsync(file, percent).WaitAsync(TimeSpan.FromSeconds(10));

        Assert.Equal("300000", _server.Headers["Content-Length"]);
        Assert.False(_server.Headers.ContainsKey("Transfer-Encoding"));
        Assert.Equal("100-continue", _server.Headers["Expect"]);
        Assert.Equal("123456", _server.Headers["X-ShelfWatch-Pin"]);
        Assert.Equal("POST /api/local?name=Lied%20%C3%A4%261.mp3 HTTP/1.1", _server.RequestLine);
        Assert.Equal(File.ReadAllBytes(file), _server.Body);
        Assert.Equal(100, percent.Values[^1]);
        Assert.Equal(percent.Values.Order(), percent.Values);
    }

    [Theory]
    [InlineData(401, "Falscher Code")]
    [InlineData(507, "Zu wenig Speicher")]
    public async Task Ablehnung_vor_dem_Inhalt_liefert_den_Fehlertext(int code, string text)
    {
        _server.RejectEarly = true;
        _server.Reply = (code, $$"""{"ok":false,"error":"{{text}}"}""");
        var percent = new Percent();
        var e = await Assert.ThrowsAsync<WatchException>(() => _client.UploadLocalAsync(MakeFile(1_000_000), percent));
        Assert.Equal((text, code), (e.Message, e.StatusCode));
        Assert.Empty(percent.Values); // kein Byte der Datei gesendet
    }

    [Fact]
    public async Task Upload_Abbruch_beendet_die_Verbindung()
    {
        _server.SendContinue = true;
        _server.NeverReply = true;
        using var cts = new CancellationTokenSource();
        var upload = _client.UploadLocalAsync(MakeFile(1_000_000), null, cts.Token);
        await _server.GotHeaders.Task.WaitAsync(TimeSpan.FromSeconds(5));
        cts.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => upload.WaitAsync(TimeSpan.FromSeconds(5)));
        await _server.ClientGone.Task.WaitAsync(TimeSpan.FromSeconds(5));
    }

    [Fact]
    public async Task Json_Anfrage_hat_ContentLength()
    {
        await _client.EnqueueAsync("abc");
        Assert.Equal("""{"itemId":"abc"}""", Encoding.UTF8.GetString(_server.Body));
        Assert.False(_server.Headers.ContainsKey("Expect"));
    }

    [Fact]
    public async Task Fehlertext_und_Statuscode_bei_401()
    {
        _server.Reply = (401, """{"ok":false,"error":"Falscher Code"}""");
        var e = await Assert.ThrowsAsync<WatchException>(() => _client.StatusAsync());
        Assert.Equal("Falscher Code", e.Message);
        Assert.True(e.IsRejectedCode);
    }

    [Fact]
    public async Task Unbekannte_Felder_werden_ignoriert()
    {
        _server.Reply = (200, """
            {"device":"Uhr","appVersion":"9","loggedIn":true,"authExpired":false,"server":"s","username":"u",
             "freeBytes":1,"usedBytes":2,"pendingSync":0,"lastSyncAt":0,"neu":{"x":[1]},"nowPlaying":null}
            """);
        Assert.Equal("Uhr", (await _client.StatusAsync()).Device);
    }

    [Fact]
    public async Task Fremde_Antwort_wird_zur_WatchException()
    {
        _server.Reply = (200, "<html>Router</html>");
        Assert.Equal(L.WatchBadReply, (await Assert.ThrowsAsync<WatchException>(() => _client.StatusAsync())).Message);
    }

    [Fact]
    public async Task Nach_Dispose_enden_Aufrufe_still()
    {
        _client.Dispose();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => _client.StatusAsync());
    }
}

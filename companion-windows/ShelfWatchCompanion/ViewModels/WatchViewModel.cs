using System.Collections;
using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;

namespace ShelfWatchCompanion.ViewModels;

public delegate IWatchClient WatchClientFactory(string ip, int port, string pin);
public delegate Task<List<DiscoveredWatch>> WatchDiscovery(TimeSpan timeout);

/// <summary>Verbindung zur Uhr, regelmäßige Statusabfrage und die Downloads auf der Uhr.</summary>
public partial class WatchViewModel : PageViewModel, IDisposable
{
    private const int DefaultPort = 8765;

    private readonly WatchClientFactory _createClient;
    private readonly WatchDiscovery _discover;
    private readonly TimeSpan _pollInterval;
    /// <summary>Titel/Autor aus der Bibliothek – für Downloads, deren Metadaten die Uhr noch nicht kennt.</summary>
    private readonly Dictionary<string, (string title, string author)> _titleCache = new();
    private Dictionary<string, WatchDownload> _watchState = new();
    private IWatchClient? _client;
    /// <summary>Client, dessen Abfrage gerade läuft (verhindert doppelte Abfragen derselben Verbindung).</summary>
    private IWatchClient? _polling;
    private CancellationTokenSource? _connectCts;
    private CancellationTokenSource? _pollCts;

    [ObservableProperty] private string _ip;
    [ObservableProperty] private string _port;
    [ObservableProperty] private string _pin;
    [ObservableProperty] private string _connectionText = L.NotConnectedHint;
    [ObservableProperty] private string _nowPlayingText = "";
    [ObservableProperty] private string _storageText = "";

    public WatchViewModel(Settings settings, StatusLine status, IDialogService dialogs,
        WatchClientFactory createClient, WatchDiscovery discover, TimeSpan? pollInterval = null)
        : base(settings, status, dialogs)
    {
        _createClient = createClient;
        _discover = discover;
        _pollInterval = pollInterval ?? TimeSpan.FromSeconds(2);
        _ip = settings.WatchIp;
        _port = settings.WatchPort.ToString();
        _pin = settings.WatchPin;
    }

    public ObservableCollection<DownloadRow> Downloads { get; } = new();

    /// <summary>Aktuelle Verbindung oder null.</summary>
    public IWatchClient? Client => _client;

    /// <summary>Eine neue Verbindung wurde hergestellt, der alte Client ist bereits freigegeben.</summary>
    public event Action? Connected;
    /// <summary>Der Zustand der Downloads auf der Uhr wurde aktualisiert.</summary>
    public event Action? DownloadsUpdated;
    /// <summary>Uhr gefunden, aber es fehlt noch der Code – Eingabefeld fokussieren.</summary>
    public event Action? PinNeeded;

    partial void OnIpChanged(string value) => Settings.WatchIp = value.Trim();
    partial void OnPortChanged(string value) => Settings.WatchPort = ParsePort(value);
    partial void OnPinChanged(string value) => Settings.WatchPin = value.Trim();

    private static int ParsePort(string text) => int.TryParse(text, out var p) ? p : DefaultPort;

    public IWatchClient RequireClient(string? message = null) =>
        _client ?? throw new WatchException(message ?? L.ConnectFirst);

    public void RememberTitle(string id, string title, string author) => _titleCache[id] = (title, author);

    public string OnWatchText(string id) =>
        _watchState.TryGetValue(id, out var d)
            ? d.Status == "complete" ? "✓" : $"{Fmt.Status(d)} {d.Progress * 100:0} %"
            : "";

    [RelayCommand]
    private Task DiscoverAsync() => Guard(async () =>
    {
        Status.Text = L.Searching;
        var found = await _discover(TimeSpan.FromSeconds(3));
        if (found.Count == 0)
        {
            Status.Text = L.NoWatchFound;
            return;
        }
        var watch = found[0];
        if (found.Count > 1)
        {
            Status.Text = L.FoundMany(found.Count);
            if (Dialogs.ChooseWatch(found) is not { } chosen) return;
            watch = chosen;
        }
        Ip = watch.Ip;
        Port = watch.Port.ToString();
        Status.Text = L.FoundOne(watch.ToString());
        if (Pin.Trim() != "") await ConnectCoreAsync();
        else PinNeeded?.Invoke();
    });

    [RelayCommand]
    private Task ConnectAsync() => Guard(ConnectCoreAsync);

    private async Task ConnectCoreAsync()
    {
        var ip = Ip.Trim();
        if (ip == "") throw new WatchException(L.EnterIp);
        var pin = Pin.Trim();
        if (pin == "") throw new WatchException(L.EnterCode);

        // Ein neuer Versuch löst einen noch laufenden ab
        _connectCts?.Cancel();
        var cts = _connectCts = new CancellationTokenSource();
        Status.Text = L.ConnectingWatch;
        IWatchClient? client = null;
        try
        {
            client = _createClient(ip, ParsePort(Port), pin);
            var st = await client.StatusAsync(cts.Token);
            cts.Token.ThrowIfCancellationRequested();
            Activate(client);
            client = null; // gehört jetzt zur Verbindung
            Settings.TrySave();
            ShowStatus(st);
            Status.Text = L.ConnectedWatch;
        }
        catch when (cts.IsCancellationRequested)
        {
            throw new OperationCanceledException(cts.Token);
        }
        finally
        {
            client?.Dispose();
            if (ReferenceEquals(_connectCts, cts)) _connectCts = null;
            cts.Dispose();
        }
        await PollAsync();
    }

    private void Activate(IWatchClient client)
    {
        _pollCts?.Cancel();
        _client?.Dispose();
        _client = client;
        _watchState = new();
        Downloads.Clear();
        _pollCts = new CancellationTokenSource();
        _ = PollLoopAsync(_pollCts.Token);
        Connected?.Invoke();
    }

    private async Task PollLoopAsync(CancellationToken ct)
    {
        try
        {
            while (true)
            {
                await Task.Delay(_pollInterval, ct);
                await PollAsync();
            }
        }
        catch (OperationCanceledException) { }
    }

    /// <summary>Fragt Status und Downloads ab. Wirft nie; Antworten einer abgelösten Verbindung werden verworfen.</summary>
    [RelayCommand]
    public async Task PollAsync()
    {
        var client = _client;
        if (client == null || ReferenceEquals(_polling, client)) return;
        _polling = client;
        try
        {
            var st = await client.StatusAsync();
            var dl = await client.DownloadsAsync();
            if (!ReferenceEquals(_client, client)) return;
            ShowStatus(st);
            UpdateDownloads(dl);
        }
        catch (Exception e)
        {
            if (!ReferenceEquals(_client, client) || e is OperationCanceledException) return;
            ConnectionText = L.ConnectionLost(e.Message);
            // Mit falschem Code nicht weiter anfragen, sonst sperrt die Uhr diesen PC
            if (e is WatchException { IsRejectedCode: true }) _pollCts?.Cancel();
        }
        finally
        {
            if (ReferenceEquals(_polling, client)) _polling = null;
        }
    }

    private void ShowStatus(WatchStatus st)
    {
        var account = st.LoggedIn
            ? L.SignedInAs(st.Username, st.Server) + (st.AuthExpired ? L.SignInExpired : "")
            : L.NotSignedIn;
        ConnectionText = L.ConnectedTo(st.Device, st.AppVersion, account);

        var sync = st.PendingSync > 0
            ? L.PendingSync(st.PendingSync)
            : st.LastSyncAt > 0
                ? L.SyncOk(DateTimeOffset.FromUnixTimeMilliseconds(st.LastSyncAt).LocalDateTime.ToString("HH:mm:ss"))
                : L.NoSyncYet;
        StorageText = L.Storage(Fmt.Bytes(st.UsedBytes), Fmt.Bytes(st.FreeBytes), sync);

        NowPlayingText = st.NowPlaying is { } np
            ? $"{(np.Playing ? L.Playing : L.Paused)}: {np.Title}  ({Fmt.Clock(np.PositionSec)} / {Fmt.Clock(np.DurationSec)})"
            : L.NoPlayback;
    }

    private void UpdateDownloads(List<WatchDownload> list)
    {
        _watchState = new();
        foreach (var d in list) _watchState[d.ItemId] = d;
        var byId = Downloads.ToDictionary(r => r.ItemId);

        foreach (var d in _watchState.Values)
        {
            if (!byId.TryGetValue(d.ItemId, out var row))
            {
                row = new DownloadRow { ItemId = d.ItemId };
                Downloads.Add(row);
            }
            _titleCache.TryGetValue(d.ItemId, out var cached);
            row.Title = !string.IsNullOrEmpty(d.Title) ? d.Title : cached.title ?? d.ItemId;
            row.Author = !string.IsNullOrEmpty(d.Author) ? d.Author : cached.author ?? "";
            row.Duration = Fmt.Duration(d.DurationSec);
            row.Size = Fmt.Bytes(d.SizeBytes);
            row.StatusText = Fmt.Status(d);
            row.Progress = Math.Round(d.Progress * 100, 1);
            row.ProgressText = $"{d.Progress * 100:0} %";
        }
        foreach (var gone in Downloads.Where(r => !_watchState.ContainsKey(r.ItemId)).ToList())
            Downloads.Remove(gone);

        DownloadsUpdated?.Invoke();
    }

    [RelayCommand]
    private Task RemoveDownloadsAsync(IList? selected) => Guard(async () =>
    {
        var client = RequireClient(L.NotConnected);
        var rows = selected?.Cast<DownloadRow>().ToList() ?? [];
        if (rows.Count == 0) return;
        if (!Dialogs.Confirm(L.ConfirmRemove(string.Join("\n", rows.Select(r => "• " + r.Title))))) return;
        foreach (var r in rows) await client.RemoveAsync(r.ItemId);
        Status.Text = L.Removed(rows.Count);
        await PollAsync();
    });

    public void Dispose()
    {
        _connectCts?.Cancel();
        _pollCts?.Cancel();
        _client?.Dispose();
        _client = null;
    }
}

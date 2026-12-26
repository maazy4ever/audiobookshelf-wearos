namespace ShelfWatchCompanion.Tests;

/// <summary>Uhr ohne Netzwerk; Antworten lassen sich pro Test ersetzen.</summary>
internal class FakeWatch : IWatchClient
{
    public string Device = "Uhr";
    public bool Disposed;
    public List<string> Uploaded = new();
    public List<(string Server, string User)> Logins = new();
    public Func<Task<WatchStatus>>? OnStatus;
    public Func<Task<List<WatchDownload>>>? OnDownloads;
    public Func<string, CancellationToken, Task>? OnUpload;

    public WatchStatus MakeStatus() => new(Device, "2.0.0", true, false, "http://abs", "max", 1, 1, 0, 0, null);

    public Task<WatchStatus> StatusAsync(CancellationToken ct) => OnStatus?.Invoke() ?? Task.FromResult(MakeStatus());
    public Task<List<WatchDownload>> DownloadsAsync(CancellationToken ct) =>
        OnDownloads?.Invoke() ?? Task.FromResult(new List<WatchDownload>());
    public Task EnqueueAsync(string itemId, CancellationToken ct) => Task.CompletedTask;
    public Task RemoveAsync(string itemId, CancellationToken ct) => Task.CompletedTask;
    public Task LoginAsync(string server, string username, string password, CancellationToken ct)
    {
        Logins.Add((server, username));
        return Task.CompletedTask;
    }
    public Task<List<WatchLocalFile>> LocalFilesAsync(CancellationToken ct) =>
        Task.FromResult(Uploaded.Select(n => new WatchLocalFile(n, 1024)).ToList());
    public Task DeleteLocalAsync(string name, CancellationToken ct) => Task.CompletedTask;

    public async Task UploadLocalAsync(string filePath, IProgress<int>? progress, CancellationToken ct)
    {
        if (OnUpload != null) await OnUpload(filePath, ct);
        Uploaded.Add(Path.GetFileName(filePath));
    }

    public void Dispose() => Disposed = true;
}

/// <summary>
/// Audiobookshelf ohne Netzwerk; jede Listenanfrage wartet, bis der Test sie beantwortet.
/// Reagiert absichtlich nicht auf den Abbruch: So lässt sich eine verspätete Antwort nachstellen.
/// </summary>
internal class FakeAbs : IAbsClient
{
    public record Request(string Library, int Page, string? Query, CancellationToken Token,
        TaskCompletionSource<(List<AbsItem>, int)> Reply)
    {
        public void Answer(int total, params string[] ids) => Reply.SetResult((ids.Select(Item).ToList(), total));
    }

    public List<Request> Requests = new();
    public List<AbsLibrary> Libs = [new() { Id = "a", Name = "A" }, new() { Id = "b", Name = "B" }];

    public const string Server = "http://abs";

    public static AbsItem Item(string id) =>
        new() { Id = id, Media = new AbsMedia { Metadata = new AbsMetadata { Title = "T-" + id } } };

    public Task<string> LoginAsync(string serverInput, string user, string password, CancellationToken ct) =>
        Task.FromResult(Server);
    public Task<List<AbsLibrary>> LibrariesAsync(CancellationToken ct) => Task.FromResult(Libs);
    public Task<(List<AbsItem> items, int total)> ItemsAsync(string libraryId, int page, int limit, CancellationToken ct) =>
        Add(libraryId, page, null, ct);
    public async Task<List<AbsItem>> SearchAsync(string libraryId, string query, CancellationToken ct) =>
        (await Add(libraryId, 0, query, ct)).Item1;

    private Task<(List<AbsItem>, int)> Add(string library, int page, string? query, CancellationToken ct)
    {
        var r = new Request(library, page, query, ct, new());
        Requests.Add(r);
        return r.Reply.Task;
    }
}

internal class FakeDialogs : IDialogService
{
    public List<string> Warnings = new();
    public IReadOnlyList<DiscoveredWatch>? Offered;
    public Func<IReadOnlyList<DiscoveredWatch>, DiscoveredWatch?> Choose = _ => null;

    public bool Confirm(string text) => true;
    public void Warn(string text) => Warnings.Add(text);
    public IReadOnlyList<string> PickAudioFiles() => [];
    public DiscoveredWatch? ChooseWatch(IReadOnlyList<DiscoveredWatch> watches)
    {
        Offered = watches;
        return Choose(watches);
    }
}

/// <summary>Eigener Ordner im Temp-Verzeichnis pro Test; berührt nie %APPDATA%. Der Ordner bleibt liegen.</summary>
internal sealed class TempDir
{
    public string Path { get; } = Directory.CreateTempSubdirectory("shelfwatch-test").FullName;
    public string File(string name) => System.IO.Path.Combine(Path, name);
}

/// <summary>Komplettes MainViewModel mit Attrappen und ohne automatische Abfrage.</summary>
internal sealed class Rig : IDisposable
{
    public FakeAbs Abs = new();
    public FakeDialogs Dialogs = new();
    public Queue<FakeWatch> Watches = new();
    public List<DiscoveredWatch> Found = new();
    public MainViewModel Vm;

    public Rig()
    {
        Vm = new MainViewModel(Settings.Load(new TempDir().File("settings.json")), Dialogs, Abs,
            (_, _, _) => Watches.Dequeue(), _ => Task.FromResult(Found), Timeout.InfiniteTimeSpan);
        Vm.Watch.Ip = "10.0.0.1";
        Vm.Watch.Pin = "123456";
    }

    public async Task<FakeWatch> Connect(FakeWatch? watch = null)
    {
        watch ??= new FakeWatch();
        Watches.Enqueue(watch);
        await Vm.Watch.ConnectCommand.ExecuteAsync(null);
        return watch;
    }

    public void Dispose() => Vm.Dispose();
}

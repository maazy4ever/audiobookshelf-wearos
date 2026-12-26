namespace ShelfWatchCompanion.Tests;

public class ViewModelTests : IDisposable
{
    private readonly Rig _rig = new();
    private LibraryViewModel Library => _rig.Vm.Library;
    private WatchViewModel Watch => _rig.Vm.Watch;
    private LocalFilesViewModel Local => _rig.Vm.LocalFiles;

    public void Dispose() => _rig.Dispose();

    private static WatchDownload Download(string id) => new(id, "Titel " + id, "", 60, 1, "complete", 1, null);

    // --- Bibliothek ----------------------------------------------------------

    [Fact]
    public async Task Doppeltes_Mehr_laden_fragt_jede_Seite_nur_einmal_ab()
    {
        await Library.SignInCommand.ExecuteAsync(null);
        Assert.False(Library.LoadMoreCommand.CanExecute(null));
        _rig.Abs.Requests[0].Answer(120, "1", "2");
        Assert.True(Library.LoadMoreCommand.CanExecute(null));

        var first = Library.LoadMoreCommand.ExecuteAsync(null);
        Assert.False(Library.LoadMoreCommand.CanExecute(null));
        _ = Library.LoadMoreCommand.ExecuteAsync(null);

        Assert.Equal([0, 1], _rig.Abs.Requests.Select(r => r.Page));
        _rig.Abs.Requests[1].Answer(120, "3");
        await first;
        Assert.Equal(["1", "2", "3"], Library.Books.Select(b => b.Id));
        Assert.True(Library.LoadMoreCommand.CanExecute(null));
    }

    [Fact]
    public async Task Anmelden_auf_der_Uhr_nimmt_den_eingetragenen_Server()
    {
        var watch = await _rig.Connect();
        Library.User = "max";
        await Library.SignInCommand.ExecuteAsync(null);
        await Library.SignInOnWatchCommand.ExecuteAsync(null);
        Library.Server = " http://anderer ";
        await Library.SignInOnWatchCommand.ExecuteAsync(null);
        Assert.Equal([("http://abs", "max"), ("http://anderer", "max")], watch.Logins);
    }

    [Fact]
    public async Task Letzte_Seite_sperrt_Mehr_laden()
    {
        await Library.SignInCommand.ExecuteAsync(null);
        _rig.Abs.Requests[0].Answer(2, "1", "2");
        Assert.False(Library.LoadMoreCommand.CanExecute(null));
    }

    [Fact]
    public async Task Bibliothekswechsel_waehrend_des_Ladens_verwirft_die_alte_Antwort()
    {
        await Library.SignInCommand.ExecuteAsync(null);
        Library.SelectedLibrary = Library.Libraries[1];
        var (old, current) = (_rig.Abs.Requests[0], _rig.Abs.Requests[1]);
        Assert.True(old.Token.IsCancellationRequested);
        Assert.Equal("b", current.Library);

        old.Answer(500, "alt");
        Assert.Empty(Library.Books);
        Assert.True(Library.IsLoading);

        current.Answer(1, "neu");
        Assert.Equal("neu", Assert.Single(Library.Books).Id);
        Assert.False(Library.IsLoading);
        Assert.False(Library.HasMore);
    }

    [Fact]
    public async Task Fehler_einer_ueberholten_Anfrage_bleibt_unsichtbar()
    {
        await Library.SignInCommand.ExecuteAsync(null);
        Library.SelectedLibrary = Library.Libraries[1];
        _rig.Abs.Requests[1].Answer(1, "neu");
        _rig.Abs.Requests[0].Reply.SetException(new AbsException("alter Fehler"));
        Assert.Equal("", _rig.Vm.Status.Text);
        Assert.Single(Library.Books);
    }

    [Fact]
    public async Task Suche_waehrend_des_Ladens_zeigt_nur_Treffer()
    {
        await Library.SignInCommand.ExecuteAsync(null);
        Library.SearchText = " krimi ";
        var search = Library.SearchCommand.ExecuteAsync(null);
        _rig.Abs.Requests[0].Answer(500, "alt");
        _rig.Abs.Requests[1].Answer(0, "treffer");
        await search;
        Assert.Equal("krimi", _rig.Abs.Requests[1].Query);
        Assert.Equal("treffer", Assert.Single(Library.Books).Id);
        Assert.False(Library.HasMore);
    }

    // --- Verbindung ----------------------------------------------------------

    [Fact]
    public async Task Verspaetete_Antwort_des_alten_Clients_aendert_nichts()
    {
        var late = new TaskCompletionSource<List<WatchDownload>>();
        var old = new FakeWatch { Device = "Alt", OnDownloads = () => late.Task };
        _rig.Watches.Enqueue(old);
        var firstConnect = Watch.ConnectCommand.ExecuteAsync(null); // hängt in der ersten Abfrage

        await _rig.Connect(new FakeWatch
        {
            Device = "Neu",
            OnDownloads = () => Task.FromResult<List<WatchDownload>>([Download("neu")]),
        });
        Assert.True(old.Disposed);
        var text = Watch.ConnectionText;

        late.SetResult([Download("alt")]);
        await firstConnect;
        Assert.Equal("neu", Assert.Single(Watch.Downloads).ItemId);
        Assert.Contains("Neu", text);
        Assert.Equal(text, Watch.ConnectionText);
    }

    [Fact]
    public async Task Verspaeteter_Fehler_des_alten_Clients_aendert_nichts()
    {
        var late = new TaskCompletionSource<List<WatchDownload>>();
        _rig.Watches.Enqueue(new FakeWatch { OnDownloads = () => late.Task });
        var firstConnect = Watch.ConnectCommand.ExecuteAsync(null);
        await _rig.Connect(new FakeWatch { Device = "Neu" });
        var text = Watch.ConnectionText;
        late.SetException(new WatchException("weg"));
        await firstConnect;
        Assert.Equal(text, Watch.ConnectionText);
    }

    [Fact]
    public async Task Ueberholter_Verbindungsversuch_wird_nicht_aktiv()
    {
        var late = new TaskCompletionSource<WatchStatus>();
        var slow = new FakeWatch { OnStatus = () => late.Task };
        _rig.Watches.Enqueue(slow);
        var first = Watch.ConnectCommand.ExecuteAsync(null);
        var current = await _rig.Connect();
        late.SetResult(slow.MakeStatus());
        await first;
        Assert.Same(current, Watch.Client);
        Assert.True(slow.Disposed);
        Assert.False(current.Disposed);
        Assert.Equal(L.ConnectedWatch, _rig.Vm.Status.Text);
    }

    [Fact]
    public async Task Fehlgeschlagene_Verbindung_gibt_den_neuen_Client_frei_und_behaelt_den_alten()
    {
        var good = await _rig.Connect();
        var bad = await _rig.Connect(new FakeWatch { OnStatus = () => throw new WatchException("falsch", 401) });
        Assert.True(bad.Disposed);
        Assert.False(good.Disposed);
        Assert.Same(good, Watch.Client);
        Assert.Equal("falsch", _rig.Vm.Status.Text);
    }

    [Fact]
    public async Task Doppelte_und_unvollstaendige_Downloads_stoeren_nicht()
    {
        await _rig.Connect(new FakeWatch
        {
            OnDownloads = () => Task.FromResult<List<WatchDownload>>(
                [Download("x"), Download("x"), new("y", null!, null!, 0, 0, null!, 0, null)]),
        });
        Assert.Equal(["x", "y"], Watch.Downloads.Select(d => d.ItemId));
        Assert.Equal("y", Watch.Downloads[1].Title);
    }

    [Fact]
    public async Task Mehrere_Uhren_werden_zur_Auswahl_angeboten()
    {
        _rig.Found.AddRange([new("ShelfWatch", "Eins", "10.0.0.5", 8765), new("ShelfWatch", "Zwei", "10.0.0.6", 9000)]);
        _rig.Dialogs.Choose = w => w[1];
        _rig.Watches.Enqueue(new FakeWatch());
        await Watch.DiscoverCommand.ExecuteAsync(null);
        Assert.Equal(2, _rig.Dialogs.Offered!.Count);
        Assert.Equal(("10.0.0.6", "9000"), (Watch.Ip, Watch.Port));
        Assert.NotNull(Watch.Client);
    }

    [Fact]
    public async Task Abgebrochene_Auswahl_laesst_die_Eingaben_unveraendert()
    {
        _rig.Found.AddRange([new("ShelfWatch", "Eins", "10.0.0.5", 8765), new("ShelfWatch", "Zwei", "10.0.0.6", 9000)]);
        await Watch.DiscoverCommand.ExecuteAsync(null);
        Assert.Equal("10.0.0.1", Watch.Ip);
        Assert.Null(Watch.Client);
    }

    [Fact]
    public async Task Einzelne_Uhr_ohne_Code_fordert_den_Code_an()
    {
        var asked = false;
        Watch.PinNeeded += () => asked = true;
        Watch.Pin = "";
        _rig.Found.Add(new("ShelfWatch", "Eins", "10.0.0.5", 8765));
        await Watch.DiscoverCommand.ExecuteAsync(null);
        Assert.True(asked);
        Assert.Null(_rig.Dialogs.Offered);
        Assert.Equal("10.0.0.5", Watch.Ip);
    }

    // --- Upload --------------------------------------------------------------

    [Fact]
    public async Task Upload_Abbruch_stoppt_alle_weiteren_Dateien()
    {
        var watch = await _rig.Connect();
        watch.OnUpload = (path, ct) => path.EndsWith("2.mp3") ? Task.Delay(Timeout.Infinite, ct) : Task.CompletedTask;
        Assert.False(Local.CancelUploadCommand.CanExecute(null));
        var upload = Local.UploadAsync(["1.mp3", "2.mp3", "3.mp3"]);
        Assert.True(Local.IsUploading);
        Assert.False(Local.AddFilesCommand.CanExecute(null));

        Local.CancelUploadCommand.Execute(null);
        await upload;
        Assert.Equal(["1.mp3"], watch.Uploaded);
        Assert.False(Local.IsUploading);
        Assert.Equal(L.UploadCancelled(1, 3), _rig.Vm.Status.Text);
        Assert.Empty(_rig.Dialogs.Warnings);
        Assert.Single(Local.Files);
    }

    [Fact]
    public async Task Upload_Teilfehler_wird_gemeldet_und_der_Rest_uebertragen()
    {
        var watch = await _rig.Connect();
        watch.OnUpload = (path, _) => path.EndsWith("2.mp3") ? throw new WatchException("kein Platz", 507) : Task.CompletedTask;
        await Local.UploadAsync(["1.mp3", "2.mp3", "3.OPUS"]);
        Assert.Equal(["1.mp3", "3.OPUS"], watch.Uploaded);
        Assert.Contains("2.mp3: kein Platz", Assert.Single(_rig.Dialogs.Warnings));
        Assert.Equal(L.UploadDone(2, 3), _rig.Vm.Status.Text);
    }

    [Fact]
    public async Task Upload_bei_abgelehntem_Code_bricht_nach_der_ersten_Datei_ab()
    {
        var watch = await _rig.Connect();
        var tries = 0;
        watch.OnUpload = (_, _) => { tries++; throw new WatchException("Code", 401); };
        await Local.UploadAsync(["1.mp3", "2.mp3"]);
        Assert.Equal(1, tries);
    }

    [Fact]
    public async Task Andere_Endungen_werden_mit_Meldung_uebersprungen()
    {
        var watch = await _rig.Connect();
        await Local.UploadAsync([@"C:\x\a.wav", @"C:\x\b.mp3"]);
        Assert.Equal(["b.mp3"], watch.Uploaded);
        Assert.Equal(L.UnsupportedFiles("• a.wav"), Assert.Single(_rig.Dialogs.Warnings));
    }

    [Fact]
    public async Task Upload_ohne_Verbindung_zeigt_Hinweis()
    {
        await Local.UploadAsync(["1.mp3"]);
        Assert.Equal(L.ConnectFirst, _rig.Vm.Status.Text);
        Assert.False(Local.IsUploading);
    }
}

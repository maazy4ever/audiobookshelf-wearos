using System.Collections;
using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;

namespace ShelfWatchCompanion.ViewModels;

/// <summary>Audiobookshelf-Konto und Bibliothek; schickt Downloads an die Uhr.</summary>
public partial class LibraryViewModel : PageViewModel
{
    private const int PageSize = 50;

    private readonly IAbsClient _abs;
    private readonly WatchViewModel _watch;
    /// <summary>Laufende Listenanfrage. Nur wer hier noch eingetragen ist, darf die Liste ändern.</summary>
    private CancellationTokenSource? _loadCts;
    private int _page;

    [ObservableProperty] private string _server;
    [ObservableProperty] private string _user;
    [ObservableProperty] private string _password;
    [ObservableProperty] private string _accountText = L.CredentialsHint;
    [ObservableProperty] private AbsLibrary? _selectedLibrary;
    [ObservableProperty] private string _searchText = "";
    [ObservableProperty] private string _countText = "";

    [ObservableProperty]
    [NotifyCanExecuteChangedFor(nameof(LoadMoreCommand))]
    private bool _isLoading;

    [ObservableProperty]
    [NotifyCanExecuteChangedFor(nameof(LoadMoreCommand))]
    private bool _hasMore;

    public LibraryViewModel(Settings settings, StatusLine status, IDialogService dialogs, IAbsClient abs, WatchViewModel watch)
        : base(settings, status, dialogs)
    {
        _abs = abs;
        _watch = watch;
        _server = settings.AbsServer;
        _user = settings.AbsUser;
        _password = settings.AbsPassword;
        watch.DownloadsUpdated += () =>
        {
            foreach (var b in Books) b.OnWatch = watch.OnWatchText(b.Id);
        };
    }

    public ObservableCollection<AbsLibrary> Libraries { get; } = new();
    public ObservableCollection<BookRow> Books { get; } = new();

    partial void OnServerChanged(string value) => Settings.AbsServer = value.Trim();
    partial void OnUserChanged(string value) => Settings.AbsUser = value.Trim();
    partial void OnPasswordChanged(string value) => Settings.AbsPassword = value;

    // --- Konto ---------------------------------------------------------------

    [RelayCommand]
    private Task SignInAsync() => Guard(async () =>
    {
        Status.Text = L.SigningIn;
        var user = User.Trim();
        var used = await _abs.LoginAsync(Server, user, Password);
        Server = used;
        Settings.TrySave();
        AccountText = L.SignedInAbs(user, used);
        var libs = await _abs.LibrariesAsync();
        var previous = SelectedLibrary?.Id;
        SelectedLibrary = null;
        Libraries.Clear();
        foreach (var l in libs) Libraries.Add(l);
        Status.Text = L.LibrariesFound(libs.Count);
        SelectedLibrary = libs.FirstOrDefault(l => l.Id == previous) ?? libs.FirstOrDefault();
    });

    [RelayCommand]
    private Task SignInOnWatchAsync() => Guard(async () =>
    {
        var client = _watch.RequireClient();
        // Nicht den Server der letzten Anmeldung am PC: Name und Passwort gehören zum eingetragenen
        var server = Server.Trim();
        if (server == "" || User.Trim() == "") throw new AbsException(L.EnterServerUser);
        Status.Text = L.WatchSigningIn;
        await client.LoginAsync(server, User.Trim(), Password);
        Settings.TrySave();
        Status.Text = L.WatchSignedIn;
        await _watch.PollAsync();
    });

    // --- Liste ---------------------------------------------------------------

    partial void OnSelectedLibraryChanged(AbsLibrary? value)
    {
        SearchText = "";
        if (value != null)
        {
            _ = Guard(() => ReloadAsync(value.Id, ""));
            return;
        }
        _loadCts?.Cancel();
        _loadCts = null;
        IsLoading = false;
        ClearBooks();
    }

    [RelayCommand(AllowConcurrentExecutions = true)]
    private Task SearchAsync() => Guard(() =>
        ReloadAsync(SelectedLibrary?.Id ?? throw new AbsException(L.SignInFirst), SearchText.Trim()));

    private bool CanLoadMore => HasMore && !IsLoading;

    [RelayCommand(CanExecute = nameof(CanLoadMore))]
    private Task LoadMoreAsync() => Guard(async () =>
    {
        if (CanLoadMore && SelectedLibrary is { } lib) await LoadPageAsync(lib.Id);
    });

    private void ClearBooks()
    {
        Books.Clear();
        _page = 0;
        HasMore = false;
        CountText = "";
    }

    private async Task ReloadAsync(string libraryId, string query)
    {
        ClearBooks();
        if (query == "")
        {
            await LoadPageAsync(libraryId);
            return;
        }
        await LoadAsync(ct => _abs.SearchAsync(libraryId, query, ct), results =>
        {
            AddBooks(results);
            CountText = L.Hits(Books.Count);
        });
    }

    private Task LoadPageAsync(string libraryId) =>
        LoadAsync(ct => _abs.ItemsAsync(libraryId, _page, PageSize, ct), result =>
        {
            _page++;
            AddBooks(result.items);
            CountText = L.NOfTotal(Books.Count, result.total);
            HasMore = result.items.Count > 0 && _page * PageSize < result.total;
        });

    /// <summary>Bricht eine laufende Anfrage ab, lädt neu und übernimmt das Ergebnis nur, wenn es nicht überholt ist.</summary>
    private async Task LoadAsync<T>(Func<CancellationToken, Task<T>> load, Action<T> apply)
    {
        _loadCts?.Cancel();
        using var cts = new CancellationTokenSource();
        _loadCts = cts;
        IsLoading = true;
        Status.Text = L.LoadingLibrary;
        try
        {
            var result = await load(cts.Token);
            if (!ReferenceEquals(_loadCts, cts)) return;
            apply(result);
            Status.Text = "";
        }
        catch when (!ReferenceEquals(_loadCts, cts))
        {
            // überholt – auch Fehler der alten Anfrage interessieren nicht mehr
        }
        finally
        {
            if (ReferenceEquals(_loadCts, cts))
            {
                _loadCts = null;
                IsLoading = false;
            }
        }
    }

    private void AddBooks(IEnumerable<AbsItem> items)
    {
        foreach (var i in items.Where(i => i.MediaType == "book"))
        {
            var title = i.Media?.Metadata?.Title ?? L.Unknown;
            var author = i.Media?.Metadata?.AuthorName ?? "";
            _watch.RememberTitle(i.Id, title, author);
            Books.Add(new BookRow
            {
                Id = i.Id,
                Title = title,
                Author = author,
                Duration = Fmt.Duration(i.Media?.Duration ?? 0),
                Size = Fmt.Bytes(i.Media?.Size ?? 0),
                OnWatch = _watch.OnWatchText(i.Id),
            });
        }
    }

    // --- Downloads zur Uhr ---------------------------------------------------

    [RelayCommand]
    private Task DownloadToWatchAsync(IList? selected) => Guard(async () =>
    {
        var client = _watch.RequireClient();
        var rows = selected?.Cast<BookRow>().ToList() ?? [];
        if (rows.Count == 0)
        {
            Status.Text = L.SelectBooks;
            return;
        }
        foreach (var r in rows) await client.EnqueueAsync(r.Id);
        Status.Text = L.DownloadsSent(rows.Count);
        await _watch.PollAsync();
    });
}

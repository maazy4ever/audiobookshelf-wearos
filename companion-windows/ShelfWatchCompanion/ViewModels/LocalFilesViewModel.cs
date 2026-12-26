using System.Collections;
using System.Collections.ObjectModel;
using System.IO;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;

namespace ShelfWatchCompanion.ViewModels;

/// <summary>Eigene MP3-/Opus-Dateien auf der Uhr: Liste, Upload und Löschen.</summary>
public partial class LocalFilesViewModel : PageViewModel
{
    private static readonly string[] Extensions = [".mp3", ".opus"];

    private readonly WatchViewModel _watch;
    private CancellationTokenSource? _uploadCts;

    [ObservableProperty] private string _infoText = "";
    [ObservableProperty] private int _uploadPercent;

    [ObservableProperty]
    [NotifyCanExecuteChangedFor(nameof(AddFilesCommand), nameof(CancelUploadCommand))]
    private bool _isUploading;

    public LocalFilesViewModel(Settings settings, StatusLine status, IDialogService dialogs, WatchViewModel watch)
        : base(settings, status, dialogs)
    {
        _watch = watch;
        watch.Connected += () =>
        {
            Files.Clear();
            InfoText = "";
            _ = RefreshQuietlyAsync();
        };
    }

    public ObservableCollection<LocalRow> Files { get; } = new();

    [RelayCommand]
    private Task RefreshAsync() => Guard(RefreshCoreAsync);

    private async Task RefreshCoreAsync()
    {
        if (_watch.Client is not { } client) return;
        var files = await client.LocalFilesAsync();
        if (!ReferenceEquals(_watch.Client, client)) return; // inzwischen neu verbunden
        Files.Clear();
        foreach (var f in files)
            Files.Add(new LocalRow(f.Name, Path.GetExtension(f.Name).TrimStart('.').ToUpperInvariant(), Fmt.Bytes(f.SizeBytes)));
        InfoText = L.LocalCount(files.Count, Fmt.Bytes(files.Sum(f => f.SizeBytes)));
    }

    /// <summary>Nach anderen Aktionen: Fehler hier sollen deren Meldung nicht überschreiben (ältere Uhren kennen die Liste nicht).</summary>
    private async Task RefreshQuietlyAsync()
    {
        try { await RefreshCoreAsync(); }
        catch (Exception e) when (e is WatchException or OperationCanceledException) { }
    }

    // --- Upload --------------------------------------------------------------

    private bool CanAddFiles => !IsUploading;

    [RelayCommand(CanExecute = nameof(CanAddFiles))]
    private Task AddFilesAsync() => Guard(async () =>
    {
        _watch.RequireClient();
        var paths = Dialogs.PickAudioFiles();
        if (paths.Count > 0) await UploadCoreAsync(paths);
    });

    /// <summary>Überträgt Dateien (auch per Drag &amp; Drop); andere Endungen werden mit einer Meldung übersprungen.</summary>
    public Task UploadAsync(IReadOnlyList<string> paths) => Guard(() => UploadCoreAsync(paths));

    [RelayCommand(CanExecute = nameof(IsUploading))]
    private void CancelUpload() => _uploadCts?.Cancel();

    private async Task UploadCoreAsync(IReadOnlyList<string> paths)
    {
        if (IsUploading) throw new WatchException(L.UploadBusy);
        var client = _watch.RequireClient();

        var files = paths.Where(p => Extensions.Contains(Path.GetExtension(p).ToLowerInvariant())).ToList();
        var skipped = paths.Except(files).Select(p => "• " + Path.GetFileName(p)).ToList();

        var uploaded = 0;
        var cancelled = false;
        var errors = new List<string>();
        using var cts = new CancellationTokenSource();
        _uploadCts = cts;
        IsUploading = true;
        try
        {
            if (skipped.Count > 0) Dialogs.Warn(L.UnsupportedFiles(string.Join("\n", skipped)));
            if (files.Count == 0) return;

            for (var i = 0; i < files.Count; i++)
            {
                var name = Path.GetFileName(files[i]);
                var number = i + 1;
                var active = true; // verspätete Fortschrittsmeldungen früherer Dateien ignorieren
                void Show(int percent)
                {
                    if (!active) return;
                    UploadPercent = percent;
                    Status.Text = L.Uploading(name, number, files.Count, percent);
                }
                Show(0);
                try
                {
                    await client.UploadLocalAsync(files[i], new Progress<int>(Show), cts.Token);
                    uploaded++;
                }
                catch (OperationCanceledException)
                {
                    // Abbrechen-Knopf oder Neuverbindung
                    cancelled = true;
                    break;
                }
                catch (Exception e) when (e is WatchException or IOException or UnauthorizedAccessException)
                {
                    errors.Add($"{name}: {e.Message}");
                    if (e is WatchException { IsRejectedCode: true }) break;
                }
                finally
                {
                    active = false;
                }
            }
        }
        finally
        {
            _uploadCts = null;
            IsUploading = false;
            UploadPercent = 0;
        }

        Status.Text = cancelled ? L.UploadCancelled(uploaded, files.Count) : L.UploadDone(uploaded, files.Count);
        await RefreshQuietlyAsync();
        if (errors.Count > 0) Dialogs.Warn(L.UploadErrors + "\n\n" + string.Join("\n", errors));
    }

    // --- Löschen -------------------------------------------------------------

    [RelayCommand]
    private Task RemoveFilesAsync(IList? selected) => Guard(async () =>
    {
        var client = _watch.RequireClient();
        var rows = selected?.Cast<LocalRow>().ToList() ?? [];
        if (rows.Count == 0) return;
        if (!Dialogs.Confirm(L.ConfirmRemoveLocal(string.Join("\n", rows.Select(r => "• " + r.Name))))) return;
        try
        {
            foreach (var r in rows) await client.DeleteLocalAsync(r.Name);
            Status.Text = L.RemovedLocal(rows.Count);
        }
        finally
        {
            await RefreshQuietlyAsync();
        }
    });
}

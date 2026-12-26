namespace ShelfWatchCompanion.ViewModels;

/// <summary>Hält die Bereiche des Hauptfensters und die gemeinsame Statuszeile.</summary>
public sealed class MainViewModel : IDisposable
{
    private readonly Settings _settings;

    public MainViewModel(Settings settings, IDialogService dialogs, IAbsClient abs,
        WatchClientFactory createClient, WatchDiscovery discover, TimeSpan? pollInterval = null)
    {
        _settings = settings;
        Watch = new WatchViewModel(settings, Status, dialogs, createClient, discover, pollInterval);
        Library = new LibraryViewModel(settings, Status, dialogs, abs, Watch);
        LocalFiles = new LocalFilesViewModel(settings, Status, dialogs, Watch);
    }

    public StatusLine Status { get; } = new();
    public WatchViewModel Watch { get; }
    public LibraryViewModel Library { get; }
    public LocalFilesViewModel LocalFiles { get; }

    /// <summary>Meldet sich beim Start mit den gespeicherten Zugangsdaten an.</summary>
    public async Task StartAsync()
    {
        if (_settings.AbsServer != "" && _settings.AbsUser != "" && _settings.AbsPassword != "")
            await Library.SignInCommand.ExecuteAsync(null);
        if (_settings.WatchIp != "" && _settings.WatchPin != "")
            await Watch.ConnectCommand.ExecuteAsync(null);
    }

    /// <summary>Beim Schließen: Eingaben sichern, laufende Übertragungen beenden.</summary>
    public void Dispose()
    {
        _settings.TrySave();
        Watch.Dispose();
    }
}

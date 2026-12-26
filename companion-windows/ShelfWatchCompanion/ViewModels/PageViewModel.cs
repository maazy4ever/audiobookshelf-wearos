using CommunityToolkit.Mvvm.ComponentModel;

namespace ShelfWatchCompanion.ViewModels;

/// <summary>Gemeinsame Statuszeile am unteren Fensterrand.</summary>
public partial class StatusLine : ObservableObject
{
    [ObservableProperty] private string _text = "";
}

/// <summary>Basis der Bereichs-ViewModels: Einstellungen, Statuszeile und einheitliche Fehleranzeige.</summary>
public abstract class PageViewModel(Settings settings, StatusLine status, IDialogService dialogs) : ObservableObject
{
    protected Settings Settings { get; } = settings;
    protected IDialogService Dialogs { get; } = dialogs;
    protected StatusLine Status { get; } = status;

    /// <summary>Führt eine Aktion aus und zeigt Fehler in der Statuszeile. Abgebrochene Aktionen bleiben still.</summary>
    protected async Task Guard(Func<Task> action)
    {
        try
        {
            await action();
        }
        catch (OperationCanceledException)
        {
            // überholt oder vom Benutzer abgebrochen
        }
        catch (Exception e) when (e is WatchException or AbsException or FormatException)
        {
            Status.Text = e.Message;
        }
        catch (Exception e)
        {
            Status.Text = L.Error(e.Message);
        }
    }
}

namespace ShelfWatchCompanion.Services;

/// <summary>Rückfragen und Dateiauswahl – abstrahiert, damit die ViewModels ohne Oberfläche testbar sind.</summary>
public interface IDialogService
{
    bool Confirm(string text);
    void Warn(string text);
    /// <summary>Leere Liste bei Abbruch.</summary>
    IReadOnlyList<string> PickAudioFiles();
    /// <summary>null bei Abbruch.</summary>
    DiscoveredWatch? ChooseWatch(IReadOnlyList<DiscoveredWatch> watches);
}

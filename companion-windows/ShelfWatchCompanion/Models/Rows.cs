using CommunityToolkit.Mvvm.ComponentModel;

namespace ShelfWatchCompanion.Models;

/// <summary>Zeile im Tab „Auf der Uhr“.</summary>
public partial class DownloadRow : ObservableObject
{
    public required string ItemId { get; init; }
    [ObservableProperty] private string _title = "";
    [ObservableProperty] private string _author = "";
    [ObservableProperty] private string _duration = "";
    [ObservableProperty] private string _size = "";
    [ObservableProperty] private string _statusText = "";
    [ObservableProperty] private double _progress;
    [ObservableProperty] private string _progressText = "";
}

/// <summary>Zeile in der Bibliotheksliste.</summary>
public partial class BookRow : ObservableObject
{
    public required string Id { get; init; }
    public string Title { get; init; } = "";
    public string Author { get; init; } = "";
    public string Duration { get; init; } = "";
    public string Size { get; init; } = "";
    [ObservableProperty] private string _onWatch = "";
}

namespace ShelfWatchCompanion.Models;

// Datenformate der Uhr-API. Unbekannte zusätzliche JSON-Felder werden ignoriert.

public record WatchHello(string App, string Device, string Version);
public record WatchNowPlaying(string ItemId, string Title, double PositionSec, double DurationSec, bool Playing);
public record WatchStatus(
    string Device, string AppVersion, bool LoggedIn, bool AuthExpired, string Server, string Username,
    long FreeBytes, long UsedBytes, int PendingSync, long LastSyncAt, WatchNowPlaying? NowPlaying);
public record WatchDownload(
    string ItemId, string Title, string Author, double DurationSec, long SizeBytes,
    string Status, double Progress, string? Error);
public record WatchResult(bool Ok, string? Error);
public record WatchLocalFile(string Name, long SizeBytes);
public record DiscoveredWatch(string App, string Device, string Ip, int Port)
{
    public override string ToString() => $"{Device} ({Ip})";
}

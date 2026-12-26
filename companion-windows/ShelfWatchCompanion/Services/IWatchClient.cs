namespace ShelfWatchCompanion.Services;

/// <summary>Fehler der Uhr-Verbindung; <see cref="StatusCode"/> ist gesetzt, wenn die Uhr geantwortet hat.</summary>
public class WatchException(string message, int? statusCode = null) : Exception(message)
{
    public int? StatusCode { get; } = statusCode;

    /// <summary>Code falsch oder wegen Fehlversuchen gesperrt – weitere Anfragen würden die Sperre nur verlängern.</summary>
    public bool IsRejectedCode => StatusCode is 401 or 429;
}

/// <summary>
/// Verbindung zu genau einer Uhr. Nach Dispose enden laufende und neue Aufrufe mit
/// <see cref="OperationCanceledException"/>.
/// </summary>
public interface IWatchClient : IDisposable
{
    Task<WatchStatus> StatusAsync(CancellationToken ct = default);
    Task<List<WatchDownload>> DownloadsAsync(CancellationToken ct = default);
    Task EnqueueAsync(string itemId, CancellationToken ct = default);
    Task RemoveAsync(string itemId, CancellationToken ct = default);
    Task LoginAsync(string server, string username, string password, CancellationToken ct = default);
    Task<List<WatchLocalFile>> LocalFilesAsync(CancellationToken ct = default);
    Task DeleteLocalAsync(string name, CancellationToken ct = default);

    /// <summary>Lädt eine Datei auf die Uhr und meldet den Fortschritt in Prozent (0–100).</summary>
    Task UploadLocalAsync(string filePath, IProgress<int>? progress = null, CancellationToken ct = default);
}

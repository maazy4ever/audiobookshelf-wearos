namespace ShelfWatchCompanion.Services;

public class AbsException(string message) : Exception(message);

/// <summary>Zugriff auf einen Audiobookshelf-Server.</summary>
public interface IAbsClient
{
    string Server { get; }
    bool IsLoggedIn { get; }

    /// <summary>Meldet an und liefert die tatsächlich verwendete Server-URL.</summary>
    Task<string> LoginAsync(string serverInput, string user, string password, CancellationToken ct = default);
    Task<List<AbsLibrary>> LibrariesAsync(CancellationToken ct = default);
    Task<(List<AbsItem> items, int total)> ItemsAsync(string libraryId, int page, int limit = 50, CancellationToken ct = default);
    Task<List<AbsItem>> SearchAsync(string libraryId, string query, CancellationToken ct = default);
}

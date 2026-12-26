using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ShelfWatchCompanion.Models;

/// <summary>Einstellungen in %APPDATA%\ShelfWatchCompanion. Passwort und Code per DPAPI verschlüsselt.</summary>
public class Settings
{
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    public string WatchIp { get; set; } = "";
    public int WatchPort { get; set; } = 8765;
    public string? WatchPinProtected { get; set; }
    public string AbsServer { get; set; } = "";
    public string AbsUser { get; set; } = "";
    public string? AbsPasswordProtected { get; set; }

    public static string DefaultPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ShelfWatchCompanion", "settings.json");

    [JsonIgnore]
    public string FilePath { get; private set; } = DefaultPath;

    // JsonIgnore ist wichtig: Bis 1.1.0 landeten beide Werte zusätzlich im Klartext in der Datei.
    [JsonIgnore]
    public string WatchPin
    {
        get => Unprotect(WatchPinProtected);
        set => WatchPinProtected = Protect(value);
    }

    [JsonIgnore]
    public string AbsPassword
    {
        get => Unprotect(AbsPasswordProtected);
        set => AbsPasswordProtected = Protect(value);
    }

    public static Settings Load(string? path = null)
    {
        path ??= DefaultPath;
        try
        {
            if (File.Exists(path))
            {
                var text = File.ReadAllText(path);
                var settings = JsonSerializer.Deserialize<Settings>(text) ?? new Settings();
                settings.FilePath = path;
                // Klartextwerte älterer Versionen sofort aus der Datei entfernen
                using var doc = JsonDocument.Parse(text);
                if (doc.RootElement.TryGetProperty(nameof(WatchPin), out _) ||
                    doc.RootElement.TryGetProperty(nameof(AbsPassword), out _))
                    settings.TrySave();
                return settings;
            }
        }
        catch { /* beschädigt → Standardwerte */ }
        return new Settings { FilePath = path };
    }

    /// <summary>Schreibt erst eine temporäre Datei und ersetzt dann das Original, damit nie eine halbe Datei übrig bleibt.</summary>
    public void Save()
    {
        Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
        var temp = $"{FilePath}.{Environment.ProcessId}.tmp";
        try
        {
            using (var fs = new FileStream(temp, FileMode.Create, FileAccess.Write, FileShare.None))
            {
                fs.Write(JsonSerializer.SerializeToUtf8Bytes(this, Json));
                fs.Flush(flushToDisk: true);
            }
            File.Move(temp, FilePath, overwrite: true);
        }
        catch
        {
            try { File.Delete(temp); } catch { /* Rest stört nicht */ }
            throw;
        }
    }

    /// <summary>Wie <see cref="Save"/>, aber Fehler sind nicht kritisch.</summary>
    public void TrySave()
    {
        try { Save(); } catch { /* nicht kritisch */ }
    }

    private static string? Protect(string value)
    {
        if (string.IsNullOrEmpty(value)) return null;
        var bytes = ProtectedData.Protect(Encoding.UTF8.GetBytes(value), null, DataProtectionScope.CurrentUser);
        return Convert.ToBase64String(bytes);
    }

    private static string Unprotect(string? value)
    {
        if (string.IsNullOrEmpty(value)) return "";
        try
        {
            var bytes = ProtectedData.Unprotect(Convert.FromBase64String(value), null, DataProtectionScope.CurrentUser);
            return Encoding.UTF8.GetString(bytes);
        }
        catch { return ""; }
    }
}

using System.Security.Cryptography;
using System.Text;

namespace ShelfWatchCompanion.Tests;

public class SettingsTests
{
    private readonly TempDir _dir = new();
    private string FilePath => _dir.File("settings.json");

    private static string Protect(string s) =>
        Convert.ToBase64String(ProtectedData.Protect(Encoding.UTF8.GetBytes(s), null, DataProtectionScope.CurrentUser));

    /// <summary>So hat Version 1.1.0 geschrieben – samt Code und Passwort im Klartext.</summary>
    private void WriteOldFile() => File.WriteAllText(FilePath, $$"""
        {
          "WatchIp": "192.168.1.20",
          "WatchPort": 9000,
          "WatchPinProtected": "{{Protect("test-code")}}",
          "AbsServer": "https://abs.example",
          "AbsUser": "max",
          "AbsPasswordProtected": "{{Protect("test-passwort")}}",
          "WatchPin": "test-code",
          "AbsPassword": "test-passwort"
        }
        """);

    [Fact]
    public void Altes_Format_bleibt_lesbar()
    {
        WriteOldFile();
        var s = Settings.Load(FilePath);
        Assert.Equal(("192.168.1.20", 9000, "test-code"), (s.WatchIp, s.WatchPort, s.WatchPin));
        Assert.Equal(("https://abs.example", "max", "test-passwort"), (s.AbsServer, s.AbsUser, s.AbsPassword));
    }

    [Fact]
    public void Klartext_aus_alten_Dateien_verschwindet_beim_Laden()
    {
        WriteOldFile();
        Settings.Load(FilePath);
        var text = File.ReadAllText(FilePath);
        Assert.DoesNotContain("test-passwort", text);
        Assert.DoesNotContain("test-code", text);
        Assert.Equal("test-passwort", Settings.Load(FilePath).AbsPassword);
    }

    [Fact]
    public void Schreiben_ersetzt_die_Datei_ohne_Reste()
    {
        File.WriteAllText(FilePath, new string('x', 5000));
        var s = Settings.Load(FilePath); // beschädigt → Standardwerte
        Assert.Equal(8765, s.WatchPort);
        s.WatchIp = "10.0.0.9";
        s.AbsPassword = "neu";
        s.Save();
        Assert.Equal([FilePath], Directory.GetFiles(_dir.Path));
        var again = Settings.Load(FilePath);
        Assert.Equal(("10.0.0.9", "neu"), (again.WatchIp, again.AbsPassword));
        Assert.Contains("\"AbsPasswordProtected\"", File.ReadAllText(FilePath));
    }

    [Fact]
    public void Fehlgeschlagenes_Schreiben_laesst_das_Original_unversehrt()
    {
        WriteOldFile();
        var s = Settings.Load(FilePath);
        var before = File.ReadAllText(FilePath);
        s.WatchIp = "anders";
        using (new FileStream(FilePath, FileMode.Open, FileAccess.Read, FileShare.Read))
            Assert.ThrowsAny<Exception>(s.Save);
        Assert.Equal(before, File.ReadAllText(FilePath));
        Assert.Equal([FilePath], Directory.GetFiles(_dir.Path));
    }
}

namespace ShelfWatchCompanion.Models;

/// <summary>Formatierung von Dauer, Größe und Zustand für die Anzeige.</summary>
public static class Fmt
{
    public static string Duration(double sec)
    {
        if (sec <= 0) return "";
        var totalMin = (long)(sec / 60);
        return totalMin >= 60 ? $"{totalMin / 60} h {totalMin % 60} min" : $"{totalMin} min";
    }

    public static string Bytes(long b) => b switch
    {
        <= 0 => "",
        >= 1L << 30 => $"{b / (double)(1L << 30):0.0} GB",
        >= 1L << 20 => $"{b / (double)(1L << 20):0} MB",
        _ => $"{b / 1024} KB",
    };

    public static string Clock(double sec)
    {
        var t = TimeSpan.FromSeconds(Math.Max(0, sec));
        return t.TotalHours >= 1 ? $"{(int)t.TotalHours}:{t.Minutes:00}:{t.Seconds:00}" : $"{t.Minutes}:{t.Seconds:00}";
    }

    public static string Status(WatchDownload d) => d.Status switch
    {
        "complete" => L.StComplete,
        "queued" => L.StQueued,
        "running" => L.StRunning,
        "waiting" => L.StWaiting,
        "failed" => L.StFailed(d.Error),
        _ => L.StIncomplete,
    };
}

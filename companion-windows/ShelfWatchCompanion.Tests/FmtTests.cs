using System.Globalization;

namespace ShelfWatchCompanion.Tests;

public class FmtTests
{
    public FmtTests() => CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;

    [Theory]
    [InlineData(0, "")]
    [InlineData(59 * 60, "59 min")]
    [InlineData(3660, "1 h 1 min")]
    public void Duration(double sec, string expected) => Assert.Equal(expected, Fmt.Duration(sec));

    [Theory]
    [InlineData(0, "")]
    [InlineData(2048, "2 KB")]
    [InlineData(5L << 20, "5 MB")]
    [InlineData(3L << 29, "1.5 GB")]
    public void Bytes(long b, string expected) => Assert.Equal(expected, Fmt.Bytes(b));

    [Theory]
    [InlineData(-5, "0:00")]
    [InlineData(65, "1:05")]
    [InlineData(90061, "25:01:01")]
    public void Clock(double sec, string expected) => Assert.Equal(expected, Fmt.Clock(sec));

    [Fact]
    public void Status()
    {
        static WatchDownload D(string status, string? error = null) => new("i", "", "", 0, 0, status, 0, error);
        Assert.Equal(L.StComplete, Fmt.Status(D("complete")));
        Assert.Equal(L.StFailed("voll"), Fmt.Status(D("failed", "voll")));
        Assert.Equal(L.StIncomplete, Fmt.Status(D("etwas Neues")));
    }
}

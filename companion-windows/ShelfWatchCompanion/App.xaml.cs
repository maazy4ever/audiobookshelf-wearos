using System.Windows;
using ShelfWatchCompanion.ViewModels;

namespace ShelfWatchCompanion;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        // „--settings <Datei>“ lenkt die Einstellungen um (zum Testen)
        var i = Array.IndexOf(e.Args, "--settings");
        var path = i >= 0 && i + 1 < e.Args.Length ? e.Args[i + 1] : null;

        var vm = new MainViewModel(Settings.Load(path), new DialogService(), new AbsClient(),
            (ip, port, pin) => new WatchClient(ip, port, pin), WatchClient.DiscoverAsync);
        MainWindow = new MainWindow(vm);
        MainWindow.Show();
    }
}

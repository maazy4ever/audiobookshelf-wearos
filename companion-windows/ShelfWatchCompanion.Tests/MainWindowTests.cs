using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace ShelfWatchCompanion.Tests;

public class MainWindowTests
{
    private sealed class Collector : TraceListener
    {
        public readonly List<string> Lines = new();
        public override void Write(string? message) { }
        public override void WriteLine(string? message) => Lines.Add(message ?? "");
    }

    /// <summary>
    /// Alle Tabs einmal aufbauen: XAML lädt und jede Bindung findet ihr Ziel. Das Fenster wird nie angezeigt.
    /// Bewusst ohne die echte App-Klasse, denn deren Start würde die echten Einstellungen laden.
    /// </summary>
    [Fact]
    public void Alle_Tabs_ohne_Bindungsfehler()
    {
        Exception? failure = null;
        var trace = new Collector();
        var thread = new Thread(() =>
        {
            try
            {
                PresentationTraceSources.Refresh();
                PresentationTraceSources.DataBindingSource.Switch.Level = SourceLevels.Warning;
                PresentationTraceSources.DataBindingSource.Listeners.Add(trace);
                var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
                app.Resources.MergedDictionaries.Add(new ResourceDictionary
                {
                    Source = new Uri("pack://application:,,,/ShelfWatchCompanion;component/Theme.xaml"),
                });
                CheckTabs();
            }
            catch (Exception e) { failure = e; }
            finally { Dispatcher.CurrentDispatcher.InvokeShutdown(); }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        thread.Join();
        Assert.Null(failure);
        Assert.Empty(trace.Lines);
    }

    private static void CheckTabs()
    {
        using var rig = new Rig();
        rig.Vm.Watch.Downloads.Add(new DownloadRow { ItemId = "x", Title = "Buch", Progress = 40, ProgressText = "40 %" });
        rig.Vm.Library.Books.Add(new BookRow { Id = "x", Title = "Buch" });
        rig.Vm.LocalFiles.Files.Add(new LocalRow("a.mp3", "MP3", "1 MB"));
        rig.Vm.LocalFiles.IsUploading = true;
        rig.Vm.LocalFiles.UploadPercent = 42;

        var root = (FrameworkElement)new MainWindow(rig.Vm).Content;
        var tabs = LogicalTreeHelper.GetChildren(root).OfType<TabControl>().Single();
        for (var i = 0; i < tabs.Items.Count; i++)
        {
            tabs.SelectedIndex = i;
            root.Measure(new Size(1000, 700));
            root.Arrange(new Rect(0, 0, 1000, 700));
            root.UpdateLayout();
            Dispatcher.CurrentDispatcher.Invoke(() => { }, DispatcherPriority.ApplicationIdle);
            // Optional Bilder zur Sichtprüfung ablegen
            if (Environment.GetEnvironmentVariable("SHELFWATCH_SHOTS") is { Length: > 0 } dir)
                Save(root, Path.Combine(dir, $"tab{i}.png"));
        }
        Assert.NotNull(new ChooseWatchWindow([new("ShelfWatch", "Uhr", "10.0.0.1", 8765)]).Selected);
    }

    private static void Save(FrameworkElement root, string path)
    {
        var bmp = new RenderTargetBitmap(1000, 700, 96, 96, PixelFormats.Pbgra32);
        bmp.Render(root);
        var png = new PngBitmapEncoder();
        png.Frames.Add(BitmapFrame.Create(bmp));
        using var fs = File.Create(path);
        png.Save(fs);
    }
}

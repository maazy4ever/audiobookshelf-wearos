using System.Windows;
using ShelfWatchCompanion.ViewModels;

namespace ShelfWatchCompanion;

/// <summary>Nur was sich nicht binden lässt: Passwortfelder, Fensterereignisse und Drag &amp; Drop.</summary>
public partial class MainWindow : Window
{
    private readonly MainViewModel _vm;

    public MainWindow(MainViewModel vm)
    {
        _vm = vm;
        DataContext = vm;
        InitializeComponent();

        WatchPin.Password = vm.Watch.Pin;
        AbsPassword.Password = vm.Library.Password;
        WatchPin.PasswordChanged += (_, _) => vm.Watch.Pin = WatchPin.Password;
        AbsPassword.PasswordChanged += (_, _) => vm.Library.Password = AbsPassword.Password;
        vm.Watch.PinNeeded += () => WatchPin.Focus();

        Loaded += async (_, _) => await vm.StartAsync();
        Closed += (_, _) => vm.Dispose();
    }

    private void Local_DragOver(object sender, DragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(DataFormats.FileDrop) ? DragDropEffects.Copy : DragDropEffects.None;
        e.Handled = true;
    }

    private void Local_Drop(object sender, DragEventArgs e)
    {
        e.Handled = true;
        if (e.Data.GetData(DataFormats.FileDrop) is not string[] files) return;
        // Erst das Ablegen beenden, sonst blockiert ein Hinweisfenster den Explorer
        _ = Dispatcher.BeginInvoke(() => _vm.LocalFiles.UploadAsync(files));
    }
}

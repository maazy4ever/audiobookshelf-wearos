using System.Windows;

namespace ShelfWatchCompanion.Services;

/// <summary>Dialoge über dem Hauptfenster.</summary>
public class DialogService : IDialogService
{
    private const string Caption = "ShelfWatch";
    private static Window Owner => Application.Current.MainWindow!;

    public bool Confirm(string text) =>
        MessageBox.Show(Owner, text, Caption, MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes;

    public void Warn(string text) =>
        MessageBox.Show(Owner, text, Caption, MessageBoxButton.OK, MessageBoxImage.Warning);

    public IReadOnlyList<string> PickAudioFiles()
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Multiselect = true,
            Title = L.ChooseFiles,
            Filter = $"{L.AudioFiles} (*.mp3;*.opus)|*.mp3;*.opus",
        };
        return dlg.ShowDialog(Owner) == true ? dlg.FileNames : [];
    }

    public DiscoveredWatch? ChooseWatch(IReadOnlyList<DiscoveredWatch> watches)
    {
        var dlg = new ChooseWatchWindow(watches) { Owner = Owner };
        return dlg.ShowDialog() == true ? dlg.Selected : null;
    }
}

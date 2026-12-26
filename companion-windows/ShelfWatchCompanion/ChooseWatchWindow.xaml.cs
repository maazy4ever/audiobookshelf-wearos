using System.Windows;

namespace ShelfWatchCompanion;

/// <summary>Auswahl, wenn mehrere Uhren gefunden wurden.</summary>
public partial class ChooseWatchWindow : Window
{
    public ChooseWatchWindow(IReadOnlyList<DiscoveredWatch> watches)
    {
        InitializeComponent();
        WatchList.ItemsSource = watches;
    }

    public DiscoveredWatch? Selected => WatchList.SelectedItem as DiscoveredWatch;

    private void Ok_Click(object sender, RoutedEventArgs e) => DialogResult = Selected != null;
}

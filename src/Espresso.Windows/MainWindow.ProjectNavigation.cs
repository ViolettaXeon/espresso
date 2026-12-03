using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Animation;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private bool leavingPlaylist;
    private bool railExpanded;
    private Storyboard? railAnimation;

    private async Task<bool> ConfirmLeavePlaylistAsync()
    {
        if (leavingPlaylist) return false;
        if ((PlaylistView.Visibility != Visibility.Visible && Workspace.Visibility != Visibility.Visible) ||
            SerializeProject() == savedProject) return true;

        leavingPlaylist = true;
        try
        {
            var choice = await new ContentDialog
            {
                XamlRoot = Root.XamlRoot,
                Title = "Proyecto sin guardar",
                Content = "Guarda la playlist antes de salir o deja los cambios pendientes en Espresso.",
                PrimaryButtonText = "Guardar y salir",
                SecondaryButtonText = "Salir sin guardar",
                CloseButtonText = "Seguir editando",
                DefaultButton = ContentDialogButton.Close
            }.ShowAsync();

            if (choice == ContentDialogResult.Secondary) return true;
            if (choice != ContentDialogResult.Primary) return false;
            await SaveAsync(false);
            return SerializeProject() == savedProject;
        }
        finally { leavingPlaylist = false; }
    }

    private async void LeavePlaylistClick(object sender, RoutedEventArgs args)
    {
        if (!busy && await ConfirmLeavePlaylistAsync()) ShowMusicLibrary();
    }

    private void MixProjectClick(object sender, RoutedEventArgs args)
    {
        if (busy || playlistPlayback is not null) return;
        if (playlist.Count >= 2)
            EditPlaylistMixClick(new Button { Tag = Math.Clamp(PlaylistList.SelectedIndex, 0, playlist.Count - 2) }, args);
        else if (playlist.Count == 0) ShowEditor();
        else Status.Text = "Agrega una segunda canción para preparar una transición.";
    }

    private void ShuffleProjectClick(object sender, RoutedEventArgs args)
    {
        if (!busy && playlistPlayback is null)
            PlayEntries(playlist.OrderBy(_ => Random.Shared.Next()).ToArray(), singleTrack: false);
    }

    private void ToggleRailClick(object sender, RoutedEventArgs args) => SetRailExpanded(!railExpanded, animate: true);

    private void SetRailExpanded(bool expanded, bool animate)
    {
        railExpanded = expanded;
        var start = Shell.ActualWidth > 0 ? Shell.ActualWidth : Shell.Width;
        var target = expanded ? 216d : 100d;
        railAnimation?.Stop();
        RailToggle.HorizontalAlignment = expanded ? HorizontalAlignment.Left : HorizontalAlignment.Center;
        RailToggle.Margin = expanded ? new Thickness(0, 0, 0, 28) : new Thickness(0, 0, 0, 20);

        foreach (var button in RailItems.Children.OfType<Button>())
        {
            if (button.Content is not StackPanel row) continue;
            row.Orientation = expanded ? Orientation.Horizontal : Orientation.Vertical;
            row.Spacing = expanded ? 14 : 4;
            if (row.Children.LastOrDefault() is TextBlock label)
            {
                label.FontSize = expanded ? 14 : 11;
                label.VerticalAlignment = VerticalAlignment.Center;
            }
            button.HorizontalContentAlignment = expanded ? HorizontalAlignment.Left : HorizontalAlignment.Center;
            button.Padding = expanded ? new Thickness(14, 12, 8, 12) : new Thickness(4, 8, 4, 8);
        }

        Shell.Width = target;
        if (!animate || !new global::Windows.UI.ViewManagement.UISettings().AnimationsEnabled) return;
        var animation = new DoubleAnimation
        {
            From = start, To = target, Duration = new Duration(TimeSpan.FromMilliseconds(230)),
            EnableDependentAnimation = true,
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
        };
        Storyboard.SetTarget(animation, Shell);
        Storyboard.SetTargetProperty(animation, "Width");
        railAnimation = new Storyboard();
        railAnimation.Children.Add(animation);
        var storyboard = railAnimation;
        storyboard.Completed += (_, _) => storyboard.Stop();
        storyboard.Begin();
    }
}

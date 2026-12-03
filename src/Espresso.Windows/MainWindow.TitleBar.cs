using System.Runtime.InteropServices;
using Microsoft.UI.Windowing;
using WinRT.Interop;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Espresso.Windows;

public sealed partial class MainWindow
{
    private bool? appliedMacTitleBar;

    private void ApplyTitleBarStyle()
    {
        if (!AppWindowTitleBar.IsCustomizationSupported() || AppWindow.Presenter is not OverlappedPresenter presenter)
            return;

        var mac = MacTitleBarSetting.IsOn;
        if (appliedMacTitleBar != mac || presenter.HasTitleBar == mac)
        {
            presenter.SetBorderAndTitleBar(true, !mac);
            ExtendsContentIntoTitleBar = true;
            SetTitleBar(EspressoTitleBar);
            appliedMacTitleBar = mac;
        }
        MacCaptionButtons.Visibility = mac ? Visibility.Visible : Visibility.Collapsed;
    }

    private void MacCaptionClick(object sender, RoutedEventArgs args)
    {
        if (sender is not Button button || AppWindow.Presenter is not OverlappedPresenter presenter) return;
        switch (button.Tag)
        {
            case "close":
                PostMessage(WindowNative.GetWindowHandle(this), 0x0010, 0, 0);
                break;
            case "minimize":
                presenter.Minimize();
                break;
            case "maximize":
                if (presenter.State == OverlappedPresenterState.Maximized) presenter.Restore();
                else presenter.Maximize();
                break;
        }
    }
    [DllImport("user32.dll", EntryPoint = "PostMessageW")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool PostMessage(nint window, uint message, nint wParam, nint lParam);
}

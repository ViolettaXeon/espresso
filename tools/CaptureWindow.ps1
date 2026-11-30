param([IntPtr]$WindowHandle, [string]$Destination)
Add-Type -AssemblyName System.Drawing
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class EspressoCapture {
    [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hwnd, out Rect rect);
    [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hwnd, IntPtr dc, uint flags);
}
'@
$rect = New-Object EspressoCapture+Rect
if (-not [EspressoCapture]::GetWindowRect($WindowHandle, [ref]$rect)) { return }
$bitmap = New-Object System.Drawing.Bitmap ($rect.Right - $rect.Left), ($rect.Bottom - $rect.Top)
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
$dc = $graphics.GetHdc()
try { $ok = [EspressoCapture]::PrintWindow($WindowHandle, $dc, 2) }
finally { $graphics.ReleaseHdc($dc) }
try { if ($ok) { $bitmap.Save($Destination, [System.Drawing.Imaging.ImageFormat]::Png) } }
finally { $graphics.Dispose(); $bitmap.Dispose() }

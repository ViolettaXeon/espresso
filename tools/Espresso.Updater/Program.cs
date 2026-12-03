using System.Diagnostics;
using System.Security.Cryptography;
using System.Runtime.InteropServices;
using Microsoft.Win32;

internal static class Program
{
    [STAThread]
    private static int Main(string[] args)
    {
        if (args.Length != 5) return 2;
        var root = Path.GetFullPath(args[1]);
        var zip = Path.GetFullPath(args[2]);
        var stage = Path.GetDirectoryName(zip)!;
        ApplicationConfiguration.Initialize();

        var highContrast = SystemInformation.HighContrast;
        var dark = !highContrast && Registry.GetValue(
            @"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
            "AppsUseLightTheme", 1) is 0;
        var foreground = dark ? Color.WhiteSmoke : SystemColors.ControlText;
        var surface = dark ? Color.FromArgb(45, 45, 45) : SystemColors.Control;

        using var window = new Form
        {
            Text = $"Actualizando Espresso · {args[4]}", StartPosition = FormStartPosition.CenterScreen,
            ClientSize = new Size(540, 150), Padding = new Padding(20), BackColor = surface, ForeColor = foreground,
            FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, ControlBox = false
        };
        var status = new Label { Dock = DockStyle.Top, Height = 58, AutoEllipsis = true, Text = "Preparando instalación…" };
        var bar = new Panel
        {
            Dock = DockStyle.Bottom, Height = 8,
            BackColor = dark ? Color.FromArgb(75, 75, 75) : SystemColors.ControlDark
        };
        var accent = dark ? Color.FromArgb(97, 204, 255) : SystemColors.Highlight;
        using var animation = new System.Windows.Forms.Timer { Interval = 30 };
        var fraction = 0d;
        var phase = 0d;
        bar.Paint += (_, e) =>
        {
            using var fill = new SolidBrush(accent);
            if (animation.Enabled)
                e.Graphics.FillRectangle(fill, (float)((phase * 1.25 - .25) * bar.Width), 0, bar.Width / 4f, bar.Height);
            else
                e.Graphics.FillRectangle(fill, 0, 0, (float)(fraction * bar.Width), bar.Height);
        };
        animation.Tick += (_, _) =>
        {
            phase = (phase + .025) % 1;
            bar.Invalidate();
        };
        window.Controls.Add(status);
        window.Controls.Add(bar);

        var exitCode = 1;
        var finished = false;
        window.FormClosing += (_, e) => e.Cancel = !finished && e.CloseReason == CloseReason.UserClosing;
        window.Shown += async (_, _) =>
        {
            if (dark)
            {
                var enabled = 1;
                if (DwmSetWindowAttribute(window.Handle, 20, ref enabled, sizeof(int)) != 0)
                    DwmSetWindowAttribute(window.Handle, 19, ref enabled, sizeof(int));
            }
            animation.Start();
            var progress = new Progress<(string Text, int Done, int Total)>(value =>
            {
                if (finished) return;
                status.Text = value.Total == 0 ? value.Text : $"{value.Text}\n{value.Done} de {value.Total} archivos";
                animation.Enabled = value.Total == 0;
                if (value.Total > 0) fraction = Math.Clamp((double)value.Done / value.Total, 0, 1);
                bar.Invalidate();
            });
            void Report(string text, int done = 0, int total = 0) =>
                ((IProgress<(string, int, int)>)progress).Report((text, done, total));

            try
            {
                await Task.Run(() =>
                {
                    Report("Verificando el paquete…");
                    using (var input = File.OpenRead(zip))
                        if (!Convert.ToHexString(SHA256.HashData(input)).Equals(args[3], StringComparison.OrdinalIgnoreCase))
                            throw new InvalidDataException("La suma SHA-256 no coincide.");

                    Report("Esperando a que Espresso se cierre…");
                    try
                    {
                        using var process = Process.GetProcessById(int.Parse(args[0]));
                        if (!process.WaitForExit(120000)) throw new TimeoutException("Espresso sigue abierto.");
                    }
                    catch (ArgumentException) { }

                    UpdateInstaller.Apply(root, zip, args[4], Report);
                });
                exitCode = 0;
                status.Text = "Instalación terminada. Abriendo Espresso…";
                await Task.Delay(500);
            }
            catch (Exception error)
            {
                try { File.WriteAllText(Path.Combine(stage, "update-error.log"), error.ToString()); }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
                MessageBox.Show(window, error.Message.Split('\n')[0], "No se pudo actualizar Espresso", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }

            if (!IsEspressoRunning(args[0]))
            {
                try { Process.Start(new ProcessStartInfo(Path.Combine(root, "Espresso.exe")) { WorkingDirectory = root, UseShellExecute = true }); }
                catch (Exception error)
                {
                    MessageBox.Show(window, error.Message, "Abre Espresso manualmente", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                }
            }
            finished = true;
            window.Close();
        };
        Application.Run(window);
        return exitCode;
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

    private static bool IsEspressoRunning(string pid)
    {
        if (!int.TryParse(pid, out var id)) return false;
        try { using var process = Process.GetProcessById(id); return !process.HasExited; }
        catch (ArgumentException) { return false; }
    }
}

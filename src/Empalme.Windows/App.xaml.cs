using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;

namespace Empalme.Windows;

public partial class App : Application
{
    private Window? window;
    private bool started;

    public App()
    {
        UnhandledException += (_, args) =>
        {
            if (!started)
                WriteStartupError("Inicialización de WinUI", args.Exception);
        };

        try
        {
            InitializeComponent();
        }
        catch (Exception error)
        {
            WriteStartupError("Cargar los recursos de la aplicación", error);
            throw;
        }
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        var stage = "Crear la ventana";
        try
        {
            window = new MainWindow();
            stage = "Abrir la ventana";
            window.Activate();
            started = true;
        }
        catch (Exception error)
        {
            var log = WriteStartupError(stage, error);
            var detail = log is null ? error.Message : $"Detalles guardados en:\n{log}";
            MessageBox(IntPtr.Zero, $"Empalme no pudo iniciar.\n\n{detail}", "Error al iniciar Empalme", 0x10);
            Exit();
        }
    }

    private static string? WriteStartupError(string stage, Exception error)
    {
        try
        {
            var directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Empalme");
            Directory.CreateDirectory(directory);
            var log = Path.Combine(directory, "startup.log");
            File.WriteAllText(log, $"{DateTimeOffset.Now:O}\n{stage}\n{error}");
            return log;
        }
        catch (IOException) { return null; }
        catch (UnauthorizedAccessException) { return null; }
    }

    [DllImport("user32.dll", EntryPoint = "MessageBoxW", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int MessageBox(IntPtr window, string text, string caption, uint options);
}

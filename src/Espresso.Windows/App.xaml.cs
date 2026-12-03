using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;

namespace Espresso.Windows;

public partial class App : Application
{
    internal static string Version { get; } = typeof(App).Assembly.GetName().Version?.ToString(3) ?? "desarrollo";

    private Window? window;
    private bool started;

    public App()
    {
        UnhandledException += (_, args) =>
        {
            if (!started)
                WriteError("startup.log", "Inicialización de WinUI", args.Exception);
        };

        try
        {
            InitializeComponent();
        }
        catch (Exception error)
        {
            WriteError("startup.log", "Cargar los recursos de la aplicación", error);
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
            var log = WriteError("startup.log", stage, error);
            var detail = log is null ? error.Message : $"Detalles guardados en:\n{log}";
            MessageBox(IntPtr.Zero, $"Espresso no pudo iniciar.\n\n{detail}", "Error al iniciar Espresso", 0x10);
            Exit();
        }
    }

    internal static string? WriteError(string fileName, string stage, Exception error)
    {
        try
        {
            var directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Espresso");
            Directory.CreateDirectory(directory);
            var log = Path.Combine(directory, fileName);
            File.WriteAllText(log, $"{DateTimeOffset.Now:O}\nEspresso {Version}\n{stage} (0x{error.HResult:X8})\n{error}");
            return log;
        }
        catch (IOException) { return null; }
        catch (UnauthorizedAccessException) { return null; }
    }

    [DllImport("user32.dll", EntryPoint = "MessageBoxW", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int MessageBox(IntPtr window, string text, string caption, uint options);
}

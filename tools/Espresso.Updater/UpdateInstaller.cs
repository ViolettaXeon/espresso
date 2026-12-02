using System.IO.Compression;

public static class UpdateInstaller
{
    public static void Apply(string root, string zip, string tag, Action<string, int, int>? progress = null)
    {
        var stage = Path.GetDirectoryName(zip)!;
        var changed = new List<(string Target, string? Backup)>();
        try
        {
            progress?.Invoke("Extrayendo el paquete…", 0, 0);
            var unpack = Path.Combine(stage, "unpacked");
            ZipFile.ExtractToDirectory(zip, unpack);
            var source = Path.Combine(unpack, "Espresso-" + tag + "-win-x64");
            if (!File.Exists(Path.Combine(source, "Espresso.exe"))) throw new InvalidDataException("Paquete incompleto.");
            var incoming = File.ReadAllLines(Path.Combine(source, "Espresso-files.txt"));
            if (!incoming.Contains("Espresso.exe") || !incoming.Contains("Espresso.Updater.exe"))
                throw new InvalidDataException("Manifiesto incompleto.");
            foreach (var file in incoming)
                if (!File.Exists(SafePath(source, file))) throw new InvalidDataException("Falta un archivo del manifiesto.");
            var previous = File.Exists(Path.Combine(root, "Espresso-files.txt"))
                ? File.ReadAllLines(Path.Combine(root, "Espresso-files.txt")) : [];
            var files = incoming.Concat(previous).Append("Espresso-files.txt").Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
            foreach (var file in files) { SafePath(root, file); SafePath(source, file); }
            using var installLock = new FileStream(Path.Combine(root, ".espresso-update.lock"), FileMode.OpenOrCreate, FileAccess.Write, FileShare.None);
            var completed = 0;
            foreach (var relative in files)
            {
                var target = SafePath(root, relative);
                var from = SafePath(source, relative);
                string? backup = null;
                if (File.Exists(target))
                {
                    backup = SafePath(Path.Combine(stage, "backup"), relative);
                    Directory.CreateDirectory(Path.GetDirectoryName(backup)!);
                    File.Copy(target, backup);
                }
                changed.Add((target, backup));
                if (File.Exists(from))
                {
                    Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                    File.Copy(from, target, true);
                }
                else File.Delete(target);
                progress?.Invoke($"{(File.Exists(from) ? "Instalado" : "Retirado")}: {relative}", ++completed, files.Length);
            }
        }
        catch (Exception error)
        {
            progress?.Invoke("Restaurando los archivos anteriores…", 0, 0);
            var errors = new List<string> { error.ToString() };
            foreach (var (target, backup) in changed.AsEnumerable().Reverse())
                try { if (backup is null) File.Delete(target); else File.Copy(backup, target, true); }
                catch (Exception rollback) { errors.Add(rollback.ToString()); }
            throw new IOException(string.Join("\n", errors), error);
        }
    }
    static string SafePath(string root, string relative)
    {
        var full = Path.GetFullPath(Path.Combine(root, relative));
        if (Path.IsPathRooted(relative) || !full.StartsWith(Path.GetFullPath(root) + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("Ruta inválida en el paquete.");
        for (var current = full; current is not null; current = Path.GetDirectoryName(current))
        {
            if ((File.Exists(current) || Directory.Exists(current)) && (File.GetAttributes(current) & FileAttributes.ReparsePoint) != 0)
                throw new InvalidDataException("No se actualizan rutas con enlaces simbólicos.");
        }
        return full;
    }

}

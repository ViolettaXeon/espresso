using System.Diagnostics;
using System.IO.Compression;
using System.Security.Cryptography;

if (args.Length != 5) return 2;
var root = Path.GetFullPath(args[1]);
var zip = Path.GetFullPath(args[2]);
var stage = Path.GetDirectoryName(zip)!;
var success = false;
try
{
    using (var input = File.OpenRead(zip))
        if (!Convert.ToHexString(SHA256.HashData(input)).Equals(args[3], StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("La suma SHA-256 no coincide.");
    try { using var process = Process.GetProcessById(int.Parse(args[0])); if (!process.WaitForExit(120000)) return 3; }
    catch (ArgumentException) { }
    UpdateInstaller.Apply(root, zip, args[4]);
    success = true;
}
catch (Exception error)
{
    File.WriteAllText(Path.Combine(stage, "update-error.log"), error.ToString());
}
// The caller keeps a per-installation attempt marker, preventing automatic retry loops.
try { Process.Start(new ProcessStartInfo(Path.Combine(root, "Espresso.exe")) { WorkingDirectory = root, UseShellExecute = true }); }
catch (Exception error) { File.WriteAllText(Path.Combine(stage, "restart-error.log"), error.ToString()); }
return success ? 0 : 1;


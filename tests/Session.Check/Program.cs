using Espresso.Windows;
using System.Security.Cryptography;
using System.Text;
if (!OperatingSystem.IsWindows()) { Console.WriteLine("DPAPI requires Windows."); return; }
var folder = Directory.CreateTempSubdirectory("espresso-session-test-");
try
{
    var path = Path.Combine(folder.FullName, "session.bin");
    var vault = new SessionVault(path);
    const string value = "test-session-material-DO-NOT-USE";
    vault.Save(value);
    if (!vault.Exists || vault.Read() != value || Encoding.UTF8.GetString(File.ReadAllBytes(path)).Contains(value))
        throw new Exception("Session was not encrypted or did not round-trip");
    vault.Save("replacement");
    if (vault.Read() != "replacement") throw new Exception("Session replacement failed");
    File.WriteAllBytes(path, new byte[64]);
    var rejected = false;
    try { vault.Read(); } catch (CryptographicException) { rejected = true; }
    if (!rejected) throw new Exception("Corrupted credentials accepted");
    vault.Remove();
    if (vault.Exists) throw new Exception("Disconnect did not remove session");
    Console.WriteLine("DPAPI round-trip, encrypted storage, replacement, corruption and removal verified.");
}
finally { folder.Delete(true); }

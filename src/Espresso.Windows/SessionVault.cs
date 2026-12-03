using System.Security.Cryptography;
using System.Text;

namespace Espresso.Windows;

internal sealed class SessionVault(string location)
{
    internal bool Exists => File.Exists(location);
    internal void Save(string value)
    {
        var plain = Encoding.UTF8.GetBytes(value);
        var temporary = location + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(location)!);
            File.WriteAllBytes(temporary, ProtectedData.Protect(plain, null, DataProtectionScope.CurrentUser));
            File.Move(temporary, location, true);
        }
        finally { CryptographicOperations.ZeroMemory(plain); File.Delete(temporary); }
    }
    internal string Read()
    {
        var plain = ProtectedData.Unprotect(File.ReadAllBytes(location), null, DataProtectionScope.CurrentUser);
        try { return Encoding.UTF8.GetString(plain); }
        finally { CryptographicOperations.ZeroMemory(plain); }
    }
    internal void Remove() => File.Delete(location);
}

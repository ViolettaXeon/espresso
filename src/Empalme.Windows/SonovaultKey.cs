using System.Security.Cryptography;
using System.Text;

namespace Empalme.Windows;

internal static class SonovaultKey
{
    private static readonly string Location = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Espresso", "sonovault-key.bin");

    public static string? Read()
    {
        if (!File.Exists(Location))
            return null;
        var data = ProtectedData.Unprotect(File.ReadAllBytes(Location), null, DataProtectionScope.CurrentUser);
        try { return Encoding.UTF8.GetString(data); }
        finally { CryptographicOperations.ZeroMemory(data); }
    }

    public static void Save(string value)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(Location)!);
        var bytes = Encoding.UTF8.GetBytes(value);
        var pending = $"{Location}.{Guid.NewGuid():N}.tmp";
        try
        {
            var encrypted = ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser);
            File.WriteAllBytes(pending, encrypted);
            File.Move(pending, Location, true);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(bytes);
            File.Delete(pending);
        }
    }

    public static void Remove() => File.Delete(Location);
}

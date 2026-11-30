using System.IO.Compression;

var scratch = Directory.CreateTempSubdirectory("espresso-update-test-");
try
{
    Test("success", false, false);
    Test("rollback", true, false);
    Test("traversal", false, true);
    Console.WriteLine("Updater: replacement, obsolete files, user data, rollback and traversal checks passed.");
}
finally { scratch.Delete(true); }

void Test(string scenario, bool fail, bool traversal)
{
    var directory = Path.Combine(scratch.FullName, scenario);
    var root = Path.Combine(directory, "installed");
    var content = Path.Combine(directory, "package", "Espresso-v9.0.0-win-x64");
    Directory.CreateDirectory(root);
    Directory.CreateDirectory(content);
    File.WriteAllText(Path.Combine(root, "Espresso.exe"), "old");
    File.WriteAllText(Path.Combine(root, "obsolete.dll"), "old library");
    File.WriteAllText(Path.Combine(root, "personal.latte"), "my project");
    File.WriteAllText(Path.Combine(root, "Espresso-files.txt"), "Espresso.exe\nobsolete.dll\n");
    File.WriteAllText(Path.Combine(content, "Espresso.exe"), "new");
    File.WriteAllText(Path.Combine(content, "Espresso.Updater.exe"), "updater");
    File.WriteAllText(Path.Combine(content, "Espresso-files.txt"), "Espresso.exe\nEspresso.Updater.exe\n" + (traversal ? "../outside.txt\n" : ""));
    if (fail) Directory.CreateDirectory(Path.Combine(root, "Espresso.Updater.exe"));
    var zip = Path.Combine(directory, "release.zip");
    ZipFile.CreateFromDirectory(Path.Combine(directory, "package"), zip);
    var rejected = false;
    try { UpdateInstaller.Apply(root, zip, "v9.0.0"); }
    catch (IOException) { rejected = true; }
    if (rejected != (fail || traversal)) throw new Exception(scenario + ": unexpected result");
    if (File.ReadAllText(Path.Combine(root, "Espresso.exe")) != (rejected ? "old" : "new")) throw new Exception("Replacement or rollback failed");
    if (File.ReadAllText(Path.Combine(root, "personal.latte")) != "my project") throw new Exception("User data changed");
    if (File.Exists(Path.Combine(root, "obsolete.dll")) != rejected) throw new Exception("Obsolete-file handling failed");
}

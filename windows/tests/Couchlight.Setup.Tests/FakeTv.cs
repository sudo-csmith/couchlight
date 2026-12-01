using System.Text.RegularExpressions;
using Couchlight.Setup.Core;

namespace Couchlight.Setup.Tests;

/// <summary>
/// A pretend Shield: answers the adb commands the setup uses the way Android 11 does, and keeps its
/// packages, settings, files and home app in memory. Any other command fails the test.
/// </summary>
internal sealed partial class FakeTv : IAdb
{
    public Dictionary<string, PackageStatus> Packages { get; } = [];
    public Dictionary<string, string> Settings { get; } = [];
    public Dictionary<string, string> Files { get; } = [];
    public string Home { get; set; } = "com.google.android.tvlauncher/.MainActivity";
    public bool FailInstall { get; set; }
    public List<string> Commands { get; } = [];
    public List<string> Installed { get; } = [];

    public static FakeTv Typical()
    {
        var tv = new FakeTv();
        foreach (var p in new[]
                 {
                     Catalog.StockLauncher, "com.google.android.tvrecommendations", "com.google.android.backdrop",
                     "com.nvidia.stats", "com.nvidia.feedback", "com.nvidia.ota", "com.google.android.katniss",
                 })
            tv.Packages[p] = PackageStatus.Enabled;
        tv.Packages["com.google.android.feedback"] = PackageStatus.NotInstalled;
        tv.Settings["secure/screensaver_components"] = "com.google.android.backdrop/.Backdrop";
        tv.Settings["secure/screensaver_enabled"] = "1";
        return tv;
    }

    public Task<string> ShellAsync(string command, CancellationToken ct = default)
    {
        Commands.Add(command);
        return Task.FromResult(Run(command));
    }

    public Task InstallAsync(string apkPath, CancellationToken ct = default)
    {
        if (FailInstall) throw new AdbException("Failure [INSTALL_FAILED_TEST]");
        var package = Path.GetFileName(apkPath) switch
        {
            "couchlight.apk" => Catalog.LauncherPackage,
            var other => other,
        };
        Packages[package] = PackageStatus.Enabled;
        Installed.Add(package);
        return Task.CompletedTask;
    }

    public Task PushAsync(string localPath, string remotePath, CancellationToken ct = default)
    {
        Commands.Add($"push {Path.GetFileName(localPath)} {remotePath}");
        return Task.CompletedTask;
    }

    public Task WriteFileAsync(string remotePath, string content, CancellationToken ct = default)
    {
        Files[remotePath] = content;
        return Task.CompletedTask;
    }

    string Run(string c)
    {
        Match m;
        if (c == "pm list packages -u") return List(_ => true);
        if (c == "pm list packages") return List(s => s is PackageStatus.Enabled or PackageStatus.Disabled);
        if (c == "pm list packages -d") return List(s => s == PackageStatus.Disabled);
        if ((m = Rx(@"^pm disable-user --user 0 (\S+)$", c)).Success)
            return IsInstalled(m.Groups[1].Value) ? Set(m.Groups[1].Value, PackageStatus.Disabled, "disabled-user") : $"Error: unknown package {m.Groups[1].Value}";
        if ((m = Rx(@"^pm enable --user 0 (\S+)$", c)).Success)
            return IsInstalled(m.Groups[1].Value) ? Set(m.Groups[1].Value, PackageStatus.Enabled, "enabled") : $"Error: unknown package {m.Groups[1].Value}";
        if ((m = Rx(@"^pm uninstall (\S+)$", c)).Success)
        {
            Packages.Remove(m.Groups[1].Value);
            return "Success";
        }
        if ((m = Rx(@"^settings get (\S+) (\S+)$", c)).Success)
            return Settings.TryGetValue($"{m.Groups[1].Value}/{m.Groups[2].Value}", out var v) ? v + "\n" : "null\n";
        if ((m = Rx(@"^settings put (\S+) (\S+) (.+)$", c)).Success)
        {
            Settings[$"{m.Groups[1].Value}/{m.Groups[2].Value}"] = m.Groups[3].Value;
            return "";
        }
        if ((m = Rx(@"^settings delete (\S+) (\S+)$", c)).Success)
        {
            Settings.Remove($"{m.Groups[1].Value}/{m.Groups[2].Value}");
            return "Deleted 1 rows\n";
        }
        if (c.StartsWith("cmd package resolve-activity", StringComparison.Ordinal))
            return "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n" + Home + "\n";
        if ((m = Rx(@"^cmd package set-home-activity (\S+)$", c)).Success)
        {
            Home = m.Groups[1].Value;
            return "Success\n";
        }
        if (c == "getprop ro.product.model") return "SHIELD Android TV\n";
        if ((m = Rx(@"^cat (\S+) 2>/dev/null$", c)).Success) return Files.GetValueOrDefault(m.Groups[1].Value, "");
        if (c.StartsWith("mkdir -p ", StringComparison.Ordinal)) return "";
        if ((m = Rx(@"^mv (\S+) (\S+)$", c)).Success)
        {
            Files[m.Groups[2].Value] = Files[m.Groups[1].Value];
            Files.Remove(m.Groups[1].Value);
            return "";
        }
        if ((m = Rx(@"^rm -rf (\S+)$", c)).Success)
        {
            foreach (var key in Files.Keys.Where(k => k.StartsWith(m.Groups[1].Value, StringComparison.Ordinal)).ToList()) Files.Remove(key);
            return "";
        }
        if (c.StartsWith("appops get ", StringComparison.Ordinal)) return "SYSTEM_ALERT_WINDOW: default; time=+1d\n";
        if (c.StartsWith("appops set ", StringComparison.Ordinal) || c.StartsWith("am start ", StringComparison.Ordinal)
            || c.StartsWith("input keyevent", StringComparison.Ordinal)) return "";
        if (c == "pidof shizuku_server") return "";
        throw new InvalidOperationException("The pretend TV doesn't know this command: " + c);
    }

    bool IsInstalled(string package) => Packages.GetValueOrDefault(package, PackageStatus.Missing) is PackageStatus.Enabled or PackageStatus.Disabled;

    string Set(string package, PackageStatus status, string word)
    {
        Packages[package] = status;
        return $"Package {package} new state: {word}\n";
    }

    string List(Func<PackageStatus, bool> which) =>
        string.Concat(Packages.Where(p => p.Value != PackageStatus.Missing && which(p.Value)).Select(p => $"package:{p.Key}\n"));

    static Match Rx(string pattern, string input) => Regex.Match(input, pattern);
}

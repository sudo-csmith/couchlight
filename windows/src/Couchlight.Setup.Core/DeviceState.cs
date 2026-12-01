namespace Couchlight.Setup.Core;

public enum PackageStatus
{
    /// <summary>Installed and running normally.</summary>
    Enabled,
    /// <summary>Installed but switched off.</summary>
    Disabled,
    /// <summary>Part of the system image but removed for this user (pm uninstall --user 0).</summary>
    NotInstalled,
    /// <summary>Not on this TV at all.</summary>
    Missing,
}

/// <summary>What the setup can change, as it is on the TV at one moment.</summary>
public sealed class DeviceState
{
    public Dictionary<string, PackageStatus> Packages { get; set; } = [];

    /// <summary>"namespace/key" to value; null when the setting has never been set.</summary>
    public Dictionary<string, string?> Settings { get; set; } = [];

    /// <summary>The app that opens on Home, e.g. "com.google.android.tvlauncher/.MainActivity".</summary>
    public string? HomeActivity { get; set; }

    public string? Model { get; set; }

    public PackageStatus StatusOf(string package) =>
        Packages.TryGetValue(package, out var s) ? s : PackageStatus.Missing;

    public bool IsInstalled(string package) => StatusOf(package) is PackageStatus.Enabled or PackageStatus.Disabled;

    public string? SettingOf(SettingChange s) => Settings.TryGetValue(s.Id, out var v) ? v : null;

    /// <summary>A separate copy, so later changes don't alter a recorded state.</summary>
    public DeviceState Copy() => new()
    {
        Packages = new(Packages),
        Settings = new(Settings),
        HomeActivity = HomeActivity,
        Model = Model,
    };
}

/// <summary>Reads the TV's current state with plain adb commands.</summary>
public static class StateReader
{
    public static async Task<DeviceState> ReadAsync(
        IAdb adb, IEnumerable<string> packages, IEnumerable<SettingChange> settings, CancellationToken ct)
    {
        var all = ParsePackageList(await adb.ShellAsync("pm list packages -u", ct));
        var installed = ParsePackageList(await adb.ShellAsync("pm list packages", ct));
        var disabled = ParsePackageList(await adb.ShellAsync("pm list packages -d", ct));
        var state = new DeviceState();
        foreach (var p in packages.Distinct())
            state.Packages[p] = Classify(p, all, installed, disabled);
        foreach (var s in settings.DistinctBy(s => s.Id))
            state.Settings[s.Id] = ParseSetting(await adb.ShellAsync($"settings get {s.Namespace} {s.Key}", ct));
        state.HomeActivity = ParseHome(await adb.ShellAsync(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME", ct));
        state.Model = (await adb.ShellAsync("getprop ro.product.model", ct)).Trim();
        return state;
    }

    public static HashSet<string> ParsePackageList(string output) =>
        output.Split('\n')
            .Select(l => l.Trim())
            .Where(l => l.StartsWith("package:", StringComparison.Ordinal))
            .Select(l => l["package:".Length..])
            .ToHashSet();

    public static PackageStatus Classify(string package, ISet<string> all, ISet<string> installed, ISet<string> disabled) =>
        installed.Contains(package) ? (disabled.Contains(package) ? PackageStatus.Disabled : PackageStatus.Enabled)
        : all.Contains(package) ? PackageStatus.NotInstalled
        : PackageStatus.Missing;

    public static string? ParseSetting(string output)
    {
        var v = output.Trim();
        return v.Length == 0 || v == "null" ? null : v;
    }

    /// <summary>The last line that names a component ("package/activity").</summary>
    public static string? ParseHome(string output) =>
        output.Split('\n').Select(l => l.Trim()).LastOrDefault(l => l.Contains('/') && !l.Contains(' '));
}

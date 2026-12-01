using System.Text.Json;

namespace Couchlight.Setup.Core;

/// <summary>Something the person needs to know or do; the message is shown as it is.</summary>
public sealed class SetupException(string message) : Exception(message);

/// <summary>Everything a setup run needs. The Windows app fills it in; the tests use a pretend TV.</summary>
public sealed class SetupContext
{
    public required IAdb Adb { get; init; }
    public required IProgress<string> Log { get; init; }

    /// <summary>Returns the local path of a pinned download, already checked.</summary>
    public required Func<PinnedDownload, CancellationToken, Task<string>> Fetch { get; init; }

    /// <summary>Folder with couchlight.apk and the kodi folder, shipped next to the app.</summary>
    public required string PayloadDir { get; init; }

    /// <summary>Makes a JSON-RPC client for Kodi on this Shield.</summary>
    public Func<KodiLogin, KodiRpc> KodiRpc { get; init; } = _ => throw new InvalidOperationException("Kodi is not reachable");

    /// <summary>Waiting for the TV; the tests skip it.</summary>
    public Func<TimeSpan, CancellationToken, Task> Delay { get; init; } = Task.Delay;

    public Task SaveAsync(Backup backup, CancellationToken ct) => BackupStore.SaveAsync(Adb, backup, ct);
}

/// <summary>What a run did, for the last page.</summary>
public sealed class RunReport
{
    public List<string> Done { get; } = [];
    public List<string> Skipped { get; } = [];
    public List<string> Problems { get; } = [];
    public List<string> ForThePerson { get; } = [];
}

public sealed class Engine(SetupContext ctx)
{
    IAdb Adb => ctx.Adb;

    /// <summary>Reads the TV, records its original state the first time, then applies the chosen items.
    /// Items of an earlier plan that are no longer chosen are put back as they were.</summary>
    public async Task<RunReport> ApplyAsync(IEnumerable<string> chosen, CancellationToken ct)
    {
        var report = new RunReport();
        var selected = Catalog.WithNeeds(chosen);
        await Tv.WakeAsync(Adb, ct);
        var state = await StateReader.ReadAsync(Adb, Catalog.TrackedPackages, Catalog.AllSettings, ct);
        var backup = await BackupStore.LoadAsync(Adb, ct);
        if (backup == null)
        {
            backup = new Backup { CreatedUtc = DateTime.UtcNow, Original = state.Copy() };
            await ctx.SaveAsync(backup, ct);
            ctx.Log.Report("Saved how the TV is set up now, on the TV itself (for Undo).");
        }

        var dropped = backup.Plan.Except(selected).ToList();
        if (dropped.Count > 0) await RestoreItemsAsync(backup, state, dropped, report, ct);
        backup.Plan = [.. selected.Order()];
        await ctx.SaveAsync(backup, ct);

        KodiLogin? login = null;
        if (selected.Contains("kodi")) login = await StepAsync(report, "Kodi", () => KodiSetup.RunAsync(ctx, backup, ct));
        // Google's home screen is only switched off once Couchlight is in place, so the TV always has one.
        var homeReady = selected.Contains("home")
            && await StepAsync(report, "Couchlight home screen", () => HomeScreenAsync(backup, state, login, ct));
        if (selected.Contains("aurora")) await StepAsync(report, "Aurora Store", () => InstallAsync(backup, state, Catalog.AuroraPackage, Pins.Aurora, ct));
        if (selected.Contains("handsfree")) await StepAsync(report, "Hands-free updates", () => HandsFreeAsync(backup, state, ct));
        if (selected.Contains("aurora"))
        {
            var todo = await StepAsync(report, "Aurora Store settings",
                () => AuroraSetup.ConfigureAsync(Adb, selected.Contains("handsfree"), ctx.Log, ct));
            if (todo != null) report.ForThePerson.AddRange(todo);
        }

        foreach (var item in Catalog.Items.Where(i => selected.Contains(i.Id)))
        {
            foreach (var package in item.Packages)
            {
                if (package == Catalog.StockLauncher && !homeReady)
                {
                    report.Skipped.Add("Google's home screen was kept, because Couchlight isn't set up as the home screen");
                    continue;
                }
                await DisableAsync(backup, state, package, report, ct);
            }
            foreach (var setting in item.Settings) await SetAsync(backup, state, setting, report, ct);
        }
        await ctx.SaveAsync(backup, ct);
        if (selected.Contains("handsfree"))
            report.ForThePerson.Add("When the TV asks \"Allow network debugging?\" for Couchlight (not for a computer), tick \"Always allow\" " +
                                    "and press OK: Couchlight needs it to start Shizuku after a restart. Its key never leaves the TV. " +
                                    "Leave Network debugging on.");
        else
            report.ForThePerson.Add("Switch Network debugging off again: Settings → Device Preferences → Developer options. " +
                                    "Switch it on again only to re-apply or undo this setup.");
        if (selected.Contains("internet-check"))
            report.ForThePerson.Add("Android's internet check stops after the TV's next restart.");
        return report;
    }

    /// <summary>What has drifted since the plan was applied (a system update can switch things back on).</summary>
    public async Task<IReadOnlyList<string>> CheckAsync(CancellationToken ct)
    {
        var backup = await BackupStore.LoadAsync(Adb, ct);
        if (backup == null) return [];
        var state = await StateReader.ReadAsync(Adb, Catalog.TrackedPackages, Catalog.AllSettings, ct);
        var drift = new List<string>();
        foreach (var item in Catalog.Items.Where(i => backup.Plan.Contains(i.Id)))
        {
            foreach (var package in item.Packages.Where(p => state.StatusOf(p) == PackageStatus.Enabled))
                drift.Add($"{item.Title}: {package} is on again");
            foreach (var setting in item.Settings.Where(s => state.SettingOf(s) != s.Value))
                drift.Add($"{item.Title}: {setting.Key} changed back");
        }
        if (backup.Plan.Contains("home") && state.HomeActivity != Catalog.LauncherActivity)
            drift.Add("Couchlight is no longer the home screen");
        if (backup.Plan.Contains("handsfree") && state.IsInstalled(Catalog.ShizukuPackage) && !await ShizukuSetup.RunningAsync(Adb, ct))
            drift.Add("Shizuku isn't running");
        return drift;
    }

    /// <summary>Applies the saved plan again.</summary>
    public async Task<RunReport> ReapplyAsync(CancellationToken ct)
    {
        var backup = await BackupStore.LoadAsync(Adb, ct) ?? throw new SetupException("There is no saved setup on this TV.");
        return await ApplyAsync(backup.Plan.ToHashSet(), ct);
    }

    /// <summary>Puts everything back as it was before Couchlight Setup first ran on this TV.</summary>
    public async Task<RunReport> UndoAsync(bool removeInstalledApps, CancellationToken ct)
    {
        var report = new RunReport();
        var backup = await BackupStore.LoadAsync(Adb, ct) ?? throw new SetupException("There is no saved setup on this TV.");
        var state = await StateReader.ReadAsync(Adb, Catalog.TrackedPackages, Catalog.AllSettings, ct);

        foreach (var entry in Enumerable.Reverse(backup.Journal))
        {
            switch (entry.Kind)
            {
                case JournalKind.PackageDisabled when backup.Original.StatusOf(entry.Target) == PackageStatus.Enabled:
                    await RunAsync(report, $"pm enable --user 0 {entry.Target}", $"{entry.Target} switched on again", ct);
                    break;
                case JournalKind.SettingChanged:
                    await RestoreSettingAsync(backup, entry.Target, report, ct);
                    break;
                case JournalKind.HomeChanged when entry.Before != null && !entry.Before.StartsWith("android/", StringComparison.Ordinal):
                    await RunAsync(report, $"cmd package set-home-activity {entry.Before}", "Home button opens the previous home screen again", ct);
                    break;
                case JournalKind.KodiConfigured:
                    await StepAsync(report, "Kodi's own settings put back", () => KodiSetup.UndoAsync(Adb, entry, ct));
                    break;
            }
        }
        if (removeInstalledApps)
            foreach (var entry in backup.Journal.Where(j => j.Kind == JournalKind.AppInstalled))
                if (state.IsInstalled(entry.Target))
                    await RunAsync(report, $"pm uninstall {entry.Target}", $"{entry.Target} removed", ct);
        await BackupStore.DeleteAsync(Adb, ct);
        report.Done.Add("The saved setup was removed from the TV.");
        report.ForThePerson.Add("Switch Network debugging off again if nothing else needs it: Settings → Device Preferences → Developer options.");
        return report;
    }

    async Task HomeScreenAsync(Backup backup, DeviceState state, KodiLogin? login, CancellationToken ct)
    {
        var apk = Path.Combine(ctx.PayloadDir, "couchlight.apk");
        ctx.Log.Report("Installing Couchlight...");
        await Adb.InstallAsync(apk, ct);
        if (!state.IsInstalled(Catalog.LauncherPackage))
            backup.Record(new(JournalKind.AppInstalled, Catalog.LauncherPackage));

        var overlay = await Adb.ShellAsync($"appops get {Catalog.LauncherPackage} SYSTEM_ALERT_WINDOW", ct);
        await Adb.ShellAsync($"appops set {Catalog.LauncherPackage} SYSTEM_ALERT_WINDOW allow", ct);
        backup.Record(new(JournalKind.OverlayAllowed, Catalog.LauncherPackage, Before: overlay.Trim()));

        // Started once so it creates its own folder, then handed Kodi's login there.
        await Tv.WakeAsync(Adb, ct);
        await Adb.ShellAsync($"am start -n {Catalog.LauncherActivity}", ct);
        await ctx.Delay(TimeSpan.FromSeconds(3), ct);
        if (login != null)
            await Adb.WriteFileAsync($"/sdcard/Android/data/{Catalog.LauncherPackage}/files/setup.json",
                JsonSerializer.Serialize(new { kodiUser = login.User, kodiPass = login.Password, kodiPort = login.Port }), ct);

        if (state.HomeActivity != Catalog.LauncherActivity)
        {
            var answer = await Adb.ShellAsync($"cmd package set-home-activity {Catalog.LauncherActivity}", ct);
            if (!answer.Contains("Success", StringComparison.OrdinalIgnoreCase))
                throw new SetupException("Android didn't accept Couchlight as the home screen: " + answer.Trim());
            backup.Record(new(JournalKind.HomeChanged, "home", Before: state.HomeActivity));
        }
        await Adb.ShellAsync("input keyevent KEYCODE_HOME", ct);
        await ctx.SaveAsync(backup, ct);
    }

    async Task InstallAsync(Backup backup, DeviceState state, string package, PinnedDownload pin, CancellationToken ct)
    {
        if (state.IsInstalled(package))
        {
            ctx.Log.Report($"{pin.Name} is already installed; it was left as it is.");
            return;
        }
        ctx.Log.Report($"Downloading {pin.Name} {pin.Version}...");
        var apk = await ctx.Fetch(pin, ct);
        ctx.Log.Report($"Installing {pin.Name}...");
        await Adb.InstallAsync(apk, ct);
        backup.Record(new(JournalKind.AppInstalled, package));
        state.Packages[package] = PackageStatus.Enabled;
        await ctx.SaveAsync(backup, ct);
    }

    async Task HandsFreeAsync(Backup backup, DeviceState state, CancellationToken ct)
    {
        await InstallAsync(backup, state, Catalog.ShizukuPackage, Pins.Shizuku, ct);
        ctx.Log.Report("Starting Shizuku...");
        await ShizukuSetup.StartAsync(Adb, ct);
        if (!await ShizukuSetup.RunningAsync(Adb, ct)) throw new SetupException("Shizuku didn't start.");
    }

    async Task DisableAsync(Backup backup, DeviceState state, string package, RunReport report, CancellationToken ct)
    {
        switch (state.StatusOf(package))
        {
            case PackageStatus.Enabled:
                var answer = await Adb.ShellAsync($"pm disable-user --user 0 {package}", ct);
                if (answer.Contains("disabled", StringComparison.Ordinal))
                {
                    state.Packages[package] = PackageStatus.Disabled;
                    backup.Record(new(JournalKind.PackageDisabled, package));
                    report.Done.Add($"{package} switched off");
                }
                else report.Problems.Add($"{package} could not be switched off: {answer.Trim()}");
                break;
            case PackageStatus.Disabled:
                report.Skipped.Add($"{package} was already off");
                break;
            default:
                report.Skipped.Add($"{package} isn't on this TV");
                break;
        }
    }

    async Task SetAsync(Backup backup, DeviceState state, SettingChange setting, RunReport report, CancellationToken ct)
    {
        var current = state.SettingOf(setting);
        if (current == setting.Value)
        {
            report.Skipped.Add($"{setting.Key} was already {setting.Value}");
            return;
        }
        await Adb.ShellAsync($"settings put {setting.Namespace} {setting.Key} {setting.Value}", ct);
        state.Settings[setting.Id] = setting.Value;
        backup.Record(new(JournalKind.SettingChanged, setting.Id, Before: current));
        report.Done.Add($"{setting.Key} set to {setting.Value}");
    }

    /// <summary>Puts back the packages and settings of items that were in the last plan but no longer are.</summary>
    async Task RestoreItemsAsync(Backup backup, DeviceState state, IEnumerable<string> ids, RunReport report, CancellationToken ct)
    {
        foreach (var item in ids.Select(Catalog.Get))
        {
            foreach (var package in item.Packages)
                if (backup.Journal.Remove(new JournalEntry(JournalKind.PackageDisabled, package))
                    && backup.Original.StatusOf(package) == PackageStatus.Enabled)
                {
                    await RunAsync(report, $"pm enable --user 0 {package}", $"{package} switched on again", ct);
                    state.Packages[package] = PackageStatus.Enabled;
                }
            foreach (var setting in item.Settings)
                if (backup.Journal.RemoveAll(j => j.Kind == JournalKind.SettingChanged && j.Target == setting.Id) > 0)
                {
                    await RestoreSettingAsync(backup, setting.Id, report, ct);
                    state.Settings[setting.Id] = backup.Original.Settings.GetValueOrDefault(setting.Id);
                }
        }
    }

    async Task RestoreSettingAsync(Backup backup, string id, RunReport report, CancellationToken ct)
    {
        var (ns, key) = (id[..id.IndexOf('/')], id[(id.IndexOf('/') + 1)..]);
        var original = backup.Original.Settings.GetValueOrDefault(id);
        await RunAsync(report, original == null ? $"settings delete {ns} {key}" : $"settings put {ns} {key} {original}",
            $"{key} put back", ct);
    }

    async Task RunAsync(RunReport report, string command, string success, CancellationToken ct)
    {
        var answer = await Adb.ShellAsync(command, ct);
        if (answer.Contains("Exception", StringComparison.Ordinal) || answer.StartsWith("Error", StringComparison.Ordinal))
            report.Problems.Add($"{command}: {answer.Trim()}");
        else report.Done.Add(success);
    }

    async Task<T?> StepAsync<T>(RunReport report, string name, Func<Task<T>> step)
    {
        try
        {
            var result = await step();
            report.Done.Add(name);
            return result;
        }
        catch (Exception e) when (e is SetupException or AdbException or InvalidDataException or HttpRequestException or InvalidOperationException)
        {
            report.Problems.Add($"{name}: {e.Message}");
            ctx.Log.Report($"{name}: {e.Message}");
            return default;
        }
    }

    /// <summary>Runs one step; true when it worked. A failed step is reported and the run goes on.</summary>
    Task<bool> StepAsync(RunReport report, string name, Func<Task> step) =>
        StepAsync<bool>(report, name, async () => { await step(); return true; });
}

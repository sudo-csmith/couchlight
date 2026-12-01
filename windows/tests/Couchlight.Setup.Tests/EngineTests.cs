using System.Text.Json;
using Couchlight.Setup.Core;

namespace Couchlight.Setup.Tests;

public class EngineTests
{
    static readonly HashSet<string> LightWithoutKodi = ["home", "recommendations", "ambient", "telemetry"];

    static (FakeTv Tv, Engine Engine) Make(FakeTv? tv = null)
    {
        tv ??= FakeTv.Typical();
        var ctx = new SetupContext
        {
            Adb = tv,
            Log = new Progress<string>(),
            Fetch = (_, _) => throw new InvalidOperationException("no downloads in these tests"),
            PayloadDir = "payload",
            Delay = (_, _) => Task.CompletedTask,
        };
        return (tv, new Engine(ctx));
    }

    static Backup? SavedBackup(FakeTv tv) =>
        tv.Files.TryGetValue(BackupStore.FilePath, out var json) ? JsonSerializer.Deserialize<Backup>(json, BackupStore.Json) : null;

    [Fact]
    public async Task Apply_records_the_original_state_and_makes_the_changes()
    {
        var (tv, engine) = Make();
        var report = await engine.ApplyAsync(LightWithoutKodi, CancellationToken.None);

        Assert.Empty(report.Problems);
        Assert.Equal(Catalog.LauncherActivity, tv.Home);
        Assert.Equal(PackageStatus.Disabled, tv.Packages[Catalog.StockLauncher]);
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.google.android.tvrecommendations"]);
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.nvidia.stats"]);
        Assert.Equal("com.android.dreams.basic/com.android.dreams.basic.Colors", tv.Settings["secure/screensaver_components"]);
        Assert.Equal(PackageStatus.Enabled, tv.Packages["com.nvidia.ota"]);      // not in Light

        var backup = SavedBackup(tv)!;
        Assert.Equal(PackageStatus.Enabled, backup.Original.StatusOf(Catalog.StockLauncher));
        Assert.Equal("com.google.android.tvlauncher/.MainActivity", backup.Original.HomeActivity);
        Assert.Contains(new JournalEntry(JournalKind.PackageDisabled, Catalog.StockLauncher), backup.Journal);
        Assert.Contains(new JournalEntry(JournalKind.AppInstalled, Catalog.LauncherPackage), backup.Journal);
        Assert.Equal(LightWithoutKodi.Order(), backup.Plan);
    }

    [Fact]
    public async Task A_second_run_never_overwrites_the_original_state()
    {
        var (tv, engine) = Make();
        await engine.ApplyAsync(LightWithoutKodi, CancellationToken.None);
        await engine.ApplyAsync(Catalog.PresetIds(Preset.Everything).Except(["kodi", "aurora", "handsfree"]).ToHashSet(), CancellationToken.None);

        var backup = SavedBackup(tv)!;
        Assert.Equal(PackageStatus.Enabled, backup.Original.StatusOf(Catalog.StockLauncher));
        Assert.Equal("1", backup.Original.Settings["secure/screensaver_enabled"]);
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.nvidia.ota"]);
    }

    [Fact]
    public async Task Undo_puts_everything_back()
    {
        var (tv, engine) = Make();
        await engine.ApplyAsync(Catalog.PresetIds(Preset.Everything).Except(["kodi", "aurora", "handsfree"]).ToHashSet(), CancellationToken.None);
        var report = await engine.UndoAsync(removeInstalledApps: true, CancellationToken.None);

        Assert.Empty(report.Problems);
        foreach (var p in new[] { Catalog.StockLauncher, "com.google.android.tvrecommendations", "com.nvidia.stats", "com.nvidia.ota", "com.google.android.katniss" })
            Assert.Equal(PackageStatus.Enabled, tv.Packages[p]);
        Assert.Equal("com.google.android.backdrop/.Backdrop", tv.Settings["secure/screensaver_components"]);
        Assert.Equal("1", tv.Settings["secure/screensaver_enabled"]);
        Assert.False(tv.Settings.ContainsKey("secure/screensaver_activate_on_sleep"));   // was never set: deleted again
        Assert.False(tv.Settings.ContainsKey("global/captive_portal_mode"));
        Assert.Equal("com.google.android.tvlauncher/.MainActivity", tv.Home);
        Assert.False(tv.Packages.ContainsKey(Catalog.LauncherPackage));
        Assert.Null(SavedBackup(tv));
    }

    [Fact]
    public async Task Undo_leaves_alone_what_was_already_off_before()
    {
        var tv = FakeTv.Typical();
        tv.Packages["com.nvidia.stats"] = PackageStatus.Disabled;
        var (_, engine) = Make(tv);
        var report = await engine.ApplyAsync(["telemetry"], CancellationToken.None);
        Assert.Contains(report.Skipped, s => s.Contains("com.nvidia.stats was already off"));
        Assert.Contains(report.Skipped, s => s.Contains("com.google.android.feedback isn't on this TV"));

        await engine.UndoAsync(removeInstalledApps: false, CancellationToken.None);
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.nvidia.stats"]);
        Assert.Equal(PackageStatus.Enabled, tv.Packages["com.nvidia.feedback"]);
    }

    [Fact]
    public async Task Googles_home_screen_stays_when_Couchlight_could_not_be_installed()
    {
        var tv = FakeTv.Typical();
        tv.FailInstall = true;
        var (_, engine) = Make(tv);
        var report = await engine.ApplyAsync(LightWithoutKodi, CancellationToken.None);

        Assert.Equal(PackageStatus.Enabled, tv.Packages[Catalog.StockLauncher]);
        Assert.Equal("com.google.android.tvlauncher/.MainActivity", tv.Home);
        Assert.Contains(report.Problems, p => p.StartsWith("Couchlight home screen"));
        Assert.Contains(report.Skipped, s => s.Contains("Google's home screen was kept"));
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.nvidia.stats"]);   // the rest still happened
    }

    [Fact]
    public async Task Check_finds_what_a_system_update_switched_back_on_and_reapply_fixes_it()
    {
        var (tv, engine) = Make();
        await engine.ApplyAsync(LightWithoutKodi, CancellationToken.None);
        Assert.Empty(await engine.CheckAsync(CancellationToken.None));

        tv.Packages["com.nvidia.stats"] = PackageStatus.Enabled;
        tv.Settings["secure/screensaver_components"] = "com.google.android.backdrop/.Backdrop";
        var drift = await engine.CheckAsync(CancellationToken.None);
        Assert.Contains(drift, d => d.Contains("com.nvidia.stats is on again"));
        Assert.Contains(drift, d => d.Contains("screensaver_components changed back"));

        await engine.ReapplyAsync(CancellationToken.None);
        Assert.Empty(await engine.CheckAsync(CancellationToken.None));
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.nvidia.stats"]);
    }

    [Fact]
    public async Task Leaving_an_item_out_of_a_new_plan_puts_it_back()
    {
        var (tv, engine) = Make();
        await engine.ApplyAsync(["telemetry", "recommendations", "no-screensaver"], CancellationToken.None);
        await engine.ApplyAsync(["telemetry"], CancellationToken.None);

        Assert.Equal(PackageStatus.Enabled, tv.Packages["com.google.android.tvrecommendations"]);
        Assert.Equal("1", tv.Settings["secure/screensaver_enabled"]);
        Assert.Equal(PackageStatus.Disabled, tv.Packages["com.nvidia.stats"]);
        var backup = SavedBackup(tv)!;
        Assert.DoesNotContain(new JournalEntry(JournalKind.PackageDisabled, "com.google.android.tvrecommendations"), backup.Journal);
        Assert.Equal(["telemetry"], backup.Plan);
    }

    [Fact]
    public async Task Nothing_to_undo_on_a_TV_that_was_never_set_up()
    {
        var (_, engine) = Make();
        await Assert.ThrowsAsync<SetupException>(() => engine.UndoAsync(true, CancellationToken.None));
        Assert.Empty(await engine.CheckAsync(CancellationToken.None));
    }
}

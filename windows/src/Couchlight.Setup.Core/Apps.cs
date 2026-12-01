using System.Text.RegularExpressions;
using System.Xml.Linq;

namespace Couchlight.Setup.Core;

/// <summary>One element on the TV's screen, from a uiautomator dump.</summary>
public sealed record UiNode(string Text, string Description, bool Checkable, bool Checked, int Left, int Top, int Right, int Bottom)
{
    public int CenterX => (Left + Right) / 2;
    public int CenterY => (Top + Bottom) / 2;
    public string Label => Text.Length > 0 ? Text : Description;
}

public static partial class UiDump
{
    public static IReadOnlyList<UiNode> Parse(string xml)
    {
        var start = xml.IndexOf("<hierarchy", StringComparison.Ordinal);
        if (start < 0) return [];
        var end = xml.LastIndexOf("</hierarchy>", StringComparison.Ordinal);
        var doc = XDocument.Parse(end < 0 ? xml[start..] : xml[start..(end + "</hierarchy>".Length)]);
        var nodes = new List<UiNode>();
        foreach (var e in doc.Descendants("node"))
        {
            var bounds = Bounds().Match((string?)e.Attribute("bounds") ?? "");
            if (!bounds.Success) continue;
            nodes.Add(new UiNode(
                (string?)e.Attribute("text") ?? "",
                (string?)e.Attribute("content-desc") ?? "",
                (string?)e.Attribute("checkable") == "true",
                (string?)e.Attribute("checked") == "true",
                int.Parse(bounds.Groups[1].Value), int.Parse(bounds.Groups[2].Value),
                int.Parse(bounds.Groups[3].Value), int.Parse(bounds.Groups[4].Value)));
        }
        return nodes;
    }

    [GeneratedRegex(@"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")]
    private static partial Regex Bounds();
}

/// <summary>Reads the TV's screen and presses on it, the way a person with a remote would.</summary>
public sealed class UiDriver(IAdb adb)
{
    public async Task<IReadOnlyList<UiNode>> ReadAsync(CancellationToken ct) => UiDump.Parse(await adb.ShellAsync(
        "uiautomator dump /sdcard/couchlight-ui.xml >/dev/null 2>&1; cat /sdcard/couchlight-ui.xml; rm -f /sdcard/couchlight-ui.xml", ct));

    /// <summary>Waits until something with this exact label is on screen.</summary>
    public async Task<UiNode?> FindAsync(string label, CancellationToken ct, int tries = 5)
    {
        for (int i = 0; i < tries; i++)
        {
            var node = (await ReadAsync(ct)).FirstOrDefault(n => n.Label == label);
            if (node != null) return node;
            await Task.Delay(TimeSpan.FromSeconds(1.5), ct);
        }
        return null;
    }

    public async Task<bool> PressAsync(string label, CancellationToken ct, int tries = 5)
    {
        var node = await FindAsync(label, ct, tries);
        if (node == null) return false;
        await TapAsync(node, ct);
        return true;
    }

    public async Task TapAsync(UiNode node, CancellationToken ct)
    {
        await adb.ShellAsync($"input tap {node.CenterX} {node.CenterY}", ct);
        await Task.Delay(TimeSpan.FromSeconds(1.5), ct);
    }

    public Task BackAsync(CancellationToken ct) => adb.ShellAsync("input keyevent KEYCODE_BACK; sleep 1", ct);
}

/// <summary>The TV's screen.</summary>
public static class Tv
{
    /// <summary>
    /// Wakes the TV if it went to sleep (it does after a few idle minutes, also while the setup
    /// waits on the computer). Kodi doesn't start and screens can't be read while it sleeps.
    /// Does nothing when the TV is awake.
    /// </summary>
    public static Task WakeAsync(IAdb adb, CancellationToken ct) => adb.ShellAsync("input keyevent KEYCODE_WAKEUP", ct);
}

/// <summary>Starts Shizuku's service, the same command a computer would run.</summary>
public static class ShizukuSetup
{
    const string Start =
        "p=$(pm path " + Catalog.ShizukuPackage + " | head -1 | cut -d: -f2); [ -n \"$p\" ] || exit 0; " +
        "pidof shizuku_server >/dev/null && exit 0; $(ls $(dirname $p)/lib/*/libshizuku.so | head -1) 2>&1";

    public static Task StartAsync(IAdb adb, CancellationToken ct) => adb.ShellAsync(Start, ct);

    public static async Task<bool> RunningAsync(IAdb adb, CancellationToken ct) =>
        !string.IsNullOrWhiteSpace(await adb.ShellAsync("pidof shizuku_server", ct));
}

/// <summary>
/// Sets Aurora Store up by pressing through its own screens (Aurora can't be configured from
/// outside). Made for the pinned Aurora version in English; whatever it can't do is returned as
/// steps for the person to do on the TV.
/// </summary>
public static class AuroraSetup
{
    public static async Task<IReadOnlyList<string>> ConfigureAsync(IAdb adb, bool handsFree, IProgress<string> log, CancellationToken ct)
    {
        var ui = new UiDriver(adb);
        var todo = new List<string>();
        // So Aurora doesn't have to ask for these on the TV.
        await adb.ShellAsync($"appops set {Catalog.AuroraPackage} REQUEST_INSTALL_PACKAGES allow", ct);
        await adb.ShellAsync($"cmd deviceidle whitelist +{Catalog.AuroraPackage}", ct);
        await Tv.WakeAsync(adb, ct);
        await adb.ShellAsync($"monkey -p {Catalog.AuroraPackage} -c android.intent.category.LAUNCHER 1", ct);
        await Task.Delay(TimeSpan.FromSeconds(4), ct);

        if (!await PastWelcomeAsync(ui, ct))
        {
            todo.Add("Open Aurora Store, choose \"Anonymous\" and finish its welcome screens.");
            return Manual(todo, handsFree);
        }
        log.Report("Aurora Store: setting automatic updates...");
        if (!await OpenSettingsAsync(ui, ct) || !await ui.PressAsync("Updates", ct))
            return Manual(todo, handsFree);
        if (await ui.PressAsync("Automatic updates", ct))
        {
            if (await ui.PressAsync("Check & install available updates automatically", ct))
                await ui.PressAsync("Allow", ct, tries: 2);     // "Let app always run in background?" (asked once)
            else todo.Add("Aurora → Settings → Updates → Automatic updates: \"Check & install available updates automatically\".");
        }
        if (!(await ui.PressAsync("Automatic updates frequency", ct) && await ui.PressAsync("Every 24 hours", ct)))
            todo.Add("Aurora → Settings → Updates → Automatic updates frequency: \"Every 24 hours\".");
        await BackUntilAsync(ui, screen => screen.Any(n => n.Text == "Installation"), ct);     // Settings

        if (handsFree)
        {
            log.Report("Aurora Store: installing updates through Shizuku...");
            if (await ui.PressAsync("Installation", ct) && await ui.PressAsync("Installation method", ct)
                && await ui.PressAsync("Shizuku installer", ct))
                await ui.PressAsync("Allow all the time", ct, tries: 4);   // Shizuku asks whether Aurora may use it
            else todo.Add("Aurora → Settings → Installation → Installation method: \"Shizuku installer\", then allow it.");
        }
        await BackUntilAsync(ui, OnMainScreen, ct);

        // Kodi must never be updated by Aurora: a newer Kodi may not fit Couchlight's player look.
        log.Report("Aurora Store: keeping Kodi as it is...");
        if (!await KeepAsync(ui, "Kodi", ct))
            todo.Add("Aurora → More → Blacklist manager: tick Kodi, so it is never updated.");
        await adb.ShellAsync("input keyevent KEYCODE_HOME", ct);
        return todo;
    }

    static IReadOnlyList<string> Manual(List<string> todo, bool handsFree)
    {
        todo.Add("Aurora → Settings → Updates: \"Check & install available updates automatically\", every 24 hours.");
        if (handsFree) todo.Add("Aurora → Settings → Installation → Installation method: \"Shizuku installer\", then allow it.");
        todo.Add("Aurora → More → Blacklist manager: tick Kodi, so it is never updated.");
        return todo;
    }

    static bool OnMainScreen(IReadOnlyList<UiNode> screen) => screen.Any(n => n.Description == "More");

    /// <summary>
    /// Presses through Aurora's welcome screens until its main screen (with "More") shows. Aurora
    /// opens where it was last left, so on one of its inner screens it goes back first.
    /// </summary>
    static async Task<bool> PastWelcomeAsync(UiDriver ui, CancellationToken ct)
    {
        string[] onwards = ["Anonymous", "Accept", "Agree", "I agree", "Next", "Continue", "Get started", "Finish", "Done", "OK", "Allow"];
        for (int step = 0; step < 15; step++)
        {
            var screen = await ui.ReadAsync(ct);
            if (OnMainScreen(screen)) return true;
            var next = onwards.Select(label => screen.FirstOrDefault(n => n.Label.Equals(label, StringComparison.OrdinalIgnoreCase)))
                .FirstOrDefault(n => n != null);
            if (next != null) await ui.TapAsync(next, ct);
            else if (screen.Any(n => n.Description == "Back")) await ui.BackAsync(ct);
            else await Task.Delay(TimeSpan.FromSeconds(2), ct);
        }
        return false;
    }

    /// <summary>Presses Back until the screen is the one wanted (at most a few times).</summary>
    static async Task BackUntilAsync(UiDriver ui, Func<IReadOnlyList<UiNode>, bool> there, CancellationToken ct)
    {
        for (int i = 0; i < 4 && !there(await ui.ReadAsync(ct)); i++) await ui.BackAsync(ct);
    }

    static async Task<bool> OpenSettingsAsync(UiDriver ui, CancellationToken ct) =>
        await ui.PressAsync("More", ct) && await ui.PressAsync("Settings", ct);

    /// <summary>Ticks an app in Aurora's Blacklist manager, unless it is ticked already.</summary>
    static async Task<bool> KeepAsync(UiDriver ui, string app, CancellationToken ct)
    {
        if (!(await ui.PressAsync("More", ct) && await ui.PressAsync("Blacklist manager", ct))) return false;
        // The list fills in a moment after the screen opens.
        IReadOnlyList<UiNode> screen = [];
        UiNode? row = null;
        for (int i = 0; i < 6 && row == null; i++)
        {
            if (i > 0) await Task.Delay(TimeSpan.FromSeconds(1.5), ct);
            screen = await ui.ReadAsync(ct);
            row = screen.FirstOrDefault(n => n.Text == app);
        }
        if (row == null)
        {
            await BackUntilAsync(ui, OnMainScreen, ct);
            return false;
        }
        var box = screen.Where(n => n.Checkable && n.CenterY >= row.Top - 40 && n.CenterY <= row.Bottom + 60)
            .OrderBy(n => Math.Abs(n.CenterY - row.CenterY)).FirstOrDefault();
        // Without a readable tick box its state is unknown: a press could untick it, so leave it to the person.
        if (box != null && !box.Checked) await ui.TapAsync(row, ct);
        await BackUntilAsync(ui, OnMainScreen, ct);
        return box != null;
    }
}

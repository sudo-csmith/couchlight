namespace Couchlight.Setup.Core;

/// <summary>How much the setup changes. Each preset includes everything of the ones below it.</summary>
public enum Preset { Light = 1, Max = 2, Everything = 3 }

public enum ItemKind
{
    /// <summary>Installs Couchlight and makes it the home screen.</summary>
    HomeScreen,
    /// <summary>Installs Kodi 21 if needed and sets up its player look.</summary>
    Kodi,
    /// <summary>Installs Aurora Store.</summary>
    Aurora,
    /// <summary>Installs Shizuku so Aurora can update apps without asking.</summary>
    HandsFreeUpdates,
    /// <summary>Only switches packages off and/or changes settings.</summary>
    Changes,
}

/// <summary>One Android setting, e.g. ("secure", "screensaver_enabled", "0").</summary>
public sealed record SettingChange(string Namespace, string Key, string Value)
{
    public string Id => $"{Namespace}/{Key}";
}

/// <summary>One line on the plan screen.</summary>
public sealed record PlanItem(
    string Id,
    string Group,
    string Title,
    string Does,
    string MayBreak,
    ItemKind Kind,
    Preset Preset,
    IReadOnlyList<string> Packages,
    IReadOnlyList<SettingChange> Settings,
    string? Needs = null);

/// <summary>Everything Couchlight Setup can do, and the three presets.</summary>
public static class Catalog
{
    public const string LauncherPackage = "io.github.sudocsmith.couchlight";
    public const string LauncherActivity = LauncherPackage + "/.MainActivity";
    public const string KodiPackage = "org.xbmc.kodi";
    public const string AuroraPackage = "com.aurora.store";
    public const string ShizukuPackage = "moe.shizuku.privileged.api";
    public const string StockLauncher = "com.google.android.tvlauncher";

    const string Home = "Home screen and apps";
    const string Screen = "Screen";
    const string Privacy = "Privacy";
    const string Nvidia = "NVIDIA extras";
    const string Google = "Google services";
    const string Network = "Network";

    static PlanItem Off(string id, string group, string title, string does, string mayBreak, Preset preset, params string[] packages) =>
        new(id, group, title, does, mayBreak, ItemKind.Changes, preset, packages, []);

    public static IReadOnlyList<PlanItem> Items { get; } =
    [
        new("home", Home, "Couchlight home screen",
            "Installs Couchlight and makes it the home screen: your apps, Continue watching and your Kodi library in one place.",
            "Google's own home screen is switched off.",
            ItemKind.HomeScreen, Preset.Light, [StockLauncher], []),
        new("kodi", Home, "Kodi with the Couchlight player",
            "Installs Kodi 21 if it's missing, adds Couchlight's player look and settings, and links Kodi to the home screen.",
            "Changes Kodi's look and switches on its web server (with a random password). Your library and files aren't touched.",
            ItemKind.Kodi, Preset.Light, [], []),
        new("aurora", Home, "Aurora Store",
            "Installs Aurora Store, an open-source app store that gets apps from Google Play without a Google account.",
            "Unofficial: not made or endorsed by Google. Apps you already have are not affected.",
            ItemKind.Aurora, Preset.Max, [], []),
        new("handsfree", Home, "Hands-free app updates",
            "Installs Shizuku so Aurora can install app updates by itself, overnight. Couchlight starts Shizuku again after each restart.",
            "Network debugging must stay on, with Couchlight always allowed to use it. Other devices at home can then ask " +
            "the TV for access: only press OK on requests you started.",
            ItemKind.HandsFreeUpdates, Preset.Everything, [], [], Needs: "aurora"),

        Off("recommendations", Home, "Recommendation rows",
            "Switches off the service that fills Google's home screen with suggested shows.",
            "Nothing, once Couchlight is your home screen.",
            Preset.Light, "com.google.android.tvrecommendations"),
        new("ambient", Screen, "Google's photo screensaver",
            "Switches off the ambient screensaver, which downloads photos and shows them when the TV is idle; a plain one is used instead.",
            "No photo screensaver.",
            ItemKind.Changes, Preset.Light, ["com.google.android.backdrop"],
            [new("secure", "screensaver_components", "com.android.dreams.basic/com.android.dreams.basic.Colors")]),
        new("no-screensaver", Screen, "No screensaver",
            "The TV simply goes to sleep on its own timer, without a screensaver first.",
            "No screensaver at all while idle.",
            ItemKind.Changes, Preset.Max, [],
            [new("secure", "screensaver_enabled", "0"), new("secure", "screensaver_activate_on_sleep", "0")]),
        new("instant-switch", Screen, "Instant app switching",
            "Switches between apps at once, without the slide animation, so leaving a video is a clean cut.",
            "No transition animations between apps.",
            ItemKind.Changes, Preset.Max, [], [new("global", "transition_animation_scale", "0")]),

        Off("telemetry", Privacy, "Usage statistics and feedback",
            "Switches off NVIDIA's usage statistics and the NVIDIA and Google feedback apps.",
            "Sending feedback to NVIDIA or Google from the TV.",
            Preset.Light, "com.nvidia.stats", "com.nvidia.feedback", "com.google.android.feedback"),
        new("internet-check", Privacy, "Android's internet check",
            "Stops Android contacting Google every few minutes to test the connection. Takes effect after the next restart.",
            "Sign-in pages of hotel and public Wi-Fi are no longer detected.",
            ItemKind.Changes, Preset.Everything, [], [new("global", "captive_portal_mode", "0")]),

        Off("nvidia-setup", Nvidia, "Setup and registration leftovers",
            "Switches off NVIDIA's welcome, registration and customisation apps and the automatic install of partner apps.",
            "Nothing after the TV's first setup.",
            Preset.Max, "com.nvidia.shield.welcome", "com.nvidia.shield.registration", "com.nvidia.shield.nvcustomize",
            "android.autoinstalls.config.nvidia", "com.google.android.partnersetup", "com.google.android.onetimeinitializer"),
        Off("nvidia-tools", Nvidia, "Factory and diagnostic tools",
            "Switches off NVIDIA's factory tests, diagnostics, profiler and developer tools.",
            "Diagnostics NVIDIA support might ask you to run.",
            Preset.Max, "com.nvidia.factory", "com.nvidia.factorybundling", "com.nvidia.factorysyschecker", "com.nvidia.diagtools",
            "com.nvidia.developerwidget", "com.nvidia.inputviewer", "com.nvidia.tegraprofiler.security", "com.nvidia.benchmarkblocker"),
        Off("nvidia-messages", Nvidia, "NVIDIA messages and beta program",
            "Switches off NVIDIA's announcements and the beta-update program.",
            "NVIDIA announcements and joining beta updates.",
            Preset.Max, "com.nvidia.app.messaging", "com.nvidia.shield.beta", "com.nvidia.shieldbeta"),
        Off("games", Nvidia, "Games hub and game streaming",
            "Switches off NVIDIA's games hub and its game-streaming service.",
            "NVIDIA's games hub and streaming games to the TV.",
            Preset.Everything, "com.nvidia.tegrazone3", "com.nvidia.nvgamecast"),
        Off("controllers", Nvidia, "Game controller helpers",
            "Switches off the helpers for pairing and mapping game controllers.",
            "Pairing new game controllers and remapping their buttons.",
            Preset.Everything, "com.nvidia.ControllerMapper", "com.nvidia.blakepairing", "com.nvidia.bluetooth.ps3usbpairer"),
        Off("remote-finder", Nvidia, "Find my remote",
            "Switches off the service that makes the remote beep so you can find it.",
            "Finding a lost remote by making it beep.",
            Preset.Everything, "com.nvidia.remotelocator"),
        Off("accessories", Nvidia, "Accessory updates",
            "Switches off battery warnings and firmware updates for the remote and controllers.",
            "Battery warnings and firmware updates for the remote and controllers.",
            Preset.Everything, "com.nvidia.shieldtech.accessoryui"),
        Off("nvidia-shortcuts", Nvidia, "NVIDIA app shortcuts",
            "Switches off NVIDIA's app selector and shortcut helpers.",
            "Customising what some remote buttons open (not fully known).",
            Preset.Everything, "com.nvidia.shield.ask", "com.nvidia.shield.appselector"),
        Off("nvidia-updates", Nvidia, "NVIDIA system updates",
            "Switches off NVIDIA's system updater.",
            "No more system updates, including security fixes. Re-enable it to update.",
            Preset.Everything, "com.nvidia.ota", "com.nvidia.NvCPLUpdater"),

        Off("live-tv", Google, "Live TV",
            "Switches off Google's Live Channels app for antennas and tuners.",
            "Watching TV from an antenna or tuner app on the Shield.",
            Preset.Max, "com.google.android.tv"),
        Off("gallery-print", Google, "Gallery and printing",
            "Switches off the photo gallery and the printing service.",
            "Viewing photos in the gallery app and printing.",
            Preset.Max, "com.android.gallery3d", "com.android.printspooler"),
        Off("calendar", Google, "Calendar sync",
            "Switches off the calendar storage and Google calendar sync.",
            "Apps that read a calendar (rare on a TV).",
            Preset.Max, "com.android.providers.calendar", "com.google.android.syncadapters.calendar"),
        Off("assistant", Google, "Google Assistant and voice search",
            "Switches off Google Assistant, voice search and \"Ok Google\".",
            "The remote's microphone button and voice search.",
            Preset.Everything, "com.google.android.katniss", "com.google.android.speech.pumpkin",
            "com.android.hotwordenrollment.okgoogle", "com.android.hotwordenrollment.xgoogle", "com.nvidia.hotwordsetup"),
        Off("cast", Google, "Chromecast built-in",
            "Switches off casting from phones and computers.",
            "Casting to the TV from apps on your phone.",
            Preset.Everything, "com.google.android.apps.mediashell"),
        Off("smart-connect", Google, "Device connection helper",
            "Switches off Google's helper for connecting nearby devices.",
            "Setting up some devices from a phone (not fully known).",
            Preset.Everything, "com.google.android.apps.nbu.smartconnect.tv"),
        Off("talkback", Google, "TalkBack screen reader",
            "Switches off TalkBack.",
            "The screen reader. Keep it if anyone in your home needs it.",
            Preset.Everything, "com.google.android.marvin.talkback"),
        Off("google-play", Google, "Google Play Store and Play Services",
            "Switches off Google Play and Google's background services.",
            "Netflix and other apps that need Google stop working. Aurora Store still works.",
            Preset.Everything, "com.android.vending", "com.google.android.gms", "com.google.android.gsf"),

        Off("public-wifi", Network, "Public Wi-Fi sign-in",
            "Switches off the sign-in pages for hotel and public Wi-Fi.",
            "Joining Wi-Fi networks that need a sign-in page.",
            Preset.Everything, "com.android.captiveportallogin", "com.android.hotspot2.osulogin"),
        Off("vpn-dialogs", Network, "VPN prompts",
            "Switches off the dialog VPN apps use to ask for permission.",
            "Starting a VPN app.",
            Preset.Everything, "com.android.vpndialogs"),
    ];

    public static PlanItem Get(string id) => Items.First(i => i.Id == id);

    public static IReadOnlySet<string> PresetIds(Preset preset) =>
        Items.Where(i => i.Preset <= preset).Select(i => i.Id).ToHashSet();

    /// <summary>Every package the setup looks at: the ones it may switch off and the apps it installs.</summary>
    public static IReadOnlyList<string> TrackedPackages { get; } =
        Items.SelectMany(i => i.Packages)
            .Concat([LauncherPackage, KodiPackage, AuroraPackage, ShizukuPackage])
            .Distinct().ToList();

    public static IReadOnlyList<SettingChange> AllSettings { get; } =
        Items.SelectMany(i => i.Settings).DistinctBy(s => s.Id).ToList();

    /// <summary>Adds what the chosen items need (hands-free updates need Aurora).</summary>
    public static HashSet<string> WithNeeds(IEnumerable<string> ids)
    {
        var set = ids.ToHashSet();
        foreach (var id in set.ToList())
            if (Get(id).Needs is { } need) set.Add(need);
        return set;
    }
}

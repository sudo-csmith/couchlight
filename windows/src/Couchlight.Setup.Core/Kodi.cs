using System.Globalization;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Xml.Linq;

namespace Couchlight.Setup.Core;

/// <summary>The login of Kodi's web server, which Couchlight uses to talk to Kodi.</summary>
public sealed record KodiLogin(string User, string Password, int Port);

/// <summary>Kodi's settings file (userdata/guisettings.xml): flat &lt;setting id="..."&gt;value&lt;/setting&gt; entries.</summary>
public static class GuiSettings
{
    public static string? Get(string? xml, string id)
    {
        if (string.IsNullOrWhiteSpace(xml)) return null;
        return XDocument.Parse(xml).Root?.Elements("setting").FirstOrDefault(e => (string?)e.Attribute("id") == id)?.Value;
    }

    /// <summary>Sets the given settings, keeps every other one, creates the file if there was none.</summary>
    public static string Apply(string? xml, IReadOnlyDictionary<string, string> values)
    {
        var doc = string.IsNullOrWhiteSpace(xml)
            ? new XDocument(new XElement("settings", new XAttribute("version", "2")))
            : XDocument.Parse(xml);
        var root = doc.Root ?? throw new InvalidDataException("guisettings.xml has no root element");
        foreach (var (id, value) in values)
        {
            var setting = root.Elements("setting").FirstOrDefault(e => (string?)e.Attribute("id") == id);
            if (setting == null) root.Add(setting = new XElement("setting", new XAttribute("id", id)));
            setting.Attribute("default")?.Remove();
            setting.Value = value;
        }
        return doc.ToString();
    }
}

/// <summary>Kodi's advanced settings file: Couchlight needs resume points kept from the first second.</summary>
public static class AdvancedSettings
{
    public static string Merge(string? existing)
    {
        var doc = string.IsNullOrWhiteSpace(existing)
            ? new XDocument(new XElement("advancedsettings", new XAttribute("version", "1.0")))
            : XDocument.Parse(existing);
        var root = doc.Root ?? throw new InvalidDataException("advancedsettings.xml has no root element");
        var video = root.Element("video");
        if (video == null) root.Add(video = new XElement("video"));
        var ignore = video.Element("ignoresecondsatstart");
        if (ignore == null) video.Add(ignore = new XElement("ignoresecondsatstart"));
        ignore.Value = "1";
        return doc.ToString();
    }
}

/// <summary>Kodi's JSON-RPC interface over its web server, on the Shield.</summary>
public sealed class KodiRpc(HttpClient http, string host, KodiLogin login)
{
    public async Task<JsonNode?> CallAsync(string method, object? parameters = null, CancellationToken ct = default)
    {
        var body = new JsonObject { ["jsonrpc"] = "2.0", ["id"] = 1, ["method"] = method };
        if (parameters != null) body["params"] = JsonSerializer.SerializeToNode(parameters);
        using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{host}:{login.Port}/jsonrpc")
        {
            Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json"),
        };
        request.Headers.Authorization = new AuthenticationHeaderValue(
            "Basic", Convert.ToBase64String(Encoding.UTF8.GetBytes($"{login.User}:{login.Password}")));
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(TimeSpan.FromSeconds(15));
        using var response = await http.SendAsync(request, cts.Token);
        response.EnsureSuccessStatusCode();
        var reply = JsonNode.Parse(await response.Content.ReadAsStringAsync(cts.Token));
        if (reply?["error"] is JsonNode error) throw new InvalidOperationException($"Kodi said: {error["message"]}");
        return reply?["result"];
    }

    public async Task<bool> PingAsync(CancellationToken ct)
    {
        try
        {
            return (await CallAsync("JSONRPC.Ping", null, ct))?.GetValue<string>() == "pong";
        }
        catch (Exception e) when ((e is HttpRequestException or OperationCanceledException or InvalidOperationException or JsonException)
                                  && !ct.IsCancellationRequested)
        {
            return false;
        }
    }
}

/// <summary>Installs Kodi 21 if needed and sets up Couchlight's player look in it.</summary>
public static class KodiSetup
{
    public const string KodiHome = "/sdcard/Android/data/org.xbmc.kodi/files/.kodi";
    public const string SkinId = "skin.estuary.couchlight";
    const string Userdata = KodiHome + "/userdata";
    const string BackupDir = Userdata + "/couchlight-backup";

    /// <summary>
    /// What the setup adds to Kodi or changes in it, relative to Kodi's home folder. Whatever of it was
    /// already there is copied first; Undo puts those copies back and removes the rest (the player
    /// look also leaves its own settings in addon_data once Kodi has run with it).
    /// </summary>
    internal static readonly string[] Touched =
    [
        "userdata/guisettings.xml", "userdata/advancedsettings.xml", "userdata/keymaps/couchlight.xml",
        $"addons/{SkinId}", $"userdata/addon_data/{SkinId}",
    ];

    public static async Task<KodiLogin> RunAsync(SetupContext ctx, Backup backup, CancellationToken ct)
    {
        var adb = ctx.Adb;
        var version = await InstalledVersionAsync(adb, ct);
        if (version is { } v && Major(v) > 21)
            throw new SetupException($"Kodi {v} is installed. Couchlight's player look is made for Kodi 21, so Kodi was left as it is.");
        if (version == null || Major(version) < 21)
        {
            ctx.Log.Report(version == null ? "Downloading Kodi 21 from kodi.tv..." : $"Updating Kodi {version} to 21...");
            var apk = await ctx.Fetch(Pins.Kodi, ct);
            ctx.Log.Report("Installing Kodi...");
            await adb.InstallAsync(apk, ct);
            if (version == null)
            {
                backup.Record(new(JournalKind.AppInstalled, Catalog.KodiPackage));
                await ctx.SaveAsync(backup, ct);
            }
        }

        // Kodi asks for storage access on its first start; grant it so nobody has to answer on the TV.
        foreach (var permission in new[] { "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE" })
            await adb.ShellAsync($"pm grant {Catalog.KodiPackage} {permission}", ct);

        if (!await ExistsAsync(adb, Userdata, ct))
        {
            ctx.Log.Report("Starting Kodi once so it creates its folders (this can take a minute)...");
            await StartAsync(adb, ct);
            if (!await WaitForAsync(() => ExistsAsync(adb, Userdata, ct), TimeSpan.FromMinutes(3), ct))
                throw new SetupException("Kodi didn't finish its first start. Open Kodi once on the TV, then run the setup again.");
            await Task.Delay(TimeSpan.FromSeconds(15), ct);
        }

        ctx.Log.Report("Closing Kodi to change its settings...");
        await adb.ShellAsync($"am force-stop {Catalog.KodiPackage}", ct);

        if (!backup.Journal.Any(j => j.Kind == JournalKind.KodiConfigured))
        {
            var existed = new List<string>();
            await adb.ShellAsync($"rm -rf '{BackupDir}'", ct);     // a leftover from an earlier run is out of date
            foreach (var path in Touched)
                if (await ExistsAsync(adb, $"{KodiHome}/{path}", ct))
                {
                    var copy = $"{BackupDir}/{path}";
                    await adb.ShellAsync($"mkdir -p '{copy[..copy.LastIndexOf('/')]}' && cp -r '{KodiHome}/{path}' '{copy}'", ct);
                    existed.Add(path);
                }
            backup.Record(new(JournalKind.KodiConfigured, Catalog.KodiPackage, Detail: string.Join(",", existed)));
            await ctx.SaveAsync(backup, ct);
            ctx.Log.Report("Kodi's own settings files were backed up on the TV.");
        }

        ctx.Log.Report("Copying the Couchlight player look into Kodi...");
        await adb.ShellAsync($"mkdir -p {KodiHome}/addons {Userdata}/keymaps", ct);
        await adb.ShellAsync($"rm -rf {KodiHome}/addons/{SkinId}", ct);
        await adb.PushAsync(Path.Combine(ctx.PayloadDir, "kodi", SkinId), $"{KodiHome}/addons/", ct);
        await adb.PushAsync(Path.Combine(ctx.PayloadDir, "kodi", "keymaps", "couchlight.xml"), $"{Userdata}/keymaps/couchlight.xml", ct);
        var advanced = await ReadAsync(adb, $"{Userdata}/advancedsettings.xml", ct);
        await adb.WriteFileAsync($"{Userdata}/advancedsettings.xml", AdvancedSettings.Merge(advanced), ct);

        // Keep a web server login that is already in use (other remotes may rely on it); otherwise make one.
        var gui = await ReadAsync(adb, $"{Userdata}/guisettings.xml", ct);
        var login = ExistingLogin(gui) ?? new KodiLogin("kodi", NewPassword(), 8080);
        await adb.WriteFileAsync($"{Userdata}/guisettings.xml", GuiSettings.Apply(gui, new Dictionary<string, string>
        {
            ["services.webserver"] = "true",
            ["services.webserverauthentication"] = "true",
            ["services.webserverusername"] = login.User,
            ["services.webserverpassword"] = login.Password,
            ["services.webserverport"] = login.Port.ToString(CultureInfo.InvariantCulture),
        }), ct);

        ctx.Log.Report("Starting Kodi and switching it to the Couchlight player look...");
        await StartAsync(adb, ct);
        var rpc = ctx.KodiRpc(login);
        if (!await WaitForAsync(() => rpc.PingAsync(ct), TimeSpan.FromMinutes(2), ct))
            throw new SetupException("Kodi's web server didn't answer. Check that nothing else on the TV uses port " + login.Port + ".");
        await rpc.CallAsync("Addons.SetAddonEnabled", new { addonid = SkinId, enabled = true }, ct);
        var skin = (await rpc.CallAsync("Settings.GetSettingValue", new { setting = "lookandfeel.skin" }, ct))?["value"]?.GetValue<string>();
        if (skin != SkinId)
        {
            await rpc.CallAsync("Settings.SetSettingValue", new { setting = "lookandfeel.skin", value = SkinId }, ct);
            await Task.Delay(TimeSpan.FromSeconds(2.5), ct);
            // Kodi asks "Keep this skin?" with No selected: move to Yes and press it.
            await rpc.CallAsync("Input.Left", null, ct);
            await rpc.CallAsync("Input.Select", null, ct);
            await Task.Delay(TimeSpan.FromSeconds(3), ct);
            skin = (await rpc.CallAsync("Settings.GetSettingValue", new { setting = "lookandfeel.skin" }, ct))?["value"]?.GetValue<string>();
            if (skin != SkinId) throw new SetupException("Kodi didn't keep the Couchlight player look.");
        }

        // The look creates its own settings on its first start; a clean restart makes Kodi load them.
        ctx.Log.Report("Restarting Kodi once to finish...");
        await rpc.CallAsync("Application.Quit", null, ct);
        await WaitForAsync(async () => string.IsNullOrWhiteSpace(await adb.ShellAsync($"pidof {Catalog.KodiPackage}", ct)),
            TimeSpan.FromSeconds(30), ct);
        await StartAsync(adb, ct);
        await WaitForAsync(() => rpc.PingAsync(ct), TimeSpan.FromMinutes(2), ct);
        return login;
    }

    /// <summary>Puts Kodi's own files back as they were and removes the Couchlight player look.</summary>
    public static async Task UndoAsync(IAdb adb, JournalEntry entry, CancellationToken ct)
    {
        await adb.ShellAsync($"am force-stop {Catalog.KodiPackage}", ct);
        var existed = (entry.Detail ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries);
        foreach (var path in Touched)
        {
            var target = $"{KodiHome}/{path}";
            await adb.ShellAsync(existed.Contains(path)
                ? $"rm -rf '{target}' && cp -r '{BackupDir}/{path}' '{target}'"
                : $"rm -rf '{target}'", ct);
        }
        await adb.ShellAsync($"rm -rf '{BackupDir}'", ct);
    }

    public static KodiLogin? ExistingLogin(string? gui)
    {
        if (GuiSettings.Get(gui, "services.webserver") != "true") return null;
        var password = GuiSettings.Get(gui, "services.webserverpassword");
        if (string.IsNullOrEmpty(password)) return null;
        var user = GuiSettings.Get(gui, "services.webserverusername");
        var port = int.TryParse(GuiSettings.Get(gui, "services.webserverport"), out var p) ? p : 8080;
        return new KodiLogin(string.IsNullOrEmpty(user) ? "kodi" : user, password, port);
    }

    public static string NewPassword()
    {
        const string alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        return string.Concat(Enumerable.Range(0, 20).Select(_ => alphabet[RandomNumberGenerator.GetInt32(alphabet.Length)]));
    }

    public static int Major(string version) =>
        int.TryParse(version.Split('.')[0], NumberStyles.Integer, CultureInfo.InvariantCulture, out var m) ? m : 0;

    static async Task<string?> InstalledVersionAsync(IAdb adb, CancellationToken ct)
    {
        var dump = await adb.ShellAsync($"dumpsys package {Catalog.KodiPackage} | grep -m1 versionName", ct);
        var at = dump.IndexOf("versionName=", StringComparison.Ordinal);
        return at < 0 ? null : dump[(at + "versionName=".Length)..].Trim();
    }

    static async Task StartAsync(IAdb adb, CancellationToken ct)
    {
        await Tv.WakeAsync(adb, ct);     // started on a sleeping TV, Kodi waits for the screen and its web server never comes up
        await adb.ShellAsync($"monkey -p {Catalog.KodiPackage} -c android.intent.category.LAUNCHER 1", ct);
    }

    static async Task<bool> ExistsAsync(IAdb adb, string path, CancellationToken ct) =>
        (await adb.ShellAsync($"[ -e '{path}' ] && echo yes", ct)).Trim() == "yes";

    static async Task<string?> ReadAsync(IAdb adb, string path, CancellationToken ct) =>
        await ExistsAsync(adb, path, ct) ? await adb.ShellAsync($"cat '{path}'", ct) : null;

    static async Task<bool> WaitForAsync(Func<Task<bool>> condition, TimeSpan limit, CancellationToken ct)
    {
        var end = DateTime.UtcNow + limit;
        while (DateTime.UtcNow < end)
        {
            if (await condition()) return true;
            await Task.Delay(TimeSpan.FromSeconds(2), ct);
        }
        return false;
    }
}

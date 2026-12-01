using System.Net;
using System.Security.Cryptography;
using Couchlight.Setup.Core;

namespace Couchlight.Setup.Tests;

public class CatalogTests
{
    [Fact]
    public void Ids_are_unique_and_every_item_is_explained()
    {
        Assert.Equal(Catalog.Items.Count, Catalog.Items.Select(i => i.Id).Distinct().Count());
        foreach (var item in Catalog.Items)
        {
            Assert.False(string.IsNullOrWhiteSpace(item.Title), item.Id);
            Assert.False(string.IsNullOrWhiteSpace(item.Does), item.Id);
            Assert.False(string.IsNullOrWhiteSpace(item.MayBreak), item.Id);
        }
    }

    [Fact]
    public void Presets_build_on_each_other()
    {
        var light = Catalog.PresetIds(Preset.Light);
        var max = Catalog.PresetIds(Preset.Max);
        var everything = Catalog.PresetIds(Preset.Everything);
        Assert.True(light.IsSubsetOf(max));
        Assert.True(max.IsSubsetOf(everything));
        Assert.Equal(Catalog.Items.Count, everything.Count);
        Assert.Contains("home", light);
        Assert.Contains("kodi", light);
        Assert.DoesNotContain("aurora", light);
        Assert.DoesNotContain("google-play", max);
        Assert.DoesNotContain("nvidia-updates", max);
        Assert.DoesNotContain("handsfree", max);     // needs Network debugging left on: only by choice
    }

    [Fact]
    public void No_package_belongs_to_two_items_and_needs_are_met()
    {
        var packages = Catalog.Items.SelectMany(i => i.Packages).ToList();
        Assert.Equal(packages.Count, packages.Distinct().Count());
        foreach (var item in Catalog.Items.Where(i => i.Needs != null))
            Assert.True(Catalog.Get(item.Needs!).Preset <= item.Preset, item.Id);
        Assert.Contains("aurora", Catalog.WithNeeds(["handsfree"]));
    }

    [Fact]
    public void The_readme_lists_every_change_and_its_manual_command()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir != null && !(File.Exists(Path.Combine(dir.FullName, "README.md")) && Directory.Exists(Path.Combine(dir.FullName, "windows"))))
            dir = dir.Parent;
        Assert.NotNull(dir);
        var readme = File.ReadAllText(Path.Combine(dir.FullName, "README.md"));
        foreach (var item in Catalog.Items.Where(i => i.Kind == ItemKind.Changes))
        {
            Assert.Contains($"| {item.Title} | {item.Preset} |", readme);
            foreach (var p in item.Packages) Assert.Contains($"pm disable-user --user 0 {p}", readme);
            foreach (var s in item.Settings) Assert.Contains($"settings put {s.Namespace} {s.Key} {s.Value}", readme);
        }
    }
}

public class StateReaderTests
{
    [Fact]
    public void Packages_are_classified()
    {
        var all = new HashSet<string> { "a", "b", "c" };
        var installed = new HashSet<string> { "a", "b" };
        var disabled = new HashSet<string> { "b" };
        Assert.Equal(PackageStatus.Enabled, StateReader.Classify("a", all, installed, disabled));
        Assert.Equal(PackageStatus.Disabled, StateReader.Classify("b", all, installed, disabled));
        Assert.Equal(PackageStatus.NotInstalled, StateReader.Classify("c", all, installed, disabled));
        Assert.Equal(PackageStatus.Missing, StateReader.Classify("d", all, installed, disabled));
    }

    [Fact]
    public void Output_is_parsed()
    {
        Assert.Equal(["x.y", "z"], StateReader.ParsePackageList("package:x.y\r\npackage:z\n\n").Order());
        Assert.Null(StateReader.ParseSetting("null\n"));
        Assert.Null(StateReader.ParseSetting(""));
        Assert.Equal("0", StateReader.ParseSetting("0\n"));
        Assert.Equal("com.a/.Main", StateReader.ParseHome("priority=0 preferredOrder=0\ncom.a/.Main\n"));
    }
}

public class DownloadTests
{
    [Fact]
    public void Only_the_exact_file_passes()
    {
        var path = Path.GetTempFileName();
        try
        {
            File.WriteAllBytes(path, [1, 2, 3, 4]);
            var hash = Convert.ToHexStringLower(SHA256.HashData([1, 2, 3, 4]));
            var good = new PinnedDownload("t", "1", "https://example.invalid/t", "t", 4, hash, null, "MIT", "");
            Assert.True(Downloader.Verify(path, good, out _));
            Assert.False(Downloader.Verify(path, good with { Size = 5 }, out var why1));
            Assert.Contains("size", why1);
            Assert.False(Downloader.Verify(path, good with { Sha256 = new string('0', 64) }, out var why2));
            Assert.Contains("SHA-256", why2);
        }
        finally
        {
            File.Delete(path);
        }
    }

    [Fact]
    public void The_signer_of_an_apk_is_read_from_its_signing_block()
    {
        var certificate = "a pretend DER certificate"u8.ToArray();
        var apk = FakeApk(certificate);
        var expected = Convert.ToHexStringLower(SHA256.HashData(certificate));
        Assert.Equal([expected], ApkSignature.SignerCertSha256(new MemoryStream(apk)));
    }

    [Fact]
    public void A_file_without_a_signing_block_is_refused()
    {
        var zipWithoutBlock = new byte[100].Concat(Eocd(centralDirectory: 100)).ToArray();
        Assert.Throws<InvalidDataException>(() => ApkSignature.SignerCertSha256(new MemoryStream(zipWithoutBlock)));
    }

    /// <summary>Local data, an APK Signing Block with one v2 signer, a dummy central directory and the end record.</summary>
    static byte[] FakeApk(byte[] certificate)
    {
        static byte[] Lp(byte[] b) => BitConverter.GetBytes(b.Length).Concat(b).ToArray();
        var signedData = Lp([]).Concat(Lp(Lp(certificate))).Concat(Lp([])).ToArray();
        var signer = Lp(signedData).Concat(Lp([])).Concat(Lp([9, 9])).ToArray();
        var value = Lp(Lp(signer));
        var pair = BitConverter.GetBytes((long)(4 + value.Length)).Concat(BitConverter.GetBytes(0x7109871a)).Concat(value).ToArray();
        long size = pair.Length + 8 + 16;
        var block = BitConverter.GetBytes(size).Concat(pair).Concat(BitConverter.GetBytes(size)).Concat("APK Sig Block 42"u8.ToArray()).ToArray();
        var local = new byte[64];
        var centralDirectory = new byte[46];
        return local.Concat(block).Concat(centralDirectory).Concat(Eocd(local.Length + block.Length)).ToArray();
    }

    static byte[] Eocd(int centralDirectory)
    {
        var eocd = new byte[22];
        BitConverter.GetBytes(0x06054b50).CopyTo(eocd, 0);
        BitConverter.GetBytes(46).CopyTo(eocd, 12);
        BitConverter.GetBytes(centralDirectory).CopyTo(eocd, 16);
        return eocd;
    }
}

public class KodiFileTests
{
    const string Gui = """
        <settings version="2">
            <setting id="services.webserver" default="true">false</setting>
            <setting id="lookandfeel.skin">skin.estuary</setting>
        </settings>
        """;

    [Fact]
    public void Settings_are_changed_and_everything_else_is_kept()
    {
        var result = GuiSettings.Apply(Gui, new Dictionary<string, string> { ["services.webserver"] = "true", ["services.webserverport"] = "8080" });
        Assert.Equal("true", GuiSettings.Get(result, "services.webserver"));
        Assert.Equal("8080", GuiSettings.Get(result, "services.webserverport"));
        Assert.Equal("skin.estuary", GuiSettings.Get(result, "lookandfeel.skin"));
        Assert.DoesNotContain("default=", result);
    }

    [Fact]
    public void A_missing_settings_file_is_created()
    {
        var result = GuiSettings.Apply(null, new Dictionary<string, string> { ["services.webserver"] = "true" });
        Assert.Contains("<settings version=\"2\">", result);
        Assert.Equal("true", GuiSettings.Get(result, "services.webserver"));
    }

    [Fact]
    public void A_web_server_login_already_in_use_is_kept()
    {
        Assert.Null(KodiSetup.ExistingLogin(Gui));
        var on = GuiSettings.Apply(Gui, new Dictionary<string, string>
        {
            ["services.webserver"] = "true", ["services.webserverpassword"] = "secret-of-the-owner", ["services.webserverport"] = "8081",
        });
        Assert.Equal(new KodiLogin("kodi", "secret-of-the-owner", 8081), KodiSetup.ExistingLogin(on));
    }

    [Fact]
    public void Advanced_settings_are_merged()
    {
        var merged = AdvancedSettings.Merge("<advancedsettings><video><playcountminimumpercent>90</playcountminimumpercent></video></advancedsettings>");
        Assert.Contains("<ignoresecondsatstart>1</ignoresecondsatstart>", merged);
        Assert.Contains("<playcountminimumpercent>90</playcountminimumpercent>", merged);
        Assert.Contains("<ignoresecondsatstart>1</ignoresecondsatstart>", AdvancedSettings.Merge(null));
    }

    [Fact]
    public async Task Undo_restores_what_was_there_and_removes_what_the_setup_added()
    {
        var tv = new RecordingAdb();
        await KodiSetup.UndoAsync(tv, new JournalEntry(JournalKind.KodiConfigured, Catalog.KodiPackage,
            Detail: "userdata/guisettings.xml,userdata/advancedsettings.xml"), CancellationToken.None);
        const string home = KodiSetup.KodiHome, backup = home + "/userdata/couchlight-backup";
        Assert.Equal($"am force-stop {Catalog.KodiPackage}", tv.Commands[0]);
        Assert.Contains($"rm -rf '{home}/userdata/guisettings.xml' && cp -r '{backup}/userdata/guisettings.xml' '{home}/userdata/guisettings.xml'", tv.Commands);
        Assert.Contains($"rm -rf '{home}/userdata/keymaps/couchlight.xml'", tv.Commands);
        Assert.Contains($"rm -rf '{home}/addons/{KodiSetup.SkinId}'", tv.Commands);
        Assert.Contains($"rm -rf '{home}/userdata/addon_data/{KodiSetup.SkinId}'", tv.Commands);
        Assert.Equal($"rm -rf '{backup}'", tv.Commands[^1]);
    }

    sealed class RecordingAdb : IAdb
    {
        public List<string> Commands { get; } = [];
        public Task<string> ShellAsync(string command, CancellationToken ct = default) { Commands.Add(command); return Task.FromResult(""); }
        public Task InstallAsync(string apkPath, CancellationToken ct = default) => throw new NotSupportedException();
        public Task PushAsync(string localPath, string remotePath, CancellationToken ct = default) => throw new NotSupportedException();
        public Task WriteFileAsync(string remotePath, string content, CancellationToken ct = default) => throw new NotSupportedException();
    }

    [Fact]
    public void Versions_and_passwords()
    {
        Assert.Equal(21, KodiSetup.Major("21.2.0"));
        Assert.Equal(0, KodiSetup.Major("weird"));
        var password = KodiSetup.NewPassword();
        Assert.Equal(20, password.Length);
        Assert.DoesNotContain(password, c => "0O1lI".Contains(c));
        Assert.NotEqual(password, KodiSetup.NewPassword());
    }
}

public class ScreenAndNetworkTests
{
    [Theory]
    [InlineData("adb.exe: device '192.0.2.7:5555' not found", true)]
    [InlineData("adb: device '192.0.2.7:5555' not found\n", true)]
    [InlineData("error: device '192.0.2.7:5555' not found", true)]
    [InlineData("adb.exe: no devices/emulators found", true)]
    [InlineData("package:org.example.app\n", false)]
    [InlineData("Success\n", false)]
    public void A_lost_adb_connection_is_recognised(string answer, bool lost) =>
        Assert.Equal(lost, AdbProcess.NotConnected(answer));

    [Fact]
    public void A_uiautomator_dump_is_read()
    {
        const string xml = """
            UI hierchary dumped to: /sdcard/x.xml<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation="0">
            <node text="Kodi" content-desc="" checkable="false" checked="false" bounds="[100,800][300,900]" />
            <node text="" content-desc="More" checkable="false" checked="false" bounds="[1840,40][1888,88]" />
            <node text="" content-desc="" checkable="true" checked="true" bounds="[1800,820][1860,880]" />
            </hierarchy>
            """;
        var nodes = UiDump.Parse(xml);
        Assert.Equal(3, nodes.Count);
        Assert.Equal((200, 850), (nodes[0].CenterX, nodes[0].CenterY));
        Assert.Equal("More", nodes[1].Label);
        Assert.True(nodes[2] is { Checkable: true, Checked: true });
        Assert.Empty(UiDump.Parse("ERROR: could not get idle state."));
    }

    [Fact]
    public void Only_small_private_networks_are_checked()
    {
        var neighbours = Discovery.Neighbours(IPAddress.Parse("192.168.1.10"), IPAddress.Parse("255.255.255.0"));
        Assert.Equal(253, neighbours.Count);
        Assert.DoesNotContain(IPAddress.Parse("192.168.1.10"), neighbours);
        Assert.Contains(IPAddress.Parse("192.168.1.1"), neighbours);
        Assert.Empty(Discovery.Neighbours(IPAddress.Parse("10.0.5.5"), IPAddress.Parse("255.255.0.0")));
        Assert.Empty(Discovery.Neighbours(IPAddress.Parse("8.8.8.8"), IPAddress.Parse("255.255.255.0")));
    }
}

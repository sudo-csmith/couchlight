using System.Text.Json;
using System.Text.Json.Serialization;

namespace Couchlight.Setup.Core;

public enum JournalKind
{
    /// <summary>A package was switched off (Target = package).</summary>
    PackageDisabled,
    /// <summary>A setting was changed (Target = "namespace/key", Before = its value then).</summary>
    SettingChanged,
    /// <summary>An app was installed that wasn't there before (Target = package).</summary>
    AppInstalled,
    /// <summary>The home app was changed (Before = the old one).</summary>
    HomeChanged,
    /// <summary>Couchlight was allowed to draw over other apps (Before = the old mode).</summary>
    OverlayAllowed,
    /// <summary>Kodi was set up (Detail = which of Kodi's files existed before, comma-separated).</summary>
    KodiConfigured,
}

public sealed record JournalEntry(JournalKind Kind, string Target, string? Before = null, string? Detail = null);

/// <summary>
/// What the TV was like before Couchlight Setup first changed it, and everything it changed since.
/// Kept on the TV itself (only adb can read that folder), never on the PC. The first run writes
/// <see cref="Original"/>; later runs never overwrite it, they only add to <see cref="Journal"/>.
/// </summary>
public sealed class Backup
{
    public int Version { get; set; } = 1;
    public DateTime CreatedUtc { get; set; }
    public DeviceState Original { get; set; } = new();
    public List<JournalEntry> Journal { get; set; } = [];

    /// <summary>The items of the last plan applied, for Re-apply.</summary>
    public List<string> Plan { get; set; } = [];

    public void Record(JournalEntry entry)
    {
        if (!Journal.Contains(entry)) Journal.Add(entry);
    }
}

public static class BackupStore
{
    public const string Folder = "/data/local/tmp/couchlight-setup";
    public const string FilePath = Folder + "/backup.json";

    internal static readonly JsonSerializerOptions Json = new()
    {
        WriteIndented = true,
        Converters = { new JsonStringEnumConverter() },
    };

    public static async Task<Backup?> LoadAsync(IAdb adb, CancellationToken ct)
    {
        var text = await adb.ShellAsync($"cat {FilePath} 2>/dev/null", ct);
        if (string.IsNullOrWhiteSpace(text) || !text.TrimStart().StartsWith('{')) return null;
        return JsonSerializer.Deserialize<Backup>(text, Json);
    }

    public static async Task SaveAsync(IAdb adb, Backup backup, CancellationToken ct)
    {
        await adb.ShellAsync($"mkdir -p {Folder}", ct);
        await adb.WriteFileAsync(FilePath + ".new", JsonSerializer.Serialize(backup, Json), ct);
        await adb.ShellAsync($"mv {FilePath}.new {FilePath}", ct);
    }

    public static Task DeleteAsync(IAdb adb, CancellationToken ct) => adb.ShellAsync($"rm -rf {Folder}", ct);
}

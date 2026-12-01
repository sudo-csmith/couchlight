using System.Security.Cryptography;

namespace Couchlight.Setup.Core;

/// <summary>
/// One file fetched from its official source at run time, never bundled. Its size and SHA-256 are
/// fixed here; an APK must also be signed by the expected key (SHA-256 of its signing certificate).
/// </summary>
public sealed record PinnedDownload(
    string Name,
    string Version,
    string Url,
    string FileName,
    long Size,
    string Sha256,
    string? ApkCertSha256,
    string License,
    string LicenseUrl);

public static class Pins
{
    /// <summary>Google's adb tools. Terms: https://developer.android.com/studio/terms</summary>
    public static readonly PinnedDownload PlatformTools = new(
        "Android SDK Platform-Tools", "37.0.3",
        "https://dl.google.com/android/repository/platform-tools_r37.0.3-win.zip",
        "platform-tools_r37.0.3-win.zip", 8188601,
        "89d108360a3bf2924d3bea837239edaccc22fd6ff5befd3787c4348a9fe4f09d", null,
        "Android Software Development Kit License Agreement", "https://developer.android.com/studio/terms");

    public static readonly PinnedDownload Aurora = new(
        "Aurora Store", "4.8.4",
        "https://auroraoss.com/downloads/AuroraStore/Release/AuroraStore-4.8.4.apk",
        "AuroraStore-4.8.4.apk", 9362660,
        "8a1ed9aa09631290da91cb793e0517b0f20dc70239ac94ae6682cd94f91a4bad",
        "4c626157ad02bda3401a7263555f68a79663fc3e13a4d4369a12570941aa280f",
        "GPL-3.0-or-later", "https://gitlab.com/AuroraOSS/AuroraStore/-/blob/master/LICENSE");

    public static readonly PinnedDownload Kodi = new(
        "Kodi", "21.3",
        "https://mirrors.kodi.tv/releases/android/arm64-v8a/kodi-21.3-Omega-arm64-v8a.apk",
        "kodi-21.3-Omega-arm64-v8a.apk", 68167494,
        "34e7526705a038fa12f70161d0c1cc38f10deb0fee305b46fbd46ff015d05b44",
        "f517b44b5db5e62a6c1ec55ba47526db7de0d61f6ba26a7987520e293499b8d5",
        "GPL-2.0-or-later", "https://github.com/xbmc/xbmc/blob/master/LICENSE.md");

    public static readonly PinnedDownload Shizuku = new(
        "Shizuku", "13.6.0",
        "https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk",
        "shizuku-v13.6.0.apk", 2571773,
        "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f",
        "268b5590e868fb08bae7e0ac413564cd1ff88f5ccff74af9dbd0dc918e30db30",
        "Apache-2.0", "https://github.com/RikkaApps/Shizuku/blob/master/LICENSE");
}

/// <summary>Downloads pinned files into a cache folder and refuses anything that doesn't match.</summary>
public sealed class Downloader(HttpClient http, string cacheDir)
{
    public async Task<string> GetAsync(PinnedDownload pin, IProgress<double>? progress, CancellationToken ct)
    {
        Directory.CreateDirectory(cacheDir);
        var path = Path.Combine(cacheDir, pin.FileName);
        if (File.Exists(path) && Verify(path, pin, out _)) return path;

        var part = path + ".part";
        using (var response = await http.GetAsync(pin.Url, HttpCompletionOption.ResponseHeadersRead, ct))
        {
            response.EnsureSuccessStatusCode();
            await using var source = await response.Content.ReadAsStreamAsync(ct);
            await using var target = File.Create(part);
            var buffer = new byte[81920];
            long done = 0;
            int n;
            while ((n = await source.ReadAsync(buffer, ct)) > 0)
            {
                await target.WriteAsync(buffer.AsMemory(0, n), ct);
                done += n;
                if (done > pin.Size) throw new InvalidDataException($"{pin.Name}: the download is larger than expected");
                progress?.Report((double)done / pin.Size);
            }
        }
        if (!Verify(part, pin, out var why))
        {
            File.Delete(part);
            throw new InvalidDataException($"{pin.Name} {pin.Version} failed its check ({why}); nothing was installed.");
        }
        File.Move(part, path, overwrite: true);
        return path;
    }

    public static bool Verify(string path, PinnedDownload pin, out string why)
    {
        var length = new FileInfo(path).Length;
        if (length != pin.Size)
        {
            why = $"size {length} instead of {pin.Size}";
            return false;
        }
        using var file = File.OpenRead(path);
        if (Convert.ToHexStringLower(SHA256.HashData(file)) != pin.Sha256)
        {
            why = "SHA-256 does not match";
            return false;
        }
        if (pin.ApkCertSha256 != null)
        {
            file.Position = 0;
            if (!ApkSignature.SignerCertSha256(file).Contains(pin.ApkCertSha256))
            {
                why = "not signed by the expected key";
                return false;
            }
        }
        why = "";
        return true;
    }
}

/// <summary>
/// Reads who signed an APK: the SHA-256 of each signer's certificate in its v3 or v2 signature
/// block. This only identifies the signer; Android itself checks the signature when installing.
/// </summary>
public static class ApkSignature
{
    const uint V2 = 0x7109871a;
    const uint V3 = 0xf05368c0;
    static readonly byte[] Magic = "APK Sig Block 42"u8.ToArray();

    public static IReadOnlyList<string> SignerCertSha256(Stream apk)
    {
        var block = ReadSigningBlock(apk);
        var pairs = Pairs(block);
        var scheme = pairs.TryGetValue(V3, out var v3) ? v3 : pairs.TryGetValue(V2, out var v2) ? v2 : null;
        if (scheme == null) return [];
        var result = new List<string>();
        var signers = LengthPrefixed(scheme, 0, out _);
        int pos = 0;
        while (pos < signers.Length)
        {
            var signer = LengthPrefixed(signers, pos, out pos);
            var signedData = LengthPrefixed(signer, 0, out _);
            LengthPrefixed(signedData, 0, out var afterDigests);
            var certificates = LengthPrefixed(signedData, afterDigests, out _);
            if (certificates.Length > 0)
                result.Add(Convert.ToHexStringLower(SHA256.HashData(LengthPrefixed(certificates, 0, out _))));
        }
        return result;
    }

    static byte[] ReadSigningBlock(Stream apk)
    {
        // End of central directory: last 22 bytes, plus up to 64 KB of comment.
        var tailLength = (int)Math.Min(apk.Length, 22 + 65535);
        var tail = new byte[tailLength];
        apk.Position = apk.Length - tailLength;
        apk.ReadExactly(tail);
        int eocd = -1;
        for (int i = tailLength - 22; i >= 0; i--)
            if (BitConverter.ToUInt32(tail, i) == 0x06054b50) { eocd = i; break; }
        if (eocd < 0) throw new InvalidDataException("not a zip file");
        long centralDirectory = BitConverter.ToUInt32(tail, eocd + 16);

        if (centralDirectory < 32) throw new InvalidDataException("no APK signing block");
        var footer = new byte[24];
        apk.Position = centralDirectory - 24;
        apk.ReadExactly(footer);
        if (!footer.AsSpan(8, 16).SequenceEqual(Magic)) throw new InvalidDataException("no APK signing block");
        // Layout: [size][id-value pairs][size][magic], where size counts everything after the first size field.
        long size = BitConverter.ToInt64(footer, 0);
        if (size < 24 || size + 8 > centralDirectory) throw new InvalidDataException("bad APK signing block");
        apk.Position = centralDirectory - size - 8;
        var head = new byte[8];
        apk.ReadExactly(head);
        if (BitConverter.ToInt64(head, 0) != size) throw new InvalidDataException("bad APK signing block");
        var block = new byte[size - 24];
        apk.ReadExactly(block);
        return block;
    }

    static Dictionary<uint, byte[]> Pairs(byte[] block)
    {
        var pairs = new Dictionary<uint, byte[]>();
        int pos = 0;
        while (pos + 12 <= block.Length)
        {
            long length = BitConverter.ToInt64(block, pos);
            if (length < 4 || pos + 8 + length > block.Length) break;
            uint id = BitConverter.ToUInt32(block, pos + 8);
            pairs[id] = block.AsSpan(pos + 12, (int)length - 4).ToArray();
            pos += 8 + (int)length;
        }
        return pairs;
    }

    static byte[] LengthPrefixed(byte[] data, int pos, out int next)
    {
        if (pos + 4 > data.Length) throw new InvalidDataException("bad APK signature data");
        int length = BitConverter.ToInt32(data, pos);
        if (length < 0 || pos + 4 + length > data.Length) throw new InvalidDataException("bad APK signature data");
        next = pos + 4 + length;
        return data.AsSpan(pos + 4, length).ToArray();
    }
}

using System.Diagnostics;
using System.Text;
using System.Text.RegularExpressions;

namespace Couchlight.Setup.Core;

/// <summary>adb could not reach the Shield, or a file could not be installed or copied.</summary>
public sealed class AdbException(string message) : Exception(message);

/// <summary>What the setup needs from adb. The real one runs adb.exe; the tests use a pretend TV.</summary>
public interface IAdb
{
    /// <summary>Runs one command in the Shield's shell and returns what it printed. Only a lost
    /// connection throws; a command that fails just prints its error.</summary>
    Task<string> ShellAsync(string command, CancellationToken ct = default);

    /// <summary>Installs or updates an app (adb install -r).</summary>
    Task InstallAsync(string apkPath, CancellationToken ct = default);

    /// <summary>Copies a file or folder from this PC to the Shield.</summary>
    Task PushAsync(string localPath, string remotePath, CancellationToken ct = default);

    /// <summary>Writes text to a file on the Shield, without a copy on this PC.</summary>
    Task WriteFileAsync(string remotePath, string content, CancellationToken ct = default);
}

/// <summary>adb.exe from Google's platform-tools, talking to one Shield over the network.</summary>
public sealed partial class AdbProcess(string adbPath, string serial) : IAdb
{
    public string Serial => serial;

    /// <summary>Where to say that the person should look at the TV (after a reconnect it may ask again).</summary>
    public IProgress<string>? Log { get; set; }

    public static async Task<(int Code, string Output)> RunAsync(
        string adbPath, IEnumerable<string> args, CancellationToken ct, TimeSpan? timeout = null, string? input = null)
    {
        var psi = new ProcessStartInfo(adbPath)
        {
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            RedirectStandardInput = input != null,
            UseShellExecute = false,
            CreateNoWindow = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8,
        };
        foreach (var a in args) psi.ArgumentList.Add(a);
        using var p = Process.Start(psi) ?? throw new AdbException("adb could not be started");
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeout ?? TimeSpan.FromMinutes(10));
        var stdout = p.StandardOutput.ReadToEndAsync(cts.Token);
        var stderr = p.StandardError.ReadToEndAsync(cts.Token);
        if (input != null)
        {
            await p.StandardInput.WriteAsync(input.AsMemory(), cts.Token);
            p.StandardInput.Close();
        }
        try
        {
            await p.WaitForExitAsync(cts.Token);
        }
        catch (OperationCanceledException)
        {
            try { p.Kill(true); } catch (InvalidOperationException) { }
            throw;
        }
        return (p.ExitCode, await stdout + await stderr);
    }

    /// <summary>"connected to ...", "already connected to ..." or an error message.</summary>
    public static async Task<string> ConnectAsync(string adbPath, string host, int port, CancellationToken ct) =>
        (await RunAsync(adbPath, ["connect", $"{host}:{port}"], ct, TimeSpan.FromSeconds(20))).Output.Trim();

    /// <summary>"device" when connected and allowed, "unauthorized" while the TV is asking, else something else.</summary>
    public static async Task<string> StateAsync(string adbPath, string serial, CancellationToken ct)
    {
        var (_, output) = await RunAsync(adbPath, ["-s", serial, "get-state"], ct, TimeSpan.FromSeconds(15));
        var text = output.Trim();
        if (text.Contains("unauthorized")) return "unauthorized";
        return text == "device" ? "device" : text;
    }

    public static Task KillServerAsync(string adbPath) =>
        RunAsync(adbPath, ["kill-server"], CancellationToken.None, TimeSpan.FromSeconds(10));

    public async Task<string> ShellAsync(string command, CancellationToken ct = default) =>
        (await OnTvAsync(["shell", command], ct)).Output;

    public async Task InstallAsync(string apkPath, CancellationToken ct = default)
    {
        var (code, output) = await OnTvAsync(["install", "-r", apkPath], ct);
        if (code != 0 || !output.Contains("Success"))
            throw new AdbException($"{Path.GetFileName(apkPath)} could not be installed: {output.Trim()}");
    }

    public async Task PushAsync(string localPath, string remotePath, CancellationToken ct = default)
    {
        var (code, output) = await OnTvAsync(["push", localPath, remotePath], ct);
        if (code != 0) throw new AdbException($"copying {Path.GetFileName(localPath)} failed: {output.Trim()}");
    }

    public async Task WriteFileAsync(string remotePath, string content, CancellationToken ct = default)
    {
        var (code, output) = await OnTvAsync(["shell", $"cat > '{remotePath}'"], ct, content);
        if (code != 0) throw new AdbException($"writing {remotePath} failed: {output.Trim()}");
    }

    /// <summary>
    /// Runs adb for this TV. When adb's background service on this PC was restarted (other programs
    /// that use adb can do that), it has forgotten the network connection and the command never
    /// reached the TV: connect again and run it once more.
    /// </summary>
    async Task<(int Code, string Output)> OnTvAsync(string[] args, CancellationToken ct, string? input = null)
    {
        string[] full = ["-s", serial, .. args];
        var result = await RunAsync(adbPath, full, ct, input: input);
        var colon = serial.LastIndexOf(':');
        if (NotConnected(result.Output) && colon > 0 && int.TryParse(serial[(colon + 1)..], out var port))
        {
            await ConnectAsync(adbPath, serial[..colon], port, ct);
            // Unless "Always allow" was ticked, the TV asks again for a new connection.
            if (await StateAsync(adbPath, serial, ct) != "device")
                Log?.Report("The connection to the TV was made again. If the TV asks to allow this computer, press OK.");
            for (var end = DateTime.UtcNow.AddMinutes(2); DateTime.UtcNow < end && await StateAsync(adbPath, serial, ct) != "device";)
                await Task.Delay(1000, ct);
            result = await RunAsync(adbPath, full, ct, input: input);
        }
        ThrowIfDisconnected(result.Output);
        return result;
    }

    /// <summary>adb's answer when the TV isn't among the devices it is connected to.</summary>
    internal static bool NotConnected(string output) => NotConnectedAnswer().IsMatch(output.TrimStart());

    [GeneratedRegex(@"^(adb(\.exe)?: )?(error: )?(device '[^']*' not found|no devices/emulators found)")]
    private static partial Regex NotConnectedAnswer();

    static void ThrowIfDisconnected(string output)
    {
        var o = output.TrimStart();
        if (NotConnected(o) || o.StartsWith("error: device", StringComparison.Ordinal) || o.StartsWith("adb: error: device", StringComparison.Ordinal)
            || o.StartsWith("adb.exe: error: device", StringComparison.Ordinal) || o.StartsWith("error: closed", StringComparison.Ordinal)
            || o.Contains("device offline") || o.Contains("device unauthorized"))
            throw new AdbException("The connection to the Shield was lost: " + o.Trim());
    }
}

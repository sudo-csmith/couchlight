using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Couchlight.Setup.Core;

/// <summary>
/// Finds the SHIELD on the home network: with network debugging on it accepts connections on the
/// adb port (5555), so each address of the home network is tried once on that port. Only outgoing
/// connections are made (no firewall prompts) and only on small private networks.
/// </summary>
public static class Discovery
{
    /// <summary>The IPv4 address and mask of each active, private (home) network on this PC.</summary>
    public static IEnumerable<(IPAddress Address, IPAddress Mask)> HomeNetworks() =>
        NetworkInterface.GetAllNetworkInterfaces()
            .Where(n => n.OperationalStatus == OperationalStatus.Up && n.NetworkInterfaceType != NetworkInterfaceType.Loopback)
            .SelectMany(n => n.GetIPProperties().UnicastAddresses)
            .Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork && IsPrivate(a.Address))
            .Select(a => (a.Address, a.IPv4Mask));

    public static bool IsPrivate(IPAddress ip)
    {
        var b = ip.GetAddressBytes();
        return b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168);
    }

    /// <summary>
    /// The other addresses of a home network, or nothing if the network is larger than 1024
    /// addresses or isn't a private one: the check stays on small home networks.
    /// </summary>
    public static IReadOnlyList<IPAddress> Neighbours(IPAddress address, IPAddress mask)
    {
        if (!IsPrivate(address)) return [];
        uint ip = ToUInt(address), m = ToUInt(mask);
        uint hosts = ~m;
        if (hosts > 1023 || hosts < 2) return [];
        uint network = ip & m;
        var list = new List<IPAddress>();
        for (uint h = 1; h < hosts; h++)
        {
            var candidate = network | h;
            if (candidate != ip) list.Add(FromUInt(candidate));
        }
        return list;
    }

    /// <summary>The addresses among <paramref name="hosts"/> that accept a connection on <paramref name="port"/>.</summary>
    public static async Task<IReadOnlyList<IPAddress>> PortOpenAsync(
        IEnumerable<IPAddress> hosts, int port, TimeSpan timeout, CancellationToken ct)
    {
        var open = new List<IPAddress>();
        await Parallel.ForEachAsync(hosts, new ParallelOptions { MaxDegreeOfParallelism = 64, CancellationToken = ct }, async (host, token) =>
        {
            using var client = new TcpClient();
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(token);
            cts.CancelAfter(timeout);
            try
            {
                await client.ConnectAsync(host, port, cts.Token);
                lock (open) open.Add(host);
            }
            catch (Exception e) when ((e is OperationCanceledException or SocketException) && !token.IsCancellationRequested) { }
        });
        return [.. open.OrderBy(ToUInt)];
    }

    static uint ToUInt(IPAddress ip)
    {
        var b = ip.GetAddressBytes();
        return (uint)(b[0] << 24 | b[1] << 16 | b[2] << 8 | b[3]);
    }

    static IPAddress FromUInt(uint v) => new([(byte)(v >> 24), (byte)(v >> 16), (byte)(v >> 8), (byte)v]);
}

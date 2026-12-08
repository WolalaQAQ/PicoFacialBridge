package dev.pico.facialprobe;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class BridgeNetworkTest {
    private static int checks;
    private static void check(boolean condition, String reason) {
        checks++; if (!condition) throw new AssertionError("BridgeNetworkTest #" + checks + ": " + reason);
    }

    private static BridgeNetwork.Candidate iface(String name, boolean up, boolean loopback, String... ips) {
        return new BridgeNetwork.Candidate(name, up, loopback, true, Arrays.asList(ips), null);
    }

    public static void main(String[] args) throws Exception {
        // Wi-Fi only
        List<BridgeNetwork.Active> wifiOnly = BridgeNetwork.select(Arrays.asList(
                iface("lo", true, true, "127.0.0.1"),
                iface("wlan0", true, false, "192.168.1.42")
        ));
        check(wifiOnly.size() == 1 && wifiOnly.get(0).name.equals("wlan0"), "Selects wlan0");
        check(BridgeNetwork.formatEndpoints(wifiOnly).equals("192.168.1.42:9030"), "Single endpoint format");
        check(BridgeNetwork.formatAddresses(wifiOnly).equals("192.168.1.42"), "Single address has no redundant label");
        check(BridgeNetwork.primaryIp(wifiOnly).equals("192.168.1.42"), "Primary IP without port");

        // USB-Ethernet only (Wi-Fi down); ignores VPN / WireGuard / Tailscale / ZeroTier
        List<BridgeNetwork.Active> ethOnly = BridgeNetwork.select(Arrays.asList(
                iface("wlan0", false, false, "192.168.1.42"),
                iface("eth0", true, false, "10.0.0.15"),
                iface("tun0", true, false, "10.8.0.2"),
                iface("wg0", true, false, "10.66.0.2"),
                iface("tailscale0", true, false, "100.64.0.1"),
                iface("zt0", true, false, "10.147.0.5")
        ));
        check(ethOnly.size() == 1 && ethOnly.get(0).name.equals("eth0"), "Falls back to USB-Ethernet and ignores VPN/WG/TS/ZT");
        check(BridgeNetwork.formatAddresses(ethOnly).equals("10.0.0.15"), "Clean single Ethernet IP");

        // USB reverse tethering
        List<BridgeNetwork.Active> usbOnly = BridgeNetwork.select(Collections.singletonList(
                iface("rndis0", true, false, "192.168.42.129")
        ));
        check(usbOnly.size() == 1 && usbOnly.get(0).name.equals("rndis0"), "Supports USB tethering interface");

        // Both Wi-Fi and Ethernet active -> both returned with interface labels
        List<BridgeNetwork.Active> dual = BridgeNetwork.select(Arrays.asList(
                iface("eth0", true, false, "192.168.2.20"),
                iface("wlan0", true, false, "192.168.1.10"),
                iface("p2p0", true, false, "192.168.49.1"),
                iface("rmnet_data0", true, false, "10.20.30.40")
        ));
        check(dual.size() == 2 && dual.get(0).name.equals("wlan0") && dual.get(1).name.equals("eth0"),
                "Keeps both Wi-Fi and Ethernet while filtering p2p/cellular");
        check(BridgeNetwork.formatEndpoints(dual).equals("192.168.1.10:9030 (wlan0) · 192.168.2.20:9030 (eth0)"),
                "Dual endpoints include interface labels");
        check(BridgeNetwork.formatAddresses(dual).equals("192.168.1.10 (wlan0) · 192.168.2.20 (eth0)"),
                "Dual addresses include interface labels");
        check(BridgeNetwork.interfaceSummary(dual).equals("wlan0,eth0"), "Interface summary");

        // Link-local USB-Ethernet (direct PC cable without DHCP) MUST be preserved alongside Wi-Fi
        List<BridgeNetwork.Active> wifiPlusLinkLocalEth = BridgeNetwork.select(Arrays.asList(
                iface("eth0", true, false, "169.254.1.2"),
                iface("wlan0", true, false, "192.168.1.99")
        ));
        check(wifiPlusLinkLocalEth.size() == 2
                        && wifiPlusLinkLocalEth.get(0).name.equals("wlan0") && !wifiPlusLinkLocalEth.get(0).linkLocal
                        && wifiPlusLinkLocalEth.get(1).name.equals("eth0") && wifiPlusLinkLocalEth.get(1).linkLocal,
                "Preserves link-local USB-Ethernet alongside routable Wi-Fi, ordering routable first");

        // Atomic snapshot consistency
        BridgeNetwork.Snapshot snap = BridgeNetwork.snapshot(wifiPlusLinkLocalEth);
        check(!snap.isEmpty() && snap.active.size() == 2 && snap.primaryIp.equals("192.168.1.99")
                        && snap.labeledAddresses.contains("169.254.1.2 (eth0)"),
                "Atomic snapshot exposes both interfaces");

        // Empty when only loopback / VPN / IPv6-only
        List<BridgeNetwork.Active> none = BridgeNetwork.select(Arrays.asList(
                iface("lo", true, true, "127.0.0.1"),
                iface("tun0", true, false, "10.9.0.1"),
                iface("wg0", true, false, "10.66.0.1"),
                iface("wlan0", true, false)
        ));
        check(none.isEmpty() && BridgeNetwork.snapshot(none).isEmpty(), "Empty when no active LAN IPv4 interface exists");

        // Subnet matching for multicast discovery ingress routing (must reject ambiguous equal-prefix matches)
        check(BridgeNetwork.sameSubnet("192.168.1.10", 24, "192.168.1.200"), "Same /24 subnet");
        check(!BridgeNetwork.sameSubnet("192.168.1.10", 24, "192.168.2.200"), "Different /24 subnet");
        check(BridgeNetwork.sameSubnet("169.254.1.2", 16, "169.254.99.88"), "Same /16 link-local subnet");
        BridgeNetwork.Active matchedEth = BridgeNetwork.matchUniqueSubnet(wifiPlusLinkLocalEth, "169.254.50.10");
        check(matchedEth != null && matchedEth.name.equals("eth0"), "Multicast sender on Ethernet link-local uniquely matches eth0");
        BridgeNetwork.Active matchedWifi = BridgeNetwork.matchUniqueSubnet(wifiPlusLinkLocalEth, "192.168.1.50");
        check(matchedWifi != null && matchedWifi.name.equals("wlan0"), "Multicast sender on Wi-Fi subnet uniquely matches wlan0");
        check(BridgeNetwork.matchUniqueSubnet(wifiPlusLinkLocalEth, "10.0.0.5") == null, "Unmatched sender returns null");

        List<BridgeNetwork.Active> sameSubnetDual = BridgeNetwork.select(Arrays.asList(
                iface("wlan0", true, false, "192.168.1.10"),
                iface("eth0", true, false, "192.168.1.20")
        ));
        check(BridgeNetwork.matchUniqueSubnet(sameSubnetDual, "192.168.1.50") == null,
                "Equal-prefix dual LAN on same 192.168.1.0/24 is ambiguous and must NOT guess wlan0");

        // Overlapping subnets with DIFFERENT prefix lengths (/24 + /16) are ALSO ambiguous for wildcard ingress
        List<BridgeNetwork.Active> overlappingPrefixDual = Arrays.asList(
                new BridgeNetwork.Active("wlan0", "192.168.1.10", 24, false, null),
                new BridgeNetwork.Active("eth0", "192.168.2.20", 16, false, null)
        );
        check(BridgeNetwork.matchUniqueSubnet(overlappingPrefixDual, "192.168.1.50") == null,
                "Overlapping /24 Wi-Fi and /16 Ethernet are ambiguous for 192.168.1.50 and must NOT pick /24");
        BridgeNetwork.Active uniqueIn16 = BridgeNetwork.matchUniqueSubnet(overlappingPrefixDual, "192.168.2.50");
        check(uniqueIn16 != null && uniqueIn16.name.equals("eth0"),
                "Non-overlapping 192.168.2.50 uniquely matches /16 Ethernet");
        check(BridgeNetwork.subnetsOverlap("192.168.1.10", 24, "192.168.2.20", 16), "/24 inside /16 overlaps");
        check(!BridgeNetwork.subnetsOverlap("192.168.1.10", 24, "192.168.2.20", 24), "Disjoint /24 subnets do not overlap");
        check(BridgeNetwork.hasOverlappingSubnet(overlappingPrefixDual, overlappingPrefixDual.get(0)),
                "Overlapping dual interfaces flagged");
        check(!BridgeNetwork.hasOverlappingSubnet(wifiPlusLinkLocalEth, wifiPlusLinkLocalEth.get(0)),
                "Disjoint Wi-Fi and link-local Ethernet not flagged as overlapping");

        // Clean endpoint formatting without leading slash
        InetSocketAddress peer = new InetSocketAddress(InetAddress.getByName("192.168.1.100"), 9030);
        String formatted = BridgeNetwork.formatEndpoint(peer);
        check(formatted.equals("192.168.1.100:9030") && !formatted.startsWith("/"), "No leading slash in formatted endpoint");

        System.out.println("PASS: " + checks + " network selection and endpoint formatting checks");
    }
}

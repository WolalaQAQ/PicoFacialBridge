package dev.pico.facialprobe;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/** Active LAN IPv4 interface selection (Wi-Fi, USB-Ethernet, USB tethering), subnet matching, and endpoint formatting. */
final class BridgeNetwork {
    static final int PORT = 9030;
    static final int USB_PORT = 19030;
    static final Active USB = new Active("USB", "127.0.0.1", 8, false, null);
    private static final String[] IGNORED_PREFIXES = {
            "lo", "tun", "tap", "ppp", "rmnet", "ccmni", "dummy", "p2p", "sit", "ip6tnl",
            "v4-", "clat", "wg", "tailscale", "zt", "utun", "ipsec", "veth", "docker", "br-", "virbr"
    };

    static final class AddressInfo {
        final String ipv4;
        final int prefixLength;

        AddressInfo(String ipv4, int prefixLength) {
            this.ipv4 = ipv4;
            this.prefixLength = prefixLength > 0 && prefixLength <= 32 ? prefixLength : 24;
        }
    }

    static final class Candidate {
        final String name;
        final boolean up, loopback, multicast;
        final List<AddressInfo> addresses;
        final NetworkInterface iface;

        Candidate(String name, boolean up, boolean loopback, boolean multicast, List<String> ipv4, NetworkInterface iface) {
            this.name = name == null ? "" : name;
            this.up = up; this.loopback = loopback; this.multicast = multicast;
            List<AddressInfo> list = new ArrayList<>(ipv4.size());
            for (String ip : ipv4) list.add(new AddressInfo(ip, ip != null && ip.startsWith("169.254.") ? 16 : 24));
            this.addresses = list;
            this.iface = iface;
        }

        Candidate(String name, boolean up, boolean loopback, boolean multicast, List<AddressInfo> addresses,
                  NetworkInterface iface, boolean withPrefix) {
            this.name = name == null ? "" : name;
            this.up = up; this.loopback = loopback; this.multicast = multicast;
            this.addresses = addresses;
            this.iface = iface;
        }
    }

    static final class Active {
        final String name, ipv4;
        final int prefixLength;
        final boolean linkLocal;
        final NetworkInterface iface;

        Active(String name, String ipv4, int prefixLength, boolean linkLocal, NetworkInterface iface) {
            this.name = name; this.ipv4 = ipv4;
            this.prefixLength = prefixLength > 0 && prefixLength <= 32 ? prefixLength : (linkLocal ? 16 : 24);
            this.linkLocal = linkLocal; this.iface = iface;
        }

        String labeledIp() { return ipv4 + " (" + name + ")"; }
    }

    /** Immutable snapshot published atomically to the UI. */
    static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(Collections.emptyList());
        final List<Active> active;
        final String endpoints;
        final String labeledAddresses;
        final String primaryIp;

        Snapshot(List<Active> active) {
            this.active = Collections.unmodifiableList(new ArrayList<>(active));
            this.endpoints = formatEndpoints(this.active);
            this.labeledAddresses = formatAddresses(this.active);
            this.primaryIp = primaryIp(this.active);
        }

        boolean isEmpty() { return active.isEmpty(); }
    }

    private BridgeNetwork() {}

    static List<Active> discover() throws SocketException {
        Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
        if (all == null) return Collections.emptyList();
        List<Candidate> candidates = new ArrayList<>();
        while (all.hasMoreElements()) {
            NetworkInterface iface = all.nextElement();
            boolean up, loopback, multicast;
            try {
                up = iface.isUp(); loopback = iface.isLoopback(); multicast = iface.supportsMulticast();
            } catch (SocketException ignored) { continue; }
            List<AddressInfo> addresses = new ArrayList<>();
            List<InterfaceAddress> ifaceAddrs = iface.getInterfaceAddresses();
            if (ifaceAddrs != null && !ifaceAddrs.isEmpty()) {
                for (InterfaceAddress ia : ifaceAddrs) {
                    InetAddress addr = ia.getAddress();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        addresses.add(new AddressInfo(addr.getHostAddress(), ia.getNetworkPrefixLength()));
                    }
                }
            } else {
                for (Enumeration<InetAddress> addrs = iface.getInetAddresses(); addrs.hasMoreElements();) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        addresses.add(new AddressInfo(addr.getHostAddress(), 24));
                    }
                }
            }
            candidates.add(new Candidate(iface.getName(), up, loopback, multicast, addresses, iface, true));
        }
        return select(candidates);
    }

    static Snapshot snapshot(List<Active> active) {
        return active == null || active.isEmpty() ? Snapshot.EMPTY : new Snapshot(active);
    }

    static List<Active> select(List<Candidate> candidates) {
        List<Active> chosen = new ArrayList<>();
        for (Candidate c : candidates) {
            if (!c.up || c.loopback || isIgnored(c.name) || c.addresses.isEmpty()) continue;
            AddressInfo bestRoutable = null, bestLinkLocal = null;
            for (AddressInfo info : c.addresses) {
                String ip = info.ipv4;
                if (ip == null || ip.isEmpty() || ip.startsWith("127.")) continue;
                if (ip.startsWith("169.254.")) {
                    if (bestLinkLocal == null) bestLinkLocal = info;
                } else {
                    bestRoutable = info;
                }
            }
            if (bestRoutable != null) {
                chosen.add(new Active(c.name, bestRoutable.ipv4, bestRoutable.prefixLength, false, c.iface));
            } else if (bestLinkLocal != null) {
                chosen.add(new Active(c.name, bestLinkLocal.ipv4, bestLinkLocal.prefixLength, true, c.iface));
            }
        }
        chosen.sort(Comparator.comparingInt((Active a) -> a.linkLocal ? 1 : 0)
                .thenComparingInt(a -> priority(a.name))
                .thenComparing(a -> a.name));
        return chosen;
    }

    static boolean isIgnored(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (String prefix : IGNORED_PREFIXES) {
            if (lower.startsWith(prefix)) return true;
        }
        return false;
    }

    static int parseIpv4(String ipv4) {
        if (ipv4 == null) return 0;
        String[] parts = ipv4.split("\\.");
        if (parts.length != 4) return 0;
        int result = 0;
        for (String part : parts) {
            int octet;
            try { octet = Integer.parseInt(part); }
            catch (NumberFormatException e) { return 0; }
            if (octet < 0 || octet > 255) return 0;
            result = (result << 8) | octet;
        }
        return result;
    }

    static boolean sameSubnet(String ipv4A, int prefixLength, String ipv4B) {
        int a = parseIpv4(ipv4A), b = parseIpv4(ipv4B);
        if (a == 0 || b == 0) return false;
        int bits = Math.max(1, Math.min(32, prefixLength));
        int mask = bits == 32 ? -1 : (~0 << (32 - bits));
        return (a & mask) == (b & mask);
    }

    /** Returns true if two IPv4 CIDR ranges overlap (one contains the other or they are identical). */
    static boolean subnetsOverlap(String ipv4A, int prefixA, String ipv4B, int prefixB) {
        int minPrefix = Math.min(Math.max(1, Math.min(32, prefixA)), Math.max(1, Math.min(32, prefixB)));
        return sameSubnet(ipv4A, minPrefix, ipv4B);
    }

    /** Returns true if any other active candidate shares an overlapping IPv4 subnet with target. */
    static boolean hasOverlappingSubnet(List<Active> active, Active target) {
        if (active == null || target == null || active.size() <= 1) return false;
        for (Active other : active) {
            if (other == target) continue;
            if (other.name.equals(target.name) && other.ipv4.equals(target.ipv4)) continue;
            if (subnetsOverlap(other.ipv4, other.prefixLength, target.ipv4, target.prefixLength)) return true;
        }
        return false;
    }

    /**
     * Picks the sole active LAN interface whose subnet contains remoteIpv4.
     * For wildcard multicast ingress, ANY two matching subnets (even with different prefix lengths
     * such as /24 and /16) are ambiguous and return null rather than guessing.
     */
    static Active matchUniqueSubnet(List<Active> active, String remoteIpv4) {
        if (active == null || active.isEmpty() || remoteIpv4 == null || remoteIpv4.isEmpty()) return null;
        Active match = null;
        for (Active candidate : active) {
            if (!sameSubnet(candidate.ipv4, candidate.prefixLength, remoteIpv4)) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match;
    }

    private static int priority(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("wlan0")) return 0;
        if (lower.startsWith("wlan")) return 1;
        if (lower.startsWith("eth")) return 2;
        if (lower.startsWith("rndis") || lower.startsWith("usb")) return 3;
        return 4;
    }

    static String formatEndpoints(List<Active> active) {
        if (active == null || active.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < active.size(); i++) {
            if (i > 0) out.append(" · ");
            Active route = active.get(i);
            out.append(route.ipv4).append(':').append(route == USB ? USB_PORT : PORT);
            if (active.size() > 1) out.append(" (").append(active.get(i).name).append(')');
        }
        return out.toString();
    }

    static String primaryIp(List<Active> active) {
        return active == null || active.isEmpty() ? "" : active.get(0).ipv4;
    }

    static String formatAddresses(List<Active> active) {
        if (active == null || active.isEmpty()) return "";
        if (active.size() == 1) return active.get(0).ipv4;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < active.size(); i++) {
            if (i > 0) out.append(" · ");
            out.append(active.get(i).labeledIp());
        }
        return out.toString();
    }

    static String formatEndpoint(InetSocketAddress sender) {
        if (sender == null) return "";
        InetAddress addr = sender.getAddress();
        String host = addr != null ? addr.getHostAddress() : sender.getHostString();
        return host + ":" + sender.getPort();
    }

    static String interfaceSummary(List<Active> active) {
        if (active == null || active.isEmpty()) return "none";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < active.size(); i++) {
            if (i > 0) out.append(',');
            out.append(active.get(i).name);
        }
        return out.toString();
    }
}

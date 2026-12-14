package dev.pico.facialprobe;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.MembershipKey;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One selector for either loopback TCP or LAN UDP (wildcard multicast listener and
 * per-interface channels bound to their local IPv4 and Android Network identity).
 */
final class BridgeTransport implements AutoCloseable {
    static final class BindResult {
        final long networkHandle;
        final boolean networkBound;
        final String fallbackReason;

        private BindResult(long networkHandle, boolean networkBound, String fallbackReason) {
            this.networkHandle = networkHandle;
            this.networkBound = networkBound;
            this.fallbackReason = fallbackReason;
        }

        static BindResult bound(long networkHandle) {
            return new BindResult(networkHandle, true, null);
        }

        static BindResult ipOnly(long networkHandle, String fallbackReason) {
            return new BindResult(networkHandle, false, fallbackReason);
        }
    }

    interface NetworkBinder {
        /**
         * Pins socket to ifaceName's Android Network and returns its binding outcome; throws IOException
         * on transient/unrecoverable bind errors. On OS-enforced EPERM (e.g. active VPN), may return
         * BindResult.ipOnly(networkHandle, reason) so the already-bound IPv4 channel stays operational
         * under its real topology handle without retry storms.
         */
        BindResult bind(DatagramSocket socket, String ifaceName) throws IOException;
        /** Returns current Android Network handle for ifaceName (or 0 if IP-only). */
        long handleFor(String ifaceName);
    }

    /** Pure-Java fallback check for EPERM bind rejections when platform ErrnoException is unavailable. */
    static boolean hasEpermMessage(Throwable error) {
        Throwable cur = error;
        for (int depth = 0; cur != null && depth < 8; depth++, cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg != null && (msg.contains("EPERM") || msg.contains("Operation not permitted"))) {
                return true;
            }
        }
        return false;
    }

    /** Exact local route identity: interface + IPv4 + Android Network handle. */
    static final class RouteId {
        static final RouteId AMBIGUOUS = new RouteId("", "", 0);
        final String ifaceName;
        final String ipv4;
        final long networkHandle;

        RouteId(String ifaceName, String ipv4, long networkHandle) {
            this.ifaceName = ifaceName == null ? "" : ifaceName;
            this.ipv4 = ipv4 == null ? "" : ipv4;
            this.networkHandle = networkHandle;
        }

        boolean isPinned() { return !ipv4.isEmpty(); }
        String key() { return ifaceName + "|" + ipv4 + "|" + networkHandle; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof RouteId)) return false;
            RouteId o = (RouteId) other;
            return networkHandle == o.networkHandle && ifaceName.equals(o.ifaceName) && ipv4.equals(o.ipv4);
        }

        @Override public int hashCode() { return Objects.hash(ifaceName, ipv4, networkHandle); }
        @Override public String toString() { return isPinned() ? ipv4 + "(" + ifaceName + "#" + networkHandle + ")" : "ambiguous"; }
    }

    static final class Inbound {
        final RouteId route;
        final InetSocketAddress sender;
        final byte[] data;

        Inbound(RouteId route, InetSocketAddress sender, byte[] data) {
            this.route = route;
            this.sender = sender;
            this.data = data;
        }
    }

    static final class SyncResult {
        final List<BridgeNetwork.Active> operational;
        final boolean allHealthy;
        final int topologyGeneration;
        final String interfaceSummary;

        SyncResult(List<BridgeNetwork.Active> operational, boolean allHealthy, int topologyGeneration, String interfaceSummary) {
            this.operational = operational;
            this.allHealthy = allHealthy;
            this.topologyGeneration = topologyGeneration;
            this.interfaceSummary = interfaceSummary;
        }
    }

    private static final class BoundChannel {
        final RouteId route;
        BridgeNetwork.Active iface;
        final DatagramChannel channel;
        final SelectionKey key;
        boolean networkBound;
        String fallbackReason;

        BoundChannel(RouteId route, BridgeNetwork.Active iface, DatagramChannel channel, SelectionKey key,
                     boolean networkBound, String fallbackReason) {
            this.route = route;
            this.iface = iface;
            this.channel = channel;
            this.key = key;
            this.networkBound = networkBound;
            this.fallbackReason = fallbackReason;
        }

        void close() {
            key.cancel();
            try { channel.close(); } catch (IOException ignored) {}
        }
    }

    private static final int WILDCARD_REPLACE_THRESHOLD = 3;
    private static final int MAX_PACKETS_PER_CHANNEL = 16;
    private final int port;
    private final InetAddress ipv4Any;
    private final InetAddress multicastGroup;
    private final NetworkBinder binder;
    private final Consumer<String> log;
    private final Selector selector;
    private final LoopbackTcp tcp;
    private final ByteBuffer receiveBuffer = ByteBuffer.allocate(64);
    private final Map<String, MembershipKey> multicastKeys = new HashMap<>();
    private final Map<String, String> joinedSignatures = new HashMap<>();
    private final Map<String, BoundChannel> boundChannels = new LinkedHashMap<>();
    // All physical candidate interfaces (including any whose bind failed) used for ambiguity checks.
    private List<BridgeNetwork.Active> discoveredInterfaces = Collections.emptyList();
    private Map<String, RouteId> activeRoutes = Collections.emptyMap();
    private DatagramChannel wildcard;
    private SelectionKey wildcardKey;
    private int wildcardReceiveErrors;
    private int topologyGeneration;
    private boolean needsWildcardReplace;
    private boolean needsSync;
    private boolean hasCancelledKeys;
    private boolean closed;

    BridgeTransport(int port, String multicastHost, NetworkBinder binder, Consumer<String> log) throws IOException {
        this(port, multicastHost, binder, log, false);
    }

    static BridgeTransport usb(int port, Consumer<String> log) throws IOException {
        return new BridgeTransport(port, null, null, log, true);
    }

    private BridgeTransport(int port, String multicastHost, NetworkBinder binder, Consumer<String> log,
                            boolean loopback) throws IOException {
        this.port = port;
        this.ipv4Any = InetAddress.getByAddress(new byte[]{0, 0, 0, 0});
        this.multicastGroup = multicastHost == null ? null : InetAddress.getByName(multicastHost);
        this.binder = binder;
        this.log = log;
        this.selector = Selector.open();
        try {
            tcp = loopback ? new LoopbackTcp(selector, port, log) : null;
            if (tcp == null) openWildcard();
        } catch (Throwable e) {
            close();
            if (e instanceof IOException) throw (IOException) e;
            if (e instanceof RuntimeException) throw (RuntimeException) e;
            throw new IOException("Failed to open listener", e);
        }
    }

    /**
     * Route ownership gate enforced before protocol state machines see control packets:
     * unresolved packets never establish or alter a session, and a pinned session only accepts
     * controls on its own route until released, expired, or lost.
     */
    static boolean routePermits(boolean connected, RouteId currentRoute, RouteId incomingRoute) {
        if (incomingRoute == null || !incomingRoute.isPinned()) return false;
        return !connected || incomingRoute.equals(currentRoute);
    }

    private void flushCancelledKeys() {
        if (hasCancelledKeys && !closed && selector.isOpen()) {
            hasCancelledKeys = false;
            try { selector.selectNow(); } catch (IOException ignored) {}
        }
    }

    private void openWildcard() throws IOException {
        closeWildcard();
        flushCancelledKeys();
        DatagramChannel ch = DatagramChannel.open(StandardProtocolFamily.INET);
        try {
            ch.configureBlocking(false);
            ch.setOption(StandardSocketOptions.SO_REUSEADDR, true);
            if (multicastGroup != null) ch.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1);
            // Explicitly bind IPv4 0.0.0.0: on Android 10, new InetSocketAddress(port) uses Inet6Address.ANY,
            // which causes DatagramChannelImpl.bind() on an INET channel to throw UnsupportedAddressTypeException.
            ch.bind(new InetSocketAddress(ipv4Any, port));
            wildcardKey = ch.register(selector, SelectionKey.OP_READ, "wildcard");
            wildcard = ch;
            wildcardReceiveErrors = 0;
            needsWildcardReplace = false;
        } catch (Throwable e) {
            try { ch.close(); } catch (IOException ignored) {}
            if (e instanceof IOException) throw (IOException) e;
            if (e instanceof RuntimeException) throw (RuntimeException) e;
            throw new IOException("Failed to bind wildcard IPv4 socket", e);
        }
    }

    private void closeWildcard() {
        for (MembershipKey key : multicastKeys.values()) {
            try { key.drop(); } catch (RuntimeException ignored) {}
        }
        multicastKeys.clear();
        joinedSignatures.clear();
        if (wildcardKey != null) { wildcardKey.cancel(); wildcardKey = null; hasCancelledKeys = true; }
        if (wildcard != null) {
            try { wildcard.close(); } catch (IOException ignored) {}
            wildcard = null;
        }
    }

    boolean needsSync() { return needsSync || needsWildcardReplace; }
    boolean hasNoOpenChannels() { return (tcp == null || closed) && (wildcard == null || !wildcard.isOpen()) && boundChannels.isEmpty(); }
    boolean hasOperationalRoutes() { return tcp != null ? !closed : !activeRoutes.isEmpty(); }
    int localPort() {
        if (tcp != null) return tcp.localPort();
        return wildcard != null && wildcard.isOpen() ? wildcard.socket().getLocalPort() : port;
    }
    int topologyGeneration() { return topologyGeneration; }
    int activeMulticastJoins() {
        int count = 0;
        for (MembershipKey key : multicastKeys.values()) {
            if (key.isValid()) count++;
        }
        return count;
    }

    /** Force-marks the wildcard listener broken (used for fault recovery and tests). */
    void markWildcardFault() {
        wildcardReceiveErrors++;
        if (wildcardReceiveErrors >= WILDCARD_REPLACE_THRESHOLD || wildcard == null || !wildcard.isOpen()) {
            needsWildcardReplace = true;
            needsSync = true;
            closeWildcard();
        }
    }

    private long handleFor(String ifaceName) {
        return binder == null ? 0L : binder.handleFor(ifaceName);
    }

    SyncResult sync(List<BridgeNetwork.Active> interfaces, boolean forceRejoin) {
        if (closed) return new SyncResult(Collections.emptyList(), false, topologyGeneration, "none");
        if (tcp != null) return new SyncResult(Collections.singletonList(BridgeNetwork.USB), true,
                topologyGeneration, BridgeNetwork.USB.name);
        needsSync = false;
        boolean allHealthy = true;
        if (needsWildcardReplace || wildcard == null || !wildcard.isOpen()) {
            try {
                openWildcard();
                forceRejoin = true;
                log.accept("WILDCARD_REOPENED port=" + localPort());
            } catch (IOException | RuntimeException e) {
                log.accept("WILDCARD_REOPEN_FAILED " + e);
                needsWildcardReplace = true;
                needsSync = true;
                allHealthy = false;
            }
        }
        if (interfaces == null || interfaces.isEmpty()) {
            if (!activeRoutes.isEmpty()) topologyGeneration++;
            discoveredInterfaces = Collections.emptyList();
            activeRoutes = Collections.emptyMap();
            closeAllBound();
            flushCancelledKeys();
            for (MembershipKey key : multicastKeys.values()) {
                try { key.drop(); } catch (RuntimeException ignored) {}
            }
            multicastKeys.clear();
            joinedSignatures.clear();
            return new SyncResult(Collections.emptyList(), false, topologyGeneration, "none");
        }
        discoveredInterfaces = new ArrayList<>(interfaces);

        // Snapshot Android Network handles once so multicast sync, stale-channel retirement,
        // and channel creation all reconcile against one consistent topology view.
        long[] snappedHandles = new long[interfaces.size()];
        Map<String, RouteId> desiredRoutes = new LinkedHashMap<>();
        for (int i = 0; i < interfaces.size(); i++) {
            BridgeNetwork.Active active = interfaces.get(i);
            long handle = handleFor(active.name);
            snappedHandles[i] = handle;
            RouteId route = new RouteId(active.name, active.ipv4, handle);
            desiredRoutes.put(route.key(), route);
        }

        // 1. Sync per-interface multicast memberships without dropping healthy ones.
        Set<String> presentNames = new HashSet<>();
        for (BridgeNetwork.Active active : interfaces) presentNames.add(active.name);
        for (Iterator<Map.Entry<String, MembershipKey>> it = multicastKeys.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, MembershipKey> entry = it.next();
            if (!presentNames.contains(entry.getKey())) {
                try { entry.getValue().drop(); } catch (RuntimeException ignored) {}
                it.remove();
                joinedSignatures.remove(entry.getKey());
            }
        }
        if (multicastGroup != null && wildcard != null && wildcard.isOpen()) {
            for (int i = 0; i < interfaces.size(); i++) {
                BridgeNetwork.Active active = interfaces.get(i);
                if (active.iface == null) continue;
                String sig = active.ipv4 + "|" + snappedHandles[i];
                MembershipKey existing = multicastKeys.get(active.name);
                if (!forceRejoin && existing != null && existing.isValid() && sig.equals(joinedSignatures.get(active.name))) {
                    continue;
                }
                if (existing != null) {
                    try { existing.drop(); } catch (RuntimeException ignored) {}
                    multicastKeys.remove(active.name);
                    joinedSignatures.remove(active.name);
                }
                try {
                    MembershipKey key = wildcard.join(multicastGroup, active.iface);
                    multicastKeys.put(active.name, key);
                    joinedSignatures.put(active.name, sig);
                } catch (IOException | RuntimeException e) {
                    allHealthy = false;
                    needsSync = true;
                    log.accept("MULTICAST_JOIN_FAILED iface=" + active.name + " " + e);
                }
            }
        }

        // 2. Sync per-route bound channels keyed by (iface, ipv4, networkHandle).
        for (Iterator<Map.Entry<String, BoundChannel>> it = boundChannels.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, BoundChannel> entry = it.next();
            BoundChannel bound = entry.getValue();
            boolean overlapInvalidatesFallback = bound.fallbackReason != null
                    && BridgeNetwork.hasOverlappingSubnet(interfaces, bound.iface);
            if (!desiredRoutes.containsKey(entry.getKey()) || !bound.channel.isOpen()
                    || !bound.key.isValid() || overlapInvalidatesFallback) {
                bound.close();
                it.remove();
                hasCancelledKeys = true;
            }
        }
        flushCancelledKeys();

        List<BridgeNetwork.Active> operational = new ArrayList<>(interfaces.size());
        Map<String, RouteId> nextActiveRoutes = new LinkedHashMap<>();
        StringBuilder summary = new StringBuilder();
        for (int i = 0; i < interfaces.size(); i++) {
            BridgeNetwork.Active active = interfaces.get(i);
            long handle = snappedHandles[i];
            boolean overlapping = BridgeNetwork.hasOverlappingSubnet(interfaces, active);
            RouteId route = new RouteId(active.name, active.ipv4, handle);
            BoundChannel existing = boundChannels.get(route.key());
            if (existing != null && existing.channel.isOpen() && existing.key.isValid()) {
                // Refresh interface metadata (e.g. prefixLength changes) without reopening the socket.
                existing.iface = active;
                if (existing.fallbackReason != null && binder != null) {
                    // Opportunistically upgrade an EPERM fallback channel in place when the restriction clears
                    // (e.g. VPN turned off on an unchanged WLAN handle) without disrupting live sessions.
                    try {
                        BindResult probe = binder.bind(existing.channel.socket(), active.name);
                        if (probe == null) throw new IOException("NetworkBinder returned null for " + active.name);
                        if (probe.networkHandle != existing.route.networkHandle) {
                            // Underlying Network handle changed mid-sync: retire old socket and recreate below.
                            existing.close();
                            boundChannels.remove(route.key());
                            hasCancelledKeys = true;
                            flushCancelledKeys();
                            existing = null;
                        } else if (probe.networkBound) {
                            existing.networkBound = true;
                            existing.fallbackReason = null;
                            log.accept("IFACE_NETWORK_BIND_RESTORED ip=" + active.ipv4 + " iface=" + active.name
                                    + " handle=" + existing.route.networkHandle);
                        } else if (probe.fallbackReason != null) {
                            existing.fallbackReason = probe.fallbackReason;
                        }
                    } catch (IOException | RuntimeException e) {
                        existing.close();
                        boundChannels.remove(route.key());
                        hasCancelledKeys = true;
                        flushCancelledKeys();
                        allHealthy = false;
                        needsSync = true;
                        log.accept("IFACE_SOCKET_BIND_FAILED ip=" + active.ipv4 + " iface=" + active.name + " " + e);
                        continue;
                    }
                }
                if (existing != null) {
                    operational.add(active);
                    nextActiveRoutes.put(route.key(), route);
                    appendSummary(summary, active.name, existing.fallbackReason != null);
                    continue;
                }
            }
            DatagramChannel ch = null;
            try {
                ch = DatagramChannel.open(StandardProtocolFamily.INET);
                ch.configureBlocking(false);
                ch.setOption(StandardSocketOptions.SO_REUSEADDR, true);
                ch.bind(new InetSocketAddress(InetAddress.getByName(active.ipv4), localPort()));
                BindResult bound;
                if (binder == null) {
                    bound = BindResult.ipOnly(0L, null);
                } else {
                    bound = binder.bind(ch.socket(), active.name);
                    if (bound == null) throw new IOException("NetworkBinder returned null for " + active.name);
                }
                if (bound.fallbackReason != null && overlapping) {
                    throw new IOException("Refusing unpinned IP-only fallback on overlapping LAN subnet (" + bound.fallbackReason + ")");
                }
                RouteId finalRoute = new RouteId(active.name, active.ipv4, bound.networkHandle);
                SelectionKey key = ch.register(selector, SelectionKey.OP_READ, finalRoute);
                BoundChannel replaced = boundChannels.put(finalRoute.key(),
                        new BoundChannel(finalRoute, active, ch, key, bound.networkBound, bound.fallbackReason));
                if (replaced != null) {
                    replaced.close();
                    hasCancelledKeys = true;
                }
                if (bound.fallbackReason != null) {
                    log.accept("IFACE_NETWORK_BIND_FALLBACK ip=" + active.ipv4 + " iface=" + active.name
                            + " handle=" + finalRoute.networkHandle + " " + bound.fallbackReason);
                }
                operational.add(active);
                nextActiveRoutes.put(finalRoute.key(), finalRoute);
                appendSummary(summary, active.name, bound.fallbackReason != null);
                ch = null;
            } catch (IOException | RuntimeException e) {
                allHealthy = false;
                needsSync = true;
                log.accept("IFACE_SOCKET_BIND_FAILED ip=" + active.ipv4 + " iface=" + active.name + " " + e);
            } finally {
                if (ch != null) try { ch.close(); } catch (IOException ignored) {}
            }
        }
        // Retire any socket absent from the final operational set (e.g. handle raced mid-sync).
        for (Iterator<Map.Entry<String, BoundChannel>> it = boundChannels.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, BoundChannel> entry = it.next();
            if (!nextActiveRoutes.containsKey(entry.getKey())) {
                entry.getValue().close();
                it.remove();
                hasCancelledKeys = true;
            }
        }
        flushCancelledKeys();
        // Bump topology generation whenever any previously active route disappeared or changed handle.
        for (String previousKey : activeRoutes.keySet()) {
            if (!nextActiveRoutes.containsKey(previousKey)) {
                topologyGeneration++;
                break;
            }
        }
        activeRoutes = nextActiveRoutes;
        return new SyncResult(operational, allHealthy, topologyGeneration, summary.length() == 0 ? "none" : summary.toString());
    }

    private static void appendSummary(StringBuilder out, String ifaceName, boolean ipOnlyFallback) {
        if (out.length() > 0) out.append(',');
        out.append(ifaceName);
        if (ipOnlyFallback) out.append("(ip-only)");
    }

    /** Single-wait poll across wildcard and every bound interface channel, with bounded per-channel drain. */
    List<Inbound> poll(long timeoutMs) throws IOException {
        if (closed) return Collections.emptyList();
        int ready;
        try {
            ready = timeoutMs <= 0 ? selector.selectNow() : selector.select(timeoutMs);
        } catch (IOException e) {
            if (tcp != null) throw e;
            needsSync = true;
            log.accept("UDP_RECEIVE_FAILED selector " + e);
            return Collections.emptyList();
        }
        if (ready == 0 && selector.selectedKeys().isEmpty()) return Collections.emptyList();
        // Snapshot and clear selectedKeys before processing so closing a faulted channel
        // cannot invalidate a live iterator.
        List<SelectionKey> readyKeys = new ArrayList<>(selector.selectedKeys());
        selector.selectedKeys().clear();
        if (tcp != null) return tcp.poll(readyKeys, MAX_PACKETS_PER_CHANNEL);
        List<Inbound> packets = Collections.emptyList();
        for (SelectionKey key : readyKeys) {
            if (!key.isValid() || !key.isReadable()) continue;
            DatagramChannel ch = (DatagramChannel) key.channel();
            Object attachment = key.attachment();
            boolean isWildcard = ch == wildcard;
            for (int drained = 0; drained < MAX_PACKETS_PER_CHANNEL; drained++) {
                receiveBuffer.clear();
                SocketAddress rawSender;
                try {
                    rawSender = ch.receive(receiveBuffer);
                } catch (IOException error) {
                    log.accept("UDP_RECEIVE_FAILED " + error);
                    if (isWildcard) {
                        markWildcardFault();
                    } else if (attachment instanceof RouteId) {
                        RouteId failedRoute = (RouteId) attachment;
                        BoundChannel broken = boundChannels.remove(failedRoute.key());
                        if (broken != null) {
                            broken.close();
                            hasCancelledKeys = true;
                        }
                        Map<String, RouteId> remaining = new LinkedHashMap<>(activeRoutes);
                        if (remaining.remove(failedRoute.key()) != null) {
                            activeRoutes = remaining;
                            topologyGeneration++;
                        }
                        needsSync = true;
                    }
                    break;
                }
                if (rawSender == null) break;
                if (isWildcard) wildcardReceiveErrors = 0;
                if (!(rawSender instanceof InetSocketAddress)) continue;
                InetSocketAddress sender = (InetSocketAddress) rawSender;
                receiveBuffer.flip();
                byte[] data = Arrays.copyOf(receiveBuffer.array(), receiveBuffer.limit());
                RouteId route = resolveInboundRoute(attachment, sender);
                if (packets.isEmpty()) packets = new ArrayList<>(4);
                packets.add(new Inbound(route, sender, data));
            }
        }
        return packets;
    }

    private RouteId activeRouteFor(BridgeNetwork.Active active) {
        if (active == null) return null;
        for (RouteId route : activeRoutes.values()) {
            if (route.ifaceName.equals(active.name) && route.ipv4.equals(active.ipv4)) return route;
        }
        return null;
    }

    /**
     * Resolves an inbound datagram's route against ALL physical candidate interfaces (including
     * ones whose bind failed), never collapsing ambiguous multi-interface traffic onto a sole
     * surviving bound channel.
     */
    private RouteId resolveInboundRoute(Object attachment, InetSocketAddress sender) {
        if (attachment instanceof RouteId) {
            RouteId pinned = (RouteId) attachment;
            return activeRoutes.containsKey(pinned.key()) ? pinned : RouteId.AMBIGUOUS;
        }
        if (discoveredInterfaces.isEmpty() || activeRoutes.isEmpty()) return RouteId.AMBIGUOUS;
        if (discoveredInterfaces.size() == 1) {
            RouteId only = activeRouteFor(discoveredInterfaces.get(0));
            return only != null ? only : RouteId.AMBIGUOUS;
        }
        String remoteHost = sender.getAddress() != null ? sender.getAddress().getHostAddress() : sender.getHostString();
        BridgeNetwork.Active unique = BridgeNetwork.matchUniqueSubnet(discoveredInterfaces, remoteHost);
        if (unique != null) {
            RouteId matched = activeRouteFor(unique);
            return matched != null ? matched : RouteId.AMBIGUOUS;
        }
        return RouteId.AMBIGUOUS;
    }

    boolean hasRoute(RouteId route) {
        if (tcp != null) return tcp.hasRoute(route);
        return route != null && route.isPinned() && activeRoutes.containsKey(route.key());
    }

    void expireUnsubscribedStream(long nowMs, boolean subscribed) {
        if (tcp != null) tcp.expireUnsubscribed(nowMs, subscribed);
    }

    void disconnectStream() {
        if (tcp != null) tcp.disconnect();
    }

    /**
     * Invites a pinned unicast follow-up for an ambiguous multicast DISCOVER_DAEMON by sending
     * ONLY the mode advert from operational bound channels whose subnet contains target.
     * Never sends when zero routes are operational and never uses the wildcard socket.
     */
    int sendMatchingSubnetDiscovery(InetSocketAddress target, byte[] advert) {
        if (closed || activeRoutes.isEmpty() || target == null || advert == null) return 0;
        String remoteHost = target.getAddress() != null ? target.getAddress().getHostAddress() : target.getHostString();
        int sent = 0;
        for (BoundChannel bound : boundChannels.values()) {
            if (!bound.channel.isOpen() || !activeRoutes.containsKey(bound.route.key())) continue;
            if (!BridgeNetwork.sameSubnet(bound.iface.ipv4, bound.iface.prefixLength, remoteHost)) continue;
            try {
                int written = bound.channel.send(ByteBuffer.wrap(advert), target);
                if (written == advert.length) sent++;
            } catch (IOException error) {
                log.accept("DISCOVERY_REPLY_FAILED route=" + bound.route + " " + error);
            }
        }
        return sent;
    }

    /** Sends strictly via the peer's exact operational pinned route; never falls back to wildcard. */
    void send(RouteId route, byte[] payload, InetSocketAddress target) throws IOException {
        send(route, payload, target, false);
    }

    /** False means a new tracking sample was dropped rather than queued behind a slow stream. */
    boolean send(RouteId route, byte[] payload, InetSocketAddress target, boolean tracking) throws IOException {
        if (closed) throw new IOException("Transport closed");
        if (route == null || !route.isPinned()) {
            throw new IOException("Refusing to send on unresolved route");
        }
        if (tcp != null) return tcp.send(route, payload, target, tracking);
        BoundChannel bound = boundChannels.get(route.key());
        if (bound == null || !bound.channel.isOpen() || !activeRoutes.containsKey(route.key())) {
            throw new IOException("Local route lost or unavailable: " + route);
        }
        int written = bound.channel.send(ByteBuffer.wrap(payload), target);
        if (written < payload.length) throw new IOException("UDP send buffer full");
        return true;
    }

    private void closeAllBound() {
        if (!boundChannels.isEmpty()) hasCancelledKeys = true;
        for (BoundChannel bound : boundChannels.values()) bound.close();
        boundChannels.clear();
    }

    @Override public void close() {
        closed = true;
        if (tcp != null) tcp.close();
        closeAllBound();
        closeWildcard();
        try { selector.close(); } catch (IOException ignored) {}
    }
}

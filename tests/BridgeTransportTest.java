package dev.pico.facialprobe;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Live loopback & multicast UDP transport tests: IPv4 wildcard under IPv6-default,
 * zero-operational refusal, physical-candidate ambiguity, route ownership isolation,
 * binder failure, same-IP handle roam, and post-replacement multicast ingress recovery.
 */
public final class BridgeTransportTest {
    private static final String MULTICAST_HOST = "239.255.255.250";
    private static int checks;
    private static void check(boolean condition, String reason) {
        checks++; if (!condition) throw new AssertionError("BridgeTransportTest #" + checks + ": " + reason);
    }

    private static BridgeNetwork.Active findMulticastCandidate() throws Exception {
        Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
        BridgeNetwork.Active loopbackFallback = null;
        while (all != null && all.hasMoreElements()) {
            NetworkInterface iface = all.nextElement();
            if (!iface.isUp() || !iface.supportsMulticast()) continue;
            for (InterfaceAddress ia : iface.getInterfaceAddresses()) {
                InetAddress addr = ia.getAddress();
                if (!(addr instanceof Inet4Address)) continue;
                String ip = addr.getHostAddress();
                BridgeNetwork.Active active = new BridgeNetwork.Active(
                        iface.getName(), ip, ia.getNetworkPrefixLength(), ip.startsWith("169.254."), iface);
                if (iface.isLoopback()) {
                    if (loopbackFallback == null) loopbackFallback = active;
                } else if (!BridgeNetwork.isIgnored(iface.getName())) {
                    return active;
                }
            }
        }
        return loopbackFallback;
    }

    public static void main(String[] args) throws Exception {
        int fixedPort;
        try (DatagramSocket probe = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            fixedPort = probe.getLocalPort();
        }
        List<String> logs = new ArrayList<>();
        AtomicInteger bindCalls = new AtomicInteger();
        AtomicBoolean failBind = new AtomicBoolean(false);
        AtomicBoolean returnNullResult = new AtomicBoolean(false);
        AtomicBoolean epermFallback = new AtomicBoolean(false);
        AtomicBoolean failSecondary = new AtomicBoolean(false);
        AtomicLong networkHandle = new AtomicLong(101L);
        AtomicLong midSyncBindHandle = new AtomicLong(0L);
        final String syntheticSecondary = "bridge_test_secondary0";
        BridgeTransport.NetworkBinder binder = new BridgeTransport.NetworkBinder() {
            @Override public BridgeTransport.BindResult bind(DatagramSocket sock, String ifaceName) throws IOException {
                bindCalls.incrementAndGet();
                if (returnNullResult.get()) return null;
                if (failBind.get()) throw new IOException("Simulated Network.bindSocket failure");
                if (failSecondary.get() && syntheticSecondary.equals(ifaceName)) {
                    throw new IOException("Simulated secondary bind failure");
                }
                long handle = syntheticSecondary.equals(ifaceName) ? 202L : networkHandle.get();
                if (!syntheticSecondary.equals(ifaceName) && midSyncBindHandle.get() != 0L) {
                    handle = midSyncBindHandle.getAndSet(0L);
                    networkHandle.set(handle);
                }
                if (epermFallback.get() && !syntheticSecondary.equals(ifaceName)) {
                    java.net.SocketException err = new java.net.SocketException(
                            "Binding socket to network " + handle + " failed: EPERM (Operation not permitted)");
                    if (BridgeTransport.hasEpermMessage(err)) {
                        return BridgeTransport.BindResult.ipOnly(handle, "vpn=true error=" + err);
                    }
                    throw err;
                }
                return BridgeTransport.BindResult.bound(handle);
            }
            @Override public long handleFor(String ifaceName) {
                return syntheticSecondary.equals(ifaceName) ? 202L : networkHandle.get();
            }
        };
        BridgeNetwork.Active loopback = new BridgeNetwork.Active("lo0", "127.0.0.1", 8, false, null);
        byte[] discover = "DISCOVER_DAEMON".getBytes(StandardCharsets.US_ASCII);
        byte[] reply = "PXR_MODE mode=normal".getBytes(StandardCharsets.US_ASCII);

        try (BridgeTransport transport = new BridgeTransport(fixedPort, MULTICAST_HOST, binder, logs::add);
             DatagramSocket client = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            client.setSoTimeout(1000);
            check(transport.localPort() == fixedPort, "Fixed IPv4 wildcard port bound (including under -Djava.net.preferIPv6Addresses=true)");

            // 1. Failing Network.bindSocket -> zero operational routes; wildcard packet is unresolved AND sending is refused
            failBind.set(true);
            BridgeTransport.SyncResult failedSync = transport.sync(Collections.singletonList(loopback), true);
            check(!failedSync.allHealthy && failedSync.operational.isEmpty() && !transport.hasOperationalRoutes() && transport.needsSync(),
                    "Failed Android Network.bindSocket leaves zero operational routes and requests retry");
            client.send(new DatagramPacket(discover, discover.length, InetAddress.getByName("127.0.0.1"), fixedPort));
            List<BridgeTransport.Inbound> whileZeroRoutes = transport.poll(500);
            check(whileZeroRoutes.size() == 1 && !whileZeroRoutes.get(0).route.isPinned(),
                    "Inbound received on wildcard while zero routes are operational is NOT pinned");
            boolean refusedAmbiguousSend = false;
            try {
                transport.send(BridgeTransport.RouteId.AMBIGUOUS, reply, whileZeroRoutes.get(0).sender);
            } catch (IOException expected) {
                refusedAmbiguousSend = true;
            }
            check(refusedAmbiguousSend, "send() refuses to transmit on unresolved/AMBIGUOUS route when zero routes are operational");
            check(transport.sendMatchingSubnetDiscovery(whileZeroRoutes.get(0).sender, reply) == 0,
                    "sendMatchingSubnetDiscovery() sends zero packets when no route is operational");
            failBind.set(false);

            // 2. Retry succeeds once binder recovers
            BridgeTransport.SyncResult synced = transport.sync(Collections.singletonList(loopback), false);
            check(synced.allHealthy && synced.operational.size() == 1 && transport.hasOperationalRoutes(),
                    "Loopback interface operational once binder succeeds");
            check(bindCalls.get() == 2, "Binder retried and succeeded");

            // 3. Live two-way handshake on fixed port -> reply comes from exact 127.0.0.1:fixedPort
            client.send(new DatagramPacket(discover, discover.length, InetAddress.getByName("127.0.0.1"), fixedPort));
            List<BridgeTransport.Inbound> received = transport.poll(500);
            check(received.size() == 1, "Received DISCOVER_DAEMON on single-selector poll");
            BridgeTransport.RouteId initialRoute = received.get(0).route;
            check(initialRoute.isPinned() && "127.0.0.1".equals(initialRoute.ipv4) && initialRoute.networkHandle == 101L,
                    "Inbound captures exact route identity including Android networkHandle");
            check(transport.hasRoute(initialRoute), "Route is active");

            transport.send(initialRoute, reply, received.get(0).sender);
            byte[] buf = new byte[64];
            DatagramPacket response = new DatagramPacket(buf, buf.length);
            client.receive(response);
            check("127.0.0.1".equals(response.getAddress().getHostAddress()) && response.getPort() == fixedPort,
                    "Reply originates from exact receiving IP and fixed port");
            check(new String(buf, 0, response.getLength(), StandardCharsets.US_ASCII).equals("PXR_MODE mode=normal"),
                    "Reply payload intact");

            // 4. Route ownership isolation gate (prevents cross-LAN same-IP hijack or STOP)
            BridgeTransport.RouteId otherLanRoute = new BridgeTransport.RouteId("eth0", "192.168.1.20", 202L);
            BridgeTransport.RouteId roamedSameIpRoute = new BridgeTransport.RouteId("lo0", "127.0.0.1", 102L);
            check(!BridgeTransport.routePermits(false, BridgeTransport.RouteId.AMBIGUOUS, BridgeTransport.RouteId.AMBIGUOUS),
                    "Unresolved route never enters protocol state machine");
            check(BridgeTransport.routePermits(false, BridgeTransport.RouteId.AMBIGUOUS, initialRoute),
                    "First pinned route establishes session");
            check(BridgeTransport.routePermits(true, initialRoute, initialRoute),
                    "Established session accepts controls on its own pinned route");
            check(!BridgeTransport.routePermits(true, initialRoute, otherLanRoute),
                    "Established session rejects controls from a different LAN route even if remote IP:port matches");
            check(!BridgeTransport.routePermits(true, initialRoute, roamedSameIpRoute),
                    "Established session rejects controls from a replaced network handle with identical IP");
            check(!BridgeTransport.routePermits(true, initialRoute, BridgeTransport.RouteId.AMBIGUOUS),
                    "Established session rejects unresolved wildcard controls");

            // 4b. Unclean VRCFT restart with new PXR_SUB ID (no STOP) using the exact service dispatch path:
            //     ambiguous DISCOVER -> delayed duplicate PXR_SUB(A) -> PXR_SUB(B) within 5s must replace A with new epoch & ACK.
            PeerProtocol peer = new PeerProtocol();
            byte[] subA = "PXR_SUB id=aaaaaaaaaaaaaaaa mask=3".getBytes(StandardCharsets.US_ASCII);
            byte[] subB = "PXR_SUB id=bbbbbbbbbbbbbbbb mask=3".getBytes(StandardCharsets.US_ASCII);
            byte[] subC = "PXR_SUB id=cccccccccccccccc mask=3".getBytes(StandardCharsets.US_ASCII);
            byte[] stop = "STOP".getBytes(StandardCharsets.US_ASCII);
            peer.armPendingDiscovery("192.168.1.50:9030", 1000);
            check(peer.receivePinned("192.168.1.50:9030", subA, 1050),
                    "Ambiguous multicast discovery completes via pinned PXR_SUB(A)");
            check(peer.subscribed() && peer.takeDiscovery() && peer.takeSubscriptionReply() && !peer.takeReplacedSubscription(),
                    "Initial subscription A active");
            check(peer.updateSelection(3, 1_000_000L), "Initial epoch established for A");
            long epochA = peer.epoch();
            // Same-IP PC on other LAN is blocked by routePermits before PeerProtocol sees subC
            check(!BridgeTransport.routePermits(peer.connected(), initialRoute, otherLanRoute),
                    "Other LAN PC with same IP:port cannot replace subscription A");
            // Restarted receiver sends ambiguous DISCOVER -> arms 5s window without resetting A
            peer.armPendingDiscovery("192.168.1.50:9030", 2000);
            // Delayed duplicate PXR_SUB(A) arrives on pin -> acknowledged without resetting epoch OR consuming the 5s window!
            check(peer.receivePinned("192.168.1.50:9030", subA, 2100),
                    "Delayed duplicate PXR_SUB(A) accepted during armed window");
            check(!peer.takeDiscovery() && !peer.takeReplacedSubscription() && peer.takeSubscriptionReply()
                            && !peer.updateSelection(3, 2_000_000L) && peer.epoch() == epochA,
                    "Duplicate A keeps active epoch and does not reset session");
            // Follow-up PXR_SUB(B) arrives within 5s on the same pin -> commits replacement with new epoch & ACK!
            check(BridgeTransport.routePermits(peer.connected(), initialRoute, initialRoute),
                    "Existing pinned route is permitted for restarted receiver");
            check(peer.receivePinned("192.168.1.50:9030", subB, 2200),
                    "PXR_SUB(B) after delayed duplicate A still commits replacement within 5s window");
            check(peer.takeDiscovery() && peer.takeReplacedSubscription() && peer.takeSubscriptionReply(),
                    "Replacement B sets discovery, replaced flag, and reply");
            check(peer.updateSelection(3, 3_000_000L) && peer.epoch() > epochA,
                    "Replacement B advances to a fresh epoch");
            String ackB = new String(peer.acknowledgement(), StandardCharsets.US_ASCII);
            check(ackB.contains("id=bbbbbbbbbbbbbbbb") && ackB.contains(String.format(java.util.Locale.ROOT, "epoch=%016x", peer.epoch())),
                    "Replacement B ACK carries new ID and fresh epoch");
            // Window was consumed by committing B -> late PXR_SUB(C) without fresh DISCOVER is rejected
            check(!peer.receivePinned("192.168.1.50:9030", subC, 2300),
                    "Armed window is consumed after replacement B commits; late subC is rejected");
            // STOP invalidates any armed rediscovery window
            peer.armPendingDiscovery("192.168.1.50:9030", 3000);
            check(peer.receivePinned("192.168.1.50:9030", stop, 3100) && !peer.connected(),
                    "STOP disconnects peer");
            check(!peer.receivePinned("192.168.1.50:9030", subC, 3200),
                    "STOP invalidates armed pending discovery window");

            // 5. Ambiguous discovery reply invites pinned unicast ONLY on matching operational channels
            int invited = transport.sendMatchingSubnetDiscovery(received.get(0).sender, reply);
            check(invited == 1, "Matching operational bound channel sends discovery advert");
            DatagramPacket advertResp = new DatagramPacket(buf, buf.length);
            client.receive(advertResp);
            check("127.0.0.1".equals(advertResp.getAddress().getHostAddress()) && advertResp.getPort() == fixedPort,
                    "Discovery advert originates from bound operational channel IP and fixed port");
            int unrelatedInvited = transport.sendMatchingSubnetDiscovery(
                    new InetSocketAddress(InetAddress.getByName("10.99.99.5"), 54321), reply);
            check(unrelatedInvited == 0, "Unmatched remote subnet does not send adverts on unrelated LAN");

            // 6. Network roam with SAME IP (networkHandle 101 -> 102) invalidates old route identity
            networkHandle.set(102L);
            BridgeTransport.SyncResult roamed = transport.sync(Collections.singletonList(loopback), false);
            check(roamed.allHealthy && roamed.topologyGeneration > synced.topologyGeneration,
                    "Same-IP network replacement advances topology generation");
            check(!transport.hasRoute(initialRoute),
                    "Old route identity (handle 101) is invalidated even though IP 127.0.0.1 stayed identical");
            boolean rejectedOldHandle = false;
            try {
                transport.send(initialRoute, reply, received.get(0).sender);
            } catch (IOException expected) {
                rejectedOldHandle = expected.getMessage() != null && expected.getMessage().contains("Local route lost");
            }
            check(rejectedOldHandle, "Send on replaced networkHandle fails explicitly instead of leaking onto new LAN");

            // 7. Complete route loss clears operational list
            BridgeTransport.SyncResult lost = transport.sync(Collections.emptyList(), true);
            check(lost.operational.isEmpty() && !transport.hasOperationalRoutes() && !transport.hasRoute(roamedSameIpRoute),
                    "Complete route loss empties operational list and invalidates all routes");

            // 7b. EPERM fallback keeps IP-bound channel operational without periodic churn, and still invalidates on roam
            check(BridgeTransport.hasEpermMessage(new java.net.SocketException(
                            "Binding socket to network 101 failed: EPERM (Operation not permitted)")),
                    "hasEpermMessage detects EPERM SocketException");
            check(BridgeTransport.hasEpermMessage(new IOException("outer", new IOException("Operation not permitted"))),
                    "hasEpermMessage walks cause chain");
            check(!BridgeTransport.hasEpermMessage(new java.net.SocketException(
                            "Binding socket to network 101 failed: ENONET (Machine is not on the network)")),
                    "hasEpermMessage rejects ENONET");
            check(!BridgeTransport.hasEpermMessage(null), "hasEpermMessage handles null");

            networkHandle.set(103L);
            epermFallback.set(true);
            int callsBeforeFallback = bindCalls.get();
            long fallbackLogsBefore = logs.stream().filter(l -> l.startsWith("IFACE_NETWORK_BIND_FALLBACK")).count();
            BridgeTransport.SyncResult fallbackSync = transport.sync(Collections.singletonList(loopback), true);
            check(fallbackSync.allHealthy && fallbackSync.operational.size() == 1
                            && transport.hasOperationalRoutes() && !transport.needsSync(),
                    "EPERM fallback keeps route operational and avoids retry storm");
            check("lo0(ip-only)".equals(fallbackSync.interfaceSummary),
                    "EPERM fallback annotates interface summary as ip-only");
            check(bindCalls.get() == callsBeforeFallback + 1, "Binder called once for fallback channel");
            check(logs.stream().filter(l -> l.startsWith("IFACE_NETWORK_BIND_FALLBACK")).count() == fallbackLogsBefore + 1,
                    "Fallback warning logged once on channel creation");

            // Periodic reconcile on same handle keeps fallback route stable without topology churn or duplicate fallback logs
            int genBeforeReconcile = fallbackSync.topologyGeneration;
            BridgeTransport.SyncResult reconciled = transport.sync(Collections.singletonList(loopback), false);
            check(reconciled.allHealthy && reconciled.topologyGeneration == genBeforeReconcile
                            && "lo0(ip-only)".equals(reconciled.interfaceSummary),
                    "Periodic reconcile keeps fallback route stable without topology churn");
            check(logs.stream().filter(l -> l.startsWith("IFACE_NETWORK_BIND_FALLBACK")).count() == fallbackLogsBefore + 1,
                    "Periodic reconcile does not duplicate fallback warning");

            // Live UDP roundtrip works on IP-only fallback channel
            client.send(new DatagramPacket(discover, discover.length, InetAddress.getByName("127.0.0.1"), fixedPort));
            List<BridgeTransport.Inbound> fallbackInbound = transport.poll(500);
            check(fallbackInbound.size() == 1 && fallbackInbound.get(0).route.isPinned()
                            && fallbackInbound.get(0).route.networkHandle == 103L,
                    "Fallback channel receives pinned inbound with real topology handle");
            BridgeTransport.RouteId fallbackRoute = fallbackInbound.get(0).route;
            transport.send(fallbackRoute, reply, fallbackInbound.get(0).sender);
            DatagramPacket fallbackResp = new DatagramPacket(buf, buf.length);
            client.receive(fallbackResp);
            check("127.0.0.1".equals(fallbackResp.getAddress().getHostAddress()) && fallbackResp.getPort() == fixedPort,
                    "Fallback channel replies from bound IP and port");

            // Same-handle recovery (VPN turned off without handle change) upgrades in place without evicting peer
            long restoredLogsBefore = logs.stream().filter(l -> l.startsWith("IFACE_NETWORK_BIND_RESTORED")).count();
            epermFallback.set(false);
            BridgeTransport.SyncResult sameHandleUpgraded = transport.sync(Collections.singletonList(loopback), false);
            check(sameHandleUpgraded.allHealthy && sameHandleUpgraded.topologyGeneration == genBeforeReconcile
                            && "lo0".equals(sameHandleUpgraded.interfaceSummary),
                    "Same-handle recovery upgrades fallback channel in place without topology churn");
            check(transport.hasRoute(fallbackRoute), "Same-handle recovery keeps existing pinned route active");
            check(logs.stream().filter(l -> l.startsWith("IFACE_NETWORK_BIND_RESTORED")).count() == restoredLogsBefore + 1,
                    "Same-handle recovery logs IFACE_NETWORK_BIND_RESTORED");
            int callsAfterUpgrade = bindCalls.get();
            BridgeTransport.SyncResult postUpgradeReconcile = transport.sync(Collections.singletonList(loopback), false);
            check(postUpgradeReconcile.allHealthy && bindCalls.get() == callsAfterUpgrade,
                    "Routine reconcile stops probing binder once channel is network-bound");

            // Prefix-only change (/8 -> /24) refreshes discovery subnet matching without reopening socket
            BridgeNetwork.Active narrowedLoopback = new BridgeNetwork.Active("lo0", "127.0.0.1", 24, false, null);
            BridgeTransport.SyncResult narrowed = transport.sync(Collections.singletonList(narrowedLoopback), false);
            check(narrowed.allHealthy && narrowed.topologyGeneration == genBeforeReconcile
                            && bindCalls.get() == callsAfterUpgrade,
                    "Prefix-only change reuses existing socket without churn");
            check(transport.sendMatchingSubnetDiscovery(
                            new InetSocketAddress(InetAddress.getByName("127.0.1.5"), 54321), reply) == 0,
                    "Discovery respects narrowed /24 prefix instead of stale /8");

            // Mid-sync handle race: handle changes inside bind() -> retired socket is pruned and topology bumps
            int genBeforeMidRace = narrowed.topologyGeneration;
            networkHandle.set(104L);
            midSyncBindHandle.set(105L);
            BridgeTransport.SyncResult midRace = transport.sync(Collections.singletonList(loopback), false);
            check(midRace.allHealthy && midRace.topologyGeneration > genBeforeMidRace,
                    "Mid-sync handle change advances topology generation");
            check(!transport.hasRoute(fallbackRoute) && !transport.hasRoute(new BridgeTransport.RouteId("lo0", "127.0.0.1", 104L))
                            && transport.hasRoute(new BridgeTransport.RouteId("lo0", "127.0.0.1", 105L)),
                    "Only final handle 105 remains active after mid-sync handle race");
            check(transport.sendMatchingSubnetDiscovery(fallbackInbound.get(0).sender, reply) == 1,
                    "Retired socket from mid-sync handle race does not emit duplicate discovery replies");
            DatagramPacket raceResp = new DatagramPacket(buf, buf.length);
            client.receive(raceResp);

            // Overlapping-subnet multi-LAN refuses EPERM fallback (preserves cross-LAN isolation)
            networkHandle.set(106L);
            epermFallback.set(true);
            BridgeNetwork.Active overlappingPeerIface = new BridgeNetwork.Active(
                    syntheticSecondary, "127.0.0.2", 8, false, null);
            failSecondary.set(true);
            BridgeTransport.SyncResult refusedOverlap = transport.sync(
                    Arrays.asList(loopback, overlappingPeerIface), false);
            check(!refusedOverlap.allHealthy && refusedOverlap.operational.isEmpty() && !transport.hasOperationalRoutes(),
                    "EPERM fallback is refused when another physical LAN candidate has an overlapping subnet");
            failSecondary.set(false);
            epermFallback.set(false);

            // Non-null binder returning null BindResult fails closed
            networkHandle.set(107L);
            returnNullResult.set(true);
            BridgeTransport.SyncResult nullBound = transport.sync(Collections.singletonList(loopback), false);
            check(!nullBound.allHealthy && nullBound.operational.isEmpty() && !transport.hasOperationalRoutes(),
                    "Null BindResult from non-null binder fails closed");
            returnNullResult.set(false);
        }

        // 8. Real multicast ingress recovery after wildcard replacement + physical-candidate ambiguity check
        BridgeNetwork.Active mcastIface = findMulticastCandidate();
        check(mcastIface != null, "Host has at least one IPv4 multicast-capable interface for recovery test");
        int mcastPort;
        try (DatagramSocket probe = new DatagramSocket(new InetSocketAddress(mcastIface.ipv4, 0))) {
            mcastPort = probe.getLocalPort();
        }
        List<String> mcastLogs = new ArrayList<>();
        try (BridgeTransport transport = new BridgeTransport(mcastPort, MULTICAST_HOST, binder, mcastLogs::add);
             MulticastSocket mcastClient = new MulticastSocket(new InetSocketAddress(mcastIface.ipv4, 0))) {
            mcastClient.setSoTimeout(1500);
            mcastClient.setNetworkInterface(mcastIface.iface);
            mcastClient.setTimeToLive(1);

            // 8a. First verify physical-candidate ambiguity: operational primary + failed same-subnet secondary
            //     must NOT collapse multicast ingress onto the sole surviving channel.
            failSecondary.set(true);
            BridgeNetwork.Active failedSameSubnet = new BridgeNetwork.Active(
                    syntheticSecondary, mcastIface.ipv4, mcastIface.prefixLength, false, null);
            BridgeTransport.SyncResult degraded = transport.sync(Arrays.asList(mcastIface, failedSameSubnet), true);
            check(!degraded.allHealthy && degraded.operational.size() == 1 && transport.activeMulticastJoins() == 1,
                    "Primary operational with multicast joined while failed secondary is excluded");
            mcastClient.send(new DatagramPacket(discover, discover.length, InetAddress.getByName(MULTICAST_HOST), mcastPort));
            List<BridgeTransport.Inbound> ambiguousMcast = transport.poll(1000);
            check(!ambiguousMcast.isEmpty() && !ambiguousMcast.get(0).route.isPinned(),
                    "Multicast ingress stays AMBIGUOUS when physical candidates have an equal-prefix tie with a failed secondary");
            failSecondary.set(false);

            // 8b. Re-sync to sole multicast interface, inject 3 wildcard faults, reopen, and verify real multicast ingress!
            BridgeTransport.SyncResult healthy = transport.sync(Collections.singletonList(mcastIface), true);
            check(healthy.allHealthy && transport.activeMulticastJoins() == 1, "Multicast group joined cleanly");
            transport.markWildcardFault();
            transport.markWildcardFault();
            check(!transport.needsSync() && transport.activeMulticastJoins() == 1,
                    "Transient wildcard faults below threshold keep multicast membership");
            transport.markWildcardFault();
            check(transport.needsSync() && transport.activeMulticastJoins() == 0,
                    "Third wildcard fault closes wildcard and drops stale membership");

            BridgeTransport.SyncResult recovered = transport.sync(Collections.singletonList(mcastIface), false);
            check(recovered.allHealthy && !transport.needsSync() && transport.localPort() == mcastPort
                            && transport.activeMulticastJoins() == 1,
                    "Wildcard reopened on same fixed port with multicast group membership restored");
            check(mcastLogs.stream().anyMatch(l -> l.startsWith("WILDCARD_REOPENED")), "Wildcard replacement logged");

            // Send DISCOVER_DAEMON strictly to multicast group 239.255.255.250:mcastPort (cannot hit unicast channel)
            mcastClient.send(new DatagramPacket(discover, discover.length, InetAddress.getByName(MULTICAST_HOST), mcastPort));
            List<BridgeTransport.Inbound> afterRecovery = transport.poll(1000);
            check(afterRecovery.size() >= 1 && afterRecovery.get(0).route.isPinned(),
                    "Post-replacement discovery received via multicast group 239.255.255.250 and resolved to pinned route");
            transport.send(afterRecovery.get(0).route, reply, afterRecovery.get(0).sender);
            byte[] buf = new byte[64];
            DatagramPacket recoveredReply = new DatagramPacket(buf, buf.length);
            mcastClient.receive(recoveredReply);
            check(mcastIface.ipv4.equals(recoveredReply.getAddress().getHostAddress()) && recoveredReply.getPort() == mcastPort,
                    "Unicast reply after multicast recovery retains exact interface IP and fixed port");
        }
        System.out.println("PASS: " + checks + " live UDP transport, IPv4-bind, route-isolation, ambiguity, and multicast-recovery checks");
    }
}

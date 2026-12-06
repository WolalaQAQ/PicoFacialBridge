package dev.pico.facialprobe;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Single-peer session and subscription state machine; payloads and source endpoint must match exactly. */
final class PeerProtocol {
    static final byte[] PING = new byte[]{'M','A','R','C','O',0};
    static final byte[] DISCOVER = "DISCOVER_DAEMON".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] POLO = "POLO".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] STOP = "STOP".getBytes(StandardCharsets.US_ASCII);
    private static final String SUBSCRIBE = "PXR_SUB id=[0-9a-f]{16} mask=[0-3]";
    private static final long PENDING_DISCOVERY_WINDOW_MS = 5000L;

    static boolean isDiscover(byte[] bytes) { return Arrays.equals(bytes, DISCOVER); }
    static boolean isSubscribe(byte[] bytes) {
        return bytes != null && new String(bytes, StandardCharsets.US_ASCII).matches(SUBSCRIBE);
    }
    private String endpoint;
    private boolean awaiting;
    private boolean discovery;
    private boolean subscriptionReply;
    private long firstPing, nextPing;
    private String subscriptionId;
    private int requestedMask, effectiveMask = -1;
    private long epoch;
    private String pendingDiscoverySender;
    private long pendingDiscoveryUntilMs;
    private boolean replacedSubscription;

    boolean matchesSubscription(byte[] bytes) {
        if (!subscribed() || bytes == null) return false;
        String control = new String(bytes, StandardCharsets.US_ASCII);
        if (!control.matches(SUBSCRIBE)) return false;
        return subscriptionId.equals(control.substring(11, 27))
                && requestedMask == (control.charAt(33) - '0');
    }

    /** Arms a 5-second window for a follow-up pinned PXR_SUB after ambiguous multicast discovery. */
    void armPendingDiscovery(String sender, long nowMs) {
        if (sender == null || sender.isEmpty()) return;
        pendingDiscoverySender = sender;
        pendingDiscoveryUntilMs = nowMs + PENDING_DISCOVERY_WINDOW_MS;
    }

    boolean takeReplacedSubscription() {
        boolean result = replacedSubscription;
        replacedSubscription = false;
        return result;
    }

    /**
     * Dispatches a control packet that arrived on a verified pinned route (already checked by
     * BridgeTransport.routePermits). A matching duplicate PXR_SUB does NOT consume the armed
     * rediscovery window; only committing a fresh/replacement handshake consumes it.
     */
    boolean receivePinned(String sender, byte[] bytes, long nowMs) {
        replacedSubscription = false;
        if (pendingDiscoverySender != null && nowMs > pendingDiscoveryUntilMs) {
            pendingDiscoverySender = null;
            pendingDiscoveryUntilMs = 0;
        }
        if (sender != null && sender.equals(pendingDiscoverySender)
                && nowMs <= pendingDiscoveryUntilMs && isSubscribe(bytes)) {
            if (endpoint != null && !endpoint.equals(sender)) return false;
            if (matchesSubscription(bytes)) {
                return receive(sender, bytes, nowMs);
            }
            boolean replacing = connected() && subscribed();
            boolean accepted = receive(sender, DISCOVER, nowMs) && receive(sender, bytes, nowMs);
            if (accepted) {
                pendingDiscoverySender = null;
                pendingDiscoveryUntilMs = 0;
                replacedSubscription = replacing;
            }
            return accepted;
        }
        boolean accepted = receive(sender, bytes, nowMs);
        if (accepted && isDiscover(bytes)) {
            pendingDiscoverySender = null;
            pendingDiscoveryUntilMs = 0;
        }
        return accepted;
    }

    /** No tracking datagram is sent before the PC has subscribed. */
    boolean subscribed() { return subscriptionId != null; }
    int requestedMask() { return requestedMask; }
    int effectiveMask(int local) { return local & requestedMask; }
    long epoch() { return epoch; }
    /** Advances the epoch whenever the effective channels change; true when the caller must reset. */
    boolean updateSelection(int local, long nowNanos) {
        if (!subscribed()) return false;
        int selected = effectiveMask(local);
        if (selected == effectiveMask) return false;
        effectiveMask = selected;
        epoch = Math.max(epoch + 1, nowNanos);
        return true;
    }
    /** Advances the epoch and queues a fresh ACK when expression availability changes at the same channel mask. */
    boolean advanceEpoch(long nowNanos) {
        if (!subscribed()) return false;
        epoch = Math.max(epoch + 1, nowNanos);
        subscriptionReply = true;
        return true;
    }
    byte[] acknowledgement() {
        return ("PXR_SUB_ACK id=" + subscriptionId + " mask=" + effectiveMask + " epoch="
                + String.format(java.util.Locale.ROOT, "%016x", epoch)).getBytes(StandardCharsets.US_ASCII);
    }

    boolean connected() { return endpoint != null; }
    boolean receive(String sender, byte[] bytes, long now) {
        if (endpoint != null && !endpoint.equals(sender)) return false;
        if (Arrays.equals(bytes, DISCOVER)) {
            endpoint = sender; awaiting = false; nextPing = now; discovery = true;
            clearSubscription();
            return true;
        }
        if (endpoint == null) return false;
        String control = new String(bytes, StandardCharsets.US_ASCII);
        if (control.matches(SUBSCRIBE)) {
            String id = control.substring(11, 27);
            int mask = control.charAt(33) - '0';
            // PC ownership/configuration is fixed until rediscovery; delayed control cannot
            // replace either the subscription identity or its demand within the same session.
            if (subscriptionId != null && (!subscriptionId.equals(id) || requestedMask != mask)) return false;
            if (subscriptionId == null) { subscriptionId = id; requestedMask = mask; effectiveMask = -1; }
            subscriptionReply = true;
            return true;
        }
        if (Arrays.equals(bytes, POLO)) { awaiting = false; nextPing = now + 25000; return true; }
        if (Arrays.equals(bytes, STOP)) { clear(); return true; }
        return false;
    }
    boolean shouldPing(long now) { return connected() && now >= nextPing; }
    void pingSent(long now) { if (!awaiting) firstPing = now; awaiting = true; nextPing = now + 5000; }
    boolean expired(long now) { return connected() && awaiting && now - firstPing >= 25000; }
    /** Every accepted discovery needs a mode reply, including a restarted PC at the same endpoint. */
    boolean takeDiscovery() { boolean result = discovery; discovery = false; return result; }
    boolean takeSubscriptionReply() { boolean result = subscriptionReply; subscriptionReply = false; return result; }
    private void clearSubscription() {
        subscriptionReply = false; subscriptionId = null; requestedMask = 0; effectiveMask = -1;
    }
    void clear() {
        endpoint = null; awaiting = false; discovery = false;
        pendingDiscoverySender = null; pendingDiscoveryUntilMs = 0;
        replacedSubscription = false;
        clearSubscription();
    }
}

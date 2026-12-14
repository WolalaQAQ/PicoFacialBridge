package dev.pico.facialprobe;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.channels.WritableByteChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** One local stream, owned by the same selector thread as the protocol state machines. */
final class LoopbackTcp implements AutoCloseable {
    static final int MAX_PAYLOAD = 4096;
    private static final long SUBSCRIBE_TIMEOUT_MS = 5000;
    private final ServerSocketChannel listener;
    private final Consumer<String> log;
    private final ByteBuffer header = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN);
    private ByteBuffer body;
    private SocketChannel client;
    private SelectionKey clientKey;
    private InetSocketAddress remote;
    private BridgeTransport.RouteId route;
    private long generation;
    private long idleSinceMs = -1;
    private Outbox outbox;

    LoopbackTcp(Selector selector, int port, Consumer<String> log) throws IOException {
        this.log = log;
        listener = ServerSocketChannel.open();
        try {
            listener.configureBlocking(false);
            listener.setOption(StandardSocketOptions.SO_REUSEADDR, true);
            listener.bind(new InetSocketAddress(BridgeNetwork.USB.ipv4, port));
            listener.register(selector, SelectionKey.OP_ACCEPT);
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
    }

    int localPort() { return listener.socket().getLocalPort(); }
    boolean hasRoute(BridgeTransport.RouteId id) { return route != null && route.equals(id); }

    // Called after protocol dispatch on every tick, including ticks without any socket events.
    void expireUnsubscribed(long nowMs, boolean subscribed) {
        if (client == null || subscribed) {
            idleSinceMs = -1;
        } else if (idleSinceMs < 0) {
            idleSinceMs = nowMs;
        } else if (nowMs - idleSinceMs >= SUBSCRIBE_TIMEOUT_MS) {
            log.accept("TCP_SUBSCRIPTION_TIMEOUT");
            disconnect();
        }
    }

    private void accept(Selector selector) throws IOException {
        SocketChannel next = listener.accept();
        if (next == null) return;
        try {
            if (client != null) return;
            next.configureBlocking(false);
            next.setOption(StandardSocketOptions.TCP_NODELAY, true);
            next.setOption(StandardSocketOptions.SO_SNDBUF, 8192);
            remote = (InetSocketAddress) next.getRemoteAddress();
            clientKey = next.register(selector, SelectionKey.OP_READ);
            // Never allow a replacement stream to inherit a previous subscription, even on port reuse.
            route = new BridgeTransport.RouteId(BridgeNetwork.USB.name, BridgeNetwork.USB.ipv4, ++generation);
            outbox = new Outbox();
            client = next;
        } catch (IOException e) {
            log.accept("TCP_ACCEPT_FAILED " + e);
        } finally {
            if (client != next) try { next.close(); } catch (IOException ignored) {}
        }
    }

    List<BridgeTransport.Inbound> poll(List<SelectionKey> ready, int limit) throws IOException {
        List<BridgeTransport.Inbound> packets = Collections.emptyList();
        for (SelectionKey key : ready) {
            if (!key.isValid()) continue;
            if (key.isAcceptable()) {
                accept(key.selector());
                continue;
            }
            if (key != clientKey) continue;
            try {
                // Consume final controls before attempting a possibly failing write.
                // Read only the current fragment. Coalesced frames beyond the budget stay in the socket.
                while (key.isReadable() && packets.size() < limit) {
                    ByteBuffer part = body == null ? header : body;
                    int count = client.read(part);
                    if (count < 0) {
                        disconnect();
                        // Dispatch complete controls (notably STOP) before retiring the session.
                        return packets;
                    }
                    if (count == 0 || part.hasRemaining()) break;
                    if (body == null) {
                        int size = header.getShort(0) & 0xffff;
                        header.clear();
                        if (size == 0 || size > MAX_PAYLOAD) throw new IOException("Invalid frame length: " + size);
                        body = ByteBuffer.allocate(size);
                    } else {
                        if (packets.isEmpty()) packets = new ArrayList<>(4);
                        packets.add(new BridgeTransport.Inbound(route, remote, body.array()));
                        body = null;
                    }
                }
                if (key.isWritable()) {
                    outbox.flush(client);
                    updateInterest();
                }
            } catch (IOException e) {
                log.accept("TCP_DISCONNECTED " + e);
                disconnect();
                return packets;
            }
        }
        return packets;
    }

    boolean send(BridgeTransport.RouteId id, byte[] data, InetSocketAddress target, boolean tracking) throws IOException {
        if (!hasRoute(id) || !remote.equals(target)) throw new IOException("TCP peer no longer connected");
        try {
            if (!outbox.send(client, data, tracking)) return false;
            updateInterest();
            return true;
        } catch (IOException e) {
            disconnect();
            throw e;
        }
    }

    private void updateInterest() {
        clientKey.interestOps(outbox.isEmpty() ? SelectionKey.OP_READ : SelectionKey.OP_READ | SelectionKey.OP_WRITE);
    }

    void disconnect() {
        if (clientKey != null) clientKey.cancel();
        if (client != null) try { client.close(); } catch (IOException ignored) {}
        clientKey = null;
        client = null;
        remote = null;
        route = null;
        outbox = null;
        idleSinceMs = -1;
        header.clear();
        body = null;
    }

    @Override public void close() {
        disconnect();
        try { listener.close(); } catch (IOException ignored) {}
    }

    /** Only the head may be partially written. Never queue poses behind it. */
    static final class Outbox {
        private static final int MAX_CONTROLS = 8;
        private final ArrayDeque<ByteBuffer> pending = new ArrayDeque<>();

        boolean isEmpty() { return pending.isEmpty(); }

        boolean send(WritableByteChannel channel, byte[] data, boolean tracking) throws IOException {
            if (data.length == 0 || data.length > MAX_PAYLOAD) throw new IOException("Invalid outgoing frame length");
            if (tracking && !pending.isEmpty()) return false;
            if (pending.size() >= 1 + MAX_CONTROLS) throw new IOException("TCP control queue full");
            ByteBuffer frame = ByteBuffer.allocate(2 + data.length).order(ByteOrder.LITTLE_ENDIAN);
            frame.putShort((short) data.length).put(data);
            frame.flip();
            // Once even one header byte is on the wire we must finish that frame. If the
            // socket accepted nothing, keep controls but let the next pose supersede this one.
            if (pending.isEmpty()) {
                int written = channel.write(frame);
                if (tracking && written == 0) return false;
            }
            if (frame.hasRemaining()) pending.addLast(frame);
            return true;
        }

        void flush(WritableByteChannel channel) throws IOException {
            while (!pending.isEmpty()) {
                ByteBuffer frame = pending.getFirst();
                channel.write(frame);
                if (frame.hasRemaining()) return;
                pending.removeFirst();
            }
        }
    }
}

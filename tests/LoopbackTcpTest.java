package dev.pico.facialprobe;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class LoopbackTcpTest {
    private static int checks;
    private static void check(boolean condition, String reason) {
        checks++;
        if (!condition) throw new AssertionError("LoopbackTcpTest #" + checks + ": " + reason);
    }

    private static void closed(Socket socket, String reason) throws IOException {
        socket.setSoTimeout(1000);
        int next;
        try { next = socket.getInputStream().read(); }
        catch (SocketException reset) { next = -1; }
        check(next == -1, reason);
    }

    private static void loopbackTcp() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (BridgeTransport usb = BridgeTransport.usb(0, message -> {})) {
            int port = usb.localPort();
            BridgeTransport.SyncResult initial = usb.sync(Collections.emptyList(), true);
            check(initial.allHealthy && initial.operational.equals(Collections.singletonList(BridgeNetwork.USB)),
                    "TCP only needs loopback");
            try (BridgeTransport duplicate = BridgeTransport.usb(port, message -> {})) {
                throw new AssertionError("Listener conflict must fail before sync");
            } catch (BindException expected) {
                check(BridgeStatusPolicy.classify(expected) == BridgeStatusPolicy.ErrorKind.PORT_IN_USE, "Bind error reaches UI");
            }
            BridgeTransport.Inbound first;
            try (Socket client = new Socket(local, port)) {
                client.setSoTimeout(1500);
                client.setTcpNoDelay(true);
                usb.poll(1000); // accept
                client.getOutputStream().write(4);
                check(usb.poll(1000).isEmpty(), "Wait for second header byte");
                client.getOutputStream().write(new byte[]{0, 'P', 'O'});
                check(usb.poll(1000).isEmpty(), "Wait for remaining payload");
                client.getOutputStream().write(new byte[]{'L', 'O', 1, 0, 0});
                List<BridgeTransport.Inbound> input = new ArrayList<>();
                for (int i = 0; i < 10 && input.size() < 2; i++) input.addAll(usb.poll(200));
                check(input.size() == 2 && Arrays.equals(input.get(0).data, new byte[]{'P','O','L','O'})
                        && Arrays.equals(input.get(1).data, new byte[]{0}), "Split and coalesced controls preserve NUL");
                first = input.get(0);
                usb.sync(Collections.singletonList(new BridgeNetwork.Active("lan", "192.0.2.1", 24, false, null)), true);
                check(usb.hasRoute(first.route) && usb.activeMulticastJoins() == 0, "LAN changes cannot replace TCP route");
                try (Socket extra = new Socket(local, port)) {
                    usb.poll(1000);
                    closed(extra, "Second client must be rejected");
                }
                byte[] payload = new byte[4096];
                for (int i = 0; i < payload.length; i++) payload[i] = (byte)i;
                usb.send(first.route, payload, first.sender);
                DataInputStream reply = new DataInputStream(client.getInputStream());
                check(reply.readUnsignedByte() == 0 && reply.readUnsignedByte() == 16, "Unsigned LE length");
                byte[] received = new byte[payload.length];
                reply.readFully(received);
                check(Arrays.equals(received, payload), "Binary reply to original peer");
                client.getOutputStream().write(new byte[]{0, 16});
                client.getOutputStream().write(payload);
                List<BridgeTransport.Inbound> big = Collections.emptyList();
                for (int i = 0; i < 10 && big.isEmpty(); i++) big = usb.poll(200);
                check(big.size() == 1 && Arrays.equals(big.get(0).data, payload), "Maximum inbound frame");
                client.getOutputStream().write(1);
                usb.poll(1000);
            }
            usb.poll(1000);
            check(!usb.hasRoute(first.route), "EOF in partial header invalidates the route immediately");
            for (int bad : new int[]{0, 4097, 65535}) {
                try (Socket client = new Socket(local, port)) {
                    usb.poll(1000);
                    client.getOutputStream().write(new byte[]{1, 0, 42});
                    List<BridgeTransport.Inbound> received = Collections.emptyList();
                    for (int i = 0; i < 10 && received.isEmpty(); i++) received = usb.poll(200);
                    check(received.size() == 1, "Read after reconnect");
                    BridgeTransport.Inbound next = received.get(0);
                    check(next.data[0] == 42 && !next.route.equals(first.route), "Reconnect gets fresh parser and route");
                    client.getOutputStream().write(new byte[]{(byte)bad, (byte)(bad >>> 8)});
                    check(usb.poll(1000).isEmpty() && !usb.hasRoute(next.route), "Reject invalid length " + bad);
                    closed(client, "Invalid length closes only the peer");
                }
            }
        }
    }

    private static void subscriptionAndEof() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (BridgeTransport usb = BridgeTransport.usb(0, message -> {})) {
            try (Socket idle = new Socket(local, usb.localPort())) {
                usb.poll(1000);
                usb.expireUnsubscribedStream(0, false);
                idle.getOutputStream().write(15);
                check(usb.poll(1000).isEmpty(), "Incomplete discovery header");
                usb.expireUnsubscribedStream(5000, false);
                closed(idle, "A partial header cannot reserve the only slot forever");
            }
            try (Socket client = new Socket(local, usb.localPort())) {
                usb.poll(1000);
                usb.expireUnsubscribedStream(5010, false);
                usb.expireUnsubscribedStream(10009, false);
                usb.expireUnsubscribedStream(10009, true);
                usb.expireUnsubscribedStream(40000, true);
                client.getOutputStream().write(new byte[]{4,0,'P','O','L','O',4,0,'S','T','O','P'});
                client.shutdownOutput();
                List<BridgeTransport.Inbound> controls = new ArrayList<>();
                for (int i = 0; i < 10; i++) {
                    controls.addAll(usb.poll(200));
                    if (!controls.isEmpty() && !usb.hasRoute(controls.get(0).route)) break;
                }
                check(controls.size() == 2 && Arrays.equals(controls.get(0).data, new byte[]{'P','O','L','O'})
                        && Arrays.equals(controls.get(1).data, new byte[]{'S','T','O','P'}), "Deliver complete controls before EOF");
                check(!usb.hasRoute(controls.get(1).route), "No live route after final STOP and EOF");
            }
            try (Socket client = new Socket(local, usb.localPort())) {
                usb.poll(1000);
                usb.expireUnsubscribedStream(41000, true);
                usb.expireUnsubscribedStream(70000, false);
                client.getOutputStream().write(new byte[]{1,0,42});
                List<BridgeTransport.Inbound> input = Collections.emptyList();
                for (int i = 0; i < 10 && input.isEmpty(); i++) input = usb.poll(200);
                check(input.size() == 1, "Ending a subscription grants a fresh handshake window");
                usb.expireUnsubscribedStream(75000, false);
                closed(client, "Unrecognized traffic cannot reset the deadline");
            }
        }
    }

    private static final class SlowChannel implements WritableByteChannel {
        final ByteArrayOutputStream wire = new ByteArrayOutputStream();
        boolean blocked;
        @Override public int write(ByteBuffer src) {
            if (blocked) return 0;
            wire.write(src.get());
            return 1;
        }
        @Override public void close() {}
        @Override public boolean isOpen() { return true; }
    }

    private static void backpressure() throws IOException {
        SlowChannel slow = new SlowChannel();
        LoopbackTcp.Outbox queue = new LoopbackTcp.Outbox();
        slow.blocked = true;
        check(!queue.send(slow, new byte[]{'E', 1}, true) && queue.isEmpty(), "Drop a pose before its first byte");
        check(queue.send(slow, new byte[]{'C'}, false) && !queue.isEmpty(), "Keep a control even on zero write");
        slow.blocked = false;
        for (int i = 0; i < 3; i++) queue.flush(slow);
        check(Arrays.equals(slow.wire.toByteArray(), new byte[]{1,0,'C'}), "No stale pose ahead of control");
        check(queue.send(slow, new byte[]{'E', 2}, true) && !queue.isEmpty(), "Partial tracking header");
        slow.blocked = true;
        queue.flush(slow);
        check(!queue.send(slow, new byte[]{'X'}, true), "Drop new tracking while blocked");
        check(queue.send(slow, new byte[]{'A'}, false) && queue.send(slow, new byte[]{'B'}, false), "FIFO behind partial frame");
        slow.blocked = false;
        for (int i = 0; i < 12 && !queue.isEmpty(); i++) queue.flush(slow);
        check(Arrays.equals(slow.wire.toByteArray(), new byte[]{1,0,'C',2,0,'E',2,1,0,'A',1,0,'B'}), "No interleaving after short writes");
        check(queue.send(slow, new byte[]{'F'}, true), "Resume fresh samples after drain");
        for (int i = 0; i < 8; i++) queue.send(slow, PeerProtocol.PING, false);
        try {
            queue.send(slow, PeerProtocol.PING, false);
            throw new AssertionError("Control queue must be bounded");
        } catch (IOException expected) {
            check(slow.wire.size() == 14, "Overflow never blocks to flush controls");
        }
    }

    public static void main(String[] args) throws Exception {
        loopbackTcp();
        subscriptionAndEof();
        backpressure();
        System.out.println("PASS: " + checks + " loopback TCP framing, isolation, reconnect and backpressure checks");
    }
}

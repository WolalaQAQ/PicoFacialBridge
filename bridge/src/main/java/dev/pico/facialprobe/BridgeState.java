package dev.pico.facialprobe;

import android.util.Log;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicLong;

final class BridgeState {
    static volatile int status = R.string.status_stopped, detail = R.string.detail_initial, clientMessage = R.string.client_none;
    static volatile String error = "", client = "", gazeClient = "", address = "-";
    static volatile BridgeNetwork.Snapshot network = BridgeNetwork.Snapshot.EMPTY;
    static final AtomicLong networkGeneration = new AtomicLong();
    private static boolean serviceOwnsNetwork;
    static volatile boolean eye, face, udp, peerAwaitingSub, avatarSendFailing;
    static volatile TrackingMode.Info mode = TrackingMode.normal();
    static volatile long packets, eyeFrames, faceFrames;
    static volatile long ringOverruns;
    static volatile long gazePackets;
    static volatile GazeStatus gaze = GazeStatus.idle(GazeStatus.Link.STOPPED);
    static volatile ExpressionStatus expressions = ExpressionStatus.empty();
    static volatile NativeEyeStatus nativeEye = NativeEyeStatus.empty();
    static volatile OutputStatus outputs = OutputStatus.empty();
    static final TransmissionRates rates = new TransmissionRates();
    static final TransmissionRates gazeRates = new TransmissionRates();
    private static final ArrayDeque<String> logs = new ArrayDeque<>();

    static synchronized void claimServiceNetwork() {
        serviceOwnsNetwork = true;
        networkGeneration.incrementAndGet();
    }

    static synchronized void releaseServiceNetwork() {
        serviceOwnsNetwork = false;
        networkGeneration.incrementAndGet();
    }

    static synchronized void publishServiceNetwork(BridgeNetwork.Snapshot snap) {
        serviceOwnsNetwork = true;
        networkGeneration.incrementAndGet();
        network = snap == null ? BridgeNetwork.Snapshot.EMPTY : snap;
        address = network.endpoints;
    }

    static synchronized boolean publishIdleNetwork(long expectedGeneration, BridgeNetwork.Snapshot snap) {
        if (serviceOwnsNetwork || udp || networkGeneration.get() != expectedGeneration) return false;
        network = snap == null ? BridgeNetwork.Snapshot.EMPTY : snap;
        return true;
    }

    static synchronized void log(String message) {
        Log.i("PicoFacialBridge", message);
        if (logs.size() >= 160) logs.removeFirst();
        logs.addLast(message);
    }
    static synchronized String logs() { return String.join("\n", logs); }
}

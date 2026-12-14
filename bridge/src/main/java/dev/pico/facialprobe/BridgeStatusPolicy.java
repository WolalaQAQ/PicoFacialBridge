package dev.pico.facialprobe;

import java.net.BindException;

/** Pure service-phase, send-failure, and error classification so UI/notifications are honest and host-testable. */
final class BridgeStatusPolicy {
    /** The wire protocol keeps "enhance" for pupil data even without an active expression plugin. */
    static boolean isPupilOnly(TrackingMode.Info mode) {
        return mode != null && mode.enhance && TrackingMode.OFF.equals(mode.plugin);
    }

    enum ErrorKind {
        NONE, NO_NETWORK, PORT_IN_USE, PERMISSION, UNSUPPORTED_FIRMWARE, TRACKING_START_FAILED, OTHER
    }

    enum Phase {
        STARTING,
        PAUSED_LOCAL,
        PAUSED_ENHANCE_DISABLED,
        PAUSED_NO_COMMON,
        PAUSED_GAZE_EYE_OFF,
        STANDBY_DISCOVERY,
        STANDBY_WAITING,
        RUNNING_SEND_ERROR,
        RUNNING_STREAMING,
        RUNNING_GAZE_ONLY_AVATAR_NO_COMMON,
        RUNNING_GAZE_ONLY_AVATAR_ENHANCE_DISABLED,
        RUNNING_AWAITING_SUB,
        RUNNING_GAZE_STREAMING,
        RUNNING_GAZE_WAITING,
        RUNNING_READY,
        RETRY_TRACKING_SETTINGS,
        RETRY_UNSUPPORTED,
        RETRY_GENERIC,
        STARTING_WAITING_FRAMES
    }

    /**
     * Tracks consecutive control and data UDP send failures separately so a single transient
     * control error never evicts a recovered peer before its retry, and a control success does not
     * mask ongoing data send failures.
     */
    static final class SendFailureTracker {
        static final int MIN_FAILURES_TO_EVICT = 3;
        static final long MIN_FAILURE_SPAN_MS = 5000L;
        private int controlFailures, dataFailures;
        private long controlFirstMs, controlLastMs, dataFirstMs, dataLastMs;

        void recordControlSuccess() { controlFailures = 0; controlFirstMs = controlLastMs = 0; }
        void recordControlFailure(long nowMs) {
            if (controlFailures == 0) controlFirstMs = nowMs;
            controlLastMs = nowMs;
            controlFailures++;
        }
        void recordDataSuccess() { clearDataFailures(); }
        void clearDataFailures() { dataFailures = 0; dataFirstMs = dataLastMs = 0; }
        void recordDataFailure(long nowMs) {
            if (dataFailures == 0) dataFirstMs = nowMs;
            dataLastMs = nowMs;
            dataFailures++;
        }
        boolean isFailing() { return controlFailures > 0 || dataFailures > 0; }
        boolean isControlFailing() { return controlFailures > 0; }
        boolean shouldEvict() {
            return (controlFailures >= MIN_FAILURES_TO_EVICT && controlLastMs - controlFirstMs >= MIN_FAILURE_SPAN_MS)
                    || (dataFailures >= MIN_FAILURES_TO_EVICT && dataLastMs - dataFirstMs >= MIN_FAILURE_SPAN_MS);
        }
        void reset() { controlFailures = dataFailures = 0; controlFirstMs = controlLastMs = dataFirstMs = dataLastMs = 0; }
    }

    private BridgeStatusPolicy() {}

    static ErrorKind classify(Throwable error) {
        if (error == null) return ErrorKind.NONE;
        if (error instanceof SecurityException) return ErrorKind.PERMISSION;
        if (error instanceof BindException) return ErrorKind.PORT_IN_USE;
        if (error instanceof UnsupportedOperationException) return ErrorKind.UNSUPPORTED_FIRMWARE;
        String message = error.getMessage();
        return classifyMessage(message == null ? error.toString() : message);
    }

    static ErrorKind classifyMessage(String message) {
        if (message == null || message.isEmpty()) return ErrorKind.OTHER;
        if (message.contains("EADDRINUSE") || message.contains("Address already in use")) return ErrorKind.PORT_IN_USE;
        if (message.contains("Connect headset to") || message.contains("no IPv4 address") || message.contains("No active LAN"))
            return ErrorKind.NO_NETWORK;
        if (message.contains("Grant permission")) return ErrorKind.PERMISSION;
        if (message.contains("not visible to app UID") || message.contains("Unsupported firmware"))
            return ErrorKind.UNSUPPORTED_FIRMWARE;
        if (message.contains("StartAlgorithm failed")) return ErrorKind.TRACKING_START_FAILED;
        return ErrorKind.OTHER;
    }

    static Phase resolve(int localSelection, boolean peerConnected, boolean peerSubscribed,
                         boolean peerAwaitingSubLong, boolean avatarDisconnected, boolean avatarSendFailing,
                         boolean gazeConnected, boolean gazeWanted, boolean gazeDelivering,
                         int selection, int captureSelection, boolean live, ErrorKind startError) {
        return resolve(localSelection, 0, 0, peerConnected, peerSubscribed, peerAwaitingSubLong, avatarDisconnected,
                avatarSendFailing, gazeConnected, gazeWanted, gazeDelivering, selection, captureSelection, live, startError);
    }

    static Phase resolve(int rawLocalSelection, int enhanceBlockedMask, boolean peerConnected, boolean peerSubscribed,
                         boolean peerAwaitingSubLong, boolean avatarDisconnected, boolean avatarSendFailing,
                         boolean gazeConnected, boolean gazeWanted, boolean gazeDelivering,
                         int selection, int captureSelection, boolean live, ErrorKind startError) {
        return resolve(rawLocalSelection, enhanceBlockedMask, 0, peerConnected, peerSubscribed, peerAwaitingSubLong,
                avatarDisconnected, avatarSendFailing, gazeConnected, gazeWanted, gazeDelivering,
                selection, captureSelection, live, startError);
    }

    static Phase resolve(int rawLocalSelection, int enhanceBlockedMask, int peerRequestedMask,
                         boolean peerConnected, boolean peerSubscribed,
                         boolean peerAwaitingSubLong, boolean avatarDisconnected, boolean avatarSendFailing,
                         boolean gazeConnected, boolean gazeWanted, boolean gazeDelivering,
                         int selection, int captureSelection, boolean live, ErrorKind startError) {
        int localSelection = rawLocalSelection & ~enhanceBlockedMask;
        if (captureSelection == 0) {
            if (!peerConnected && gazeConnected && !gazeWanted) {
                return Phase.PAUSED_GAZE_EYE_OFF;
            }
            if (rawLocalSelection == 0) return Phase.PAUSED_LOCAL;
            if (localSelection == 0) return Phase.PAUSED_ENHANCE_DISABLED;
            if (peerConnected && peerSubscribed && selection == 0) {
                int rawCommon = rawLocalSelection & peerRequestedMask;
                if (rawCommon != 0 && (rawCommon & enhanceBlockedMask) != 0) {
                    return Phase.PAUSED_ENHANCE_DISABLED;
                }
                return Phase.PAUSED_NO_COMMON;
            }
            return avatarDisconnected ? Phase.STANDBY_DISCOVERY : Phase.STANDBY_WAITING;
        }
        if (startError != null && startError != ErrorKind.NONE) {
            if (startError == ErrorKind.TRACKING_START_FAILED) return Phase.RETRY_TRACKING_SETTINGS;
            if (startError == ErrorKind.UNSUPPORTED_FIRMWARE) return Phase.RETRY_UNSUPPORTED;
            return Phase.RETRY_GENERIC;
        }
        if (peerConnected && peerAwaitingSubLong) {
            return Phase.RUNNING_AWAITING_SUB;
        }
        if (live) {
            if (peerConnected && avatarSendFailing) return Phase.RUNNING_SEND_ERROR;
            if (peerConnected && peerSubscribed && selection != 0) return Phase.RUNNING_STREAMING;
            if (peerConnected && peerSubscribed && selection == 0 && gazeWanted) {
                if (!gazeDelivering) return Phase.RUNNING_GAZE_WAITING;
                int rawCommon = rawLocalSelection & peerRequestedMask;
                if (rawCommon != 0 && (rawCommon & enhanceBlockedMask) != 0) {
                    return Phase.RUNNING_GAZE_ONLY_AVATAR_ENHANCE_DISABLED;
                }
                return Phase.RUNNING_GAZE_ONLY_AVATAR_NO_COMMON;
            }
            if (!peerConnected && gazeWanted) {
                return gazeDelivering ? Phase.RUNNING_GAZE_STREAMING : Phase.RUNNING_GAZE_WAITING;
            }
            return Phase.RUNNING_READY;
        }
        return Phase.STARTING_WAITING_FRAMES;
    }
}

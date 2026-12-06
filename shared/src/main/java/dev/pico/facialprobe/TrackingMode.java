package dev.pico.facialprobe;

/**
 * Which capability set the headset side can offer, and the exact control line it advertises to the
 * PC module. Pure logic (no Android or file APIs) so the host tests cover it directly.
 *
 * <p>normal: rootless, or rooted without an active enhancement module. The bridge forwards the
 * fused gaze, the facial expression prefix and the per-eye openness the firmware exposes without
 * its per-eye gate.
 *
 * <p>enhance: rooted and an active enhancement module opens the per-eye gate inside the
 * eye-tracking service. Real pupil diameter becomes available, and in dual mode the service emits
 * true per-eye gaze instead of its fixed-depth split of the fused gaze.
 */
public final class TrackingMode {
    public static final String PREFIX = "PXR_MODE";
    public static final String NORMAL = "normal", ENHANCE = "enhance";
    public static final String OFF = "off", LEFT = "left", RIGHT = "right", DUAL = "dual";
    public static final String GATE_ON = "on", GATE_OFF = "off";
    private TrackingMode() {}

    /** Immutable snapshot of what the bridge detected on the device. */
    public static final class Info {
        public final boolean rooted, enhanceModule, gateOn, enhance;
        public final boolean eyeBlocked, mouthBlocked;
        public final String plugin, label;
        Info(boolean rooted, boolean enhanceModule, boolean gateOn, boolean enhance, String plugin,
             boolean eyeBlocked, boolean mouthBlocked) {
            this.rooted = rooted; this.enhanceModule = enhanceModule; this.gateOn = gateOn; this.enhance = enhance;
            this.plugin = normalizePlugin(plugin);
            this.eyeBlocked = eyeBlocked;
            this.mouthBlocked = mouthBlocked;
            this.label = enhance ? ENHANCE : NORMAL;
        }
        /** True only when the enhancement plugin really computes independent per-eye gaze. */
        public boolean keepPerEyeGaze() { return enhance && DUAL.equals(plugin); }
        /**
         * Bitmask of Avatar channels fully disabled by PicoET-Enhance.
         * Only mouth/face (bit 1) has no alternate source when mouth inference is off;
         * disabling eye expression inference (eyeBlocked) never stops native headset gaze/pupil (E packets)
         * or standalone gaze, so bit 0 is intentionally never blocked here.
         */
        public int enhanceBlockedMask() { return mouthBlocked ? 2 : 0; }
        /** Bitmask (1 = eye expressions off, 2 = mouth expressions off) for UI and notification hints. */
        public int enhanceNoticeMask() { return (eyeBlocked ? 1 : 0) | (mouthBlocked ? 2 : 0); }
        /** Which FT expression groups (1 = eye expressions, 2 = mouth expressions) still need SHM kind=3 capture. */
        public int morphologyMask(int primaryCaptureSelection) {
            return (((primaryCaptureSelection & 1) != 0 && !eyeBlocked) ? 1 : 0)
                    | (primaryCaptureSelection & 2);
        }
        public int allowedMask(int localSelection) { return localSelection & ~enhanceBlockedMask(); }
        public boolean anyChannelBlocked() { return eyeBlocked || mouthBlocked; }
        public boolean sameNativeMode(Info other) {
            return other != null && rooted == other.rooted && enhanceModule == other.enhanceModule
                    && gateOn == other.gateOn && enhance == other.enhance && plugin.equals(other.plugin);
        }
        public boolean sameAs(Info other) {
            return sameNativeMode(other) && eyeBlocked == other.eyeBlocked && mouthBlocked == other.mouthBlocked;
        }
    }

    public static Info normal() { return new Info(false, false, false, false, OFF, false, false); }

    /** Only root + a published enhancement state + a mounted gate reaches enhance. */
    public static Info detect(boolean rooted, boolean modulePresent, String gate, String plugin) {
        return detect(rooted, modulePresent, gate, plugin, GATE_ON, GATE_ON);
    }

    /** Detects enhancement mode plus whether PicoET-Enhance explicitly disabled eye or mouth inference. */
    public static Info detect(boolean rooted, boolean modulePresent, String gate, String plugin,
                              String eyeChannel, String mouthChannel) {
        boolean gateOn = modulePresent && GATE_ON.equals(trim(gate));
        String normalizedPlugin = normalizePlugin(plugin);
        boolean activePlugin = modulePresent && !OFF.equals(normalizedPlugin);
        boolean eyeBlocked = activePlugin && GATE_OFF.equals(trim(eyeChannel));
        boolean mouthBlocked = activePlugin && GATE_OFF.equals(trim(mouthChannel));
        return new Info(rooted, modulePresent, gateOn, rooted && modulePresent && gateOn, normalizedPlugin,
                eyeBlocked, mouthBlocked);
    }

    /** The control datagram the bridge sends; it also identifies a BridgeSplit peer to the PC. */
    public static String advertise(Info info) {
        return PREFIX + " mode=" + info.label + " rooted=" + (info.rooted ? 1 : 0)
                + " enhance=" + (info.enhanceModule ? 1 : 0) + " gate=" + (info.gateOn ? 1 : 0)
                + " plugin=" + info.plugin;
    }

    /** Mirror of the PC-side parser, keeping one format on both ends. Null when it is not ours. */
    public static Info parse(String line) {
        if (line == null) return null;
        String text = line.trim();
        if (!text.startsWith(PREFIX)) return null;
        boolean rooted = false, module = false, gate = false, enhance = false, hasMode = false;
        String plugin = "";
        for (String token : text.substring(PREFIX.length()).trim().split("\\s+")) {
            int equals = token.indexOf('=');
            if (equals <= 0) continue;
            String key = token.substring(0, equals), value = token.substring(equals + 1).trim();
            switch (key) {
                case "rooted": rooted = "1".equals(value); break;
                case "enhance": module = "1".equals(value); break;
                case "gate": gate = "1".equals(value); break;
                case "plugin": plugin = value; break;
                case "mode": hasMode = true; enhance = ENHANCE.equals(value); break;
                default: break;
            }
        }
        if (!hasMode) enhance = gate && module;
        if (plugin.isEmpty()) plugin = OFF; // an unknown plugin never unlocks per-eye gaze
        return new Info(rooted, module, gate, enhance, plugin, false, false);
    }

    /** Parses the single atomic picoet.enhance.state property ("mode=... gate=... eye=... mouth=..."), or null if absent/invalid. */
    public static Info detectFromState(boolean rooted, String stateProperty) {
        String text = trim(stateProperty);
        if (text.isEmpty()) return null;
        String plugin = statusValue(text, "mode");
        String gate = statusValue(text, "gate");
        if (plugin.isEmpty() && gate.isEmpty()) return null;
        String eye = statusValue(text, "eye");
        String mouth = statusValue(text, "mouth");
        return detect(rooted || true, true, gate, plugin, eye.isEmpty() ? GATE_ON : eye, mouth.isEmpty() ? GATE_ON : mouth);
    }

    /** Reads one key out of a "mode=dual gate=on" style status line; empty when absent. */
    public static String statusValue(String statusLine, String key) {
        if (statusLine == null) return "";
        for (String token : statusLine.trim().split("\\s+")) {
            int equals = token.indexOf('=');
            if (equals > 0 && token.substring(0, equals).equals(key)) return token.substring(equals + 1).trim();
        }
        return "";
    }

    private static String normalizePlugin(String plugin) {
        String value = trim(plugin);
        switch (value) {
            case LEFT: case RIGHT: case DUAL: return value;
            default: return OFF;
        }
    }
    private static String trim(String value) { return value == null ? "" : value.trim(); }
}

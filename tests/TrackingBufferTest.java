package dev.pico.facialprobe;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Dependency-free tests runnable with a JDK before Android packaging. */
public final class TrackingBufferTest {
    static int checks;
    static ByteBuffer ring(int slotBytes, int index) {
        ByteBuffer memory = ByteBuffer.allocate(32 + 4 * slotBytes).order(ByteOrder.LITTLE_ENDIAN);
        memory.putInt(0, 1); memory.putInt(4, slotBytes); memory.putInt(8, 4);
        memory.putInt(12, index); memory.putInt(16, 32);
        return memory;
    }
    static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    static void rejects(ByteBuffer data, String name) {
        try { TrackingBuffer.latest(data, 148); }
        catch (IllegalArgumentException expected) { checks++; return; }
        throw new AssertionError("Accepted invalid " + name);
    }
    public static void main(String[] args) {
        ByteBuffer data = ring(152, 2);
        data.putLong(32 + 2 * 152, 123456789L);
        data.putInt(32 + 2 * 152 + 8, 7);
        byte[] sample = TrackingBuffer.latest(data, 148);
        check(sample.length == 152, "Preserve native slot padding");
        check(ByteBuffer.wrap(sample).order(ByteOrder.LITTLE_ENDIAN).getLong() == 123456789L, "Use data offset and slot stride");
        check(TrackingBuffer.latest(ring(152, -1), 148) == null, "Empty ring is not tracking success");
        rejects(ByteBuffer.allocate(19), "short header");
        ByteBuffer invalid = ring(152, 4); rejects(invalid, "index >= capacity");
        invalid = ring(152, -2); rejects(invalid, "negative index");
        invalid = ring(152, 0); invalid.putInt(0, 2); rejects(invalid, "unknown version");
        invalid = ring(152, 0); invalid.putInt(8, 0); rejects(invalid, "zero capacity");
        invalid = ring(152, 0); invalid.putInt(4, 147); rejects(invalid, "undersized slot");
        invalid = ring(152, 0); invalid.putInt(16, 0); rejects(invalid, "header overlap");
        invalid = ring(152, 0); invalid.putInt(16, 0x7fffffff); rejects(invalid, "offset overflow");
        invalid = ring(152, 0); invalid.putInt(8, 0x7fffffff); rejects(invalid, "capacity overflow");
        invalid = ring(152, 0); invalid.putInt(4, -1); rejects(invalid, "unsigned stride overflow");
        data.putLong(32 + 2 * 152, 123456790L);
        check(!Arrays.equals(sample, TrackingBuffer.latest(data, 148)), "Ring wrap at same index may hold a new timestamp");
        ByteBuffer face = ring(384, 0); face.putLong(32, 123L); face.putFloat(32 + 8 + 7 * 4, 0.75f);
        face.putFloat(32 + 296, 1f); face.putFloat(32 + 300, 1f);
        byte[] facial = TrackingBuffer.latest(face, 380);
        check(facial.length == 384, "Preserve face tail padding");
        check(ByteBuffer.wrap(facial).order(ByteOrder.LITTLE_ENDIAN).getFloat(8 + 7 * 4) == 0.75f, "Face blendshape offset");
        ByteBuffer modernEye = ring(200, 0);
        modernEye.putInt(32, 20); modernEye.putInt(36, 20); modernEye.putInt(40, 3);
        modernEye.putFloat(32 + 72, 0.3f); modernEye.putFloat(32 + 76, -0.2f); modernEye.putFloat(32 + 80, -1f);
        modernEye.putFloat(32 + 84, 0.8f); modernEye.putLong(32 + 168, 9000000000L);
        byte[] eyeBytes = TrackingBuffer.latest(modernEye, 200, 168);
        check(TrackingData.eyeTimestamp(eyeBytes) == 9000000000L, "Firmware eye timestamp at 168, not 0");
        check(TrackingData.eyeValid(eyeBytes), "Combined gaze bit 1 is valid");
        check(TrackingData.combinedGazeX(eyeBytes) == 0.3f, "Combined gaze at 72");
        byte[] facePacket = TrackingData.facePacket(facial, 3, 1);
        check(facePacket.length == 227 && facePacket[0] == 'F', "Compact facial datagram has the face tag");
        ByteBuffer faceWire = ByteBuffer.wrap(facePacket).order(ByteOrder.LITTLE_ENDIAN);
        check(faceWire.getLong(11) == 123L, "Facial timestamp preserved");
        check(facePacket[2] == 3, "Facial video-validity flags carried");
        check(Arrays.equals(Arrays.copyOfRange(facial, 8, 8 + 52 * 4), Arrays.copyOfRange(facePacket, 19, 19 + 52 * 4)),
                "All 52 used blendshapes copied verbatim");
        byte[] eyePacket = TrackingData.eyePacket(eyeBytes, false, 1, 1);
        check(eyePacket.length == 83 && eyePacket[0] == 'E', "Compact eye datagram has the eye tag");
        ByteBuffer eyeWire = ByteBuffer.wrap(eyePacket).order(ByteOrder.LITTLE_ENDIAN);
        check(eyeWire.getLong(11) == 9000000000L, "Real eye timestamp on the wire");
        check(eyeWire.getInt(19) == 4 && eyeWire.getInt(23) == 4, "Left/right eye status offsets");
        check(eyeWire.getInt(27) == 2, "Combined eye status offset");
        check(eyeWire.getFloat(55) == 0.3f && eyeWire.getFloat(59) == -0.2f && eyeWire.getFloat(63) == -1f, "Combined gaze vector carried");
        check(eyeWire.getFloat(67) == 0.8f, "Left openness carried");
        // The per-eye gaze point (0x80) and gaze vector (0x100) validity bits are intentionally
        // dropped so the receiver keeps the fused gaze, while openness (0x4), pupil diameter
        // (0x800) and the combined status survive.
        byte[] gatedEye = eyeBytes.clone();
        ByteBuffer gated = ByteBuffer.wrap(gatedEye).order(ByteOrder.LITTLE_ENDIAN);
        gated.putInt(0, 0x984); gated.putInt(4, 0x984);
        ByteBuffer stripped = ByteBuffer.wrap(TrackingData.eyePacket(gatedEye, false, 1, 1)).order(ByteOrder.LITTLE_ENDIAN);
        check(stripped.getInt(19) == 0x804 && stripped.getInt(23) == 0x804,
                "Strip only per-eye gaze point/vector validity bits");
        check(stripped.getInt(27) == 2, "Combined eye status is never stripped");
        check(gated.getInt(0) == 0x984 && gated.getInt(4) == 0x984, "Stripping must not mutate the source sample");
        eyeBytes[8] = 0;
        check(!TrackingData.eyeValid(eyeBytes), "No gaze-valid bit is not eye tracking success");
        check(TrackingData.forwardable(facial, eyeBytes, 9100000000L) == false, "Old face timestamp must not be forwarded");
        ByteBuffer.wrap(facial).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 9000000000L);
        check(TrackingData.forwardable(facial, eyeBytes, 9100000000L), "Fresh invalid gaze still forwards blink/face data");
        check(!TrackingData.forwardable(facial, eyeBytes, 12000000000L), "Stale mappings stop packets");
        check(StreamHealth.reconnectDue(true, false, 1000, 999), "Binder death reconnects immediately");
        check(!StreamHealth.reconnectDue(true, true, 9999, 0), "Allow startup grace interval");
        check(StreamHealth.reconnectDue(true, true, 10000, 0), "Stalled mapping reconnects after grace");
        check(!StreamHealth.reconnectDue(false, false, 20000, 0), "Do not recover an intentionally closed session");
        int[] cleanup = {0};
        try {
            ResourceScope.close(() -> { cleanup[0]++; throw new Exception("unmap"); },
                    () -> { cleanup[0]++; throw new Exception("fd"); }, () -> cleanup[0]++);
            throw new AssertionError("Expected aggregate cleanup failure");
        } catch (Exception expected) { check(cleanup[0] == 3 && expected.getSuppressed().length == 1, "Cleanup still invokes STOP after earlier failures"); }
        try { TrackingData.facePacket(new byte[383], 3, 1); throw new AssertionError("Accepted short face"); }
        catch (IllegalArgumentException expected) { checks++; }
        try { TrackingData.eyePacket(new byte[199], false, 1, 1); throw new AssertionError("Accepted short eye"); }
        catch (IllegalArgumentException expected) { checks++; }
        // Enhance mode with the dual plugin is the only case that keeps the real per-eye bits.
        ByteBuffer kept = ByteBuffer.wrap(TrackingData.eyePacket(gatedEye, true, 1, 1)).order(ByteOrder.LITTLE_ENDIAN);
        check(kept.getInt(19) == 0x904 && kept.getInt(23) == 0x904,
                "Enhance mode keeps the real per-eye validity bits");
        check(gated.getInt(0) == 0x984 && gated.getInt(4) == 0x984, "Enhance-mode packet never mutates the source sample");
        // Mode detection: only root + a published, gate-open module reaches enhance.
        check(!TrackingMode.detect(false, false, "on", "dual").enhance, "Rootless stays normal");
        check(!TrackingMode.detect(true, false, "on", "dual").enhance, "Root without a module stays normal");
        check(!TrackingMode.detect(true, true, "off", "dual").enhance, "A closed gate stays normal");
        TrackingMode.Info enhance = TrackingMode.detect(true, true, "on", "dual");
        check(enhance.enhance && enhance.keepPerEyeGaze() && TrackingMode.ENHANCE.equals(enhance.label),
                "Root + module + gate + dual is enhance");
        check(TrackingMode.detect(true, true, "on", "left").enhance, "Single-eye plugin is enhance without per-eye gaze");
        check(!TrackingMode.detect(true, true, "on", "left").keepPerEyeGaze(), "Only dual keeps per-eye gaze");
        String advert = TrackingMode.advertise(enhance);
        check(advert.startsWith(TrackingMode.PREFIX), "Advert carries the control prefix");
        check(advert.length() != 6 && advert.charAt(0) != 'E' && advert.charAt(0) != 'F', "Advert cannot be mistaken for a ping or a tracking packet");
        check(enhance.sameAs(TrackingMode.parse(advert)), "Advert round-trips through the PC parser");
        TrackingMode.Info noMode = TrackingMode.parse("PXR_MODE rooted=1 enhance=1 gate=1 plugin=dual");
        check(noMode != null && noMode.enhance && noMode.keepPerEyeGaze(), "Mode falls back to gate+enhance");
        check(TrackingMode.parse("DISCOVER_DAEMON") == null, "Foreign datagrams are not mode messages");
        check(TrackingMode.OFF.equals(TrackingMode.parse("PXR_MODE mode=enhance rooted=1 enhance=1 gate=1").plugin),
                "An absent plugin never unlocks per-eye gaze");
        check(TrackingMode.statusValue("mode=left gate=on", "mode").equals("left")
                && TrackingMode.statusValue("mode=left", "gate").isEmpty(), "Status line parser");
        TrackingMode.Info mouthOff = TrackingMode.detect(true, true, "on", "dual", "on", "off");
        check(!mouthOff.eyeBlocked && mouthOff.mouthBlocked && mouthOff.enhanceBlockedMask() == 2
                && mouthOff.enhanceNoticeMask() == 2 && mouthOff.allowedMask(3) == 1
                && mouthOff.morphologyMask(1) == 1 && mouthOff.anyChannelBlocked(),
                "PicoET-Enhance mouth=off blocks only face channel while keeping eye");
        TrackingMode.Info eyeOff = TrackingMode.detect(true, true, "on", "dual", "off", "on");
        check(eyeOff.eyeBlocked && !eyeOff.mouthBlocked && eyeOff.enhanceBlockedMask() == 0
                && eyeOff.enhanceNoticeMask() == 1 && eyeOff.allowedMask(3) == 3
                && eyeOff.morphologyMask(3) == 2 && eyeOff.morphologyMask(1) == 0 && eyeOff.anyChannelBlocked(),
                "PicoET-Enhance eye=off never blocks native eye channel; only drops eye morphology");
        TrackingMode.Info bothOff = TrackingMode.detect(true, true, "on", "dual", "off", "off");
        check(bothOff.eyeBlocked && bothOff.mouthBlocked && bothOff.enhanceBlockedMask() == 2
                && bothOff.enhanceNoticeMask() == 3 && bothOff.allowedMask(3) == 1
                && bothOff.morphologyMask(1) == 0 && bothOff.morphologyMask(3) == 2,
                "PicoET-Enhance eye=off and mouth=off blocks face channel while keeping native eye");
        TrackingMode.Info pluginOff = TrackingMode.detect(true, true, "off", "off", "off", "off");
        check(!pluginOff.eyeBlocked && !pluginOff.mouthBlocked && pluginOff.enhanceBlockedMask() == 0
                && pluginOff.enhanceNoticeMask() == 0 && pluginOff.morphologyMask(3) == 3,
                "When enhanced plugin is off, eye/mouth block flags never suppress native channels");
        check(!mouthOff.sameAs(enhance), "Channel-block transitions trigger mode refresh");
        check(mouthOff.sameNativeMode(enhance) && eyeOff.sameNativeMode(enhance),
                "Expression-only toggles preserve native mode so standalone gaze is never reset");
        TrackingMode.Info atomicEyeOff = TrackingMode.detectFromState(false, "mode=dual gate=on eye=off mouth=on");
        check(atomicEyeOff != null && atomicEyeOff.enhance && atomicEyeOff.eyeBlocked && !atomicEyeOff.mouthBlocked,
                "Atomic state property parses mode/gate/eye/mouth without tearing");
        TrackingMode.Info atomicOff = TrackingMode.detectFromState(false, "mode=off gate=off eye=off mouth=off");
        check(atomicOff != null && !atomicOff.enhance && !atomicOff.eyeBlocked && !atomicOff.mouthBlocked,
                "Atomic off state never blocks native channels");
        check(TrackingMode.detectFromState(false, "") == null, "Empty state property falls back to legacy properties");

        // Mouth-only EPI1 v2 (mask=4) where vendor left timestamp (+0) advances without bit 0 set must NOT false-overrun.
        ByteBuffer groupedRing = ring(384, -1);
        TrackingBuffer.Cursor groupedCursor = new TrackingBuffer.Cursor(groupedRing, 384, 0);
        for (int i = 0; i < 6; i++) {
            int slot = i % 4;
            int base = 32 + slot * 384;
            long ts = (i + 1) * 1000L;
            groupedRing.putLong(base, ts);           // left camera timestamp advances
            groupedRing.putInt(base + 228, 0x31495045); // EPI1
            groupedRing.putInt(base + 232, 2);       // version 2
            groupedRing.putInt(base + 236, 4);       // only mouth updated (bit 2)
            groupedRing.putLong(base + 240, ts);     // mouth timestamp advances
            groupedRing.putLong(base + 248, 0L);     // right eye unused
            groupedRing.putInt(12, slot);
            java.util.List<byte[]> batch = groupedCursor.read();
            check(batch.size() == 1, "Mouth-only read #" + i + " yields 1 sample");
            check(groupedCursor.overruns() == 0, "Mouth-only sequential read #" + i + " must not report false overrun");
        }
        // True ring wraparound (5 writes without reading on a 4-slot ring) MUST report overrun.
        for (int i = 6; i < 11; i++) {
            int slot = i % 4;
            int base = 32 + slot * 384;
            long ts = (i + 1) * 1000L;
            groupedRing.putLong(base, ts);
            groupedRing.putInt(base + 228, 0x31495045);
            groupedRing.putInt(base + 232, 2);
            groupedRing.putInt(base + 236, 4);
            groupedRing.putLong(base + 240, ts);
            groupedRing.putLong(base + 248, 0L);
            groupedRing.putInt(12, slot);
        }
        check(!groupedCursor.read().isEmpty() && groupedCursor.overruns() == 1,
                "True wraparound on mouth-only ring still increments overrun counter");
        System.out.println("PASS: " + checks + " shared-memory checks");
    }
}

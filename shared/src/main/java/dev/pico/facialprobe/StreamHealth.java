package dev.pico.facialprobe;

final class StreamHealth {
    private StreamHealth() {}
    static long requiredFreshness(int primaryMask, boolean gazeWanted, long eye, long morphology) {
        return requiredFreshness(primaryMask, primaryMask, gazeWanted, eye, morphology);
    }
    static long requiredFreshness(int primaryMask, int morphologyMask, boolean gazeWanted, long eye, long morphology) {
        // An auxiliary gaze stall must not restart a healthy face-only avatar.
        if (primaryMask != 0) {
            boolean needEye = (primaryMask & 1) != 0;
            boolean needMorphology = morphologyMask != 0;
            if (needEye && needMorphology) return Math.min(eye, morphology);
            return needEye ? eye : morphology;
        }
        return gazeWanted ? eye : morphology;
    }
    static boolean reconnectDue(boolean active, boolean binderAlive, long nowMillis, long lastFreshMillis) {
        return active && (!binderAlive || nowMillis - lastFreshMillis >= 10000);
    }
}

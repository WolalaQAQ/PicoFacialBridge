package dev.pico.facialprobe;

import java.io.IOException;
import java.net.BindException;

public final class BridgeStatusPolicyTest {
    private static int checks;
    private static void check(boolean condition, String reason) {
        checks++; if (!condition) throw new AssertionError("BridgeStatusPolicyTest #" + checks + ": " + reason);
    }

    public static void main(String[] args) {
        // The pupil gate can stay active while the expression plugin is unavailable.
        TrackingMode.Info pupilOnly = TrackingMode.detectFromState(false, "mode=off gate=on eye=on mouth=on");
        check(BridgeStatusPolicy.isPupilOnly(pupilOnly),
                "A mounted pupil gate with plugin off needs a distinct UI label");
        check(pupilOnly.enhance && !pupilOnly.keepPerEyeGaze()
                        && "PXR_MODE mode=enhance rooted=1 enhance=1 gate=1 plugin=off".equals(TrackingMode.advertise(pupilOnly)),
                "The display distinction keeps pupil support and the existing PC protocol");
        TrackingMode.Info pupilOnlyChannelsOff = TrackingMode.detectFromState(false, "mode=off gate=on eye=off mouth=off");
        check(BridgeStatusPolicy.isPupilOnly(pupilOnlyChannelsOff)
                        && !pupilOnlyChannelsOff.eyeBlocked && !pupilOnlyChannelsOff.mouthBlocked,
                "Pupil-only state without an active plugin never marks expression channels as blocked");
        check(!BridgeStatusPolicy.isPupilOnly(null)
                        && !BridgeStatusPolicy.isPupilOnly(TrackingMode.normal())
                        && !BridgeStatusPolicy.isPupilOnly(TrackingMode.detect(true, true, "off", "off"))
                        && !BridgeStatusPolicy.isPupilOnly(TrackingMode.detect(true, true, "off", "dual"))
                        && !BridgeStatusPolicy.isPupilOnly(TrackingMode.detect(true, true, "on", "dual"))
                        && !BridgeStatusPolicy.isPupilOnly(TrackingMode.detect(true, true, "on", "left"))
                        && !BridgeStatusPolicy.isPupilOnly(TrackingMode.detect(true, true, "on", "right")),
                "Null, normal, gate-off, and active plugin modes retain their existing badges");

        // Error classification
        check(BridgeStatusPolicy.classify(new SecurityException("Grant permission in app")) == BridgeStatusPolicy.ErrorKind.PERMISSION,
                "Classifies SecurityException as permission");
        check(BridgeStatusPolicy.classify(new BindException("bind failed: EADDRINUSE")) == BridgeStatusPolicy.ErrorKind.PORT_IN_USE,
                "Classifies BindException as port in use");
        check(BridgeStatusPolicy.classify(new IllegalStateException("No active LAN IPv4 interface")) == BridgeStatusPolicy.ErrorKind.NO_NETWORK,
                "Classifies missing LAN as no network");
        check(BridgeStatusPolicy.classify(new UnsupportedOperationException("Unsupported firmware slot size")) == BridgeStatusPolicy.ErrorKind.UNSUPPORTED_FIRMWARE,
                "Classifies unsupported slot size");
        check(BridgeStatusPolicy.classify(new IOException("Eye tracking service not visible to app UID")) == BridgeStatusPolicy.ErrorKind.UNSUPPORTED_FIRMWARE,
                "Classifies missing PICO service");
        check(BridgeStatusPolicy.classify(new IOException("StartAlgorithm failed; wake/wear headset and retry")) == BridgeStatusPolicy.ErrorKind.TRACKING_START_FAILED,
                "Classifies StartAlgorithm failure");

        // Zero-capture phases: standby vs local pause vs no-common vs gaze eye-switch off
        check(BridgeStatusPolicy.resolve(3, false, false, false, true, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.STANDBY_DISCOVERY,
                "PC disconnected with switches on enters standby discovery, NOT no-common-channels");
        check(BridgeStatusPolicy.resolve(3, false, false, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.STANDBY_WAITING,
                "Idle waiting with no prior avatar disconnect does not claim PC disconnected");
        check(BridgeStatusPolicy.resolve(0, false, false, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_LOCAL,
                "Both local switches off pauses capture");
        check(BridgeStatusPolicy.resolve(1, true, true, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_NO_COMMON,
                "Connected & subscribed PC with zero overlap reports no common channels");
        check(BridgeStatusPolicy.resolve(2, false, false, false, false, false, true, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_GAZE_EYE_OFF,
                "Gaze subscribed with local eye switch off reports gaze-eye-off pause, NOT PC disconnected");

        // Live phases: avatar, standalone gaze delivering vs waiting, mixed zero-overlap avatar + gaze, send failure, legacy module
        check(BridgeStatusPolicy.resolve(3, false, false, false, false, false, false, false, false, 0, 3, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_READY,
                "Headset live without any client reports ready");
        check(BridgeStatusPolicy.resolve(3, true, true, false, false, false, false, false, false, 3, 3, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_STREAMING,
                "Headset live with subscribed PC and non-zero selection reports streaming");
        check(BridgeStatusPolicy.resolve(1, false, false, false, false, false, true, true, true, 0, 1, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_GAZE_STREAMING,
                "Standalone gaze actively delivering reports gaze streaming");
        check(BridgeStatusPolicy.resolve(1, false, false, false, false, false, true, true, false, 0, 1, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_GAZE_WAITING,
                "Standalone gaze with expired >150ms sample or no recent send does NOT claim streaming");
        check(BridgeStatusPolicy.resolve(1, true, true, false, false, false, true, true, true, 0, 1, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_GAZE_ONLY_AVATAR_NO_COMMON,
                "Gaze active with zero-overlap avatar does not falsely claim avatar streaming");
        check(BridgeStatusPolicy.resolve(3, true, true, false, false, true, false, false, false, 3, 3, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_SEND_ERROR,
                "Avatar UDP send failure overrides Streaming even while sensors stay fresh");
        check(BridgeStatusPolicy.resolve(3, true, false, true, false, false, false, false, false, 0, 3, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_AWAITING_SUB,
                "Connected PC that never sends PXR_SUB warns about UnifiedPicoModule when live");
        check(BridgeStatusPolicy.resolve(3, true, false, true, false, false, false, false, false, 0, 3, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_AWAITING_SUB,
                "Legacy module warning also surfaces before headset is worn");

        // Startup retry classification
        check(BridgeStatusPolicy.resolve(3, false, false, false, false, false, false, false, false, 0, 3, false, BridgeStatusPolicy.ErrorKind.TRACKING_START_FAILED)
                == BridgeStatusPolicy.Phase.RETRY_TRACKING_SETTINGS,
                "StartAlgorithm error gives actionable PICO settings guidance");
        check(BridgeStatusPolicy.resolve(3, false, false, false, false, false, false, false, false, 0, 3, false, BridgeStatusPolicy.ErrorKind.UNSUPPORTED_FIRMWARE)
                == BridgeStatusPolicy.Phase.RETRY_UNSUPPORTED,
                "Missing service reports unsupported firmware");
        check(BridgeStatusPolicy.resolve(3, false, false, false, false, false, false, false, false, 0, 3, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.STARTING_WAITING_FRAMES,
                "Session open awaiting first fresh frame reports starting/waiting");

        // PicoET-Enhance channel-disabled states (mouth/face channel only; eye expressions never block native eye/gaze)
        check(BridgeStatusPolicy.resolve(2, 2, false, false, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_ENHANCE_DISABLED,
                "Face-only local selection blocked by PicoET-Enhance reports enhance-paused rather than local-paused");
        check(BridgeStatusPolicy.resolve(2, 2, 2, true, true, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_ENHANCE_DISABLED,
                "Face-only PC + local face blocked by PicoET-Enhance reports enhance-disabled");
        check(BridgeStatusPolicy.resolve(3, 2, 2, true, true, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_ENHANCE_DISABLED,
                "Local both + PC face-only + PicoET mouth-off reports enhance-disabled instead of no-common");
        check(BridgeStatusPolicy.resolve(3, 2, true, true, false, false, false, false, false, false, 1, 1, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_STREAMING,
                "Mouth disabled by PicoET-Enhance still streams eye channel normally");
        check(BridgeStatusPolicy.resolve(0, 0, 0, false, false, false, false, false, true, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_GAZE_EYE_OFF,
                "Standalone gaze subscribed with independent gaze switch off reports gaze pause even when avatar switches are off");
        check(BridgeStatusPolicy.resolve(1, 2, 2, true, true, false, false, false, false, false, false, 0, 0, false, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.PAUSED_NO_COMMON,
                "Local eye-only + PC face-only with no raw overlap stays no-common");
        check(BridgeStatusPolicy.resolve(2, 2, 2, true, true, false, false, false, true, true, true, 0, 1, true, BridgeStatusPolicy.ErrorKind.NONE)
                == BridgeStatusPolicy.Phase.RUNNING_GAZE_ONLY_AVATAR_ENHANCE_DISABLED,
                "Standalone gaze streaming with avatar face blocked by PicoET-Enhance reports enhance-disabled instead of no-common");

        // SendFailureTracker: one failed ping must NOT evict a recovered PC before retry
        BridgeStatusPolicy.SendFailureTracker tracker = new BridgeStatusPolicy.SendFailureTracker();
        tracker.recordControlFailure(1000);
        check(tracker.isFailing() && !tracker.shouldEvict(),
                "Single failed ping does not evict");
        tracker.recordControlSuccess();
        check(!tracker.isFailing() && !tracker.shouldEvict(),
                "Restored route clears single transient control failure on retry");

        // Persistent control failures across >= 5s do evict
        tracker.recordControlFailure(10000);
        tracker.recordControlFailure(11500);
        check(!tracker.shouldEvict(), "Two failures do not meet repeat threshold");
        tracker.recordControlFailure(15500);
        check(tracker.shouldEvict(), "Three failures spanning >= 5s trigger eviction");

        // Short burst of 3 data failures in one batch followed by pause must NOT evict 5s later
        tracker.reset();
        tracker.recordDataFailure(20000);
        tracker.recordDataFailure(20001);
        tracker.recordDataFailure(20002);
        check(tracker.isFailing() && !tracker.shouldEvict(),
                "Short burst within 2ms does not meet 5s failure span even if no further sends occur");
        tracker.clearDataFailures();
        check(!tracker.isFailing() && !tracker.shouldEvict(),
                "Pausing/changing effective selection retires obsolete data failures");

        // Control success must NOT mask ongoing data send failures
        tracker.reset();
        tracker.recordDataFailure(30000);
        tracker.recordDataFailure(32000);
        tracker.recordControlSuccess();
        check(tracker.isFailing(), "Control success does not clear active data failures");
        tracker.recordDataFailure(35100);
        check(tracker.shouldEvict(), "Persistent data failures spanning >= 5s still evict even after a control success");
        tracker.recordDataSuccess();
        check(!tracker.isFailing(), "Data success clears data failures");

        System.out.println("PASS: " + checks + " service phase, send-failure, and error classification checks");
    }
}

# Changelog

English | [简体中文](CHANGELOG_zh.md)

## [0.9.0] - 2026-12-14

### Features
- **Opt-in USB only (ADB) loopback TCP transport** (contributed by [@Enderingit](https://github.com/Enderingit) in [#4](https://github.com/WolalaQAQ/PicoFacialBridge/pull/4)): Added a **USB only (ADB)** toggle under **Eye & face → PC connection** for environments where LAN discovery is blocked (such as campus Wi-Fi with AP isolation). Uses an ordinary USB data cable with `adb -d forward tcp:19030 tcp:19030`—no root, USB tethering, or separate relay binary required.
- **Single-selector loopback TCP framing (`LoopbackTcp`)**: Binds exclusively to `127.0.0.1:19030` (`SO_REUSEADDR`, `TCP_NODELAY`, `SO_SNDBUF=8192`) inside the existing non-blocking selector without opening LAN sockets, joining multicast, or holding a Wi-Fi `MulticastLock`. Uses `[uint16 LE payload length][unchanged BridgeSplit/control datagram]` framing (1–4096 bytes), fails fast on initial port conflicts, enforces a single active client with a 5-second unsubscribed slot timeout, drops new tracking frames under congestion instead of queueing stale poses (while finishing any partially written frame atomically and keeping a bounded control queue), and clears sessions immediately on TCP disconnect.
- **Live transport switching**: Toggling **USB only (ADB)** while the service is running cleanly closes the previous listener and restarts on the newly selected transport; toggling while stopped only saves the preference.

### Design Rationale
- Using a pure loopback TCP listener on the headset paired with standard `adb forward` and TCP support in `UnifiedPicoModule v0.6.0+` avoids shipping a cross-compiled helper executable in `/data/local/tmp` or running an external PC relay while keeping both apps free of ADB/USB management logic.
- Keeping LAN UDP `9030` as the default preserves zero-configuration behavior for existing LAN setups, while capping `SO_SNDBUF` and dropping congested tracking frames prevents USB stalls from blocking capture or building up pose latency.

### Notes & Caveats
- `versionCode` is `15`. Upgrades in place from `v0.8.x` while preserving saved preferences and signing identity. LAN mode remains default and fully compatible with earlier `UnifiedPicoModule` versions; **USB only (ADB)** mode requires **`UnifiedPicoModule v0.6.0+`** configured with `Bridge.Transport: "Tcp"`.
- Verified with all 13 host Java suites (including 38 new `LoopbackTcpTest` checks under normal and IPv6-preferred JVMs), Python dashboard/inspector/rootless/APK checks, bilingual resource checks, full Gradle/NDK/lint builds, on-device `BridgeUiTest` (71 checks), and live end-to-end testing on PICO 4 Pro (PICO OS 5.13.7.S) with `PicoET-Enhance 2.9.0`, `PICO Connect 10.6.6` wired USB streaming, Steam VRCFT, and VRChat (~90 Hz `X` v2, `drops=0`, including physical USB unplug/replug recovery after re-applying `adb forward`). Long-duration multi-hour stability has not yet been tested.
- Loopback TCP is unauthenticated and accessible to other local apps on the headset; authorize only trusted PCs and never expose port `19030` to the public internet.

## [0.8.3] - 2026-12-08

### Fixed
- **`Network.bindSocket()` `EPERM` failures on Android 10 (VPNs & background networks)**:
  - Declared the normal `android.permission.CHANGE_NETWORK_STATE` permission so Android 10 `netd` allows binding non-foreground or secondary physical interfaces (`Required permission: NETWORK`).
  - When the OS still rejects `Network.bindSocket()` with `EPERM` (for example while an active `VpnService` such as Virtual Hosts or a LAN-bypass proxy blocks underlying physical socket binding), `BridgeTransport` now keeps the already-bound local IPv4 channel operational in IP-only fallback mode (`interfaces=wlan0(ip-only)`) under its real Android `Network` topology handle instead of closing the socket and retrying every 3 seconds with zero packets sent.
  - Logs `IFACE_NETWORK_BIND_FALLBACK` once per fallback route (with `vpn=true/false` diagnostic context), automatically probes and restores full `Network.bindSocket()` in place (`IFACE_NETWORK_BIND_RESTORED`) on periodic reconciliation when the VPN/restriction clears without dropping active sessions, and still fails closed when multiple physical LAN interfaces share overlapping subnets to preserve cross-LAN route isolation.
- **Selector lifecycle & topology reconciliation hardening**:
  - Snapshots `Selector.selectedKeys()` before iterating in `BridgeTransport.poll()` and defers cancelled-key flushing to `sync()` so wildcard fault recovery cannot mutate a live iterator or leave stale bound sockets open across channel replacement.
  - Snapshots interface handles once per `sync()`, retires sockets absent from the final active set, guards `sendMatchingSubnetDiscovery()` against retired routes, refreshes reused channel subnet prefix lengths without reopening sockets, and fails closed if a non-null `NetworkBinder` returns `null`.

### Notes & Caveats
- `versionCode` is `14`. Wire-compatible with `UnifiedPicoModule` and existing standalone gaze clients; upgrades in place from `v0.8.0`–`v0.8.2` while preserving saved preferences.
- If a VPN tunnels local LAN subnets without LAN bypass (capturing your PC's LAN IP into `tun0`), a rootless app cannot bypass `netd`; exclude PicoFacialBridge in the VPN app's per-app bypass list or enable LAN bypass.

## [0.8.2] - 2026-12-06

### Features
- **Dedicated switch for standalone native gaze**: Added an independent **Forward standalone native gaze** switch (`transmit_gaze`, enabled by default) on the **Gaze** tab. Standalone native gaze (for tools such as foveated rendering) is now completely decoupled from the **Eye & face** tab's Avatar switches and from `PicoET-Enhance` expression switches.
- **Decoupled native eye tracking from eye expression inference**: Disabling eye expression inference in `PicoET-Enhance` no longer locks the Avatar Eye switch or blocks native eye (`E` packets) or standalone gaze. Native gaze and real pupil diameter keep streaming while the Eye card, banner, and notification note that eye expressions are off; when mouth inference is also unused, the facial shared-memory ring (`SHM kind=3`) is skipped automatically.

### Fixed
- **Byte-level filtering & Avatar epoch reset when eye expressions turn off**: Passed the active morphology mask into `FramePump` and `TrackingData.facePacket` so negotiated `mask=3` packets keep their wire layout for `UnifiedPicoModule` while filtering disabled eye update bits, validity flags, per-eye quality, and shapes to zero. Toggling eye expression availability on an active eye subscription now advances and acknowledges the Avatar `epoch` so receivers do not stay stuck on the last blink or gaze pose.
- **Inspector, health watchdog, and mixed-consumer status**: Separated native-eye and expression display masks in Tracking Inspector so the **Native** tab stays live during gaze-only sessions; scoped freshness startup grace to newly required primary sources so auxiliary gaze changes cannot delay stalled-face recovery or mark a healthy face-only Avatar as waiting; distinguished enhance-blocked Avatar face output from no-common-channels while standalone gaze is streaming; updated Avatar Eye hints and docs to reflect the separate gaze switch.

### Design Rationale
- PICO OS runs native eye tracking (ET: gaze, real pupil, openness) independently from face tracking (FT: eye and mouth expression models). Keeping standalone gaze on its own switch and limiting `PicoET-Enhance` eye-off effects strictly to FT eye morphology aligns Bridge with the underlying hardware and OS boundaries without breaking `UnifiedPicoModule` or `GAZE-PROTOCOL` compatibility.

### Notes & Caveats
- `versionCode` is `13`. Fully wire-compatible with `UnifiedPicoModule` and existing standalone gaze clients; upgrades in place from `v0.8.0`/`v0.8.1` while preserving saved preferences (standalone gaze defaults to enabled).

## [0.8.1] - 2026-12-06

### Features
- **Automatic detection of channels disabled in PicoET-Enhance**: Reads the atomic `picoet.enhance.state` property (with bounded fallback to legacy `picoet.enhance.*` properties) while staying 100% rootless. When `PicoET-Enhance` disables eye or mouth inference, PicoFacialBridge automatically pauses forwarding for the disabled channel(s) without overwriting your saved Bridge preferences, locks the affected switch with a clear explanation, and surfaces the reason in the channel card, service banner, and foreground notification.
- **Standalone native gaze gating**: When eye tracking is disabled in `PicoET-Enhance`, standalone native gaze forwarding is paused alongside avatar eyes and clearly labeled in the **Gaze** tab.
- **On-demand shared-memory ring mapping**: `TrackingSession` now maps only the shared-memory rings actually needed by active channels (`needEyeRing` / `needFaceRing`) and dynamically syncs mappings when channels are toggled or paused.

### Fixed
- **False ring overruns in mouth-only mode**: Separated published `EPI1` v2 slot identity from per-group consumed timestamps in `TrackingBuffer.Cursor`, preventing mouth-only sessions from reporting false ring overruns when eye timestamps stay stationary.
- **Idle/active UI mode ownership & switch state restoration**: Guarded idle mode refreshes with `BridgeState.modeGeneration` so stale background checks never overwrite active service state, refreshed mode before negotiating each loop, and disabled view-state auto-restoration on locked switches so configuration changes (such as language switches) preserve true preference state.

### Design Rationale
- Preferring the single atomic `picoet.enhance.state` property avoids torn reads while `PicoET-Enhance` switches modes or channel flags, while keeping compatibility with older `PicoET-Enhance` builds via legacy properties.
- Mapping shared-memory rings on demand avoids opening unneeded system tracking handles when only one channel is active or when both channels are paused.

### Notes & Caveats
- `versionCode` is `12`. No changes to the BridgeSplit or standalone gaze wire protocols; existing preferences and release signing key are preserved for in-place upgrades from `v0.8.0`.
- Full channel-disable coordination requires `PicoET-Enhance v2.8.3+`; older `PicoET-Enhance` versions and stock rootless setups continue to work identically.

## [0.8.0] - 2026-12-03

### Features
- **Multi-LAN UDP transport (Wi-Fi, USB-Ethernet, USB tethering)**: Replaced the Wi-Fi-only socket with a single-selector non-blocking IPv4 transport that discovers and binds Wi-Fi, USB-Ethernet (including direct link-local `169.254.x.x`), and USB tethering interfaces while filtering out VPN and virtual adapters. Each interface binds its own local IPv4 address and Android `Network` handle, recovers automatically from repeated listener errors, reconciles USB interfaces periodically, and releases only the affected consumer when a link drops or changes network identity.
- **Headset IP display and one-tap copy**: The **PC connection** card now displays the headset's active LAN IPv4 address(es) even before the service starts, with a one-tap copy button (and an address picker when multiple interfaces are active) for pinned-IP PC setup.
- **Actionable onboarding, permission recovery, and status feedback**: Added a direct **Open app settings** button when Android stops showing permission prompts, immediate error feedback if no active LAN is available on Start, clearer guidance when a PC client connects without sending `PXR_SUB` (such as legacy `PicoFacialDataModule`), and distinct states for standby, local pause, send recovery, and standalone gaze waiting. Foreground notifications now follow the same resolved service phase as the dashboard and refresh immediately on language switches.
- **Warm-dark UI and icon refresh**: Updated both Bridge and Probe layouts, cards, and adaptive launcher icons to a warm-dark theme.

- **Signed release builds**: Official GitHub Releases now ship a non-debuggable `release` APK (`PicoFacialBridge-v0.8.0-arm64-v8a-release.apk`) signed with a persistent release keystore, allowing future releases to upgrade in place without losing preferences.

### Design Rationale
- Explicit IPv4 `0.0.0.0` binding avoids `UnsupportedAddressTypeException` on Android 10's IPv6-default NIO wildcard, and per-route `(interface, IPv4, networkHandle)` ownership prevents cross-LAN interference when two networks share overlapping private subnets.
- Separating control and data send-failure windows lets transient route blips recover on retry before evicting a peer, while keeping a short duplicate-safe rediscovery window lets PC clients reconnect cleanly after an unclean restart without `STOP`.

### Notes & Caveats
- Wire protocols (`BridgeSplit`, `PXR_SUB`, and standalone native gaze) and the rootless boundary are unchanged; existing `UnifiedPicoModule` and direct-gaze clients remain compatible.
- Verified with all 12 host Java test suites (including IPv6-default binding, route isolation, and multicast recovery), Python contract and inspector checks, bilingual resource checks, Gradle release/debug build & lint, and on a PICO 4 Pro (Android 10) via `BridgeUiTest` (64 checks) plus live LAN multicast/unicast/restart/gaze/STOP tests.
- When upgrading from an older `v0.7.x` debug-signed build to this release-signed APK, uninstall the previous version once before installing `v0.8.0`. Subsequent releases share the same persistent signing key and can upgrade in place.

## [0.7.1] - 2026-11-29

### Features
- **Clear status when PC pauses a channel**: When a connected PC client leaves an enabled channel unsubscribed (such as when `PicoET PC Studio` enhanced mouth tracking or an external mouth tracker like Cymple takes over face tracking and `UnifiedPicoModule` subscribes to eye tracking only), the Face card now displays `0.0 Hz` with **Not subscribed by PC (enhanced / external face active)** instead of appearing stalled, and the Eye card shows **Not subscribed by PC** if eye tracking is unsubscribed.

### Design Rationale
- You can leave both **Transmit eye tracking** and **Transmit face tracking** enabled in Bridge once; PC-side `UnifiedPicoModule` dynamically yields and restores face subscription over `PXR_SUB` whenever an enhanced or external face tracker starts or stops, while the headset dashboard immediately reflects which path is active.

### Notes & Caveats
- Wire protocol (`BridgeSplit` / `PXR_SUB`) and rootless headset behavior are unchanged; fully compatible with existing `UnifiedPicoModule` (`v0.4.x` / `v0.5.0-beta.1`) and direct-gaze clients.

## [0.7.0] - 2026-11-17

### Features
- Add Tracking values as the first Diagnostics entry, with Eye expr. / Cheeks / Mouth / Native tabs, defaulting to Eye expr. View all 52+1 expressions, pupil diameter in raw units and mm, native openness, gaze XYZ and status words.
- Add bilingual paired readings, quantity-appropriate bars, search, valid-nonzero filtering and display freeze. Sent packet details show source snapshots and the last successful avatar/gaze E/A/F/X sends, including masks, quality, epochs and group clocks.
- Refresh visible readings on display frames using the latest source values, without a fixed 10 Hz limit or interpolation.

### Design Rationale
- Keep debugging under Diagnostics, with a fixed toolbar and independently scrolling readings.
- Publish new immutable snapshots as observations arrive and reuse unchanged snapshots, without changing capture, forwarding cadence or subscriptions. Preserve separate left/right/mouth source clocks and distinguish observed values from successful UDP sends.

### Notes & Caveats
- Readings are Bridge-side values before PC processing, not final avatar output. Invalid, stale, disabled, uncaptured and mode-filtered data are distinct from zero; independent right inner brow requires EPI1.
- Existing BridgeSplit and independent-gaze clients remain compatible. Samples inspected by this screen stay in memory and are not written to logs.

## [0.6.0] - 2026-10-28

### Features
- Add a direct native-gaze subscription alongside the existing BridgeSplit avatar session, with its own endpoint, ID, epoch and renewable lease.
- Replace the single scrolling status screen with a responsive dark dashboard: Eye & face, Gaze and Diagnostics pages, large controls, separate transmission cards, a shared service/mode header, and a matching application icon.
- Add a dedicated gaze inspector for subscription state, endpoint, ID, epoch, lease remaining, sample validity/age, successful send rate, packet count and send errors. Add collapsible/copyable diagnostic logs.

### Design Rationale
- Keep gaze consumers independent of VRCFaceTracking and preserve the existing avatar source selection, processing and UDP9030 session.
- Share the headset UDP socket while separating control namespaces; gaze unsubscribe cannot issue an avatar STOP.
- Send only the latest fresh native observation for gaze rendering, while retaining the avatar stream's existing history/cadence behavior. Gaze-only health does not require facial-expression updates.
- Publish an immutable, read-only gaze snapshot for the interface. Display clocks age the lease and source without renewing them; subscribed, locally disabled, invalid and stale are separate states. Page/language changes do not issue tracking or subscription commands.
- Scroll the whole dashboard in short windows, keep independently scrolling pages in taller windows, and move language controls below the title when space is narrow.

### Notes & Caveats
- Requires a matching direct-gaze client; existing BridgeSplit clients continue to work without changes. Published 0.5.0 APKs do not contain this protocol.
- Host protocol/loopback tests, Android build/lint, headset replay coexistence and Bridge process-restart recovery pass. Real gaze also reached an active NVIDIA 616.92 consumer in normally EAC-protected VRChat through the direct client; rendered-region alignment was not visually confirmed.
- Update the enhanced-mode label to describe independent eye expressions rather than implying independent native gaze.
- The dashboard redesign is build/static checked. Device UI tests cover navigation, translations, shared-switch behavior and subscription diagnostics in source, but have not been run on a headset for this redesign. Design previews use illustrative data, not captured telemetry.

## [0.5.0] - 2026-10-17

### Features
- Forward EPI1 v2 as BridgeSplit `X` v2: 131-byte eye-only and 263-byte dual-channel packets retain independent left-eye, right-eye and mouth update bits and source timestamps. EPI1 v1 and ordinary `E`/`A`/`F` packets remain supported.
- Drain expression updates when either eye or the mouth advances, and report distinct per-group source rates. Dual-channel Face Hz counts new mouth observations rather than fast eye updates.
- Log an `X_DELIVERY` line every five seconds with the `X` packets sent, their v1/v2 split and the distinct left-eye, right-eye and mouth observations.

### Fixed
- Start from a fresh frame pump when the tracking mode changes or a stale session reconnects, so source state from the previous session cannot suppress the first frames of the next one.

### Design Rationale
- Preserve each group's source identity and per-eye quality state, so a held or unavailable eye cannot suppress another group's forwarding. Held mouth data stays in dual-channel packets without becoming a new mouth observation.
- Advance source health and cached mouth validity only on that group's new observation; require each subscribed group to remain fresh, including during held or blocked frames. Expired groups lose their outgoing update bits without changing their source timestamps.

### Notes & Caveats
- `X` v2 requires PicoET-Enhance 2.3.0 or later and UnifiedPicoModule 0.4.0 or later; receivers that support only `X` v1 reject v2 packets. There is no automatic wire-version negotiation.
- Validated on a PICO 4 Pro with PicoET-Enhance 2.3.0, UnifiedPicoModule 0.4.0 and official VRCFT 5.4.5 during an 84-second worn Virtual Desktop session with Cymple mouth tracking and PICO eye tracking. The Bridge sent about 89.7 `X` packets per second, each carrying a new eye source. Eye-only and combined PICO tracking also ran normally. This was a short session, not a long-duration stability test.
- Host tests now include `IndependentExpressionTest`, which covers `X` v1/v2 framing, per-group freshness, grouped shared-memory reads and the delivery counters.

## [0.4.0] - 2026-10-15

### Features
- Forward independent eye expressions as BridgeSplit `X` v1: 111-byte eye-only packets and 243-byte dual-channel packets carry the standard shapes plus an independent right inner brow and per-eye quality states, bound to one epoch and timestamp.
- Count both-channel `X` packets toward Face Hz; eye-only subscriptions still report zero Face Hz.
- A non-finite right inner brow marks only the right eye unusable and is sent as a finite placeholder, so the rest of the frame stays usable.

### Design Rationale
- The facial source publishes an explicit `EPI1` marker and version, so the extension is enabled only for a matching source and only when eye is subscribed. Ordinary packets and face-only transmission stay unchanged.

### Notes & Caveats
- Requires a receiver with `X` support (UnifiedPicoModule v0.3.0 or later); its `X` path selects expression-derived gaze and eyelids and keeps each eye's own validity. Older receivers reject `X`. Enhanced per-eye expressions need PicoET-Enhance 2.2.0 or later on the headset; normal mode still works with older companions.
- Validated with PicoET-Enhance 2.2.0, UnifiedPicoModule 0.3.0 and official VRCFT 5.4.5: image replay through native eye inference, the per-eye publisher and shared memory reached the PC with `E` and `X` values matching their sources. The replay used about 23.7 Hz recorded images in an accelerated loop, so it verifies inference throughput and transport, not an original 90 Hz camera sequence.
- The existing host checks, translation check and debug build pass, but they do not cover the new `X` behavior. Single-eye quality failure, reference recovery and malformed extensions remain unverified.

## [0.3.1] - 2026-10-03

### Fixed
- Monitor each required tracking source independently so a healthy stream cannot hide a stalled one from automatic reconnection. Eye-only mode also monitors the auxiliary morphology source; face-only mode does not wait for native eye data. Startup and channel changes retain a ten-second grace interval.
- Release the diagnostic probe's shared-memory mapping and file descriptor if writing the initial ring snapshot fails.
- Distinguish locally disabled transmission from a lack of overlap with the PC subscription in the English and Chinese pause messages.

### Validation
- All 398 existing host checks, translation checks, Bridge/Probe debug builds, Bridge lint and APK distribution checks pass.
- Single-source stalls, diagnostic write failures and the updated headset UI have not yet been revalidated on hardware.

## [0.3.0] - 2026-10-01
### Features
- With UnifiedPicoModule, expose the four eye-expression outputs left unmapped by the upstream PicoFacialDataModule parser: `EyeWideLeft/Right` (wide eyes) and `EyeSquintLeft/Right` (squinting). Bridge v0.2.0 already forwarded the corresponding PICO fields; v0.3.0 carries them in facial `F` packets or eye-only auxiliary `A` packets, and the companion module maps them to VRCFT. These mappings do not require enhanced mode or the enhancement module.
- Fix split-stream recovery: eye validity no longer depends on the cached facial validity flag; expire facial-derived eye data after 250 ms and clear it on reconnect.
- Detect the tracking mode automatically on the headset (normal when rootless or without an active enhancement module, enhanced when rooted with one) and show it in the app.
- Advertise the detected mode to the receiver on a separate `PXR_MODE` control datagram, sent on every accepted discovery (including same-endpoint reconnects), whenever the detected mode changes, and at least every 10 seconds as a keep-alive (instead of a fixed 2-second repeat).
- Speak the BridgeSplit protocol instead of one fixed 536-byte packet: the PC subscribes with `PXR_SUB` after `PXR_MODE`, and the bridge sends nothing until the subscription is acknowledged. Transmitted channels are the local switches AND the PC request, with an epoch that advances on every change.
- Send eye and facial updates as separate tagged datagrams with a 19-byte header, at their own source rates and carrying only the subscribed fields: `E` 83 bytes of native eyes, `A` 95 bytes of eye morphology for eye-only (blink fallback, brow, EyeWide/EyeSquint; Face Hz stays 0), `F` 151 bytes for face-only and 227 bytes for both. The eye stream (~90 Hz) no longer re-sends the facial frame (~23 Hz), and the unread gaze points, position guides, foveated slots and always-zero fields are dropped.
- Zero a single non-finite morphology value without invalidating its whole eye/face group; zero non-finite native eye fields with their own validity cleared.
- Keep the vendor's per-eye validity bits only when the enhancement module really computes independent per-eye gaze; strip them otherwise, as before.
### Design Rationale
- The enhancement module publishes the state it actually applied as transient namespaced properties, so a removed or disabled module can never leave a stale "enhanced" behind and no persistent system property is written.
- The mode is a hint, not a trust boundary: the receiver still checks the per-eye and pupil validity bits on every sample.
- Eye and facial tracking update at very different rates, so the old combined packet re-sent the unchanged half on every update of the other half. Splitting the streams removes that duplication and keeps the fast eye path independent of the slow facial model.
- The eye parser still needs the slow-rate facial blendshapes (blink fallback, EyeWide, EyeSquint, brow), so eye-only sends them as a compact auxiliary packet at their source rate instead of a full facial frame.
- The PC subscribes only after `PXR_MODE`, so it never sends unknown control to the legacy daemon, which treats any non-POLO heartbeat reply as a failure.
### Notes & Caveats
- A first real-headset acceptance round passed on 2026-10-01 (subscription and ACK, all four effective-channel combinations, epoch agreement, cache clearing on switch changes, pause with both switches off, missing-frame to neutral, and application-restart recovery: headset UI about 6 s, PC re-subscription about 33 s). Enhanced-mode avatar output was verified on 2026-10-02. A full headset reboot, legacy-daemon co-existence and long-run stability are still unverified.
- The wire format is a breaking change: the bridge and the companion [UnifiedPicoModule](https://github.com/WolalaQAQ/UnifiedPicoModule) must be updated together. The upstream module, the earlier PicoFacialDataModule fork and the stock 536-byte `picofacialdatadaemon` framing are no longer spoken.
- Mode detection is firmware-specific and reads no user data. Enhanced mode requires the companion enhancement module; without it the app behaves exactly as before.

## [0.2.0] - 2026-09-15
### Features
- Add independent, persistent eye/face transmission switches, including both-off pause and hot changes without restarting the service.
- Show separate successful-send eye/face source-frame Hz over the trailing second; held samples and keepalive packets do not inflate rates.
- Add switchable English/Chinese UI, statuses and foreground notification, with a saved language preference.
- Add GitHub Actions host tests, translation checks, Android lint and automatically debug-signed APK builds on branch pushes and pull requests.
- Attach an automatically debug-signed arm64 bridge APK, SHA-256 checksums and license notices when a GitHub Release is published, with manual retry for an existing release tag.
- Rewrite separate English/Chinese READMEs for users and developers; add bilingual maintainer release guides.
- Adopt MIT licensing, explicitly credit thoricelli's original projects, and include both project and upstream notices in bridge APKs.
- Document tested Virtual Desktop coexistence and keep intermediate development records out of the public file tree.
### Design Rationale
- Preserve the 536-byte PC module protocol. Use its existing VIDEO_INPUT_EYE / VIDEO_INPUT_FACE validity flags and clear disabled data, including eye-related fields inside the facial prefix.
- Eye-only mode retains raw blink/brow fields consumed by the stock eye parser. Enabled channels do not wait for a missing or stale other channel; no interpolation or smoothing is introduced.
- Transmission selection is separate from the shared PICO capture algorithm and PC module configuration; the receiver-side DisableEyeTracking / DisableFaceTracking settings are unchanged.
- Use Gradle's automatic debug signing for simple sideload distribution, with no keystore setup or custom Secrets. Keep the upload job's write token separate from the build.
- Verify the tag against the APK's embedded version; build manual releases from the requested tag, not the workflow UI's selected branch.
- Keep the existing Android 10 runtime target and exempt only the Google Play target-SDK lint check; all other lint errors remain fatal.
### Notes & Caveats
- Both switches default on; both off releases the capture subscription while leaving discovery/control handling available. Single-channel transmission still uses the shared algorithm and requires both PICO runtime permissions.
- Stock VRCFT parsers skip invalid channels and may retain their last output: disabling transmission does not reset an avatar to neutral or toggle module capability indicators.
- Single-channel avatar behavior requires further testing; disabling a channel is not a neutral-pose reset.
- No signing Secrets are required. Post-publication uploads require mutable release assets; tag pushes alone do not create releases.
- Different CI builds may use different debug keys, so updating can require uninstalling the old app and resetting its preferences. These are debuggable sideload APKs, not Google Play builds.
- Virtual Desktop coexistence has been tested successfully on the supported setup. CI does not replace device or avatar testing. No tracking/protocol behavior is changed in this update.

## [0.1.1] - 2026-09-14
### Features
- Remove the eye-and-face simultaneous-update gate; forward either source's new raw samples without interpolation or smoothing.
- Shorten control polling stalls and drain retained shared-memory history instead of skipping straight to the latest slot.
- Add publication-race checks, explicit ring-overrun reporting and per-client ordered SHA-256 delivery accounting without changing the 536-byte protocol.
### Design Rationale
- Eye and face sensors update at different rates. Waiting for both discarded faster eye updates.
- Keep the other channel's last real sample unchanged; do not fabricate intermediate facial values to imitate a higher source rate.
- Compare complete sender and receiver sessions, not packet lengths alone, when assessing loss.
### Notes & Caveats
- Transmission rates depend on sensor output and scheduling. Packet accounting does not guarantee against network loss, overwritten history after long stalls, or downstream rendering/sampling limits.

## [0.1.0] - 2026-09-14
### Features
- Ordinary-UID arm64 Binder probe with linker, permissions, transaction, FD, mmap and tracking diagnostics.
- Rootless foreground facial bridge with Start/Stop/Restart, live status, bounded logs and original UDP discovery/control/data framing.
- Firmware-specific ring/field validation, deterministic FD/mmap cleanup and stale/dead-session recovery.
- Reproducible Windows/Conda-assisted Android build and protocol/resource regression tests.
### Design Rationale
- Public libbinder_ndk transport plus Java Parcel's raw-FD reader avoids private framework-library loading without changing UID/domain or creating an OpenXR session.
- Preserve 384 face bytes + 152 eye bytes (536 total) rather than redesigning the module protocol.
- Keep freshness separate from gaze validity so blinking does not suppress facial updates.
- Restrict unsupported firmware layouts explicitly rather than silently misinterpreting biometric data.
### Notes & Caveats
- Experimental debug-signed APK targeting PICO OS 5.13.7 / Android 10; other firmware is not confirmed compatible.
- Existing unencrypted/unauthenticated LAN protocol requires a trusted network; VPN adapters can interfere with discovery.
- No root, system-partition changes, SELinux changes, bootloader unlock, or PICO Connect dependency introduced.

<div align="center">

# PicoFacialBridge

Rootless LAN eye and face tracking bridge for PICO 4 Pro. Runs alongside Virtual Desktop with no Root, Magisk, or PICO Connect required.

[![Android CI](https://github.com/WolalaQAQ/PicoFacialBridge/actions/workflows/android.yml/badge.svg)](https://github.com/WolalaQAQ/PicoFacialBridge/actions/workflows/android.yml)
[![Release](https://img.shields.io/github/v/release/WolalaQAQ/PicoFacialBridge)](https://github.com/WolalaQAQ/PicoFacialBridge/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![PicoEnhance](https://img.shields.io/badge/Suite-PicoEnhance-0A24FF.svg)](https://wolalaqaq.github.io/PicoEnhance/)

**English** | [简体中文](README_zh.md)

[Quick Start](#quick-start) · [Enhanced Mode](#optional-enhanced-mode) · [App Interface](#app-interface) · [Standalone Gaze](#standalone-native-gaze) · [Troubleshooting](#troubleshooting) · [Development](#development) · [Community](#community)

</div>

---

## Why PicoFacialBridge

PicoFacialBridge is a standalone Android app on the PICO 4 Pro that reads the headset's eye and face tracking data and streams it over your local network to a Windows PC.

- **Rootless and self-contained:** No Root, Magisk, Shizuku, or PICO Connect required. ADB is optional for installation or debugging and is not needed for daily use.
- **Runs alongside streaming apps:** Does not occupy an OpenXR session, so it works side by side with Virtual Desktop. A foreground service keeps forwarding after you close the app window.
- **Zero-lag split streaming:** Eye and face channels transmit independently at their native source rates without smoothing or interpolation, sending only what the PC actually subscribes to.
- **Dual-consumer support:** Serves VRCFaceTracking via [UnifiedPicoModule](https://github.com/WolalaQAQ/UnifiedPicoModule) and an independent native-gaze client at the same time.

```mermaid
flowchart LR
    subgraph Headset["PICO 4 Pro Headset"]
        PICO["PICO Tracking Service"] -->|"Binder / Shared Memory"| Bridge["PicoFacialBridge"]
        Enhance["PicoET-Enhance (Optional)"] -.->|"Enhanced Mode"| Bridge
    end

    subgraph PC["Windows PC (LAN)"]
        Module["UnifiedPicoModule"] --> VRCFT["VRCFaceTracking"]
        VRCFT -->|"OSC"| VRChat["VRChat"]
        Gaze["Standalone Gaze Client"]
    end

    Bridge -->|"LAN UDP 9030 or USB TCP 19030 · BridgeSplit"| Module
    Bridge -->|"LAN UDP 9030 · Native Gaze"| Gaze
```

> [!IMPORTANT]
> Avatar tracking uses the **BridgeSplit** protocol and requires [UnifiedPicoModule](https://github.com/WolalaQAQ/UnifiedPicoModule). Legacy `PicoFacialDataModule` builds and forks cannot receive this format; use [v0.2.0](https://github.com/WolalaQAQ/PicoFacialBridge/releases/tag/v0.2.0) if you still need the old protocol.

---

## Compatibility & Requirements

Verified on **PICO 4 Pro** running **PICO OS 5.13.7** (Android 10 / API 29, `arm64-v8a`), rootless.

| Component | Requirement |
|---|---|
| **Headset** | PICO 4 Pro with working eye and face tracking hardware |
| **Firmware** | PICO OS 5.13.7 (depends on PICO's internal tracking service and shared-memory layout) |
| **PC (Avatar tracking)** | Windows with VRCFaceTracking and [UnifiedPicoModule](https://github.com/WolalaQAQ/UnifiedPicoModule) |
| **PC (Standalone gaze)** | Any client implementing the [gaze subscription protocol](GAZE-PROTOCOL.md) |
| **Network** | Trusted LAN with **UDP 9030** reachable (default), or a USB data cable with ADB forwarding and `UnifiedPicoModule v0.6.0+` |
| **VRChat** | Face-tracking-ready avatar with OSC enabled |

---

## Quick Start

### 1. Install the APK on your headset

1. Download `PicoFacialBridge-v<version>-arm64-v8a-release.apk` (for example `PicoFacialBridge-v0.8.2-arm64-v8a-release.apk`) from [Releases](https://github.com/WolalaQAQ/PicoFacialBridge/releases). Do not download the GitHub source ZIP.
2. Sideload the APK with your usual headset file manager or installer. If you prefer ADB, enable Developer Mode and USB Debugging, connect the headset, and run:

   ```sh
   adb install -r PicoFacialBridge-v0.8.2-arm64-v8a-release.apk
   ```

3. Open **PicoFacialBridge** from the headset's 2D app library. Ensure eye and face tracking are enabled in PICO system settings, tap **Start**, and grant both tracking permissions when prompted.

> [!NOTE]
> Starting with `v0.8.0`, official releases use a persistent release signing key so future releases can upgrade in place without losing preferences. If you are upgrading from an older `v0.7.x` debug-signed release, uninstall the old app once before installing the new release APK.

### 2. Install UnifiedPicoModule on your PC

1. Install the PC receiver module in VRCFaceTracking by following the [UnifiedPicoModule README](https://github.com/WolalaQAQ/UnifiedPicoModule). Disable other PICO modules first to prevent UDP 9030 port conflicts.
2. By default, `UnifiedPicoModule` discovers the headset automatically via LAN multicast (`239.255.255.250`). If discovery fails or you have multiple headsets on the same network, copy the headset IPv4 address from the **PC connection** card on the **Eye & face** tab, set it in `UnifiedPicoModule.json`, and restart VRCFT:

   ```json
   "Bridge": { "IP": "192.168.1.123" }
   ```

   See the [UnifiedPicoModule configuration guide](https://github.com/WolalaQAQ/UnifiedPicoModule/blob/main/docs/configuration.md) for the config file path and all available options.

#### Optional: USB only (ADB)

Use this instead of LAN discovery when the PC and headset cannot reach each other. It requires **`UnifiedPicoModule v0.6.0+`**; UDP-only builds cannot use this mode. No USB tethering or relay app is needed.

1. Connect a USB data cable, enable USB debugging and authorize your PC on the headset. Under **Eye & face → PC connection**, turn on **USB only (ADB)** and tap **Start**. Switching while running restarts the connection automatically. LAN sockets and multicast are disabled in this mode.
2. On the PC, run `adb -d forward tcp:19030 tcp:19030`. Repeat after reconnecting the cable if the forward is gone.
3. Update `UnifiedPicoModule.json` as shown below, then restart VRCFT. Use `127.0.0.1:19030` on the PC, not the headset LAN address.

   ```json
   { "Source": "Bridge", "Bridge": { "Transport": "Tcp" } }
   ```

To return to LAN, turn off the switch, restore the module's UDP settings and remove the forward with `adb -d forward --remove tcp:19030`.

### 3. Daily workflow

1. Put on the headset, open **PicoFacialBridge**, and tap **Start**. You can close the window once the status shows **Running**.
2. Launch **VRCFaceTracking** on your PC. Once connected, PicoFacialBridge displays the client address with non-zero send rates, and VRCFT's Output page shows `Bridge/BridgeSplit: state=Connected`.
3. Launch Virtual Desktop and VRChat, and make sure OSC is enabled.
4. When finished, tap **Stop** inside the app or directly from the persistent Android notification.

---

## Optional Enhanced Mode

If your headset has the optional [PicoET-Enhance](https://github.com/WolalaQAQ/PicoET-Enhance) Magisk module installed, PicoFacialBridge automatically detects **Enhanced mode** and forwards real pupil diameter alongside independent per-eye expressions (including separate right inner-brow tracking via `X` packets).

When `PicoET-Enhance` disables mouth inference, PicoFacialBridge automatically pauses face forwarding and shared-memory capture without changing your saved Bridge switches, and explains the paused state in the Face card, banner, and notification. When `PicoET-Enhance` disables eye expression inference (blink, brows, eye look), native headset eye tracking (gaze, real pupil diameter, and standalone native gaze) stays active and continues forwarding while the Eye card and banner note that eye expressions are off.

PicoFacialBridge itself remains completely rootless. Post-processing settings and module installation live in [PicoET-Enhance](https://github.com/WolalaQAQ/PicoET-Enhance).

---

## App Interface

The app stays organized around a persistent service header (status, detected tracking mode, **Start / Stop / Restart**, and the **English / 中文** switcher) above three tabs. Changing language preserves your active tab and saved transmission switches.

### Eye & face

Controls avatar tracking sent to `UnifiedPicoModule`:

- **Transmit eye tracking / Transmit face tracking:** Independent Avatar channel switches saved automatically and applied immediately. Turning both off pauses Avatar output while keeping discovery, control, and standalone native gaze (controlled separately on the **Gaze** tab) unaffected.
- **Send rates (Hz):** Counts new source frames successfully sent to the avatar client over the last second. Held frames and keepalives are excluded, so `0 Hz` means no client is connected, the channel is off, the PC did not subscribe to that channel, or no fresh frames are arriving.
- **Channel intersection rule:** Only channels enabled locally *and* subscribed to by the PC are sent. When the PC subscribes to eye tracking only (for example when face tracking is disabled in VRCFT, or when an external mouth tracker handles face tracking), eye-region expressions (blink, brows, `EyeWide`, `EyeSquint`, etc.) are still sent alongside native eye data, and the Face card shows `0.0 Hz` with **Not subscribed by PC (disabled on PC or external face active)** — you can leave **Transmit face tracking** turned on in Bridge so face tracking resumes automatically when the PC re-enables it. When only face tracking is active, neither native eye data nor eye-region expressions are sent.
- **PC connection & Headset IP:** Shows the connected PC address, sent packet count, and the headset's current LAN IPv4 address with a one-tap **Copy headset IP** button for manual `Bridge.IP` setup.
- **Permissions note:** PICO runs eye and face tracking in one shared algorithm, so both runtime permissions are required even if you only transmit one channel. If permissions were blocked by Android, an **Open app permissions** button appears on the service card.

### Gaze

Optional tab for third-party tools that read raw gaze directly (regular VRChat / VRCFT users do not need to configure this tab):

- Displays subscription state (`Waiting for a subscriber`, `Subscribed`, `Client unsubscribed`, `Subscription expired`, or `Send failed`), client endpoint, subscription ID, epoch, remaining lease, send rate, and packet count.
- Reports the latest **Native sample** state (`Waiting`, `Fresh · valid combined gaze`, `Fresh sample · invalid gaze`, or `Sample expired`) and source age separately.
- **Forward standalone native gaze:** Dedicated local switch for standalone native gaze (enabled by default), completely independent of the Eye & face tab and `PicoET-Enhance` expression switches.

### Diagnostics

Shows the headset's listening endpoint (LAN UDP or loopback TCP), native eye/face frame counts, ring history overruns, latest error, and expandable/copyable service logs.

Tapping **Tracking values →** at the top of Diagnostics opens the read-only live **Tracking Inspector**:

- **Four region tabs:** `Eye expr.` (default), `Cheeks`, `Mouth`, and `Native`. The expression tabs display all 52 + 1 expressions (`BrowInnerUpR` in enhanced mode) in 32 paired/single rows; `Native` shows raw wire pupil values and millimeters (`raw ÷ 10`), 0–1 eye openness, signed −1…1 head-relative XYZ gaze vectors, status words, and source timestamps.
- **Live & honest readings:** Refreshes on each display frame while open and stops callbacks on exit, without requesting extra capture or modifying PC subscriptions. Numbers are never clamped to the 0–1 bar range (out-of-scale values turn amber), and invalid, expired, mode-filtered, uncaptured, or disabled values appear with explicit states instead of fabricated zeroes.
- **Toolbar & Inspector tools (`⋯`):** Search expressions by English or Chinese name, filter to active nonzero values (`|v| > 0.01`), toggle **Freeze / Live** to pause the display while forwarding continues, or open **Sent packet details** to inspect source snapshots alongside the last `E`, `A`, `F`, and `X` packets accepted for sending (with flags, channel masks, epochs, and group clocks) separately for avatar and gaze routes.

---

## Standalone Native Gaze

Compatible PC gaze consumers can subscribe directly to the headset on **UDP 9030** from their own ephemeral PC UDP port without running VRCFaceTracking or a PC relay.

- **Independent lifecycle:** The avatar client and standalone gaze client connect, renew, and stop independently. Stopping one never unsubscribes the other.
- **Low-latency native `E` packets:** Gaze-only sessions forward only the newest fresh native `E` sample (within 150 ms) without waiting for facial expressions or sending `A`/`F`/`X` packets.
- **Dedicated local gaze switch:** Controlled by **Forward standalone native gaze** on the **Gaze** tab (enabled by default), independent of avatar eye/face switches and expression inference settings.

For wire commands, lease renewal, epoch handling, and byte offsets, see [GAZE-PROTOCOL.md](GAZE-PROTOCOL.md).

---

## Troubleshooting

| Symptom | What to check |
|---|---|
| **VRCFT cannot find the headset** | Confirm PC and headset are on the same LAN without router client isolation or guest Wi-Fi, and check for VPNs or virtual network adapters. Set `Bridge.IP` explicitly in `UnifiedPicoModule.json`. |
| **Firewall blocks connection** | Allow VRCFaceTracking to use **UDP 9030** on Private networks in Windows Firewall rather than disabling the firewall globally. |
| **Connected, but send rate stays at 0 Hz** | If the status shows *Awaiting PC subscription*, replace the legacy `PicoFacialDataModule` with `UnifiedPicoModule`. Otherwise confirm the switches are on, wear and wake the headset, and check both permissions and PICO system tracking settings. |
| **Error or unsupported layout shown** | Check the hint on the service card, or open **Diagnostics → Service logs** to copy the full error and verify your headset model and PICO OS version. |
| **Tracking stops after sleep or network change** | Wake the headset; Bridge automatically refreshes LAN multicast on reconnect. If you configured a static `Bridge.IP` and the headset IP changed, update `Bridge.IP` in `UnifiedPicoModule.json` (or remove it to restore automatic discovery) and restart VRCFT. |
| **Data arrives in VRCFT, but avatar does not move** | Check VRCFT's Output tab, confirm VRChat OSC is enabled, and verify your avatar supports VRCFT parameters. |
| **APK update fails to install** | Upgrading from an older `v0.7.x` debug-signed build (or between a local debug build and an official release) requires uninstalling the old app once. Starting with `v0.8.0`, official release APKs share a persistent signing key. Make sure you downloaded the release APK, not the `androidTest` APK. |

When [opening an issue](https://github.com/WolalaQAQ/PicoFacialBridge/issues), include the app version, headset model, PICO OS version, VRCFT/module versions, reproduction steps, and sanitized diagnostic logs. Do not upload raw biometric samples, device identifiers, or signing keys.

---

## Privacy & Security

PicoFacialBridge forwards tracking data to connected clients via LAN UDP or loopback TCP, keeps inspected samples strictly in memory (never written to disk or logs), and logs only connection state, rates, and validity. It uses standard Android runtime permissions, keeps system camera/sensor indicators intact, and does not modify system partitions or bundle proprietary PICO libraries.

> [!WARNING]
> Bridge does not authenticate clients or encrypt payloads. Use LAN mode only on trusted networks. USB mode listens on headset loopback, so local apps can also connect. Only authorize trusted PCs and never expose either port to the public internet.

---

## Development

### Project Structure & Protocol

| Directory | Contents |
|---|---|
| `bridge/` | Rootless Android app, UI dashboard, Tracking Inspector, and foreground transport service |
| `shared/` | JNI native bridge, shared-memory parsers, frame pump, and BridgeSplit wire framing |
| `probe/` | Developer diagnostic app |
| `tests/` | Host unit/protocol/cadence/gaze suites, static UI contracts, and APK verification |

USB mode accepts one TCP connection on `127.0.0.1:19030`. Both directions use `[uint16 LE payload length][unchanged datagram]` for every control and tracking packet. Lengths outside 1–4096 bytes close the connection. Subscribe within five seconds of connecting or ending the last subscription. A disconnect clears the session; reconnect and subscribe again. If no byte of a tracking frame can be written, the frame is dropped. While a write is pending, the sender finishes the current frame, queues up to eight more controls and drops new tracking samples. Control overflow closes the connection.

On LAN, BridgeSplit communicates over **UDP 9030** with multicast discovery on **239.255.255.250**. Full packet formats and control flows are documented in the [UnifiedPicoModule protocol reference](https://github.com/WolalaQAQ/UnifiedPicoModule/blob/main/docs/protocol.md), and the standalone gaze namespace is specified in [GAZE-PROTOCOL.md](GAZE-PROTOCOL.md). Protocol changes must be coordinated with `UnifiedPicoModule`.

### Building from Source

Requires **JDK 17** and the Android SDK command-line tools (Gradle Wrapper `8.9`, Android Gradle Plugin `8.7.3`). Set `JAVA_HOME` and `ANDROID_HOME`, add `sdkmanager` to `PATH`, and install the pinned toolchain:

```sh
sdkmanager --licenses
sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;26.1.10909125" "cmake;3.22.1"

git clone https://github.com/WolalaQAQ/PicoFacialBridge.git
cd PicoFacialBridge

# Linux / macOS
bash ./gradlew :bridge:assembleDebug

# Windows PowerShell
.\gradlew.bat :bridge:assembleDebug
```

Only `:bridge` is needed for the user app (`:probe` is for developer diagnostics). The installable debug-signed APK is written to `bridge/build/outputs/apk/debug/bridge-debug.apk`.

### Host Checks

```sh
bash tests/run-host-tests.sh
python3 tests/test_ui_dashboard.py
python3 tests/test_inspector_frames.py
python3 tests/test_rootless_boundary.py
pwsh -File tests/check-translations.ps1

# Requires a built debug APK (uses Python 3 stdlib only)
python3 tests/test_apk_distribution.py
```

On Windows, focused PowerShell runners are also available under `tests/` (`run-unit.ps1`, `run-protocol.ps1`, `run-cadence.ps1`, `run-forwarding.ps1`, `run-independent.ps1`, `run-expressions.ps1`, `run-gaze.ps1`). They read the JDK path from the untracked local file `tools/jdk-path.txt`, which you can create with `Set-Content tools/jdk-path.txt $env:JAVA_HOME`.

For version history and the automated GitHub Releases workflow, see [CHANGELOG.md](CHANGELOG.md) and [docs/RELEASING.md](docs/RELEASING.md).

### Contributing

Issues and pull requests are welcome. Keep the wire protocols compatible, preserve native per-channel send cadence, and update both READMEs and EN/ZH UI string resources when changing user-facing behavior. Never commit signing keys, local SDK paths, raw biometric captures, or personal test dumps.

---

## Pico-Enhance Ecosystem

| Project | Role |
|---|---|
| **[PicoFacialBridge](https://github.com/WolalaQAQ/PicoFacialBridge)** | Rootless PICO 4 Pro eye & face tracking bridge *(this repository)* |
| **[UnifiedPicoModule](https://github.com/WolalaQAQ/UnifiedPicoModule)** | Windows VRCFaceTracking module receiving BridgeSplit streams |
| **[PicoET-Enhance](https://github.com/WolalaQAQ/PicoET-Enhance)** | Optional Magisk module for independent per-eye expressions and real pupil diameter |
| **[VRCFT-Enhance](https://github.com/WolalaQAQ/VRCFT-Enhance)** | Lower-latency OSC output patch for VRCFaceTracking |
| **[VD-PicoEnhance](https://github.com/WolalaQAQ/VD-PicoEnhance)** | Virtual Desktop enhancements for PICO (bitrate/resolution unlock and quality-of-life tweaks) |
| **[PicoRegionSwitch](https://github.com/WolalaQAQ/PicoRegionSwitch)** | Switch PICO system apps between CN and Global regions |
| **[PicoUSB-Quiet](https://github.com/WolalaQAQ/PicoUSB-Quiet)** | Suppresses repetitive Android USB permission prompts on PICO |

---

## Community

Join the Pico-Enhance community for help, discussion, and release announcements.

<a href="https://discord.gg/ueSEydeVD8"><img src="https://img.shields.io/badge/Discord-Join%20Pico--Enhance-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Join Pico-Enhance on Discord"></a>

**QQ group:** 1129699813. Scan the code below with QQ to join.

<img src="assets/community/qq-group-qr.png" alt="Pico-Enhance QQ group QR code" width="240">

---

## Acknowledgements

Thanks to [thoricelli](https://github.com/thoricelli) for the original [PicoFacialDataDaemon](https://github.com/thoricelli/PicoFacialDataDaemon) and [PicoFacialDataModule](https://github.com/thoricelli/PicoFacialDataModule).

Thanks also to [Enderingit](https://github.com/Enderingit) for contributing the opt-in USB loopback TCP transport ([#4](https://github.com/WolalaQAQ/PicoFacialBridge/pull/4)) and completing live end-to-end verification on PICO 4 Pro alongside PICO Connect wired USB streaming.

PicoFacialBridge builds on those projects' Binder calls, shared-memory layouts, and UDP discovery design, reimplementing the headset side as a rootless Android app with independent lifecycle management and the BridgeSplit wire format.

This is an independent community project. It is not an official PICO product and is not an official release by the upstream author.

## License

Licensed under the [MIT License](LICENSE), consistent with the upstream projects. The full license and retained upstream copyright notice are in [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); both files are bundled inside every APK and GitHub Release.

---

Part of the **[PicoEnhance](https://wolalaqaq.github.io/PicoEnhance/)** suite ([GitHub](https://github.com/WolalaQAQ/PicoEnhance)).

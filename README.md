# BambuTV

Google TV app for monitoring Bambu Lab 3D printers.

BambuTV is intended to provide an at-a-glance view of an ongoing print from the couch, with live camera footage and printer telemetry on a TV-friendly dashboard. The initial target is the Bambu Lab X2D running on the same local network as a Google TV device (TCL 55C8L).

## Features

- Live printer camera and print job name, status, progress, remaining time and layer information.
- Actual and target nozzle and bed temperatures, per-extruder readings, and AMS materials, colors and active tray where supported.
- Reported printer warnings and intervention alerts, print phase and speed, and chamber temperature where supported.
- Full-screen camera view with optional telemetry, digital zoom and D-pad panning.
- User-controlled keep-awake mode and a compact system picture-in-picture (PiP) monitor on supported Android 14+ TV devices, with Floating monitor as a fallback.
- Remote-control navigation, a fixed 16:9 dashboard camera and five dark Cinema color themes.
- Local read-only monitoring for one printer. Compatibility with the target X2D and TCL television is pending.

The initial release will focus on monitoring a single printer. Printer controls, notifications, multiple printers and historical statistics are potential extensions.

## Documentation

- [Application design and development roadmap](docs/design.md) — scope, TV experience, architecture, candidate protocols, technical validation and milestones.
- [Android MQTT integration](docs/mqtt-integration.md) — implementation, security model, verification record and limitations.
- [Extended printer telemetry](docs/extended-telemetry.md) — capture evidence, field mappings and freshness policy.
- [Printer session lifecycle](docs/session-lifecycle.md) — lifecycle owner, channel cleanup, provenance and verification record.
- [System overlay support](docs/system-overlay-experiment.md) — TCL 55C8L feasibility experiment and platform behavior.
- [Connectivity proof of concept tools](Tools/README.md) — local network diagnostics for MQTT and camera connectivity.
- [Connectivity findings](docs/connectivity-findings.md) — verified results, assumptions and pending hardware checks.

## Project status

The app opens on the TV dashboard. Open **Full-screen camera** for an aspect-ratio-preserving view with a Select-controlled telemetry overlay. **Setup & diagnostics** provides saved printer setup, separate MQTT and camera retry and disconnect controls, and camera resolution and first-frame timing. Back returns to the dashboard and restores focus to the control that opened the screen.

Open **Setup & diagnostics → Appearance** to select Copper (the default), Iris, Coral, Glacier or Mint with the D-pad. Each option previews its colors. Selecting a theme updates the app immediately and saves the choice across restarts. The dashboard fits its 16:9 camera viewport to the available space. Video keeps its source proportions.

Select **Zoom** in the full-screen camera and use **+** or **−** to adjust magnification from 1× to 3× in 0.25× steps. Above 1×, select **Pan** and use the D-pad to move around the image. Select or Back ends panning and returns control to **Pan**. Use **Reset** to center the image at 1×. Back closes the zoom panel, then returns to the dashboard. Each visit to the full-screen camera starts centered at 1×.

Select **Keep awake: Off** to keep the screen active while BambuTV is the active full-screen app. Select it again to restore normal inactivity behavior. The toggle starts off on a fresh launch and applies to the app window. During printer monitoring or simulation, select **PiP** to show the camera above another app in a system-managed 16:9 window. The button appears on Android 14 or newer when the TV advertises PiP and allows it for BambuTV. Expand or close the window using the TV's system PiP controls. Monitoring continues while PiP is visible and the app releases its keep-awake flag. See the [emulator results and target-TV checklist](docs/session-lifecycle.md#keep-awake-and-pip-verification-2026-12-25).

When PiP is unavailable, select **Floating monitor** on the dashboard during a live or simulated session. If prompted, open Android Settings, allow BambuTV to display over other apps, and return to select **Floating monitor** again. Press Home to see the 252 × 142 dp panel in the top-right corner. Returning to BambuTV hides the panel. Select **Stop floating monitor** on the dashboard to end it, or use the ongoing notification where your TV exposes notifications. Each new app process starts with Floating monitor off.

Both compact monitors fit the camera to the window and overlay printer status, progress and remaining time along its bottom edge, for example **Printing · 42% · 1h 14m**. The overlay marks stale and unavailable readings and shows a warning symbol for active printer alerts. The preview identifies simulated imagery and displays camera interruptions or failures.

Select **Start simulation** to use BambuTV without a printer. In diagnostics, **Next** cycles through printing, sparse and stale reports, partial updates, job transitions, health alerts and clearing, and independent MQTT and camera failures. Stopped simulation retains its labeled snapshot and removes the synthetic preview. Open **Telemetry details** for alert codes and freshness, printer Wi-Fi, fan levels, light states, AMS temperature, humidity and drying time, and additional extruder and filament readings. See the [field evidence and limitations](docs/extended-telemetry.md).

The dashboard, full-screen camera, diagnostics, PiP and Floating monitor share one process-owned printer session. The dashboard displays stale fields explicitly and estimates finish time only from fresh printing state and remaining time. On first launch, open **Setup & diagnostics**, enter the printer address, certificate serial and LAN access code, then choose **Save and connect**. The app saves one printer locally and reconnects both channels on the next launch. **Disconnect all** keeps the saved printer and stops both channels until you reconnect or relaunch the process. **Edit printer** lets you keep the code for the same address and serial or enter a new one. **Forget printer** removes the saved configuration after confirmation.

The LAN access code is encrypted with Android Keystore-backed AES-GCM. DataStore holds the address, serial and encrypted code in app-private storage excluded from backup. Starting simulation disconnects the live printer. After stopping simulation, choose **Connect saved printer** to resume live monitoring. See the [session lifecycle record](docs/session-lifecycle.md) for verification and outstanding device work.

Temporary MQTT and camera failures recover independently while BambuTV is visible full-screen, in PiP or enabled in Floating monitor. Setup & diagnostics shows retry status and keeps a separate retry and disconnect action for each channel. MQTT can remain connected while its telemetry is stale. The camera labels interrupted imagery as the last frame and discards it when reconnecting. Confirmed security, configuration and compatibility failures require action in setup. See the [recovery policy and real-printer checklist](docs/session-lifecycle.md#connection-recovery).

## Android app build and install

The app uses Kotlin, Jetpack Compose for TV, and AndroidX Media3. The included Gradle Wrapper builds on Windows ARM64 using Android Studio's bundled JBR and a locally installed Android SDK. No machine-specific SDK path is committed.

In PowerShell, from the repository root:

```powershell
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:PATH = "$env:ANDROID_HOME\platform-tools;$env:PATH"
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

When an Android TV emulator or TV is connected through ADB, install and launch the debug APK with:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb shell monkey -p cz.marsian.bambutv 1
```

For wireless ADB on a physical TV, enable developer options and wireless debugging on the TV, pair using the pairing address and code shown there, then connect to the separate ADB connection address:

```powershell
adb pair <tv-ip>:<pairing-port>
adb connect <tv-ip>:<adb-port>
```

With the debug app installed, run the remote-navigation regression on a dedicated emulator. Use a dedicated emulator with no saved printer. The test restarts the app, exercises the simulator and closed loopback ports, and saves, edits and removes a synthetic configuration.

```powershell
.\Tools\tests\test_tv_navigation.ps1 -Serial emulator-5554
```

The regression checks color theme selection and persistence, dashboard camera bounds across telemetry scenarios, full-screen zoom and pan, the keep-awake flag, native PiP on supported images, and the Floating monitor fallback. Use `-CameraOnly` for the full-screen camera controls or `-FloatingOnly` for the Floating monitor checks in isolation. Use `-RecoveryOnly` to run the connection recovery and saved setup checks, including PiP dismissal during camera recovery on a compatible image. With an untrusted TLS fixture listening on a host loopback port, pass `-UntrustedTlsPort <port>` to verify that each channel stops on certificate rejection while the other continues retrying.

## License

[MIT](LICENSE). BambuTV is an independent project and is not an official Bambu Lab application.

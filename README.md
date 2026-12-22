# BambuTV

Google TV app for monitoring Bambu Lab 3D printers.

BambuTV is intended to provide an at-a-glance view of an ongoing print from the couch, with live camera footage and printer telemetry on a TV-friendly dashboard. The initial target is the Bambu Lab X2D running on the same local network as a Google TV device (TCL 55C8L).

## Planned features

- Live printer camera and print status, progress, remaining time and layer information.
- Nozzle and bed temperatures, and AMS/filament status where available.
- Full-screen camera view with an optional telemetry overlay.
- Remote-control navigation and a dark, readable, ten-foot interface.
- Local-first connectivity, subject to verification against the printer firmware.

The initial release will focus on monitoring a single printer. Printer controls, notifications, multiple printers and historical statistics are potential extensions.

## Documentation

- [Application design and development roadmap](docs/design.md) — scope, TV experience, architecture, candidate protocols, technical validation and milestones.
- [Android MQTT integration](docs/mqtt-integration.md) — implementation, security model, verification record and limitations.
- [Connectivity proof of concept tools](Tools/README.md) — local network diagnostics for MQTT and camera connectivity.
- [Connectivity findings](docs/connectivity-findings.md) — verified results, assumptions and pending hardware checks.

## Project status

Milestone 2 now includes a foreground, read-only HiveMQ MQTT 1.4.2 integration, defensive telemetry reduction, per-field stale tracking, and a simulated source on the existing camera proof screen. All 25 unit tests and the debug build pass. The user confirmed that changing live MQTT telemetry and camera playback ran together on the API 34 ARM64 Android TV emulator, then stopped both channels; a later screen inspection showed the expected disconnected state and stale retained readings. The configured printer endpoint returned authenticated H.264 media over RTSPS. The endpoint model is not independently confirmed as the target X2D. Physical-TV compatibility and playback measurements remain unverified. See [connectivity findings](docs/connectivity-findings.md) and the [MQTT integration record](docs/mqtt-integration.md) for results and limitations.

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
adb shell monkey -p tv.bambutv 1
```

For wireless ADB on a physical TV, enable developer options and wireless debugging on the TV, pair using the pairing address and code shown there, then connect to the separate ADB connection address:

```powershell
adb pair <tv-ip>:<pairing-port>
adb connect <tv-ip>:<adb-port>
```

The proof screen accepts a printer address, certificate serial, and masked LAN access code for one in-memory session. Camera and MQTT have independent states and disconnect controls; MQTT subscribes only to printer reports. The simulator is clearly labeled, and credentials are not saved. Persistent credential storage and the final dashboard remain out of scope. Detailed checks and limitations are in [connectivity findings](docs/connectivity-findings.md) and [MQTT integration](docs/mqtt-integration.md).

## License

[MIT](LICENSE). BambuTV is an independent project and is not an official Bambu Lab application.

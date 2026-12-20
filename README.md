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
- [Connectivity proof of concept tools](Tools/README.md) — local network diagnostics for MQTT and camera connectivity.
- [Connectivity findings](docs/connectivity-findings.md) — verified results, assumptions and pending hardware checks.

## Project status

Milestone 1 has a native Android TV skeleton and an experimental camera playback screen. The app launches on the Android TV API 34 arm64 emulator, and the basic remote navigation flow has been verified there. Python connectivity diagnostic tools remain available in [Tools](Tools/README.md). The configured printer endpoint returned authenticated H.264 media over RTSPS, though the endpoint has not been independently confirmed as the target X2D. Decoded Media3 playback and physical-TV compatibility remain unverified. See [connectivity findings](docs/connectivity-findings.md) for the current results and limitations.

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

The camera screen accepts a printer address, certificate serial, and LAN access code for one in-memory session. It does not save credentials or send printer-control commands. Detailed manual playback checks and current limitations are in [connectivity findings](docs/connectivity-findings.md).

## License

[MIT](LICENSE). BambuTV is an independent project and is not an official Bambu Lab application.

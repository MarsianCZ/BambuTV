# BambuTV — application design

**Status:** Milestone 2 includes the TV dashboard, full-screen camera, diagnostics, keep-awake toggle and API 34+ system PiP and an opt-in Floating monitor fallback on the shared MQTT and Media3 foundation. Secure persistent setup and independent connection recovery are implemented. The user confirmed automatic camera and MQTT reconnection and working Floating monitor on 2026-12-26. Detailed recovery scenarios, sustained operation and remaining target-hardware checks are still open.

## 1. Purpose and scope

BambuTV is a native Google TV / Android TV application for monitoring a Bambu Lab 3D printer without having to reach for a phone or open a desktop slicer. It should make the most important information about a running print readable from a sofa and keep the live camera readily accessible.

The initial target hardware is a **Bambu Lab X2D** printer and a **TCL 55C8L** Google TV. Start with one printer, one TV and a shared local network; avoid a dedicated server and cloud authentication if the printer firmware permits direct access. This is a local-first design goal, not a verified compatibility claim.

### Initial scope (MVP)

- Configure and connect to a single printer on the local network.
- Display live camera footage and continuously updated printer telemetry together.
- Show printer and job state, progress, estimated remaining time and completion time, current/total layer count, nozzle and bed temperatures, and AMS/filament information as supported by the printer.
- Switch between the main dashboard and full-screen camera view with an optional information overlay.
- Let the user opt in to keeping the screen awake during full-screen monitoring, and enter a compact system PiP monitor on compatible TVs.
- Clearly indicate connection failures, stale telemetry and unavailable camera footage; reconnect automatically where practical.
- Surface fresh printer alerts and intervention-required conditions. Keep individual codes and health freshness in Telemetry details.
- Use a TV remote for the entire application, including setup.

Monitoring is read-only in the MVP. Printer controls, multi-printer monitoring, print history and advanced analytics are not required to prove the initial concept.

### Candidate extensions

These are ideas from the brainstorming discussion, not commitments for the first release:

- Technical view with detailed telemetry and temperature charts.
- Notifications for print completion, pause, failure or other intervention-required states.
- Printer controls (see priorities below).
- Multiple printers, print history/statistics and optional intelligent analysis of the camera or telemetry.

## 2. TV user experience

Design for a ten-foot interface, not a phone application scaled up. Use a dark, minimalist landscape layout, high contrast, large numbers, clear D-pad focus states and generously sized controls. Important print information should be legible at normal viewing distance; avoid dense tables on the dashboard.

The independent BambuTV visual identity combines a display outline, an FDM nozzle and three printed layers in mint green on midnight navy. Use the same mark for the dashboard title, adaptive launcher icon and landscape TV banner; the banner includes the BambuTV wordmark. Keep the mark simple and legible under launcher icon masks.

### Main dashboard

The camera is the dominant element, with print progress and the most important telemetry visible alongside it.

```text
+-----------------------------------------------------------------+
| Printer name                         Connected | Printer state  |
|                                                                 |
|  +---------------------------------+  Job name                  |
|  |                                 |  Progress          62%     |
|  |          LIVE CAMERA            |  =================----    |
|  |                                 |  Remaining       1h 24m    |
|  |                                 |  Layer          124/200    |
|  +---------------------------------+  Finish at          ...   |
|                                                                 |
|  Nozzle ... / ...    Bed ... / ...    AMS / active filament     |
+-----------------------------------------------------------------+
```

This wireframe is illustrative; the layout and proportions are not final. Values are examples, not readings from an actual printer.

The Cinema dashboard uses a low-contrast surface palette with a prominent camera, progress and remaining time. After measuring the header, alerts, lower telemetry and controls, the camera takes the largest whole-pixel 16:9 viewport that fits the remaining height and the left two-thirds of the main row. The job column uses the remaining width. Media3 fits the source inside the viewport, so a non-16:9 stream can retain bars. The simulator and camera placeholders share the same dashboard viewport.

Appearance in Setup & diagnostics offers Copper (default), Iris, Coral, Glacier and Mint. A separate DataStore file holds the selected theme. The Activity and Floating monitor collect this preference independently of session ownership and player construction. Theme accents apply to the app chrome and telemetry emphasis. Connection, warning and error colors and reported filament colors retain their own meanings.

- The dashboard should remain useful even if the camera or some telemetry is unavailable.
- Distinguish idle, preparing, printing, paused, finished, error and unknown states where the protocol provides enough information.
- Show supported heating, calibration and filament-change phases while the job is active, with the speed preset and magnitude when available.
- Show nozzle temperatures individually when multiple nozzles are exposed, and the chamber temperature if available and useful.
- Show active AMS slot, filament color/material and additional slot status only when the data is available. Do not present missing values as zero.

### Full-screen camera

- Maximize video area while preserving the original camera aspect ratio.
- Toggle a minimal overlay (printer state, progress and remaining time) using the remote.
- Open **Zoom** for 1×–3× digital magnification in 0.25× steps. **Pan** is available above 1× and uses repeated D-pad input while active. Select and Back finish panning with focus on **Pan**. **Reset** restores the centered 1× view. Back closes the panel before returning to the dashboard.
- Keep zoom and pan local to each full-screen visit. Fit the source aspect ratio, then scale only the image and clamp each pan axis to the part of the scaled image extending beyond the viewport. The full-screen Media3 texture supports local transforms on the existing output surface, while telemetry and alerts stay fixed.
- Show the leading fresh printer alert briefly on entry and when it changes, independent of the optional telemetry overlay.
- Return to the dashboard with Back without requiring a new printer connection.
- Show a meaningful error or loading state rather than a permanently frozen frame.

### Keep awake and picture-in-picture

- The dashboard provides an explicit **Keep awake** toggle for the current monitoring session, off on a fresh launch. Apply `FLAG_KEEP_SCREEN_ON` while opted in and resumed full-screen. Clear it on pause, PiP entry or manual disable. Media3 uses `WAKE_MODE_NONE` and the merged application manifest removes its wake-lock permission. See [Android TV Ambient Mode](https://developer.android.com/training/tv/playback/ambient-mode).
- The dashboard offers **PiP** during a monitoring session or simulation on API 34+ devices advertising `FEATURE_PICTURE_IN_PICTURE` and allowing the app to use it. The activity declares `supportsPictureInPicture` and uses the TV `smartHome` category for the connected printer camera and status. BambuTV sets a system title and subtitle and enters PiP on explicit selection. If Android rejects entry, the dashboard stays open and explains the failure. See [Android TV multitasking](https://developer.android.com/training/tv/get-started/multitasking) and [TV app quality](https://developer.android.com/docs/quality-guidelines/tv-app-quality).
- Request a 16:9 PiP window. The system handles position, actual size, expansion and dismissal. Returning restores dashboard focus. Floating monitor uses a 252 × 142 dp panel at the top end of the screen.
- Both compact modes fit the camera to the entire window at its original aspect ratio. A translucent dark strip at the bottom overlays the printer state, progress and reported remaining time, with text sized to fit on one line. Each reading keeps its stale or unavailable indication. A warning symbol beside the printer state flags an active alert. The preview retains simulation and camera failure messages. Both compact modes use a Media3 texture surface to composite the video and telemetry together.
- Keep one existing session/decoder pair across full-screen and PiP surface changes. The started/stopped lifecycle continues monitoring while the Activity is visible in PiP, including when paused; suspend both channels once no longer visible. Native PiP uses the Activity window.
- The TCL 55C8L running AU08 does not advertise native PiP. The integrated Floating monitor displayed decoded camera imagery and job state from the configured printer over Google TV Home and TCL Media Center after granting access in Android Settings. Foreground video coexistence and active TV inputs remain open. See the [integration verification](session-lifecycle.md#floating-monitor-verification-2026-12-25) and [overlay feasibility experiment](system-overlay-experiment.md).

### Setup and navigation

- First launch without a saved printer opens the dashboard with disconnected channels. Open **Setup & diagnostics** to enter an address, certificate serial and masked LAN access code, then select **Save and connect**. The screen displays the saved address and serial and supports editing or confirming **Forget printer**.
- Use D-pad and Select to start or stop simulation, inspect channel diagnostics, retry or disconnect either channel, or disconnect both channels. Disconnecting or starting simulation retains the saved configuration. After stopping simulation, explicitly connect to the saved printer to return to live monitoring.
- Back from diagnostics or full-screen camera restores focus to the dashboard control that opened it. The full-screen telemetry overlay uses a focused Show or Hide telemetry button.

### Future printer controls

The brainstorming priorities below are relative priorities **within the future controls feature**, not MVP requirements.

| Priority | Candidate actions |
| --- | --- |
| High | Chamber light, pause, resume, stop (explicit confirmation before stopping) |
| Medium | Print speed preset |
| Low | Temperatures, fans, initiating a new print |

Before enabling any action, verify firmware permissions, the command protocol and acknowledgement behavior. Clearly distinguish pending, successful and failed actions. Do not silently retry destructive commands, and never indicate success based solely on sending a request.

## 3. Printer connectivity — hypotheses to validate

The proposed integration uses separate channels for telemetry and video. The following endpoints are candidates from the original discussion; they are **not yet verified for the X2D or its installed firmware**. Different Bambu Lab printer models and firmware versions may expose different capabilities and authorization requirements.

| Purpose | Proposed local interface |
| --- | --- |
| Telemetry | MQTT over TLS, TCP port `8883` |
| Authentication | Username `bblp`, password = printer LAN access code |
| Telemetry reports | Subscription to `device/{serial}/report` |
| Camera | RTSPS, TCP port `322` |
| Candidate video URL | `rtsps://bblp:{access_code}@{ip}:322/streaming/live/1` |

The access code and serial number above are placeholders; a real connection URI containing credentials must never be logged or committed to the repository.

### Telemetry

- Establish a local authenticated MQTT connection and subscribe only to the relevant printer reports for continuous monitoring.
- Determine how to obtain a complete initial status snapshot. Reports may contain partial JSON updates rather than the full printer state.
- Parse reports defensively and merge partial updates into a maintained domain state, preserving values omitted from an update. Treat explicit nulls, resets and array changes according to the observed protocol semantics.
- Map device-specific fields into an independent printer model; ignore unknown fields to tolerate compatible firmware changes.
- Record telemetry freshness separately from broker connectivity. After interruption or reconnection, reacquire current state and mark old data stale until refreshed.
- Use bounded reconnect backoff; avoid aggressive polling and unnecessary traffic.

### Camera

- On the target, verify the separate **LAN Only Liveview** setting. It may be required to expose local RTSPS even when LAN access is enabled. The user reports it is enabled. Camera TLS, Digest authentication, and H.264 media delivery have been verified at the configured endpoint, and the user reports successful decoded playback in the emulator. Endpoint model identity and playback on the physical TV remain unverified. The Android experiment is documented in [connectivity findings](connectivity-findings.md).
- Preserve remote access through Bambu Handy, including its camera feed. LAN Only Liveview is distinct from the printer-wide LAN Only mode: the Home Assistant guide reports that it enables local RTSP without disabling remote camera access. Do not require printer-wide LAN Only mode; verify this coexistence on the target firmware.
- Test whether the candidate RTSPS stream is available and what codecs, authentication and transport it uses.
- The user reports that AndroidX Media3 plays the live camera stream in the emulator through the experimental TLS socket adapter; verify the same path on the physical TV. Media3 supports RTSP, Digest authentication, H.264 SDP initialization data, and interleaved TCP in documented cases, but does not expose a native RTSPS mode. The experiment supplies a TLS socket factory that validates the Bambu CA chain and serial identity before RTSP is sent. See [connectivity findings](connectivity-findings.md) for unknowns and hardware test steps. The development host's VLC 3.0.24 log reports no access module for `rtsps`.
- Keep camera/video errors and lifecycle separate from MQTT. Telemetry should continue when video is interrupted or not displayed.
- Release video resources when no longer needed, and recover gracefully from network interruptions and screen changes.
- Measure startup time, latency, frame stability and concurrent access with the printer's normal companion applications before choosing the video implementation.

### Credentials and security

- Store the address and serial with the encrypted LAN access code in one Preferences DataStore transaction. Android Keystore backs the AES-GCM key. Encryption uses a fresh provider-generated IV and authenticates the address and serial. The record lives in app-private no-backup storage, and application backup is disabled. A damaged record or unavailable key leaves the printer disconnected and prompts the user to enter the configuration again or forget it.
- Keep secrets out of logs, exceptions shown in the UI, test fixtures and source control. Use redacted or synthetic recordings for development.
- Validate the device's TLS certificate with a suitable trust strategy. If self-signed certificates are used, investigate explicit device trust/pinning with a documented setup flow rather than disabling TLS validation globally.
- No cloud credentials, remote access through the internet, or transmission of printer data to external services in the MVP. Do not assume LAN access is allowed without confirming the printer's actual settings.

## 4. Proposed architecture

### Technology stack

| Area | Candidate technology |
| --- | --- |
| Platform and language | Native Android TV / Google TV, Kotlin, Android Gradle Plugin 9.2.1, compile/target SDK 37, min SDK 26 |
| UI | Jetpack Compose for TV, Compose BOM 2026.09.00, TV Material 1.1.0, Activity Compose 1.13.0 |
| Presentation | Compose dashboard, full-screen camera and diagnostics with immutable session state in an Activity-scoped ViewModel |
| Video | AndroidX Media3 1.11.1 ExoPlayer and RTSP module, with a custom TLS `SSLSocketFactory` adapter |
| Tests | JUnit 4.13.2 unit tests for camera endpoints, certificate identity, telemetry reduction/freshness, and controlled HiveMQ TLS/MQTT endpoints |
| Build | Gradle Wrapper 9.4.1 and Kotlin Compose compiler plugin 2.2.10, using AGP's built-in Kotlin support |
| MQTT | HiveMQ MQTT Client 1.4.2, MQTT 3.1.1 asynchronous client, QoS 0 report subscription. Build and controlled TLS/MQTT tests pass; simultaneous live MQTT and camera playback was user-confirmed on the API 34 ARM64 emulator. See [MQTT integration](mqtt-integration.md) |
| JSON | kotlinx.serialization JSON 1.9.0 |
| Future video fallback | If Media3's RTSP parser or decoder cannot handle the observed SDP/media, evaluate a dedicated RTSPS client using Android `MediaCodec`. VLC 3.0.24 on the development host does not recognize `rtsps` |
| Preferences and configuration | Jetpack DataStore; Android Keystore-backed credential encryption |
| Persistence | Room if/when history or other structured persistent data is needed |
| Dependency injection | Hilt, subject to project setup and dependency compatibility |

The MQTT library builds in the app and passes controlled local TLS/CONNECT/SUBACK tests. The user confirmed a successful live connection and changing telemetry at the configured endpoint without a separate serial-valued SNI override. The endpoint's printer model remains unconfirmed.

Milestone 1 dependency versions are pinned in `gradle/libs.versions.toml`. Compose BOM 2026.09.00 was selected because the newer 2026.12.00 BOM requires API 37.1 while the installed SDK platform is API 37.0. The dependency selection and actual playback compatibility remain subject to testing on the target TV.

### Logical components / candidate Gradle modules

```text
app (TV shell, navigation, dependency wiring)
  features/dashboard, camera, diagnostics [persistent setup; later: controls]
      ViewModels -> printer-api
                        ^
                        |
           +------------+-----------+
           |                        |
        bambu                   simulator
   MQTT + video adapter       simulated printer
           |
      Bambu Lab X2D (LAN)
```

- `printer-api`: platform-independent contracts and domain models for printer identity, telemetry, print job, temperatures, AMS, connection state and capabilities. The UI should not depend on Bambu's raw MQTT JSON schema.
- `bambu`: device-specific integration, including MQTT connection and report parsing, state reduction, video source/authentication and, later, supported command handling.
- `simulator`: deterministic or time-driven simulated printer state and sample camera source, including fault and disconnect scenarios. Allows UI development independently of a printer and without real credentials.
- `app` / `features`: Compose for TV screens, navigation, ViewModels and application-level orchestration. Use the same interfaces with either a simulator or physical printer.
- `docs`: design, protocol investigation results and significant architecture decisions.

These are logical boundaries within the single app module.

### State and lifecycle

The intended data flow is:

```text
MQTT report -> parse -> merge into printer state -> StateFlow
                                                      |
                                       Dashboard, full-screen camera and diagnostics

Video connection -> video source / player ------------> Camera view
```

The application process owns one `PrinterSessionCoordinator` and loads the saved configuration once. A started Activity, including visible PiP, and the user-enabled Floating monitor service can each retain the session. When the last owner leaves, both channels suspend, reconnect and watchdog work is cancelled, and playback resources are released. The coordinator retains channel intent and the validated in-memory configuration, then resumes only channels that remain desired. An explicit disconnect or simulator selection takes precedence during the current process. `PrinterMqttSession` owns the MQTT client, freshness timer, bounded retry and simulator timer on one executor. `Media3CameraSession` owns player creation, secure socket setup, playback callbacks and release on the main looper. Compose observes immutable owner, MQTT and camera state, attaches a player surface and reports its availability. Camera and MQTT stop/retry independently. Unknown measurements use nullable fields and render as unavailable. Per-field elapsed-time timestamps mark retained live values stale after disconnect and after each reconnect attempt until that field is refreshed. Synthetic snapshots keep simulator provenance after stop and are cleared when the source changes. Saved edits take effect after the storage transaction succeeds. The coordinator stops the old channels and changes the configuration revision so queued updates from the prior configuration are excluded, even when the serial stays the same.

Navigation changes screen and focus state within the Activity. Camera views attach to the same Media3 player. The visible Activity takes precedence over the background overlay, and each departing view clears only its own binding. The session owns player replacement and monitors rendered output for stalls. Transient errors, unexpected stream end and confirmed stalls can trigger automatic recovery. Confirmed terminal failures and exhausted retry budgets require manual retry. The synthetic camera preview is a local illustration with separate unavailable and interrupted states.

The app should collect state and manage resources according to the Android activity/application lifecycle. Where native PiP is unavailable, the dashboard can start an opt-in foreground service. It displays the compact monitoring panel only while the Activity is stopped and shuts down on permission loss. The overlay has no input focus and requests no keep-awake behavior.

## 5. Development environment and test targets

- Development repository: `BambuTV` (Git, MIT license), intended for development with Codex/ChatGPT.
- Development host: Windows on ARM64 (Snapdragon X Elite).
- The Gradle Wrapper unit tests and debug APK build completed on Windows ARM64 using Android Studio's bundled JBR. See `README.md` and [MQTT integration](mqtt-integration.md) for the current checks.
- The Android TV ARM64 API 34 AVD launched the app at 1280×720 without a fatal exception in the inspected logcat. The user confirmed that camera playback and changing live MQTT telemetry worked together, then stopped both. First-frame time, decoded dimensions, playback duration, stability, and reconnection measurements have not been recorded.
- Earlier ADB checks reported `arm64-v8a` and OpenGL ES 3.1 through ANGLE/Vulkan on the Qualcomm Adreno GPU. This confirms those emulator properties, not application compatibility or printer connectivity.
- Test on the emulator for repeatable UI/navigation scenarios and on the actual TCL 55C8L for remote controls, rendering, network and video playback.
- Test against the actual Bambu Lab X2D and record the printer model, firmware, access mode and observed supported features. Do not assume emulator video behavior is representative of the physical TV.

## 6. Roadmap and acceptance criteria

### Milestone 0 — connectivity proof of concept

Before building the full application:

- [x] Create read-only Python diagnostics for TCP/TLS, MQTT reports, RTSPS camera, concurrent sessions and synthetic telemetry/security tests.
- [x] Run a credential-free TCP/TLS probe against the configured LAN address and record certificate/port observations.
- [x] Run TCP/TLS, MQTT, camera and concurrent diagnostics against the configured LAN endpoint and record observations in `docs/connectivity-findings.md` (concurrent camera success is user-reported).
- [ ] Independently confirm that the configured endpoint is the target X2D.
- [x] Establish verified certificate trust paths for the configured MQTT and camera endpoints using the Bambu Studio root, the observed N6-V2 intermediate where needed, and serial-based hostname validation. This does not verify the printer model, firmware, or stream compatibility.

- [ ] Verify the printer's local access settings and required authentication on-device (the user reports firmware `01.03.00.00`, LAN access with a passcode, and LAN Only Liveview enabled; settings have not been independently inspected).
- [x] Connect from the development laptop to MQTT using the available credentials (a user-run authenticated subscription received reports from the configured endpoint on 2026-12-20).
- [x] Capture sanitized status reports during an active print and after printing, including progress, temperatures, layers and AMS where available (captures recorded as `printing.jsonl` and `idle.jsonl`; the latter showed `FINISH`).
- [ ] Observe a literal `IDLE` state and establish complete initial-snapshot and incremental-update behavior; the report-only captures do not request a full snapshot.
- [x] Verify the proposed RTSPS endpoint and authentication and identify the stream codec and transport (H.264 over interleaved TCP; resolution and frame rate are not advertised in SDP).
- [x] Test decoded video playback on the development machine (Android TV emulator; user-reported success on 2026-12-22).
- [ ] Test decoded video playback on the target TV.
- [x] Run the MQTT and camera diagnostics concurrently for 600 seconds on the configured endpoint (success reported by the user; the sanitized concurrent capture contains MQTT reports).
- [ ] Test interruption/reconnection and coexistence with normal printer apps, including Bambu Handy liveview over mobile data outside the LAN.
- [ ] Record findings and select compatible Android libraries based on actual results. If local access is restricted, revisit the connectivity design before proceeding.

### Milestone 1 — Android application skeleton and camera proof of concept

- [x] Create a Kotlin/Compose for TV application, Android TV launcher entry, Gradle Wrapper, and minimal D-pad-focused camera setup screen.
- [x] Implement the experimental Media3 RTSP playback path with a custom TLS socket adapter, serial identity verification, and in-memory credentials.
- [x] Build the debug APK and pass endpoint/certificate unit tests on the Windows ARM64 development host.
- [x] Install and launch the app on the Android TV API 34 arm64 emulator and verify the setup field and Connect button navigation using D-pad events.
- [x] Verify decoded live camera playback in the Android TV emulator (user-reported success on 2026-12-22).
- [ ] Verify decoded playback, invalid-certificate and wrong-identity rejection, time to first frame, resolution, stability, and reconnection on an actual X2D and TCL 55C8L. The configured endpoint is not independently identified as the target X2D.
- [x] Add the minimal printer/job/temperature/AMS telemetry model and deterministic simulator in the subsequent MQTT proof-of-concept work.
- [x] Add persistent secure setup.

### Milestone 2 — live single-printer monitoring (MVP)

The dashboard, full-screen camera and diagnostics use the existing read-only MQTT and Media3 sessions. The user confirmed live joint playback and telemetry in the earlier connectivity stage. This dashboard stage used the simulator and a controlled loopback endpoint.

- [x] Integrate HiveMQ MQTT 1.4.2 with Bambu CA trust and serial-aware identity validation; keep the camera player and MQTT lifecycles independent.
- [x] Subscribe only to the per-printer report topic at QoS 0 and wait for SUBACK; send no MQTT publish or printer-control command.
- [x] Add partial-report merging, explicit unavailable values, per-field stale tracking, and a clearly labeled deterministic simulator.
- [x] Pass 38 local unit tests for telemetry parsing/freshness, source provenance, camera playback states, coordinator lifecycle/retry, and controlled TLS/MQTT CONNECT and SUBACK behavior, including untrusted CA and identity rejection with independent endpoint packet observations.
- [x] Build, install, and launch the app on the Android TV API 34 ARM64 emulator.
- [x] Verify changing MQTT telemetry while the live camera plays on the API 34 ARM64 Android TV emulator (user-confirmed on 2026-12-22).
- [x] Stabilize session ownership, source provenance, freshness, retry cancellation, foreground lifecycle, and controlled TLS rejection tests. See [session lifecycle record](session-lifecycle.md).
- [x] Verify D-pad simulator access, provenance after stop, source switch clearing, foreground suspend/resume and explicit-stop behavior on the API 34 ARM64 Android TV emulator.
- [x] Implement independent camera and MQTT recovery, bounded retry delays, startup and stall detection, SUBACK deadlines and reconnect cancellation. See the [connection recovery record](session-lifecycle.md#connection-recovery).
- [x] Confirm automatic reconnection for both camera and MQTT in actual use (user-reported on 2026-12-26).
- [ ] Record detailed failure-isolation, interruption and recovery scenarios with both live channels on the target hardware.
- [x] Implement the dashboard, camera overlay and remote navigation with in-memory diagnostics setup and deterministic scenarios.
- [x] Implement Cinema styling, five persistent color themes and exact 16:9 dashboard camera bounds.
- [ ] Verify the Cinema redesign at viewing distance on the TCL 55C8L, including D-pad focus and decoded X2D camera playback in the dashboard and compact monitors.
- [x] Add full-screen-only digital zoom and D-pad panning. Verify scale, pan boundaries and reset in unit tests, and verify focus, telemetry, and decoded and simulated image transforms on the API 34 TV emulator.
- [ ] Check zoom and pan with the TCL remote and decoded video on the target TCL 55C8L and X2D.
- [x] Add persistent credential storage and startup connection. See the [session lifecycle record](session-lifecycle.md).
- [x] Extend read-only reports and the simulator with job names, per-extruder and bed actual/target readings, and AMS filament details. Show additional supported readings in paginated diagnostics. See [field evidence and limitations](extended-telemetry.md).
- [x] Add health reporting, speed and detailed stages, chamber temperature, AMS humidity and drying timer, printer Wi-Fi, fan levels and light states using the documented report interpretations. Exercise job and health deltas through scheduled simulator scenarios.
- [x] Recheck the updated application against the real printer in the emulator (user-reported success on 2026-12-25; individual field and recovery checks remain open).
- [x] Implement the explicit keep-awake toggle and API 34+ system PiP presentation using the shared monitoring session.
- [x] Verify the keep-awake window flag and simulator PiP entry, progress updates, compact layout and D-pad focus on expansion on the API 34 TV emulator. See the [verification record](session-lifecycle.md#keep-awake-and-pip-verification-2026-12-25).
- [x] Verify camera retry, nonoverlapping Media3 player lifetimes and retry cancellation after PiP dismissal using closed emulator loopback ports.
- [ ] Verify decoded video and live MQTT in PiP, firmware support, system window sizing and controls, compact telemetry readability at viewing distance, and Ambient Mode and Energy Saver behavior on the TCL 55C8L. See the [target-TV checklist](session-lifecycle.md#tcl-55c8l-and-x2d-checklist).
- [x] Integrate the Floating monitor fallback, standard Android overlay permission flow and shared process session.
- [x] Verify the redesigned compact layout on the API 34 TV emulator in both modes. Decoded 16:9 video from the configured printer played beneath the bottom telemetry row. The emulator used a 256 × 144 px PiP window and a 335 × 189 px Floating monitor at 213 dpi. Live updates were observed in PiP, and simulator progress advanced in both modes. PiP also displayed stale readings, unavailable values, a printer warning and a simulated camera failure. Floating monitor displayed the last-frame message during live rebuffering.
- [x] Verify Floating monitor over Home and TCL Media Center, D-pad focus and stop, and manual Ambient Mode entry on the TCL 55C8L.
- [x] Confirm that the integrated Floating monitor works in actual use (user-reported on 2026-12-26).
- [ ] Verify sustained Floating monitor playback, live telemetry readability at viewing distance, and recovery on the TCL 55C8L and X2D, including foreground video coexistence, protected video, live TV, active HDMI, automatic Ambient Mode and Energy Saver.
- [ ] Confirm active HMS and print errors, operational telemetry and phase mappings, external spool selection and multi-module tray mapping with independently identified hardware.
- [ ] Validate on the TCL 55C8L with an independently identified X2D; physical hardware was explicitly excluded from this task.

The dashboard-stage Gradle run passed all 44 unit tests and assembled the debug APK. Unit coverage includes freshness and estimated completion, simulator scenarios, first-frame gating, terminal camera callbacks and channel isolation.

On the Android TV API 34 ARM64 emulator at 1280 × 720, D-pad checks covered the three screens, overlay toggling, Back and focus restoration, masked setup, all simulator scenarios, and simulator foreground resume and explicit stop. Screenshot review covered the dashboard, camera and diagnostics layouts. A controlled closed loopback connection exercised the real Media3 player and the MQTT reconnect path. SurfaceFlinger showed new view surfaces during navigation. Media3 logged one player initialization across those changes and one release after explicit disconnect. This check covered view changes in the failed-stream state. Active decoded RTSPS playback across screen changes and combined live reconnect remain unverified in this stage. No physical TV or printer was used.

In the Cinema verification run, the debug build and 87 unit tests passed on Windows ARM64. The TV regression passed D-pad theme selection and restart persistence, viewport checks with long job names, alerts, missing values and connection failures, zoom and pan, both compact monitors, independent recovery and persistent setup. On the 1280 × 720 API 34 TV emulator, the live and simulated printing dashboard camera both measured 640 × 360 pixels. The saved printer showed decoded video and live MQTT. Camera recovery also occurred during the session outside the measured selection window. The measured theme change in live diagnostics did not initialize or release a Media3 player. Sustained live playback and the viewing-distance check remain open on the TCL 55C8L.

### Milestone 3 — optional extensions

Prioritize based on actual usage: printer controls, notifications, expanded diagnostics, multiple printers and history. Reassess feasibility and security for each feature separately.

## 7. Open decisions

| Topic | Question / decision criterion |
| --- | --- |
| X2D LAN access | Which access mode, firmware settings (including LAN Only Liveview) and authorization restrictions apply? |
| Telemetry schema | What reports and capabilities are actually exposed, and how is a complete initial state obtained? |
| Video | Does the emulator playback path also work reliably on the target TV? Measure playback characteristics and verify error and recovery behavior. |
| SDK and dependencies | Which Android versions and library versions are supported by the target TV and ARM64 development setup? |
| UI | Final layout, terminology, detail level and control placement after testing at viewing distance. |
| PiP and notifications | What is supported by the real TV and what behavior is appropriate outside the running app? |
| Printer control | Are supported, authorized commands available, and what safeguards are needed? |
| Localization and distribution | Application languages, packaging and distribution beyond local development are to be decided. |

This document is a baseline for implementation and refinement, not a fixed specification. Update it when experiments establish actual protocol behavior or when design decisions change.

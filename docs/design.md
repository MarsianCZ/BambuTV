# BambuTV — application design

**Status:** Initial design proposal, 2026-12-19. Python connectivity diagnostic tools are available; X2D protocol behavior remains unverified pending device identification and authenticated tests.

## 1. Purpose and scope

BambuTV is a native Google TV / Android TV application for monitoring a Bambu Lab 3D printer without having to reach for a phone or open a desktop slicer. It should make the most important information about a running print readable from a sofa and keep the live camera readily accessible.

The initial target hardware is a **Bambu Lab X2D** printer and a **TCL 55C8L** Google TV. Start with one printer, one TV and a shared local network; avoid a dedicated server and cloud authentication if the printer firmware permits direct access. This is a local-first design goal, not a verified compatibility claim.

### Initial scope (MVP)

- Configure and connect to a single printer on the local network.
- Display live camera footage and continuously updated printer telemetry together.
- Show printer and job state, progress, estimated remaining time and completion time, current/total layer count, nozzle and bed temperatures, and AMS/filament information as supported by the printer.
- Switch between the main dashboard and full-screen camera view with an optional information overlay.
- Clearly indicate connection failures, stale telemetry and unavailable camera footage; reconnect automatically where practical.
- Use a TV remote for the entire application, including setup.

Monitoring is read-only in the MVP. Printer controls, multi-printer monitoring, print history and advanced analytics are not required to prove the initial concept.

### Candidate extensions

These are ideas from the brainstorming discussion, not commitments for the first release:

- Compact picture-in-picture (PiP) view: evaluate both in-app compact mode and system-level PiP, depending on TV support.
- Technical view with detailed telemetry and temperature charts.
- Notifications for print completion, pause, failure or other intervention-required states.
- Printer controls (see priorities below).
- Multiple printers, print history/statistics and optional intelligent analysis of the camera or telemetry.

## 2. TV user experience

Design for a ten-foot interface, not a phone application scaled up. Use a dark, minimalist landscape layout, high contrast, large numbers, clear D-pad focus states and generously sized controls. Important print information should be legible at normal viewing distance; avoid dense tables on the dashboard.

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

- The dashboard should remain useful even if the camera or some telemetry is unavailable.
- Distinguish idle, preparing, printing, paused, finished, error and unknown states where the protocol provides enough information.
- Show nozzle temperatures individually when multiple nozzles are exposed, and the chamber temperature if available and useful.
- Show active AMS slot, filament color/material and additional slot status only when the data is available. Do not present missing values as zero.

### Full-screen camera

- Maximize video area while preserving the original camera aspect ratio.
- Toggle a minimal overlay (printer state, progress and remaining time) using the remote.
- Return to the dashboard with Back without requiring a new printer connection.
- Show a meaningful error or loading state rather than a permanently frozen frame.

### Setup and navigation

- First launch: set up the printer connection with display name, host/IP address, printer serial number and LAN access code, subject to the authentication requirements confirmed by the proof of concept.
- Show connectivity and validation feedback, and retain previously configured settings securely.
- Configure the printer through a settings screen if the host or credentials change. Start with manual setup; consider discovery later.
- All essential actions must be reachable using directional navigation, Select and Back; touch or mouse input must not be required.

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

- On the X2D, verify the separate **LAN Only Liveview** setting. It may be required to expose the local RTSPS stream even when LAN access is enabled; this is reported by the [Home Assistant Bambu Lab setup guide](https://docs.page/greghesp/ha-bambulab/setup) and an [X2D community investigation](https://github.com/ClusterM/open-bamboo-networking/issues/105). The user reports it is enabled on the target. Camera TLS, Digest authentication, and H.264 media delivery have been verified at the configured endpoint; the diagnostic now skips leading interleaved frames. Endpoint identity and decoded playback remain open.
- Preserve remote access through Bambu Handy, including its camera feed. LAN Only Liveview is distinct from the printer-wide LAN Only mode: the Home Assistant guide reports that it enables local RTSP without disabling remote camera access. Do not require printer-wide LAN Only mode; verify this coexistence on the target firmware.
- Test whether the candidate RTSPS stream is available and what codecs, authentication and transport it uses.
- Determine whether a standard Android video player can handle the actual stream, including TLS and authentication, or whether a dedicated client is needed. The development host's VLC 3.0.24 log reports no access module for `rtsps`, so that build cannot serve as the decoder test; evaluate a decoder with verified RTSPS support.
- Keep camera/video errors and lifecycle separate from MQTT. Telemetry should continue when video is interrupted or not displayed.
- Release video resources when no longer needed, and recover gracefully from network interruptions and screen changes.
- Measure startup time, latency, frame stability and concurrent access with the printer's normal companion applications before choosing the video implementation.

### Credentials and security

- Store printer configuration locally; protect the LAN access code using encryption backed by Android Keystore.
- Keep secrets out of logs, exceptions shown in the UI, test fixtures and source control. Use redacted or synthetic recordings for development.
- Validate the device's TLS certificate with a suitable trust strategy. If self-signed certificates are used, investigate explicit device trust/pinning with a documented setup flow rather than disabling TLS validation globally.
- No cloud credentials, remote access through the internet, or transmission of printer data to external services in the MVP. Do not assume LAN access is allowed without confirming the printer's actual settings.

## 4. Proposed architecture

### Technology stack

| Area | Candidate technology |
| --- | --- |
| Platform and language | Native Android TV / Google TV, Kotlin |
| UI | Jetpack Compose for TV |
| Presentation | MVVM, ViewModel, immutable UI state |
| Asynchronous processing | Kotlin Coroutines, Flow / StateFlow |
| MQTT | Evaluate HiveMQ MQTT Client or another compatible MQTT client |
| JSON | kotlinx.serialization |
| Video | Evaluate AndroidX Media3 or a dedicated RTSPS client after hardware tests; VLC 3.0.24 on the development host does not recognize `rtsps` |
| Preferences and configuration | Jetpack DataStore; Android Keystore-backed credential encryption |
| Persistence | Room if/when history or other structured persistent data is needed |
| Dependency injection | Hilt, subject to project setup and dependency compatibility |

Library choices, supported Android API levels and versions remain open until the development environment and printer protocol have been tested.

### Logical components / candidate Gradle modules

```text
app (TV shell, navigation, dependency wiring)
  features/dashboard, camera, settings [later: diagnostics, controls]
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

These are logical boundaries first; introduce physical Gradle modules where they provide value, rather than creating all modules before the proof of concept.

### State and lifecycle

The intended data flow is:

```text
MQTT report -> parse -> merge into printer state -> StateFlow
                                                      |
                                               ViewModel / UI

Video connection -> video source / player ------------> Camera view
```

Plan for independent telemetry connection and video playback state. Keep printer connection ownership out of individual composables so navigation does not repeatedly reconnect. Represent unknown measurements explicitly and preserve a last-known snapshot without implying that it is live when disconnected.

The app should collect state and manage resources according to the Android activity/application lifecycle. Continuous background monitoring and background alerts are future work requiring separate evaluation of TV OS constraints and permissions.

## 5. Development environment and test targets

- Development repository: `BambuTV` (Git, MIT license), intended for development with Codex/ChatGPT.
- Development host: Windows on ARM64 (Snapdragon X Elite).
- Android SDK / ADB and an Android TV emulator are being prepared. Earlier ADB checks reported `arm64-v8a` and OpenGL ES 3.1 through ANGLE/Vulkan on the Qualcomm Adreno GPU. This confirms those emulator properties, not application compatibility or printer connectivity.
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
- [ ] Test decoded video playback on the development machine and the target TV.
- [x] Run the MQTT and camera diagnostics concurrently for 600 seconds on the configured endpoint (success reported by the user; the sanitized concurrent capture contains MQTT reports).
- [ ] Test interruption/reconnection and coexistence with normal printer apps, including Bambu Handy liveview over mobile data outside the LAN.
- [ ] Record findings and select compatible Android libraries based on actual results. If local access is restricted, revisit the connectivity design before proceeding.

### Milestone 1 — native application skeleton and simulated dashboard

- [ ] Create the Kotlin/Compose for TV application and run it on the Android TV emulator.
- [ ] Establish the printer contract and simulator with realistic states, progress and representative missing-data/failure scenarios.
- [ ] Implement dashboard, full-screen camera with sample video, setup/settings and remote navigation.
- [ ] Verify layout readability and focus behavior on the TV.

### Milestone 2 — live single-printer monitoring (MVP)

- [ ] Integrate validated local telemetry and camera clients behind the printer interfaces.
- [ ] Complete secure printer setup and persistent configuration.
- [ ] Verify all available status values update correctly during actual prints; missing data is explicitly unavailable rather than fabricated.
- [ ] Verify full-screen and dashboard transitions, normal TV lifecycle, reconnect behavior and clear degraded/offline states.
- [ ] Demonstrate the application on the TCL 55C8L alongside an actual X2D print, operable entirely by remote control and without requiring an additional server or cloud login if verified LAN access permits it.

### Milestone 3 — optional extensions

Prioritize based on actual usage: printer controls, notifications, PiP, expanded diagnostics, multiple printers and history. Reassess feasibility and security for each feature separately.

## 7. Open decisions

| Topic | Question / decision criterion |
| --- | --- |
| X2D LAN access | Which access mode, firmware settings (including LAN Only Liveview) and authorization restrictions apply? |
| Telemetry schema | What reports and capabilities are actually exposed, and how is a complete initial state obtained? |
| Video | Which endpoint, codec and TLS/authentication implementation work on both emulator and real TV? |
| SDK and dependencies | Which Android versions and library versions are supported by the target TV and ARM64 development setup? |
| UI | Final layout, terminology, detail level and control placement after testing at viewing distance. |
| PiP and notifications | What is supported by the real TV and what behavior is appropriate outside the running app? |
| Printer control | Are supported, authorized commands available, and what safeguards are needed? |
| Localization and distribution | Application languages, packaging and distribution beyond local development are to be decided. |

This document is a baseline for implementation and refinement, not a fixed specification. Update it when experiments establish actual protocol behavior or when design decisions change.

# Printer session lifecycle and architecture

**Status:** Visible Activity session ownership, secure persistent setup and independent reconnection are implemented. The verification below records the automated and emulator results.

## Connection recovery

Both channels retry confirmed transient connection failures independently while BambuTV is visible full-screen or in PiP, with delays of 1, 2, 4, 8, 16 and up to 30 seconds. An unclassified failure has a two-retry budget per recovery cycle. Confirmed security, configuration and protocol or media incompatibility failures stop automatic attempts. Diagnostics use fixed summaries and show a retry number and the scheduled delay when useful.

Camera TCP connect and TLS handshake are bounded at eight seconds each. The watchdog allows 20 seconds to reach playback readiness and a separate 20 seconds for video output once ready with a surface. After the last frame, a three-second gap removes the live label, and a 12-second stall reconnects. Twelve seconds of continuous post-startup buffering also triggers recovery. Media3 errors, unexpected idle and end-of-stream can trigger earlier recovery. Fifteen seconds of advancing video resets camera backoff.

The camera uses Media3's first-frame callback and samples its rendered-output decoder counter once per second. The surface reports availability so a surface replacement gets a fresh first-frame allowance and a deliberate detachment pauses frame checks. Startup and buffering checks can still act without a surface. A rendered-output counter shows that the decoder submitted frames. It cannot prove the television displayed them or detect a source that keeps sending identical images. A player that drops all frames or exposes no advancing output also cannot be marked live. See [Media3 decoder counters](https://developer.android.com/reference/androidx/media3/exoplayer/DecoderCounters).

The owner retains one desired state per channel. Manual retry invalidates pending work before opening a replacement. Explicit stop, configuration changes and simulation invalidate previous attempts. Background suspension removes retries and watchdog work, releases the camera player and its sockets, and disconnects MQTT. A pending MQTT handshake or CONNACK can still drain within its phase deadline, with callbacks gated and replacement deferred. Foreground return starts only channels still desired and eligible for automatic recovery. Confirmed terminal failures and exhausted retry budgets survive suspension. See the [MQTT transport policy](mqtt-integration.md#client-and-connection).

### Recovery verification

- The Windows ARM64 wrapper ran `:app:testDebugUnitTest` and `:app:assembleDebug` successfully with 74 unit tests. Coverage includes camera startup and stall timing, stable frame progress and surface transitions, MQTT certificate and authentication classification, missed SUBACK and transport recovery, a quiet broker, same-tick freshness boundaries, and cleanup during manual disconnect, suspension, configuration replacement and simulator activation.
- The API 34 ARM64 Android TV emulator ran the simulator and D-pad navigation scenarios in an isolated Android user profile. With both loopback ports closed, the debug APK retried both channels. The regression checked nonoverlapping Media3 player lifetimes, navigation between views, background cancellation and foreground restart, and explicit disconnect during retry.
- The recovery run also verified saved setup after relaunch, masked editing, simulator isolation, reconnection with the saved configuration, and confirmed deletion of the synthetic configuration. Inspected playback diagnostics contained no fixture credentials or credential-bearing URLs.
- A localhost TLS fixture presented an untrusted synthetic certificate to one emulator channel at a time through ADB reverse. The fixture observed two rejected TLS connections in total, one per channel. Each terminal channel stopped retrying while the other channel continued its loopback retries.
- A decoded RTSPS stream was unavailable as a controlled fixture. Successful decoded playback after an actual interruption and combined live recovery remain open.

### Real-printer and physical-TV checklist

1. On the X2D and TCL 55C8L, verify both channels become live. Record time to first frame, resolution and firmware. Navigate between the dashboard, camera and diagnostics several times and check that video returns without a reconnect.
2. With the setup unchanged, briefly interrupt the TV's network and restore it. Check that the last image is labeled during the stall and that both channels recover without input. Verify that only fields refreshed by the new session become live.
3. During a retry, disconnect one channel in diagnostics. Confirm the other remains live or continues recovery. Retry the stopped channel manually. Repeat with the channels reversed.
4. Press Home and return during both healthy playback and a pending retry. Confirm that only desired channels resume. Try an intentionally incorrect LAN access code in the app and restore the correct code after confirming automatic attempts stop.
5. Monitor a long print without changing printer settings. Record unsolicited reconnects, prolonged buffering, delayed telemetry and any D-pad issues.

## Keep-awake and PiP verification (2026-12-25)

- The Windows ARM64 wrapper passed all 77 unit tests and assembled the debug APK. Coverage includes API and feature gating, the keep-awake policy, compact printer state and alert text, missing and stale progress, and ETA suppression when inputs are stale.
- On the API 34 ARM64 Android TV emulator at 1280 × 720, the regression verified the default off state, D-pad toggle, selection across dashboard, camera and diagnostics, and actual `FLAG_KEEP_SCREEN_ON` state through Home, PiP entry, expansion and manual disable.
- Android provided a 235 × 176 px PiP window (177 × 132 dp). Screenshots showed the aspect-ratio-preserving synthetic preview, visible `SIMULATED` label, printer state, progress increasing from 43% to 46%, and estimated finish. With Android TV Settings in the foreground, the same window visibly fit stale state and progress, unavailable finish, and a printer error with an intervention alert. System expansion restored dashboard focus to **PiP**. The emulator checks used an isolated Android user profile.
- Disabling PiP for BambuTV immediately before selecting the dashboard button left the simulated dashboard open, removed the unavailable button and returned focus to **Full-screen camera**. The permission was restored after the check.
- The final APK passed the recovery regression with closed emulator loopback ports. Media3 continued retrying in PiP without overlapping player lifetimes. Dismissing the window stopped further camera attempts, and reopening BambuTV restored MQTT retry. Background retry cancellation, foreground recovery, explicit disconnect and saved setup also passed. Coordinator unit tests exercise suspension of both channels.
- An initial emulator run exposed Media3's default partial wake lock during failed camera connection attempts. The final player configuration uses `WAKE_MODE_NONE`, and the rebuilt APK omits the inherited `WAKE_LOCK` permission. Android's power log recorded no app wake-lock acquisition during the final recovery run.

### TCL 55C8L and X2D checklist

1. With approval, check the installed TV firmware for Android 14+ PiP support and the system setting for BambuTV. Start simulation and verify the button, system menu, window size, readable text at viewing distance, and D-pad focus on expansion. Where the TV exposes a PiP permission, disable it and verify the dashboard stays usable.
2. With both live channels running, enter PiP and open another app. Confirm that the camera continues rendering with the correct aspect ratio, that fresh MQTT updates change progress and ETA, and that stale, unavailable and alarm states are legible. Interrupt and restore the network to exercise independent recovery while pinned, then expand and dismiss PiP to check transport continuity and cleanup.
3. Check Ambient Mode and Energy Saver on the TV with Keep awake enabled and disabled, on Home, and while PiP is visible. The emulator result covers Android window flags. Actual panel behavior, decoded RTSPS playback and authenticated MQTT in PiP remain target-device checks.

## Prior implementation and verification record

- `PrinterSessionCoordinator` is retained in an Activity-scoped ViewModel across configuration recreation. `MainActivity.onStart/onStop` controls foreground session lifetime. A process recreation creates a fresh owner and loads the saved printer asynchronously.
- The coordinator keeps an immutable, in-memory printer configuration, source mode, and desired state for each channel. Changing printer identity stops both old channels before applying the new configuration. Camera retry is disabled in simulator mode so synthetic telemetry cannot be paired with a real camera.
- `PrinterMqttSession` and `Media3CameraSession` own their transport resources independently. MQTT timestamps use an injectable monotonic clock. Each connection attempt has its own freshness boundary; reconnect-retained values stay stale until a report from that attempt refreshes each field. SUBSCRIBING remains distinct until a successful SUBACK, including reports delivered just before the local SUBACK callback is processed.
- MQTT owns and cancels one freshness future, one retry future and one simulator future. The bounded retry sequence resets after successful subscription; TLS, identity and authentication failures remain terminal until explicit retry. Generation and client identity checks ignore obsolete callbacks.
- Media3 player construction, TLS socket setup, playback callbacks, diagnostics and release moved to `Media3CameraSession`. Camera state distinguishes connecting, initial buffering, playing, rebuffering, interruption, failure, stopped and suspended. Compose attaches/detaches a `PlayerView` without owning or releasing the session.
- Synthetic and live telemetry snapshots do not cross source transitions. Live snapshots are associated with the printer serial and configuration revision and are cleared when the configuration changes. A stopped simulator snapshot remains visibly `SIMULATED (stopped)`. The UI evaluates current-layer and total-layer freshness separately.
- Terminal MQTT trust/identity/authentication failures and camera failures survive background suspension and are not automatically retried on foreground return. Transient MQTT retry and healthy desired sessions resume; failed channels expose a manual retry.
- TLS gate tests use the shared production `MqttTlsPolicy`, synthetic local certificates and an observable local endpoint. They assert client rejection and no MQTT CONNECT packet independently on each of two attempts for untrusted CA, wrong identity and mismatching SAN cases. Positive trusted identity and report-only QoS 0 SUBACK controls pass.
- `:app:testDebugUnitTest :app:assembleDebug` passed using the Windows ARM64 Gradle wrapper; 38 unit tests passed.
- The app installed and launched on the attached `sdk_google_atv64_arm64` Android TV emulator (API 34, `arm64-v8a`, 1280Ä‚—720). D-pad navigation reached and started the simulator. The screen showed visibly synthetic changing values, preserved the `SIMULATED (stopped)` label after stop, and cleared synthetic values when switching to an empty live configuration. Background/foreground resumed the desired simulator and did not restart it after explicit stop. The resumed app had one process and no fatal exception appeared in the inspected logcat.
- Coordinator unit tests cover MQTT-only and camera-only failures, independent retry, printer identity changes, repeated foreground transitions and final disposal. The emulator stage did not exercise a live network interruption or live camera/MQTT failure isolation because no printer host, serial or access code was entered. The prior user-confirmed joint live run remains recorded in [connectivity findings](connectivity-findings.md); it was not repeated here.
- Physical TV and live printer verification remain open for the persistence milestone.

## Persistent printer configuration

The Activity-scoped ViewModel starts one asynchronous load. A valid saved printer enables both channels through the coordinator. The coordinator opens network and decoder resources only in the foreground. An explicit disconnect survives foreground transitions in the same process, and a fresh process can reconnect automatically. Starting simulation stops live sessions, preserves the saved printer and prevents startup auto-connection if loading is still in progress. Stopping simulation leaves live connection intent off.

Setup validates the entire record before saving it. The DataStore edit writes the address, serial and encrypted credential in one transaction. A successful save updates the coordinator. A failed save keeps the previous configuration and connection intent. Changing any configuration field stops the previous channels and advances the configuration revision. The MQTT worker clears its previous snapshot when it starts the new revision. Presentation filters any older revision still queued for delivery. Existing MQTT and Media3 callback generation checks continue to reject callbacks from retired attempts.

AES-GCM uses a 256-bit Android Keystore key, a fresh provider-generated 96-bit IV and a 128-bit tag. Associated data authenticates the address and serial. DataStore holds only the address, serial and encoded IV and ciphertext with its tag. The file is in the app's no-backup directory, and application backup remains disabled. The masked editor uses in-memory field state and publishes masked text to Android accessibility. A missing key is never generated during decryption, and unreadable credentials cannot trigger a connection. Re-entering the printer details allows recovery when Keystore is available. Forgetting the printer clears the record and stops the current session after confirmation.

### Persistence verification

- The Windows ARM64 Gradle wrapper passed all 52 unit tests and built the debug application and instrumentation APKs. Unit tests cover validation, authenticated encryption, startup with and without saved configuration, explicit disconnect, source changes and obsolete MQTT state.
- The API 34 ARM64 Android TV emulator passed the instrumentation test with Android Keystore and real Preferences DataStore. The test reopens the store, updates and deletes the record, rejects tampered configuration, and verifies that losing the key leaves the credential unavailable until the user supplies a replacement.
- The D-pad regression on the same emulator verified first-run setup, masked entry and accessibility output, persistence across force-stop and relaunch, automatic connection attempts on both channels, explicit disconnect across foreground transitions, simulator scenarios, editing, and deletion with confirmation. Closed loopback ports exercised the connection failure path and Media3 player lifecycle.
- Live streaming and authenticated MQTT on the X2D, including combined interruption and recovery, and playback and remote behavior on the TCL 55C8L remain hardware checks.

## Original lifecycle implementation brief

### Goal

Turn the working Android camera/MQTT proof of concept into a reusable, lifecycle-aware single-printer monitoring foundation. Fix the correctness and verification gaps found during the review. Preserve the existing working RTSPS and MQTT implementations, TV controls, and read-only scope. Final UI, persistent configuration, and physical-TV testing are separate tasks.

Read AGENTS.md, README.md, docs/design.md, docs/connectivity-findings.md, and docs/mqtt-integration.md before starting. Inspect Git status and preserve existing changes. Use the existing Kotlin/Compose for TV app module, HiveMQ 1.4.2 and Media3 versions unless a verified blocker requires a change.

## 1. Fix the review findings

The following findings refer to the current proof of concept, not to an independently reproduced runtime failure.

| Finding | Required behavior |
| --- | --- |
| Simulator/provenance: PrinterMqttSession retains the same snapshot when switching sources; disconnect clears the simulated flag. | Never present a synthetic reading as actual or last-known printer data, even after stopping simulation or connecting to the printer. Isolate real and simulator snapshots and preserve source identity independently of connection status. Clear or retain a clearly labeled snapshot when switching source. Test simulator start, stop, and switch to live with partial reports. |
| TLS negative tests: MqttTlsGateTest combines server-side observation and client success in one boolean, so a failed client can make a test pass even if the server received CONNECT. | Assert client rejection and absence of MQTT CONNECT independently for an untrusted CA, wrong identity, and mismatching SAN. Use a valid positive control, an observable test-endpoint outcome, and synthetic credentials. Distinguish expected rejection from test infrastructure failure. Exercise the same TLS configuration path used by the app and confirm failure also prevents sending CONNECT on retry. |
| Scheduled freshness work: PrinterMqttSession.scheduleFreshnessCheck creates a periodic task without retaining/canceling its future. | Exactly one active freshness task per live session; cancel it on disconnect, source switch, terminal failure and final close. Cancel retry and simulator tasks along with their owners. No resource accumulation over repeated connect/disconnect cycles. Reset exponential backoff after successful subscription; prevent duplicate reconnects. |
| Camera state: CameraProofScreen only handles buffering before the first frame; a frozen last frame can still be labeled Playing. | Represent initial loading, playback, rebuffering/interruption, failure, stopped and recovery explicitly. Make unavailable or last-known imagery unambiguous. Distinguish a prior rendered frame from currently active playback. Do not retain a stale Playing label. |
| Layer freshness: TelemetryPanel.layerValue checks only current-layer freshness for the combined current/total reading. | Evaluate freshness and availability for both fields independently. A combined reading must not imply both are live if either is stale or unavailable. |

Also address two related session hazards identified during code inspection:

- Keep the transport destination, serial, access code and session generation immutable for each connection attempt. The setup cannot silently become a different printer while one channel is still connected. Apply configuration changes atomically (stop both old channels before switching), or prevent editing until disconnected. Do not carry last-known data across different printers. Ignore callbacks from superseded sessions and attempts, including late player callbacks and TLS/MQTT callbacks. Never store real access codes in logs, test fixtures or saved instance state.
- Gate subscribed/live state on successful SUBACK and correctly handle reports arriving around subscription completion. Use a monotonic elapsed-time source for freshness, timeouts and retry timing, with a testable policy. Old readings after reconnect stay stale field-by-field until a new-session report refreshes them. Do not let an unrelated report refresh the snapshot.

## 2. Establish session ownership and interfaces

- Introduce a small, lifecycle-aware printer session coordinator or ViewModel above individual composables. It owns selected mode, one in-memory printer configuration, desired channel states, and immutable UI-facing state. The coordinator is not a second connection implementation; delegate to the existing MQTT adapter and extracted video adapter.
- Extract Media3 player creation, secure socket setup, playback callbacks, diagnostics, retry/release and independent playback state out of CameraProofScreen into a camera session/controller. Keep Media3 and printer-specific transport details out of the domain/UI state, except for the minimal presentation bridge required to render the existing player surface. Respect Media3 thread confinement.
- Keep MQTT and camera lifecycles independent: an MQTT transport/auth/subscribe error must not stop video; a camera error must not stop telemetry. Support independent retry/stop and a combined stop. Keep the report client subscribe-only and the existing serial-aware TLS validation for both channels.
- Retain the single app Gradle module, organized into logical packages and small interfaces. Introduce injectable clocks, session sources or factories where needed for deterministic testing, but do not add a DI framework or speculative abstraction layers.
- Make the live and deterministic simulated sources interchangeable behind the same domain contract. Use an explicit source mode and provenance; the simulated mode must run without a physical printer. Keep simulated fixtures synthetic and visibly labeled throughout their lifetime. Do not combine them with a live camera in a way that suggests actual printer telemetry.
- A screen change or recomposition must not recreate or reconnect the entire session. A player surface may be detached/reattached without restarting the underlying active session just because the user navigates. A later dashboard and full-screen camera should consume the same state and camera session. Add a minimal test navigation seam only if helpful for proving this; do not design the final screens.

## 3. Foreground-only lifecycle policy

- Keep active network and decoder resources only while the app is in the foreground. Define a clear lifecycle boundary (for example, activity stopped versus started), rather than relying solely on Compose disposal. Foreground screen changes and configuration recreation must be handled without leaked resources or duplicate active sessions.
- On leaving the app, stop/suspend both channel resources and cancel their reconnect/freshness work. Mark retained real telemetry stale and show that playback is not live. On return, resume only the channels that the user had explicitly enabled before suspension, using the validated in-memory configuration. Manual stop must not cause an automatic restart. Process recreation without an in-memory configuration returns to setup; do not persist secrets yet.
- Implement bounded reconnect for transient interruptions while a channel is desired and the app is foregrounded. Avoid tight loops; prevent retry on invalid credentials or trust/identity failures until explicit retry or configuration change. For camera failures that cannot yet be reliably classified, expose a remote-accessible manual retry with clear state rather than unsafe automatic retries. Never retry after disposal, explicit stop or app suspension.
- Make teardown idempotent and safe across in-flight callbacks. Release the player and MQTT resources, cancel all scheduled work, and clear session credentials when no longer needed. No background service, partial wake lock, new permissions unrelated to the task, or keep-alive while the app is not visible.

## 4. Preserve and adapt the proof screen

Keep the current functional screen as a diagnostic view of the shared state holder. Maintain masked configuration entry, D-pad focus, camera aspect ratio, playback diagnostics, existing telemetry fields and explicit stale/unavailable states. Expose independent Connect/Retry/Disconnect actions sufficient to test channel isolation and recovery with a remote. The screen must not own network or player lifecycles.

Do not redesign the final dashboard, add persistent credential storage, expand telemetry schema speculatively, introduce cloud connectivity, or add printer controls. The app remains one-printer and read-only. Do not send MQTT application PUBLISH, pushall/full-state requests, or any device-changing command.

## 5. Verification and handover

- Add deterministic tests for source transitions and provenance, printer identity changes, per-field and composite freshness, reconnect/SUBACK ordering, generation/callback isolation, retry policy and terminal failures, cancellation and repeated lifecycle transitions. Test the coordinator using fake sources, including camera-only and MQTT-only failure and recovery, navigation/recomposition, foreground/background/foreground, explicit stop, and final disposal.
- Correct the TLS gate tests as described above; preserve the existing positive and negative certificate identity tests, and ensure the test exercises the production trust/identity configuration. Do not weaken TLS or log payloads/credentials. Test-only CA/key material must remain isolated from the app build.
- Run the Gradle wrapper on the Windows ARM64 host: .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug. Report actual results, including any tooling or sandbox blocker. The previous review could read existing 25-test reports with zero failures but could not rerun Gradle because the wrapper cache lock was inaccessible.
- Install and run the debug app on the API 34 ARM64 Android TV emulator. Verify D-pad actions, simulated mode and source changes, channel isolation, network interruption/retry, app background/resume, explicit stop, and no duplicate sessions. Use controlled or simulated sources for repeatable fault cases.
- If the live printer is reachable, ask the user to enter its access code in the emulator and confirm existing live camera plus changing MQTT telemetry still work together. Do not invent verification, expose real credentials or interrupt a print. Do not test or change the physical TCL TV in this task.
- Review the diff for regressions and secret exposure. Update README.md, docs/design.md, docs/connectivity-findings.md, docs/mqtt-integration.md and this task's status with actual verification results and remaining limitations. Do not mark hardware or live tests complete if not run. No commit/push unless explicitly requested.

## Acceptance criteria

The same app and proof screen work with independent MQTT and camera sessions under one lifecycle-aware owner. Simulator readings cannot appear as real data, stale readings and frozen video are clearly represented, reconnect/stop/foreground transitions are deterministic, and the negative TLS tests actually prove that rejected sessions transmit no MQTT CONNECT packet. The build, relevant unit tests and emulator checks pass (or blockers are accurately recorded). Preserve the previously demonstrated live combined playback/telemetry behavior and record any live revalidation separately. Final dashboard, secure persistent setup and physical-TV validation remain for later milestones.

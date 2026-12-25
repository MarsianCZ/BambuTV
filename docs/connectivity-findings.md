# Bambu Lab X2D connectivity findings

**Status:** Credential-free TCP and validated TLS, authenticated MQTT reports, and authenticated RTSPS delivery of H.264 media were verified at the configured endpoint. The Android app builds with HiveMQ MQTT Client 1.4.2 and passes 38 unit tests, including independently observed TLS rejection/no-CONNECT checks. The user confirmed that live MQTT telemetry changed while the camera played on the API 34 ARM64 Android TV emulator, then stopped both channels. The lifecycle stage separately verified simulator provenance and foreground behavior on that emulator; it did not repeat live access. The printer model is not independently confirmed, and firmware/access settings remain user-reported. Physical-TV playback and detailed playback measurements remain unverified.

This document separates project targets and protocol hypotheses from results verified against an actual printer. A successful script start or synthetic test does not verify X2D connectivity.

## Test record

| Item | Finding |
| --- | --- |
| Printer model | Bambu Lab X2D is the project target; configured endpoint's model not independently confirmed |
| Firmware version | User reports `01.03.00.00`; not independently inspected |
| Printer access mode | User reports LAN access is enabled and requires a passcode; not independently inspected |
| Test computer | CPython 3.12.16 on Windows ARM64; `paho-mqtt` 2.2.0 and `python-vlc` 3.0.21203 installed in an ignored virtual environment. The user reports native VLC 3.0.24 is installed; an authenticated preview attempt still failed before decoded playback was confirmed. |
| Local tooling checks | 11 synthetic unit tests passed; all four CLI help checks, Python compilation and dependency consistency check passed |
| MQTT connection test | User-run authenticated subscription received sanitized reports from the configured endpoint on 2026-12-20; endpoint model remains unconfirmed |
| Test date | Credential-free network probe rerun on 2026-12-20; initial probe on 2026-12-19 |
| Network | Configured private LAN address tested from the development machine |

## Endpoints and protocols

| Purpose | Current status | Candidate |
| --- | --- | --- |
| MQTT | TCP/TLS validated; user-run authenticated subscription to the candidate report topic received repeated live print reports; initial snapshot completeness is unknown | TLS/TCP `8883`, username `bblp`, report topic `device/{serial}/report` |
| Camera | Authenticated RTSPS `DESCRIBE`/`SETUP`/`PLAY` succeeded with Digest auth; H.264 RTP arrived over interleaved TCP; resolution and frame rate were not advertised in SDP. VLC 3.0.24 does not register an `rtsps` access module; the subsequent Android TV emulator playback succeeded according to the user | RTSPS/TCP `322`, `/streaming/live/1`, username `bblp` |
| Authentication | User reports LAN access requires a passcode; user-run MQTT monitor succeeded with the code entered at its hidden prompt | Printer LAN access code |
| TLS certificate | MQTT validates with the installed Bambu Studio root; camera validates with that root plus the observed N6-V2 intermediate; both use the configured serial as TLS name | Explicit per-connection CA file with chain and hostname validation |
| Video transport | H.264 media received in the printer's RTSP interleaved TCP session; successful Android TV emulator playback reported by the user | RTSP interleaved RTP over TCP |

### Credential-free live observations (2026-12-19)

The configured host and serial were probed without an access code. These results establish what answered at that network address; the printer model and firmware were not independently confirmed.

- TCP `8883` accepted a connection. With the system trust store alone, certificate validation failed with `unable to get local issuer certificate`.
- An inspection-only TLS handshake (no MQTT credentials or application data) exposed a certificate issued by `BBL Device CA N6-V2`. It had no subject alternative names and was valid from 2026-08-03 through 2036-07-31.
- Passing the installed Bambu Studio `resources\cert\printer.cer` as `--ca-file` validated the certificate chain and hostname on port `8883`. This file alone was sufficient for the observed endpoint; no downloaded intermediate or trust bypass was used. Because the leaf has no SAN, the tool used the configured serial as the TLS server name while TCP connected to the configured host. Successful hostname validation confirms the configured serial matches the certificate's common name.
- TCP `322` refused the connection, so no camera TLS or RTSP exchange was possible.
- MQTT authentication/subscription and camera authentication/streaming were not attempted. The config has no access code, and none was entered at the hidden runtime prompt.

### Credential-free live observations (2026-12-20)

The probe was rerun from the development machine using the ignored local host/serial configuration and the installed Bambu Studio CA, before LAN Only Liveview was enabled. No credentials or application data were sent.

- TCP `8883` accepted a connection and TLS chain plus hostname validation succeeded with the configured serial as the server name. The observed leaf certificate fingerprint was `15ddb0e67f34309889e799d16a28873b98c144b55274035006b3a1dee04cde24`; its issuer and validity dates matched the prior observation.
- TCP `322` refused the connection, so RTSPS/RTSP was not attempted.
- The endpoint identity remains unconfirmed. This run does not establish that it is the target X2D or reveal firmware or LAN access mode.
- MQTT authentication/subscription, telemetry, and camera behavior remain untested in this run because the access code was not available to the diagnostic process.

### User-reported MQTT follow-up (2026-12-19)

The user reported an MQTT connection before sanitized output was available. Later captures below document the authenticated subscription and received reports. The printer model and firmware are still not independently confirmed.

### User-reported device details (2026-12-20)

The user reports that the target printer allows LAN access with a passcode, runs firmware `01.03.00.00`, and has LAN Only Liveview enabled. These settings have not been independently inspected on the printer. The configured endpoint returned authenticated camera media, but its identity as the target X2D remains unconfirmed.

### User-run MQTT capture (2026-12-20)

A read-only 60-second monitor run used the hidden passcode prompt while the printer was actively printing. It received 49 `print` reports over 58 seconds, with a median interval of about one second, plus one separate `liveview` report. The 49 print reports had the same observed nested field shape. The local capture is stored at the Git-ignored `Tools/captures/printing.jsonl`; it is not committed.

Observed print field paths included `print.gcode_state`, `print.mc_percent`, `print.mc_remaining_time`, `print.layer_num`, `print.total_layer_num`, `print.3D.layer_num`, `print.3D.total_layer_num`, `print.nozzle_temper`, and `print.bed_temper`. The payload also included AMS state and slot data under `print.ams`. Progress, layer and nozzle-temperature values changed during the capture; bed temperature was present. Job metadata and exact live telemetry values are omitted here.

This verifies an authenticated report subscription and these fields during one in-progress print on the configured endpoint. It does not confirm the endpoint model, literal idle behavior, a complete initial snapshot, or whether every omitted field is sent only on change. Chamber temperature was not observed in this capture.

### User-run post-print and concurrent captures (2026-12-20)

The user ran another read-only MQTT capture, named `Tools/captures/idle.jsonl`. It contains 51 `print` reports over 59 seconds; every report showed `gcode_state` as `FINISH`, with progress complete and remaining time at zero. No report showed the literal `IDLE` state, so this is evidence for post-print behavior rather than a verified idle-state sample. The local capture is Git-ignored and is not committed.

The user also reports that the concurrent MQTT and camera diagnostic completed successfully for a 600-second run. Its MQTT capture, `Tools/captures/concurrent.jsonl`, contains 503 `print` and 4 `system` reports across 597 seconds. Print reports included `RUNNING` and `FINISH`; their median interval was one second and the maximum observed gap was two seconds. Two nested report shapes appeared, differing only by `print.ams.ams[0].dry_sf_reason[0]`, which was absent in some reports. The capture records MQTT only; camera-session success for the concurrent run is user-reported from the command outcome. Both captures are Git-ignored and are not committed.

### Camera TLS retest after Liveview enablement (2026-12-20)

After the user reported enabling LAN Only Liveview, TCP `322` became reachable. The printer presented the same leaf certificate as port `8883`, but the camera port sent only the leaf; the MQTT port also sent the `BBL Device CA N6-V2` intermediate. The installed Bambu Studio `printer.cer` contains the `BBL CA2 RSA` root, which by itself did not validate the leaf-only camera handshake.

The intermediate received from port `8883` was verified locally against the installed BBL CA2 root, then combined with that root in a temporary `Tools/captures/camera-ca-bundle.pem`. Using this bundle, the camera port's certificate chain and serial-based hostname validated successfully. The bundle and inspection certificates are Git-ignored. No credentials or RTSP application data were sent during these TLS checks.

TCP/TLS and an unauthenticated RTSP `401 Unauthorized` challenge using Digest/MD5 without `qop` are verified. The authenticated run below succeeded after the diagnostic was updated to skip a leading interleaved frame.

### User-run authenticated camera stream (2026-12-20)

The probe completed Digest authentication with RTSP status `200 OK`, negotiated `RTP/AVP/TCP` interleaving on channels `0-1`, and received H.264 media. The initial authenticated response had a leading `$`-framed interleaved packet before the RTSP status line; the updated parser consumed it. Over three consecutive five-second observation windows, the probe counted 2,362 RTP packets and 3,140,489 media bytes. The first media packet arrived 0.047 seconds after `PLAY`. The SDP did not advertise resolution or frame rate, so those remain unknown. No decoded preview was captured; playback compatibility is still unverified.

The probe's prior output labeled later window offsets (`5.031s` and `10.047s`) as startup. Those were elapsed times since `PLAY` during subsequent windows, not new startup measurements. The camera diagnostic now reports startup only once per session.

The user's first decoded-preview attempt established the authenticated RTSPS session but stopped at the diagnostic's former guard against libVLC's lack of a separate TLS-name setting. Later attempts showed that VLC 3.0.24 rejects the diagnostic's old `--tls-ca-file` and `--tls-check-cert` options. The preview now supplies the configured CA bundle through VLC's GnuTLS trust directory and leaves VLC's certificate and hostname checks at their defaults. Because the certificate's serial name must resolve to the configured LAN address, the user added a local hosts mapping and the name-to-address check now passes. Two subsequent preview attempts reached libVLC but ended before `Playing`, including one after explicitly requesting RTP over RTSP/TCP, matching the transport verified by the Python probe. The standalone VLC 3.0.24 log now identifies the failure: it reports no access or access-demux module matching `rtsps`, then marks the input dead. The printer URL therefore never reaches VLC's TLS or RTSP handlers in this build. The local installation contains Live555, GnuTLS and file-logger plugin DLLs; their presence does not make the `rtsps` scheme available. An RTSPS-capable decoder is still needed for decoded playback validation.

These observations are not proof that the endpoint is the intended X2D: the configured address responded with a Bambu-branded certificate, but printer model remains unconfirmed and firmware details are user-reported rather than independently verified. The tools accept a separate TLS server name (defaulting to the configured serial), preserving chain and hostname validation while connecting to the configured host. Do not copy the inspected leaf into a production trust store.

## Telemetry observations

The [extended telemetry analysis](extended-telemetry.md) covers all 603 print reports across the three local captures. It records corroborated job, packed temperature and AMS mappings and the limits of the chamber and filament selector evidence.

The printing capture confirms the listed print state, progress, remaining-time, layer, nozzle/bed temperature, and AMS paths during an active print. The post-print capture confirms repeated `FINISH` reports with completed progress and zero remaining time. The concurrent capture adds a longer report sample and shows that one AMS reason path is optional across reports. Other candidate fields, including chamber temperature and error/warning records, remain unverified. These observations are not yet independently tied to an X2D.

Snapshot versus incremental-report behavior is still unverified. The MQTT tool does not request a full state snapshot, and the captures do not establish which message is complete initial state or how reports behave after reconnect. The `printing.jsonl` reports shared one observed nested shape, while the longer concurrent sample omitted one AMS reason path from some reports. The tool subscribes to reports only and sends no printer command.

## Connection recovery verification

Controlled recovery checks exercise TLS and read-only MQTT with synthetic loopback endpoints. A decoded local RTSPS fixture is unavailable. The unit watchdog tests exercise timeouts and frame progress with simulated time, and the emulator verified repeated camera attempts on a closed port, foreground cleanup, and terminal TLS rejection while MQTT kept retrying. Reversing the fixture roles stopped MQTT retry after one certificate rejection while camera attempts continued. Successful decoded playback after an actual interruption, combined live recovery, and playback and remote behavior on the TCL 55C8L remain open. See the [current policy and manual checklist](session-lifecycle.md#connection-recovery).

## Camera observations

TCP reachability, the validated TLS chain/name, Digest authentication, and H.264 RTP delivery are confirmed on the candidate camera port using the local root plus N6-V2 intermediate bundle. The SDP omits resolution and frame rate. A 15-second stream sample delivered media in all three observation windows; a separate 600-second concurrent diagnostic was reported successful by the user. The user subsequently reported successful decoded playback in the Android TV emulator on the development machine; physical-TV playback remains untested. The diagnostic reports values advertised in SDP and measures time to the first interleaved RTP media packet. Mark unadvertised properties unknown unless measured by preview or another validated decoder.

The [Home Assistant Bambu Lab setup guide](https://docs.page/greghesp/ha-bambulab/setup) explicitly states that **LAN Only Liveview** can be enabled independently of printer-wide LAN Only mode and that remote camera access through Bambu Handy and Bambu Studio remains available. This is a third-party report, not a result verified on the target X2D firmware `01.03.00.00`. Preserving remote Bambu Handy access is a project requirement; test local RTSPS with LAN Only Liveview enabled and printer-wide LAN Only mode disabled, including simultaneous access from Bambu Handy over mobile data.

## Limitations and application implications

- No behavior has been verified on an independently identified X2D. Keep the candidate MQTT and camera clients behind replaceable application interfaces until testing establishes compatibility.
- TCP reachability and a validated certificate chain/name were verified at the configured LAN address, and an authenticated MQTT report subscription succeeded. The endpoint's printer identity is still unconfirmed. The Python protocol clients use certificate-chain and hostname validation with an explicit per-connection trust file. The VLC preview uses a temporary GnuTLS trust directory for the configured CA bundle and retains VLC's default certificate and hostname checks; its URL hostname must resolve to the configured printer address.
- The MQTT tool subscribes to reports only. If the printer does not emit a complete initial state, a future read-only snapshot mechanism must be separately researched and authorized.
- The camera probe currently handles TCP-interleaved RTP. Other transports or endpoint paths need a separate diagnostic extension if observed.
- An [X2D community investigation](https://github.com/ClusterM/open-bamboo-networking/issues/105) on firmware `01.02.00.00` found that enabling the separate **LAN Only Liveview** setting exposed RTSPS on port `322` and produced 1920x1080 at 30 fps. The [Home Assistant Bambu Lab setup guide](https://docs.page/greghesp/ha-bambulab/setup) also says X2D requires this setting for local RTSP. The user reports that it is enabled on the target's firmware `01.03.00.00`; authenticated H.264 media has now been received at the configured endpoint, and the user subsequently reported live playback on the Android TV emulator. Endpoint identity and physical-TV playback remain unverified.
- VLC preview requires the Python binding and a matching native VLC installation; it opens another camera session. When the URL host differs from the certificate name, local DNS or a hosts entry must map the certificate name to the configured printer address so VLC can retain hostname validation.
- Live checks require the user to run the tools on a network that can reach the printer and provide its LAN details at runtime. No credentials or real captures belong in Git.

## Results to fill in after a live run

Record the firmware, printer access mode, host naming/certificate details, result for each port, authentication outcome, MQTT topic and sample sanitized payloads, telemetry cadence and reconnect observations, camera SDP and decoded stream characteristics, startup time, simultaneous-session behavior and any compatibility limitations. Update the roadmap only for claims directly verified on the target hardware.

## Android TV camera experiment (2026-12-20)

### Implementation

The Android project is a single `app` module using Kotlin, Jetpack Compose for TV, Gradle Wrapper, and AndroidX Media3 ExoPlayer. The experimental screen provides printer address, serial, masked LAN access code, Connect/Disconnect, playback state, diagnostics, decoded dimensions, and time to first rendered frame. The video view preserves its aspect ratio. Explicit D-pad up/down links connect the three fields and Connect button. The first two fields use the TV keyboard's Next action to advance while entering values. The app is read-only and credentials are held only in Compose memory for the active screen session.

Media3 does not create TLS sockets from the RTSPS URI scheme itself, so the experiment gives `RtspMediaSource.Factory.setSocketFactory()` a custom `SSLSocketFactory`. The URI starts directly with `rtsps://` at the verified `/streaming/live/1` path. Media3's socket hook connects TCP to the entered address, completes TLS with an app-local trust set containing the Bambu CA2 root and observed N6-V2 intermediate, and validates the entered serial as the TLS identity. The observed leaf has no parsed SAN entries, so the serial is checked against its CN using the certificate's RFC 2253 distinguished name. The adapter does not provide a plaintext fallback. RTSP authentication and RTP interleaving then use the TLS socket.

This design addresses the observed difference between TCP destination and certificate name without a hosts-file edit. It is an experiment against Media3's RTSP socket hook, not evidence that the full printer stream plays. Media3's documentation describes RTSP Digest, interleaved RTP/TCP, and H.264 playback when the SDP supplies SPS/PPS through `sprop-parameter-sets`. The captured diagnostics do not establish whether the printer SDP has those initialization values. The printer has also returned a leading interleaved `$` frame before an RTSP status line in the Python diagnostic; Media3 handling of that response order is untested. See the [Media3 RTSP documentation](https://developer.android.com/media/media3/exoplayer/rtsp).

The Android resources contain only the public CA root and intermediate certificates needed for chain construction. No leaf certificate, private key, printer settings, credentials, or captures were added. The CA bundle was assembled from the ignored local bundle already used for validated camera diagnostics.

### Build and tests

Pinned versions are in `gradle/libs.versions.toml`. The project uses AGP 9.2.1, Gradle 9.4.1 Wrapper, Kotlin Compose compiler plugin 2.2.10 with AGP built-in Kotlin, compile/target SDK 37, min SDK 26, Compose BOM 2026.09.00, TV Material 1.1.0, Activity Compose 1.13.0, and Media3 1.11.1. Compose BOM 2026.09.00 was selected because BOM 2026.12.00 required API 37.1 while the installed SDK was API 37.0. Versions and platform support should be revisited against the target TV before release.

On the Windows ARM64 development host, `:app:testDebugUnitTest :app:assembleDebug` completed successfully using Android Studio's bundled JBR. Eleven JVM tests passed, covering endpoint validation and encoding, IPv6 URI formatting, diagnostic redaction, SAN/CN identity matching, refusal to fall back when a SAN mismatches, and CN parsing with an escaped RDN delimiter. Python diagnostics were left unchanged. Their 11 synthetic tests and all four CLI `--help` checks passed after the Android changes.

### Emulator and live-device status

The Android TV arm64 API 34 AVD launched the APK at 1280×720. Installation succeeded, `tv.bambutv.MainActivity` resumed, and no fatal app exception appeared in the inspected logcat window. D-pad Up and Down moved focus through all three fields and Connect. Keyboard Next also moved from address to serial and from serial to access code. Back hid the keyboard. Selecting Connect with empty fields displayed the expected readable address validation error. A synthetic access code appeared masked, and force-stopping and relaunching cleared the setup fields.

The first live Android TLS check rejected the CN-only certificate identity even though a TLS-only host check using the same address, serial, and bundled CA passed. CN extraction through `javax.naming.ldap.LdapName` was replaced with RFC 2253 principal parsing, and parsed SAN entries now determine whether CN fallback applies. The rebuilt app passed TLS chain and identity validation on the emulator. A later attempt returned `DESCRIBE 404`. Investigation showed that the printer redirects an `rtsp://` connection on this port to `rtsps://.../1`, whereas the verified Python probe connects directly to `rtsps://.../streaming/live/1`. Media3 follows the redirect and requests the changed path. The app now starts directly with the `rtsps` scheme and documented endpoint; its custom socket factory still performs validated TLS and the URI carries Digest credentials only inside that TLS connection. This correction was built and deployed for the next emulator retry; see the user-reported follow-up below.

### User-reported playback follow-up (2026-12-22)

The user confirmed that the live camera works in the Android TV emulator. This is a user-reported successful playback test, not a separately reproduced test in this session. First-frame time, decoded resolution, playback duration, stability, and reconnect behavior have not been recorded. Unit tests cover identity selection logic, and earlier emulator testing verified the live TLS chain and serial identity. Playback on the physical TCL 55C8L and independent confirmation of the configured endpoint as the target X2D remain pending.

### Manual completion steps

1. Start a working Android TV emulator from Android Studio Device Manager or attach the TCL 55C8L with wireless debugging enabled. Pair and connect with `adb pair <tv-ip>:<pairing-port>` and `adb connect <tv-ip>:<adb-port>` when using wireless debugging.
2. From the repository root in PowerShell, set `JAVA_HOME` to Android Studio's bundled `jbr`, set `ANDROID_HOME` to the local Android SDK, add `$env:ANDROID_HOME\platform-tools` to the session `PATH`, then run `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug`.
3. Install and launch the app using `adb install -r app\build\outputs\apk\debug\app-debug.apk` and `adb shell monkey -p cz.marsian.bambutv 1`. Use only the TV remote to move between all three fields and Connect/Disconnect. Confirm visible focus, masked code entry, and Back behavior.
4. On the intended printer, enter its reachable LAN address, the exact serial from its certificate, and its LAN access code. Confirm the printer's separate LAN Only Liveview setting is enabled if required. Connect, record the displayed first-frame time and dimensions, and verify the image retains its aspect ratio. Confirm the access code is not saved after leaving the screen or process.
5. To test wrong identity, use the correct network address and access code with a deliberately incorrect serial. The TLS handshake should fail before RTSP authentication. To test an incorrect access code, keep the correct serial and observe whether the printer returns the expected 401 message over TLS. Do not modify the printer certificate or disable validation.
6. To test an invalid CA, use a controlled test endpoint or test-only app build with a synthetic untrusted certificate. The production CA resource and printer trust should not be weakened. Confirm rejection occurs before RTSP credentials are sent.
7. Leave playback active for at least 30 minutes, record stalls or disconnects, and manually disconnect/reconnect the camera after a network interruption. Camera automatic reconnect is not implemented. Do not send printer-control commands.

Record results with the printer model and firmware independently checked, TV model/software, decoded dimensions, first-frame time, duration, observed stalls, and each certificate/authentication test result. Keep credentials and raw private captures out of Git.

## Android MQTT implementation (2026-12-22)

### Implementation and security

The single-module Android app now uses HiveMQ MQTT Client 1.4.2 with MQTT 3.1.1 and kotlinx.serialization JSON 1.9.0. An Activity-scoped `PrinterSessionCoordinator` retains source mode, immutable in-memory configuration and independent channel intent. `PrinterMqttSession` owns MQTT and deterministic simulation away from the Compose UI thread. `Media3CameraSession` owns the camera player, serial-aware TLS socket setup and playback state. Activity start/stop suspends resources in the background and resumes only channels the user left enabled. The proof screen observes their state and no longer owns either transport.

The MQTT client uses the app-bundled Bambu CA root/intermediate trust set and a strict HiveMQ hostname verifier that checks DNS SAN, or CN only when SAN is absent, against the entered serial. TCP still uses the entered printer address. The custom verifier is applied per client through `MqttTlsPolicy`. Controlled local TLS tests use the same policy with synthetic certificates, verify valid positive controls, and independently assert client rejection and server-side absence of MQTT CONNECT for untrusted CA, wrong identity and mismatching SAN cases, including a second attempt after rejection.

The current implementation does not set a serial-valued SNI override. The user confirmed that the app connected, subscribed, received changing reports, and played the camera at the configured endpoint without a separate serial-valued SNI override. This does not independently confirm the endpoint model or behavior across other firmware versions.

The app sends no MQTT PUBLISH, pushall/full-state request, or printer-control command. It subscribes only to `device/{serial}/report` at QoS 0 and checks a successful SUBACK before showing the subscribed state. Controlled loopback tests verify that topic/QoS and a successful SUBACK. Test-only PKCS#12 fixtures under `app/src/test/resources/tls-test` contain synthetic self-signed certificates and private keys only; they are not printer credentials or captured device data.

Report updates are parsed into immutable job, temperature, AMS, and printer telemetry models. The reducer merges partial updates, ignores unknown paths, preserves values when fields are absent or malformed, clears explicit JSON nulls, prefers observed `print.3D` layer paths when present, and counts only the reported AMS array length. No AMS tray identity or missing measurement is inferred. Each recognized field has separate freshness; old fields remain stale across reconnect until refreshed after the new subscription.

### Verification completed and pending

- `:app:testDebugUnitTest :app:assembleDebug` pass on Windows ARM64. The suite has 38 tests covering camera endpoint/playback states, certificate identity, source provenance, reducer behavior and freshness, coordinator lifecycle/retry, and controlled HiveMQ TLS CONNECT and report SUBACK checks.
- The APK installed and launched on the Android TV API 34 ARM64 AVD (`sdk_google_atv64_arm64`) at 1280×720. The app resumed and no fatal exception appeared in the inspected logcat.
- The lifecycle-stage emulator run used no printer credentials: D-pad actions started/stopped simulation; synthetic readings retained their provenance after stop and cleared on source change; foreground return resumed the desired simulator; explicit stop prevented restart. Live network interruption and live-channel isolation were not exercised in this stage.
- The user confirmed successful simultaneous camera playback and changing MQTT telemetry in the app. After the user stopped both channels, a later screen inspection showed disconnected status and retained telemetry marked stale. This is a user-confirmed live run; the active stream was not independently inspected before shutdown.
- The physical TCL TV was not accessed. Endpoint model identity, complete initial telemetry state, exact idle behavior, longer-term reconnect, and coexistence with Bambu Handy remain unverified.

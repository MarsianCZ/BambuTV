# Android MQTT integration

**Updated:** 2026-12-25

**Status:** Implemented with HiveMQ MQTT Client 1.4.2. Unit tests, controlled TLS/MQTT endpoint checks, debug build, and emulator installation/launch pass. The user confirmed simultaneous live MQTT telemetry and camera playback in the Android TV emulator on 2026-12-22. No physical TV test was made.

## Client and connection

The app uses HiveMQ MQTT Client 1.4.2 over MQTT 3.1.1 and kotlinx.serialization JSON 1.9.0. An Activity-scoped `PrinterSessionCoordinator` owns source mode, immutable in-memory configuration, desired channel states and foreground transitions. `PrinterMqttSession` owns MQTT and deterministic simulation on one executor; the extracted `Media3CameraSession` owns the camera player and its TLS socket path. MQTT connects directly to the validated printer address on TCP 8883, uses `bblp` and the in-memory LAN access code, creates a random client ID, and requests a clean session with a 60-second keepalive. The setup repository loads or saves the printer separately from MQTT. Both channels are automatically requested after successful startup loading and can be retried or stopped independently. The simulator clears camera intent so synthetic telemetry cannot be paired with a real camera.

The app subscribes only to `device/{serial}/report` at QoS 0. `ReadOnlyReportSubscription` is the only MQTT operation exposed by the app integration; there is no publish call, full-state request, or printer control. The UI reports the subscription as active only after a successful SUBACK.

TCP connect, TLS handshake, CONNACK and SUBACK each have an eight-second timeout. Successful SUBACK gates report publication to app state. A non-retained report received around that callback is merged provisionally and becomes visible only after a successful acknowledgement. Reports flagged as broker-retained cannot establish freshness.

Known transport failures use delays of 1, 2, 4, 8, 16 and up to 30 seconds while the channel is desired and foregrounded. Backoff resets after 15 seconds of an acknowledged subscription. Invalid configuration, confirmed certificate or identity rejection, refused credentials, unsupported MQTT version and rejected subscriptions require manual retry or a configuration change. Generic SSL errors without a confirmed cause get at most two retries. The MQTT keepalive supervises transport while a healthy but quiet broker remains subscribed. A connected session with no fresh fields shows waiting or stale telemetry and keeps listening.

The session keeps at most one reconnect timer, one SUBACK deadline and one freshness timer. Attempt identity and configuration generation gate callbacks. On cancellation, an established connection disconnects and no further reports or retries can affect app state. HiveMQ's public API cannot abort a socket already waiting for CONNACK. The obsolete attempt can finish its bounded current phase and is disconnected if it succeeds. A cancelled TLS verifier refuses to advance to MQTT CONNECT when cancellation reaches it first. Replacement waits for this cleanup. Each reconnect establishes a freshness boundary strictly after the prior samples, including attempts in the same clock tick.

## TLS and printer identity

MQTT builds a per-client `TrustManagerFactory` from the app-bundled Bambu CA root and observed intermediate. HiveMQ's strict custom hostname verifier checks the peer leaf's DNS SAN against the configured serial; CN is used only when the certificate has no SAN. The entered host remains the TCP destination. No trust-all path, system TLS change, plaintext fallback, or secret-bearing URL is used.

Controlled local TLS/MQTT tests with synthetic test-only certificates cover trusted CN-only identity, rejection of an untrusted CA, rejection of a wrong serial and SAN precedence. The tests use the same `MqttTlsPolicy` as the app and independently assert client rejection and no server-observed MQTT CONNECT packet, including a second attempt after each TLS rejection. A matching SAN with a different CN is accepted. A local MQTT broker test confirms the report subscription requests only the expected topic at QoS 0 and observes a successful SUBACK.

The implementation does not set a separate SNI override: HiveMQ uses the entered server host for transport configuration, while the custom verifier enforces the serial identity. The user confirmed that this Android client connected, subscribed, and received changing telemetry from the configured endpoint without a separate serial-valued SNI override. The endpoint model remains independently unconfirmed.

## Telemetry and freshness

`PrinterTelemetryReducer` parses JSON into job, temperature, filament, health and operational data without exposing HiveMQ types or raw payloads to Compose. It merges extruders, AMS modules and trays by ID, retains identity-only reports, and clears old job state and metadata at recognized job boundaries. The `print.3D` layer paths take precedence when present. Explicit null clears recognized values and omitted or malformed readings preserve the last valid data. See the [capture analysis](extended-telemetry.md) for decoding, selector limits, and collection clear rules.

The AMS model retains reported modules, trays and external slots by explicit identifier. Active selection is limited to the supported single-module layout. Per-module temperature, humidity and drying timer are independently fresh. Per-extruder temperatures use neutral numeric identifiers. The chamber sensor uses the low word of the nested CTC report.

Each mapped field has its own observation time. After reconnect, retained values stay stale until each field is received again on the new attempt. A report that updates only one field does not refresh the others. Switching to another printer serial clears the prior snapshot. Null values render as unavailable; old values are labeled stale.

HMS and the primary print error are separate report channels. A valid empty HMS array or zero print error clears its channel. Missing data, stale data and confirmed empty reports have separate presentations. The dashboard and camera use only fresh conditions for alerts. The synthetic source uses the same JSON reducer and schedules updates for printing, partial reports, job transitions and alert clearing. Simulator values remain labeled after stop, and source changes clear the old snapshot.

## Verification record

- The recovery update passed the 74-test Gradle suite. The production session recovered from a dropped connection and from a missing SUBACK on a synthetic TLS broker. Tests also covered ignoring retained packets, staying subscribed with stale data, and closing a late CONNACK after suspension or source replacement. See the [recovery verification](session-lifecycle.md#recovery-verification).

- The extended telemetry update passed 66 Gradle unit tests and assembled the debug APK. The 720p TV emulator exercised alert visibility, health clearing and freshness, operational diagnostics, and simulator job transitions. See the [extended telemetry verification record](extended-telemetry.md#verification).
- `:app:testDebugUnitTest :app:assembleDebug` passed on the Windows ARM64 development host after the lifecycle changes. The suite contains 38 tests covering camera endpoint and playback states, shared certificate identity rules, source provenance, parsing and partial telemetry merges, per-field freshness, coordinator lifecycle/retry, and controlled HiveMQ TLS/CONNECT/SUBACK behavior.
- The controlled endpoint tests use synthetic certificates and local loopback sockets only. They are not printer credentials or captured printer data.
- The debug APK installed and launched on the Android TV API 34 ARM64 emulator (`sdk_google_atv64_arm64`) at 1280×720. D-pad navigation started and stopped simulation. Synthetic values stayed labeled after stop; changing to an empty live configuration cleared them. Background/foreground resumed only the still desired simulator, while an explicit stop did not restart on resume. The inspected logcat had no fatal exception. Live-network interruption and channel-isolation checks were not run in this stage.
- The user confirmed that actual MQTT telemetry changed while the camera played in the Android TV API 34 ARM64 emulator on 2026-12-22. The user then stopped both channels. A later screen inspection showed disconnected state with the retained readings marked stale, as expected after disconnect. No physical TV was accessed.

## Remaining limitations

- Revalidate combined live MQTT and camera playback plus channel failure isolation and reconnect on the emulator when the printer endpoint is available. The previously confirmed combined session is documented above, but was not re-run in this stage.
- Initial snapshot completeness and exact incremental/null/array semantics remain unverified against the printer.
- Physical-TV validation and long-duration testing remain open. The app already includes secure persistent setup and the camera-first dashboard. Active fault semantics and new operational mappings still need target-printer corroboration.

## Library references

- [HiveMQ MQTT Client](https://github.com/hivemq/hivemq-mqtt-client)
- [HiveMQ Android installation guide](https://hivemq.github.io/hivemq-mqtt-client/docs/installation/android/)
- [HiveMQ client configuration](https://hivemq.github.io/hivemq-mqtt-client/docs/client-configuration/)
- [HiveMQ MQTT Client 1.4.2 artifact](https://mvnrepository.com/artifact/com.hivemq/hivemq-mqtt-client/1.4.2)
- [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization)

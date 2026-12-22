# Android MQTT integration

**Updated:** 2026-12-22  
**Status:** Implemented with HiveMQ MQTT Client 1.4.2. Unit tests, controlled TLS/MQTT endpoint checks, debug build, and emulator installation/launch pass. Simultaneous live MQTT telemetry and camera playback on the emulator is still awaiting the current manual printer run. No physical TV test was made.

## Client and connection

The app uses HiveMQ MQTT Client 1.4.2 over MQTT 3.1.1 and kotlinx.serialization JSON 1.9.0. It connects directly to the entered printer address on TCP 8883, uses `bblp` and the in-memory LAN access code, creates a random client ID, and requests a clean session with a 60-second keepalive. The MQTT connection and Media3 camera player are started and stopped independently from the proof screen.

The app subscribes only to `device/{serial}/report` at QoS 0. `ReadOnlyReportSubscription` is the only MQTT operation exposed by the app integration; there is no publish call, full-state request, or printer control. The UI reports the subscription as active only after a successful SUBACK.

Reconnect delay grows through 1, 2, 4, 8, 16, and 30 seconds. TLS trust or identity failures and MQTT authentication refusals stop retrying until the user retries. Explicit disconnect and screen disposal stop timers and disconnect the client.

## TLS and printer identity

MQTT builds a per-client `TrustManagerFactory` from the app-bundled Bambu CA root and observed intermediate. HiveMQ's strict custom hostname verifier checks the peer leaf's DNS SAN against the configured serial; CN is used only when the certificate has no SAN. The entered host remains the TCP destination. No trust-all path, system TLS change, plaintext fallback, or secret-bearing URL is used.

Controlled local TLS/MQTT tests with synthetic test-only certificates verify a trusted CN-only identity, rejection of an untrusted CA, rejection of a wrong serial, SAN precedence, and that rejected handshakes deliver no MQTT CONNECT packet. A matching SAN with a different CN is also accepted. A local MQTT broker test confirms the app's report subscription requests only the expected topic at QoS 0 and observes a successful SUBACK.

The implementation does not set a separate SNI override: HiveMQ uses the entered server host for transport configuration, while the custom verifier enforces the serial identity. The user confirmed that this Android client connected, subscribed, and received changing telemetry from the configured endpoint without a separate serial-valued SNI override. The endpoint model remains independently unconfirmed.

## Telemetry and freshness

`PrinterTelemetryReducer` parses JSON without exposing HiveMQ types or raw payloads to the Compose screen. It maps observed fields for `gcode_state`, progress, remaining minutes, layer counts, nozzle and bed temperatures, and a limited AMS count. The `print.3D` layer paths take precedence when present; malformed preferred values are ignored and do not fall back to a conflicting legacy value. Explicit JSON null clears a known value. Missing and malformed values preserve the last valid value. Unknown fields and unrelated reports do not update telemetry freshness.

The AMS count reports only the length of the observed `print.ams.ams` array. The app does not infer tray identity, filament details, or the meaning of array positions. Job metadata, chamber temperature, a second nozzle, and a complete initial snapshot are not fabricated.

Each mapped field has its own observation time. After reconnect, retained values stay stale until each field is received again on the new session. A report that updates only one field does not refresh the others. Null values render as unavailable; old values are labeled stale.

The proof screen includes a deterministic synthetic telemetry source using the same JSON reducer. Its values are labeled `SIMULATED`, and stopping it leaves the last fixture readings marked stale.

## Verification record

- `:app:testDebugUnitTest :app:assembleDebug` passed on the Windows ARM64 development host after the implementation changes. The suite contains 25 tests covering existing camera endpoints, shared certificate identity rules, parsing and partial telemetry merges, null/malformed/unrelated reports, freshness across reconnect, and controlled HiveMQ TLS/CONNECT/SUBACK behavior.
- The controlled endpoint tests use synthetic certificates and local loopback sockets only. They are not printer credentials or captured printer data.
- The debug APK installed and launched on the Android TV API 34 ARM64 emulator (`sdk_google_atv64_arm64`) at 1280×720. The app resumed without a fatal exception in the inspected logcat. Runtime MQTT use and the simulator screen have not yet been confirmed during this session.
- The user confirmed that actual MQTT telemetry changed while the camera played in the Android TV API 34 ARM64 emulator on 2026-12-22. The user then stopped both channels. A later screen inspection showed disconnected state with the retained readings marked stale, as expected after disconnect. No physical TV was accessed.

## Remaining limitations

- Complete emulator reconnect and channel-isolation checks after live connectivity, including camera failure while MQTT remains active and MQTT failure while camera remains active.
- Initial snapshot completeness and exact incremental/null/array semantics remain unverified against the printer.
- Persistent credential storage, final dashboard design, physical-TV validation, long-duration testing, and printer controls remain out of scope for this implementation.

## Library references

- [HiveMQ MQTT Client](https://github.com/hivemq/hivemq-mqtt-client)
- [HiveMQ Android installation guide](https://hivemq.github.io/hivemq-mqtt-client/docs/installation/android/)
- [HiveMQ client configuration](https://hivemq.github.io/hivemq-mqtt-client/docs/client-configuration/)
- [HiveMQ MQTT Client 1.4.2 artifact](https://mvnrepository.com/artifact/com.hivemq/hivemq-mqtt-client/1.4.2)
- [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization)

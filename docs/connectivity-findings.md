# Bambu Lab X2D connectivity findings

**Status:** Credential-free TCP and validated TLS succeeded at the configured endpoint. The user reports that an MQTT connection also succeeded. Printer model, firmware, received telemetry and camera behavior remain unverified.

This document separates project targets and protocol hypotheses from results verified against an actual printer. A successful script start or synthetic test does not verify X2D connectivity.

## Test record

| Item | Finding |
| --- | --- |
| Printer model | Bambu Lab X2D is the project target; configured endpoint's model not independently confirmed |
| Firmware version | Not provided; not tested |
| Printer access mode | Not provided; not tested |
| Test computer | CPython 3.12.16 on Windows ARM64; `paho-mqtt` 2.2.0 and `python-vlc` 3.0.21203 installed in an ignored virtual environment. Native VLC was not installed/discoverable, so preview loading is unverified. |
| Local tooling checks | 11 synthetic unit tests passed; all four CLI help checks, Python compilation and dependency consistency check passed |
| MQTT connection test | User reports the connection succeeded; no sanitized output, topic/subscription result or payload was provided |
| Test date | 2026-12-19 credential-free network probe |
| Network | Configured private LAN address tested from the development machine |

## Endpoints and protocols

| Purpose | Current status | Candidate |
| --- | --- | --- |
| MQTT | TCP/TLS validated by credential-free probe; user reports an MQTT connection succeeded. Subscription and telemetry payload details were not provided | TLS/TCP `8883`, username `bblp`, report topic `device/{serial}/report` |
| Camera | TCP `322` refused; RTSP not attempted | RTSPS/TCP `322`, `/streaming/live/1`, username `bblp` |
| Authentication | User reports an MQTT connection succeeded; credential and access-mode details were not provided | Printer LAN access code |
| TLS certificate | Validated with the installed Bambu Studio CA file and configured serial as TLS name; system trust alone did not validate it | Explicit per-connection CA file with chain and hostname validation |
| Video transport | Not inspected on a printer | RTSP interleaved RTP over TCP is what the current diagnostic client requests |

### Credential-free live observations (2026-12-19)

The configured host and serial were probed without an access code. These results establish what answered at that network address; the printer model and firmware were not independently confirmed.

- TCP `8883` accepted a connection. With the system trust store alone, certificate validation failed with `unable to get local issuer certificate`.
- An inspection-only TLS handshake (no MQTT credentials or application data) exposed a certificate issued by `BBL Device CA N6-V2`. It had no subject alternative names and was valid from 2026-08-03 through 2036-07-31.
- Passing the installed Bambu Studio `resources\cert\printer.cer` as `--ca-file` validated the certificate chain and hostname on port `8883`. This file alone was sufficient for the observed endpoint; no downloaded intermediate or trust bypass was used. Because the leaf has no SAN, the tool used the configured serial as the TLS server name while TCP connected to the configured host. Successful hostname validation confirms the configured serial matches the certificate's common name.
- TCP `322` refused the connection, so no camera TLS or RTSP exchange was possible.
- MQTT authentication/subscription and camera authentication/streaming were not attempted. The config has no access code, and none was entered at the hidden runtime prompt.

### User-reported MQTT follow-up (2026-12-19)

The user reports that their MQTT connection test succeeded. This records a successful user-run connection, but the sanitized test output was not shared, so the exact authentication details, topic, subscription result, whether any reports arrived, and telemetry fields remain unverified here. The printer model and firmware are still not independently confirmed.

These observations are not proof that the endpoint is the intended X2D: the configured address responded with a Bambu-branded certificate, but printer model and firmware remain unverified. The tools accept a separate TLS server name (defaulting to the configured serial), preserving chain and hostname validation while connecting to the configured host. Do not copy the inspected leaf into a production trust store.

## Telemetry observations

No live telemetry payload from the configured endpoint has been shared or independently reviewed. Candidate labels the monitor searches for include printer state, job name, progress, remaining time, current/total layer, nozzle/bed/chamber temperature, AMS and filament details, and error/warning records. These are schema search hints only; no field is marked supported.

Snapshot versus incremental-report behavior is unverified. The MQTT tool subscribes to the candidate report topic and records each incoming JSON object, but does not publish a request or other printer command. A capture should be made during idle and printing, with the actual field paths, update cadence, reconnect behavior and any missing fields noted here after testing.

## Camera observations

The candidate endpoint, RTSPS protocol, authentication, certificate, codec, resolution, frame rate, startup latency and stream stability have not been tested against the printer. The diagnostic reports values advertised in SDP and measures time to the first interleaved RTP media packet. Some attributes may not be advertised; mark such values unknown unless measured by preview or another validated decoder.

## Limitations and application implications

- No behavior has been verified on an independently identified X2D. Keep the candidate MQTT and camera clients behind replaceable application interfaces until testing establishes compatibility.
- TCP reachability and a validated certificate chain/name were verified at the configured LAN address, but authenticated printer behavior and device identity are not verified. The tools default to certificate and hostname validation and support an explicit per-connection trust file. They do not use a trust-all mode or pin a raw fingerprint outside normal TLS validation.
- The MQTT tool subscribes to reports only. If the printer does not emit a complete initial state, a future read-only snapshot mechanism must be separately researched and authorized.
- The camera probe currently handles TCP-interleaved RTP. Other transports or endpoint paths need a separate diagnostic extension if observed.
- A [community report on X2D firmware `01.02.00.00`](https://github.com/ClusterM/open-bamboo-networking/issues/105) observed `rtsp_url` disabled and BRTC enabled on port `6000`; this was not tested on the configured printer and may be firmware-dependent. Treat the RTSPS candidate as especially uncertain until the target firmware and camera mode are identified.
- VLC preview requires the Python binding and a matching native VLC installation; preview opens another camera session.
- Live checks require the user to run the tools on a network that can reach the printer and provide its LAN details at runtime. No credentials or real captures belong in Git.

## Results to fill in after a live run

Record the firmware, printer access mode, host naming/certificate details, result for each port, authentication outcome, MQTT topic and sample sanitized payloads, telemetry cadence and reconnect observations, camera SDP and decoded stream characteristics, startup time, simultaneous-session behavior and any compatibility limitations. Update the roadmap only for claims directly verified on the target hardware.

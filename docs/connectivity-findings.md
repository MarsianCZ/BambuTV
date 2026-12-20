# Bambu Lab X2D connectivity findings

**Status:** Credential-free TCP and validated TLS, authenticated MQTT reports, and authenticated RTSPS delivery of H.264 media were verified at the configured endpoint. The printer model is not independently confirmed, firmware and access settings are user-reported, and decoded video playback remains unverified.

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
| Camera | Authenticated RTSPS `DESCRIBE`/`SETUP`/`PLAY` succeeded with Digest auth; H.264 RTP arrived over interleaved TCP; resolution and frame rate were not advertised in SDP. VLC 3.0.24 does not register an `rtsps` access module, so decoded playback remains untested | RTSPS/TCP `322`, `/streaming/live/1`, username `bblp` |
| Authentication | User reports LAN access requires a passcode; user-run MQTT monitor succeeded with the code entered at its hidden prompt | Printer LAN access code |
| TLS certificate | MQTT validates with the installed Bambu Studio root; camera validates with that root plus the observed N6-V2 intermediate; both use the configured serial as TLS name | Explicit per-connection CA file with chain and hostname validation |
| Video transport | H.264 media received in the printer's RTSP interleaved TCP session; preview decoding not tested | RTSP interleaved RTP over TCP |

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

The printing capture confirms the listed print state, progress, remaining-time, layer, nozzle/bed temperature, and AMS paths during an active print. The post-print capture confirms repeated `FINISH` reports with completed progress and zero remaining time. The concurrent capture adds a longer report sample and shows that one AMS reason path is optional across reports. Other candidate fields, including chamber temperature and error/warning records, remain unverified. These observations are not yet independently tied to an X2D.

Snapshot versus incremental-report behavior is still unverified. The MQTT tool does not request a full state snapshot, and the captures do not establish which message is complete initial state or how reports behave after reconnect. The `printing.jsonl` reports shared one observed nested shape, while the longer concurrent sample omitted one AMS reason path from some reports. The tool subscribes to reports only and sends no printer command.

## Camera observations

TCP reachability, the validated TLS chain/name, Digest authentication, and H.264 RTP delivery are confirmed on the candidate camera port using the local root plus N6-V2 intermediate bundle. The SDP omits resolution and frame rate. A 15-second stream sample delivered media in all three observation windows; a separate 600-second concurrent diagnostic was reported successful by the user. Decoded playback on the development machine or TV remains untested. The diagnostic reports values advertised in SDP and measures time to the first interleaved RTP media packet. Mark unadvertised properties unknown unless measured by preview or another validated decoder.

The [Home Assistant Bambu Lab setup guide](https://docs.page/greghesp/ha-bambulab/setup) explicitly states that **LAN Only Liveview** can be enabled independently of printer-wide LAN Only mode and that remote camera access through Bambu Handy and Bambu Studio remains available. This is a third-party report, not a result verified on the target X2D firmware `01.03.00.00`. Preserving remote Bambu Handy access is a project requirement; test local RTSPS with LAN Only Liveview enabled and printer-wide LAN Only mode disabled, including simultaneous access from Bambu Handy over mobile data.

## Limitations and application implications

- No behavior has been verified on an independently identified X2D. Keep the candidate MQTT and camera clients behind replaceable application interfaces until testing establishes compatibility.
- TCP reachability and a validated certificate chain/name were verified at the configured LAN address, and an authenticated MQTT report subscription succeeded. The endpoint's printer identity is still unconfirmed. The Python protocol clients use certificate-chain and hostname validation with an explicit per-connection trust file. The VLC preview uses a temporary GnuTLS trust directory for the configured CA bundle and retains VLC's default certificate and hostname checks; its URL hostname must resolve to the configured printer address.
- The MQTT tool subscribes to reports only. If the printer does not emit a complete initial state, a future read-only snapshot mechanism must be separately researched and authorized.
- The camera probe currently handles TCP-interleaved RTP. Other transports or endpoint paths need a separate diagnostic extension if observed.
- An [X2D community investigation](https://github.com/ClusterM/open-bamboo-networking/issues/105) on firmware `01.02.00.00` found that enabling the separate **LAN Only Liveview** setting exposed RTSPS on port `322` and produced 1920x1080 at 30 fps. The [Home Assistant Bambu Lab setup guide](https://docs.page/greghesp/ha-bambulab/setup) also says X2D requires this setting for local RTSP. The user reports that it is enabled on the target's firmware `01.03.00.00`; authenticated H.264 media has now been received at the configured endpoint, but endpoint identity and decoded playback remain unverified.
- VLC preview requires the Python binding and a matching native VLC installation; it opens another camera session. When the URL host differs from the certificate name, local DNS or a hosts entry must map the certificate name to the configured printer address so VLC can retain hostname validation.
- Live checks require the user to run the tools on a network that can reach the printer and provide its LAN details at runtime. No credentials or real captures belong in Git.

## Results to fill in after a live run

Record the firmware, printer access mode, host naming/certificate details, result for each port, authentication outcome, MQTT topic and sample sanitized payloads, telemetry cadence and reconnect observations, camera SDP and decoded stream characteristics, startup time, simultaneous-session behavior and any compatibility limitations. Update the roadmap only for claims directly verified on the target hardware.

# BambuTV connectivity tools

These Python diagnostics investigate direct, read-only LAN access to one Bambu Lab printer. The MQTT topic, RTSPS endpoint, ports, credentials and telemetry field names are hypotheses until a live test confirms them on the target printer and firmware. The tools do not send printer control commands or request a status refresh.

## Install

From the repository root in PowerShell, using `uv`:

```powershell
uv venv --python 3.12 .venv
.\.venv\Scripts\Activate.ps1
uv pip install --python .venv\Scripts\python.exe -r Tools\requirements.txt
```

Alternatively, with the Python launcher installed, create the environment with `py -3.12 -m venv .venv` and install with `python -m pip install -r Tools\requirements.txt`. Use Python 3.10 or later; the development validation here used CPython 3.12 on Windows ARM64. The Python packages are portable bindings. Paho MQTT uses Python's TLS implementation. For preview, install the matching native VLC release as well as `python-vlc`. VideoLAN provides a Windows ARM64 VLC installer; use a build matching the architecture of Python. The scripts can probe RTSP without VLC, but `--preview` requires both pieces.

## Printer prerequisites

- The computer and printer must be reachable on the same local network; check router isolation and firewall rules if TCP is blocked.
- Enable the printer's LAN access mode and obtain its serial number and LAN access code from the printer's own settings. The exact menu labels depend on firmware.
- Keep the access code available for the hidden runtime prompt. It is never accepted as a command-line option or in the JSON configuration file.
- The initial candidates are MQTT/TLS on `8883`, topic `device/{serial}/report`, username `bblp`, and RTSPS on `322` at `/streaming/live/1`. They have not yet been confirmed for the X2D.

An optional local JSON file can hold non-secret settings and is ignored by Git. For example, `Tools/printer.local.json`:

```json
{
  "host": "printer.local",
  "serial": "YOUR_PRINTER_SERIAL",
  "tls_server_name": "YOUR_PRINTER_SERIAL"
}
```

Credential-like config keys are rejected. CLI flags override config values. Pass `--config Tools\printer.local.json` to any script that supports the relevant fields.

## Secure device trust

TLS certificate and hostname validation stay enabled for MQTT and RTSPS. The system trust store is used by default. If validation fails, inspect the peer certificate without sending credentials or application data:

```powershell
python Tools\check_connection.py --host printer.local --inspect-untrusted-certificate --save-peer-cert Tools\printer-local.pem
```

The saved peer certificate is a leaf certificate, not necessarily a CA. Do not use it as a CA file by itself. Bambu Studio installs its CA file under `resources\cert\printer.cer` in its installation directory. The observed printer leaf was issued by `BBL Device CA N6-V2`, but this CA file alone successfully validated the certificate chain and name at the configured endpoint on port `8883`; a separate intermediate download was not needed for that test. This is a verified result for the configured endpoint, whose printer model and firmware have not been independently confirmed.

The printer certificate has no subject alternative name; its common name is the printer serial. The tools therefore use `serial` as the TLS server name by default while still connecting TCP to `host`. You can override this with `tls_server_name`. Keep the credential-free `check_connection.py` check passing before running MQTT. Do not disable TLS validation or trust a raw fingerprint by itself.

For the configured X2D, the installed `printer.cer` root alone validates MQTT on port `8883`, but the camera service on port `322` sends only the leaf certificate. An inspection-only handshake on `8883` supplied the missing `BBL Device CA N6-V2` intermediate; it was verified against the installed `BBL CA2 RSA` root. A temporary root-plus-intermediate bundle is available as the Git-ignored `Tools/captures/camera-ca-bundle.pem` for local camera diagnostics:

```powershell
.\.venv\Scripts\python.exe Tools\camera_test.py --config Tools\printer.local.json --ca-file Tools\captures\camera-ca-bundle.pem --duration 60
```

The bundle is specific to the configured endpoint and remains local. Do not trust the printer leaf certificate as a permanent CA or disable TLS validation. If the bundle is missing, obtain and verify the issuing intermediate before probing the camera. For VLC preview, the tool supplies this CA bundle through a temporary GnuTLS trust directory and leaves VLC's normal certificate and hostname checks enabled. If the printer's certificate name differs from its LAN address, configure local DNS or a hosts entry so the certificate name resolves to the same LAN address; libVLC uses the URL host for both connection and TLS hostname validation.

The optional plaintext `rtsp` mode refuses to send the access code unless `--allow-plaintext-credentials` is explicitly supplied. Prefer RTSPS.

## Usage

Check TCP reachability and validated TLS certificates:

```powershell
$bambuCa = Join-Path $env:ProgramFiles 'Bambu Studio\resources\cert\printer.cer'
python Tools\check_connection.py --config Tools\printer.local.json --ca-file $bambuCa
python Tools\check_connection.py --host 192.0.2.10 --ports 8883,322 --tls-ports 8883,322 --timeout 4
```

Subscribe to telemetry; Ctrl+C stops the default continuous run:

```powershell
$bambuCa = Join-Path $env:ProgramFiles 'Bambu Studio\resources\cert\printer.cer'
python Tools\mqtt_monitor.py --config Tools\printer.local.json --ca-file $bambuCa
python Tools\mqtt_monitor.py --host printer.local --serial YOUR_PRINTER_SERIAL --raw --duration 60
python Tools\mqtt_monitor.py --host printer.local --serial YOUR_PRINTER_SERIAL --capture Tools\captures\capture.jsonl
```

The human-readable mode prints candidate field labels and all observed JSON leaf paths. It compares each message's path set with prior reports to flag subset-like updates or newly seen fields, but does not claim that any message is a complete snapshot. These labels help find the X2D's actual schema; a label match does not establish that the field has stable semantics. Paho restores the subscription after reconnect, with bounded reconnect delay. The monitor subscribes only to reports. It does not publish a request for a full snapshot, so the first values available depend on the printer's broker behavior.

Probe and observe the camera; default observation is 30 seconds:

```powershell
python Tools\camera_test.py --host printer.local --duration 60
python Tools\camera_test.py --host printer.local --preview --duration 60
python Tools\camera_test.py --host printer.local --preview --capture-frame Tools\captures\frame.jpg
.\.venv\Scripts\python.exe Tools\camera_test.py --config Tools\printer.local.json --ca-file Tools\captures\camera-ca-bundle.pem --preview --duration 60
```

The camera probe validates TLS, performs RTSP `DESCRIBE`, `SETUP` and `PLAY`, skips complete interleaved frames received before an RTSP status line, and reads interleaved RTP over TCP. It reports SDP-advertised codec/resolution/frame rate and first-packet startup once per session, then prints packet counts in five-second windows. Some cameras do not advertise every video property in SDP; VLC may report the rendered frame size when preview is enabled. For preview, the probe closes its preflight RTSP session before libVLC opens its own read-only session and explicitly requests RTP over RTSP/TCP. The CA bundle is passed to the libVLC instance through a temporary GnuTLS trust directory and removed when preview closes. The probe also requires the certificate name to resolve to the configured LAN address because libVLC uses the URL host for both connection and hostname validation. The probe currently requires RTSP-over-TCP and reports when the endpoint only supports another transport.

Test telemetry and camera at the same time:

```powershell
python Tools\concurrent_test.py --host printer.local --serial YOUR_PRINTER_SERIAL --duration 600
.\.venv\Scripts\python.exe Tools\concurrent_test.py --config Tools\printer.local.json --ca-file Tools\captures\camera-ca-bundle.pem --duration 1800 --capture Tools\captures\concurrent.jsonl
```

MQTT and camera connections reconnect independently. Output records each connection's interruptions and retries so you can compare telemetry continuity during a camera outage. Long-running stability still needs a live test on the target printer.

## Output and captures

- `check_connection.py` distinguishes TCP reachability from a certificate-validated TLS handshake and reports the certificate fingerprint and names.
- `mqtt_monitor.py` timestamps each report, lists observed fields, and flags that snapshot completeness is not inferred. JSONL captures redact credential-like keys, credential strings in URLs, the known access code and the real serial in the topic.
- `camera_test.py` reports authentication challenge type, negotiated TCP interleaving, SDP properties, packet arrival, stream startup and reconnect errors. Credential-bearing URLs are never constructed or printed.
- Captures and local certificates are stored only at the path you choose; the standard capture/output directories and certificate extensions are Git-ignored. Review a capture before sharing it because non-secret print metadata may still be sensitive.

## Troubleshooting

- **Timeout/refused:** confirm LAN access is enabled, IP is current, the devices can reach each other and the router is not isolating Wi-Fi clients.
- **Certificate verify failed:** inspect the presented certificate and use an explicitly trusted CA file with `--ca-file`. Check the certificate name against `--serial` or `--tls-server-name`.
- **MQTT authentication rejected:** recheck the serial, LAN access code and printer access mode. The guessed topic and `bblp` username may not match the X2D firmware.
- **No telemetry after subscribing:** reports may be incremental or only emitted while state changes. The monitor does not issue command topics or request a snapshot. Observe a real print and record what arrives.
- **Camera 401:** the access code may be wrong, or the camera may use different authentication. The diagnostic reports the observed RTSP challenge scheme.
- **No SDP details:** some endpoints omit codec dimensions or frame rate. Try `--preview` to let VLC expose decoded video size, and record unknown properties rather than guessing.
- **VLC unavailable:** check that the native VLC ARM64 build matches the Python process architecture and that libVLC is discoverable. Protocol probing works without VLC.
- **VLC does not recognize RTSPS:** if the log says no access module matched `rtsps`, that VLC build cannot open this TLS URL. Use a decoder build with RTSPS support. Keep the `rtsps` scheme; changing it to plaintext `rtsp` would expose the access code.
- **Invalid RTSP response:** the camera probe skips complete leading interleaved frames before parsing an RTSP status line. If the response is still invalid, it prints a short redacted status-line preview. Share that diagnostic line without adding the access code or raw traffic captures.

## Test

Synthetic tests need no printer or network:

```powershell
python -m unittest discover -s Tools\tests -v
```

CLI help can be checked with `python Tools\<script>.py --help`. Hardware-dependent claims belong in `docs/connectivity-findings.md` only after a real run.

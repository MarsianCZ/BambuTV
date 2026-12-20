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

Planning and technical feasibility phase. Python connectivity diagnostic tools are available in [Tools](Tools/README.md); no Android application code has been implemented. Authenticated MQTT reports and H.264 camera media delivery over validated RTSPS were verified at the configured LAN endpoint. Its printer model and complete telemetry behavior remain unverified, and decoded video playback has not been tested.

## License

[MIT](LICENSE). BambuTV is an independent project and is not an official Bambu Lab application.

# BambuTV — agent instructions

## Project context

BambuTV is an independent native Google TV / Android TV application for monitoring Bambu Lab 3D printers. The initial target is a Bambu Lab X2D and a TCL 55C8L on the same local network. The development host runs Windows on ARM64.

## Project documentation

Read the relevant documentation before making implementation or architectural changes:

- [README.md](README.md) — project overview, initial scope and current status.
- [Application design and roadmap](docs/design.md) — requirements, TV user experience, proposed architecture, connectivity hypotheses, milestones and open decisions.
- [LICENSE](LICENSE) — MIT license.

Follow the current design and roadmap unless the user requests a change. The design is a living proposal, not proof of protocol compatibility. Update relevant documentation when requirements, verified findings, architectural decisions or milestone status change. Clearly distinguish verified facts from assumptions and planned work.

## Development principles

- Keep the initial MVP focused on read-only monitoring of one printer. Do not introduce cloud services, a separate server or printer controls without an explicit decision to expand scope.
- Prefer native Kotlin and Jetpack Compose for TV. Follow the proposed separation of printer contracts, Bambu-specific integration, simulation and presentation. Keep dependencies and abstractions proportional to the current milestone.
- Keep device-specific JSON, MQTT and video implementation details out of the UI. Model capabilities, missing data and connection state explicitly; never display fabricated telemetry as real data.
- Keep telemetry and video lifecycles independent. Handle partial updates, disconnects, stale data and reconnects deliberately.
- Design for TV viewing distance and D-pad navigation, including visible focus, Select and Back behavior. Do not require touch or mouse input.
- Support development with a deterministic simulator and test fixtures rather than requiring a physical printer for routine UI and automated tests.
- Choose libraries and protocol implementations based on verified X2D and Android TV compatibility. Avoid hard-coding unverified assumptions about firmware or device capabilities.

## Security and device interaction

- Protect access codes and credentials with Keystore-backed encryption. Never store real credentials in source code, version control, test fixtures or logs, including credential-bearing URLs.
- Keep TLS certificate validation enabled; implement an appropriate device trust strategy rather than a global trust-all workaround.
- Use sanitized captures and synthetic data for repeatable tests. Never send printer data to external services without explicit authorization.
- Treat live printer operations as read-only by default. Ask for explicit approval before sending commands that change printer settings, affect a print job or otherwise control physical hardware. Use the simulator for command testing whenever possible.

## Working in the repository

- Inspect the current files and Git status before modifying code. Preserve unrelated user changes; do not revert or overwrite them.
- Keep changes focused, readable and consistent with existing conventions. Use English for code identifiers, comments and project documentation unless the user requests otherwise.
- Prefer the project's Gradle wrapper once available. Account for Windows on ARM64 in development scripts, tooling and native dependencies.
- Do not add machine-specific paths, credentials, generated builds or local SDK configuration to version control.
- Add or update tests for behavioral changes. Run relevant available tests and build checks; use the emulator for TV navigation and layout checks. Verify hardware-dependent claims on the actual X2D and TV before marking them complete.
- Do not claim that a build, test or device check passed unless it was actually run. Report unverified behavior, failed checks and remaining limitations.
- Do not commit, push or modify repository history unless the user requests it.

## Before finishing a task

1. Review the diff for unintended changes and exposed secrets.
2. Verify applicable tests or document why they could not be run.
3. Keep the relevant documentation and roadmap in sync with completed work.
4. Summarize what changed, verification results and any outstanding decisions or limitations.

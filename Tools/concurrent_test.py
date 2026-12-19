"""Run independent MQTT and RTSPS diagnostics concurrently."""

from __future__ import annotations

import argparse
import sys
import threading
import time

from camera_test import run_camera
from common.cli import add_config_argument, apply_config_defaults, prompt_access_code
from common.security import redact_text
from mqtt_monitor import run_monitor


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    add_config_argument(parser)
    parser.add_argument("--host", help="Printer hostname or IP address.")
    parser.add_argument("--serial", help="Printer serial number for the report topic.")
    parser.add_argument("--tls-server-name", help="TLS certificate name to validate (defaults to --serial, then --host).")
    parser.add_argument("--mqtt-port", type=int, default=8883)
    parser.add_argument("--camera-port", type=int, default=322)
    parser.add_argument("--camera-path", default="/streaming/live/1")
    parser.add_argument("--camera-scheme", choices=("rtsps", "rtsp"), default="rtsps")
    parser.add_argument("--duration", type=float, default=300.0, help="Concurrent observation duration in seconds.")
    parser.add_argument("--timeout", type=float, default=5.0)
    parser.add_argument("--ca-file", help="Explicit CA/certificate file for validated TLS connections.")
    parser.add_argument("--capture", help="Append sanitized MQTT telemetry JSONL locally.")
    parser.add_argument("--raw", action="store_true", help="Print compact JSON telemetry.")
    parser.add_argument("--allow-plaintext-credentials", action="store_true", help="Permit credentials over unencrypted RTSP if selected.")
    apply_config_defaults(parser, {"host", "serial", "tls_server_name", "mqtt_port", "camera_port", "camera_path", "camera_scheme", "duration", "timeout", "ca_file", "capture", "raw"})
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not args.host or not args.serial:
        parser.error("--host and --serial are required (or set them in --config).")
    if "@" in args.host or "://" in args.host or any(char.isspace() for char in args.host):
        parser.error("--host must be a hostname or IP address, not a URL.")
    if any(char in args.serial for char in "/+#"):
        parser.error("--serial must be one topic path component without MQTT wildcards.")
    if not args.camera_path.startswith("/") or "@" in args.camera_path or any(ord(char) < 32 or char.isspace() for char in args.camera_path):
        parser.error("--camera-path must be absolute and contain no user information, whitespace or control characters.")
    if not 1 <= args.mqtt_port <= 65535 or not 1 <= args.camera_port <= 65535 or args.timeout <= 0 or args.duration <= 0:
        parser.error("Ports and timeout must be valid; duration must be positive.")
    password = prompt_access_code()
    tls_server_name = args.tls_server_name or args.serial
    stop = threading.Event()
    errors: dict[str, str] = {}

    def telemetry_worker() -> None:
        try:
            connected = run_monitor(
                args.host, args.serial, password, args.mqtt_port, args.timeout, args.ca_file,
                args.raw, args.capture, args.duration, stop, tls_server_name,
            )
            if not connected:
                errors["MQTT"] = "No successful broker connection was observed."
        except Exception as exc:
            errors["MQTT"] = redact_text(str(exc), (password,))
            print(f"MQTT worker failed independently: {errors['MQTT']}", flush=True)

    def camera_worker() -> None:
        try:
            connected = run_camera(
                args.host, password, args.camera_port, args.camera_path, args.camera_scheme,
                args.timeout, args.ca_file, args.duration, args.allow_plaintext_credentials, stop,
                tls_server_name=tls_server_name,
            )
            if not connected:
                errors["Camera"] = "No successful RTSP session was observed."
        except Exception as exc:
            errors["Camera"] = redact_text(str(exc), (password,))
            print(f"Camera worker failed independently: {errors['Camera']}", flush=True)

    workers = [
        threading.Thread(target=telemetry_worker, name="mqtt-monitor", daemon=True),
        threading.Thread(target=camera_worker, name="camera-monitor", daemon=True),
    ]
    started = time.monotonic()
    print(f"Starting independent MQTT/TLS and {args.camera_scheme.upper()} sessions for {args.duration:g}s.")
    for worker in workers:
        worker.start()
    try:
        while time.monotonic() - started < args.duration:
            time.sleep(min(0.5, max(0, args.duration - (time.monotonic() - started))))
    except KeyboardInterrupt:
        print("\nStopping both diagnostics.")
    finally:
        stop.set()
        for worker in workers:
            worker.join(timeout=args.timeout + 3)
    print("Concurrent observation finished. MQTT and camera errors are reported separately.")
    return 1 if errors else 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ValueError as exc:
        print(f"Configuration error: {exc}", file=sys.stderr)
        raise SystemExit(2)

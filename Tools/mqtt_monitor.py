"""Subscribe to read-only printer report telemetry over MQTT/TLS."""

from __future__ import annotations

import argparse
import json
import sys
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from common.cli import add_config_argument, apply_config_defaults, prompt_access_code
from common.security import safe_topic, sanitized_json, sanitize_value, redact_text
from common.telemetry import ReportTracker, parse_payload, summary_lines
from common.tls import make_tls_context


def _client_module() -> Any:
    try:
        import paho.mqtt.client as mqtt
    except ImportError:
        raise RuntimeError("paho-mqtt is missing. Install Tools/requirements.txt in the active virtual environment.") from None
    return mqtt


def run_monitor(
    host: str,
    serial: str,
    password: str,
    port: int = 8883,
    timeout: float = 5.0,
    ca_file: str | None = None,
    raw: bool = False,
    capture: str | None = None,
    duration: float = 0,
    stop_event: threading.Event | None = None,
    tls_server_name: str | None = None,
) -> bool:
    mqtt = _client_module()
    external_stop = stop_event or threading.Event()
    connected = threading.Event()
    capture_lock = threading.Lock()
    tracker = ReportTracker()
    capture_handle = None
    if capture:
        capture_path = Path(capture)
        capture_path.parent.mkdir(parents=True, exist_ok=True)
        capture_handle = capture_path.open("a", encoding="utf-8")

    topic = f"device/{serial}/report"
    class TLSNameClient(mqtt.Client):
        """Keep TCP destination and certificate name separate for serial-issued device certs."""

        def _ssl_wrap_socket(self, tcp_sock: Any) -> Any:
            if not tls_server_name or tls_server_name == self._host:
                return super()._ssl_wrap_socket(tcp_sock)
            context = self._ssl_context
            if context is None:
                raise ValueError("MQTT TLS context is not configured.")
            wrapped = context.wrap_socket(
                tcp_sock,
                server_hostname=tls_server_name,
                do_handshake_on_connect=False,
            )
            wrapped.settimeout(self.connect_timeout)
            wrapped.do_handshake()
            return wrapped

    client = TLSNameClient(mqtt.CallbackAPIVersion.VERSION2, client_id="bambutv-connectivity-poc")
    client.username_pw_set("bblp", password)
    client.tls_set_context(make_tls_context(ca_file))
    client.connect_timeout = timeout
    client.reconnect_delay_set(min_delay=1, max_delay=30)

    def on_connect(client: Any, userdata: Any, flags: Any, reason_code: Any, properties: Any) -> None:
        if getattr(reason_code, "is_failure", False):
            print(f"MQTT connection rejected: {reason_code}", flush=True)
            return
        connected.set()
        print(f"MQTT connected; subscribing to {safe_topic(topic, serial)}", flush=True)
        result, _mid = client.subscribe(topic, qos=0)
        if result != mqtt.MQTT_ERR_SUCCESS:
            print(f"MQTT subscribe request failed with code {result}.", flush=True)

    def on_disconnect(client: Any, userdata: Any, disconnect_flags: Any, reason_code: Any, properties: Any) -> None:
        connected.clear()
        if not external_stop.is_set():
            print(f"MQTT disconnected ({reason_code}); automatic reconnect is enabled.", flush=True)

    def on_message(client: Any, userdata: Any, message: Any) -> None:
        received = datetime.now(timezone.utc).isoformat(timespec="seconds")
        safe = safe_topic(message.topic, serial)
        try:
            data = parse_payload(message.payload)
            shape = tracker.observe(data)
            if raw:
                print(f"[{received}] {safe} report shape: {shape}; {sanitized_json(data, (password, serial))}", flush=True)
            else:
                print(f"\n[{received}] {safe}", flush=True)
                print(f"  Report shape: {shape}", flush=True)
                for line in summary_lines(sanitize_value(data, (password, serial))):
                    print(line, flush=True)
        except (json.JSONDecodeError, UnicodeError):
            text = message.payload.decode("utf-8", errors="replace")
            print(f"[{received}] {safe} non-JSON payload: {redact_text(text, (password,))}", flush=True)
            data = {"unparsed_payload": text}
        if capture_handle:
            entry = {"received_at": received, "topic": safe, "payload": data}
            line = sanitized_json(entry, (password, serial))
            with capture_lock:
                capture_handle.write(line + "\n")
                capture_handle.flush()

    client.on_connect = on_connect
    client.on_disconnect = on_disconnect
    client.on_message = on_message
    try:
        print(f"Connecting to {host}:{port} with validated TLS. No full-state request or printer command is sent.", flush=True)
        client.connect_async(host, port, keepalive=60)
        client.loop_start()
        started = time.monotonic()
        while not external_stop.is_set() and (duration <= 0 or time.monotonic() - started < duration):
            external_stop.wait(0.25)
        if not connected.is_set():
            print("MQTT did not reach a connected state during this run.", flush=True)
        return connected.is_set()
    finally:
        if stop_event is None:
            external_stop.set()
        try:
            client.disconnect()
            client.loop_stop()
        except Exception:
            pass
        if capture_handle:
            capture_handle.close()


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    add_config_argument(parser)
    parser.add_argument("--host", help="Printer hostname or IP address.")
    parser.add_argument("--serial", help="Printer serial number used in device/{serial}/report.")
    parser.add_argument("--tls-server-name", help="TLS certificate name to validate (defaults to --serial, then --host).")
    parser.add_argument("--port", type=int, default=8883)
    parser.add_argument("--timeout", type=float, default=5.0, help="MQTT connection timeout in seconds.")
    parser.add_argument("--ca-file", help="Explicit CA/certificate file for validated TLS trust.")
    parser.add_argument("--raw", action="store_true", help="Print compact JSON instead of field summaries.")
    parser.add_argument("--capture", help="Append sanitized JSONL telemetry to a local capture file.")
    parser.add_argument("--duration", type=float, default=0, help="Stop after seconds; default 0 runs until Ctrl+C.")
    apply_config_defaults(parser, {"host", "serial", "tls_server_name", "port", "timeout", "ca_file", "raw", "capture", "duration"})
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
    if args.port < 1 or args.port > 65535 or args.timeout <= 0 or args.duration < 0:
        parser.error("Port and timeout values must be valid; duration cannot be negative.")
    password = prompt_access_code()
    try:
        run_monitor(
            args.host, args.serial, password, args.port, args.timeout, args.ca_file,
            args.raw, args.capture, args.duration,
            tls_server_name=args.tls_server_name or args.serial,
        )
    except KeyboardInterrupt:
        print("\nStopped.")
    except Exception as exc:
        print("MQTT monitor stopped: " + redact_text(str(exc), (password,)), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ValueError as exc:
        print(f"Configuration error: {exc}", file=sys.stderr)
        raise SystemExit(2)

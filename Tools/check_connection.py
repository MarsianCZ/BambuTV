"""Check TCP reachability and validated TLS certificates for candidate ports."""

from __future__ import annotations

import argparse
import socket
import ssl
import sys
import time
from pathlib import Path

from common.cli import add_config_argument, apply_config_defaults
from common.security import redact_text
from common.tls import certificate_summary, inspect_untrusted_certificate, make_tls_context, print_certificate


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    add_config_argument(parser)
    parser.add_argument("--host", help="Printer hostname or IP address.")
    parser.add_argument("--serial", help="Optional printer serial; used as TLS server name if --tls-server-name is omitted.")
    parser.add_argument("--tls-server-name", help="TLS certificate name to validate (defaults to --serial, then --host).")
    parser.add_argument("--ports", default="8883,322", help="Comma-separated TCP ports (default: 8883,322).")
    parser.add_argument("--tls-ports", default="8883,322", help="Ports to probe with TLS (default: 8883,322).")
    parser.add_argument("--timeout", type=float, default=3.0, help="Timeout per connect or TLS handshake in seconds.")
    parser.add_argument("--ca-file", help="Explicit CA/certificate file to trust for validated TLS connections.")
    parser.add_argument("--inspect-untrusted-certificate", action="store_true", help="After TLS validation fails, inspect the peer certificate without sending credentials or application data.")
    parser.add_argument("--save-peer-cert", help="Save an inspection-only PEM certificate (requires --inspect-untrusted-certificate).")
    apply_config_defaults(parser, {"host", "serial", "tls_server_name", "ports", "tls_ports", "timeout", "ca_file"})
    return parser


def probe(host: str, port: int, timeout: float, tls: bool, ca_file: str | None, tls_server_name: str | None = None) -> bool:
    label = "TCP/TLS" if tls else "TCP"
    print(f"{host}:{port} {label}: ", end="", flush=True)
    started = time.monotonic()
    try:
        with socket.create_connection((host, port), timeout=timeout) as raw:
            if tls:
                print("TCP reachable; testing validated TLS ...", flush=True)
                with make_tls_context(ca_file).wrap_socket(raw, server_hostname=tls_server_name or host) as wrapped:
                    print(f"connected and certificate validated ({time.monotonic() - started:.2f}s)")
                    print_certificate(certificate_summary(wrapped))
            else:
                print(f"reachable ({time.monotonic() - started:.2f}s)")
        return True
    except ssl.SSLCertVerificationError as exc:
        print("TLS certificate validation failed.")
        print("  " + redact_text(str(exc)))
        if not ca_file:
            print("  If this is the expected printer, inspect its certificate and configure an explicit --ca-file trust anchor.")
        return False
    except (OSError, ssl.SSLError) as exc:
        print(redact_text(f"failed: {exc}"))
        return False


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not args.host:
        parser.error("--host is required (or set it in --config).")
    if "@" in args.host or "://" in args.host or any(char.isspace() for char in args.host):
        parser.error("--host must be a hostname or IP address, not a URL.")
    if args.timeout <= 0:
        parser.error("--timeout must be positive.")
    if args.save_peer_cert and not args.inspect_untrusted_certificate:
        parser.error("--save-peer-cert requires --inspect-untrusted-certificate.")
    if args.save_peer_cert and Path(args.save_peer_cert).exists():
        parser.error("--save-peer-cert will not overwrite an existing file; choose a new path.")
    try:
        ports = {int(value.strip()) for value in args.ports.split(",")}
        tls_ports = {int(value.strip()) for value in args.tls_ports.split(",")}
        if not ports or any(port < 1 or port > 65535 for port in ports | tls_ports):
            raise ValueError
    except ValueError:
        parser.error("--ports and --tls-ports must contain valid comma-separated TCP ports.")

    okay = True
    for port in sorted(ports):
        tls_server_name = args.tls_server_name or args.serial or args.host
        if not probe(args.host, port, args.timeout, port in tls_ports, args.ca_file, tls_server_name):
            okay = False
            if args.inspect_untrusted_certificate and port in tls_ports and not args.ca_file:
                try:
                    result = inspect_untrusted_certificate(args.host, port, args.timeout)
                    print(f"  Inspection-only peer SHA-256: {result['sha256']}")
                    print("  To trust it, verify this fingerprint independently, then save the PEM certificate and pass --ca-file.")
                    if args.save_peer_cert:
                        Path(args.save_peer_cert).write_text(result["pem"], encoding="ascii")
                        print(f"  Wrote inspection-only certificate to {args.save_peer_cert}. It is not trusted until passed explicitly with --ca-file.")
                except (OSError, ssl.SSLError) as exc:
                    print("  Certificate inspection failed: " + redact_text(str(exc)))
    return 0 if okay else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ValueError as exc:
        print(f"Configuration error: {exc}", file=sys.stderr)
        raise SystemExit(2)

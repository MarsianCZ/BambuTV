"""TLS context construction and certificate summaries."""

from __future__ import annotations

import hashlib
import socket
import ssl
from pathlib import Path
from typing import Any


def make_tls_context(ca_file: str | Path | None = None) -> ssl.SSLContext:
    context = ssl.create_default_context(cafile=str(ca_file) if ca_file else None)
    context.check_hostname = True
    context.hostname_checks_common_name = True
    context.verify_mode = ssl.CERT_REQUIRED
    return context


def certificate_summary(sock: ssl.SSLSocket) -> dict[str, Any]:
    der = sock.getpeercert(binary_form=True)
    cert = sock.getpeercert()
    subject = ", ".join("/".join(f"{key}={value}" for key, value in part) for part in cert.get("subject", ()))
    issuer = ", ".join("/".join(f"{key}={value}" for key, value in part) for part in cert.get("issuer", ()))
    return {
        "sha256": hashlib.sha256(der).hexdigest(),
        "subject": subject or "(not provided)",
        "issuer": issuer or "(not provided)",
        "not_before": cert.get("notBefore", "(not provided)"),
        "not_after": cert.get("notAfter", "(not provided)"),
        "subject_alt_names": ", ".join(f"{kind}:{name}" for kind, name in cert.get("subjectAltName", ())) or "(not provided)",
    }


def print_certificate(summary: dict[str, Any]) -> None:
    print("TLS certificate (validated):")
    for key, value in summary.items():
        print(f"  {key}: {value}")


def inspect_untrusted_certificate(host: str, port: int, timeout: float) -> dict[str, str]:
    """Inspect only a peer certificate; never send credentials or application data."""
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    with socket.create_connection((host, port), timeout=timeout) as raw:
        with context.wrap_socket(raw, server_hostname=host) as wrapped:
            der = wrapped.getpeercert(binary_form=True)
    return {"sha256": hashlib.sha256(der).hexdigest(), "pem": ssl.DER_cert_to_PEM_cert(der)}

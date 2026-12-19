"""Shared command-line and credential helpers."""

from __future__ import annotations

import argparse
import getpass
import json
import re
from pathlib import Path
from typing import Iterable


_SECRET_KEY = re.compile(r"password|passwd|access.?code|credential|secret|token", re.I)
_NON_SECRET_CONFIG_KEYS = {
    "host", "serial", "port", "ports", "tls_ports", "mqtt_port", "camera_port",
    "camera_path", "camera_scheme", "scheme", "path", "timeout", "duration",
    "ca_file", "tls_server_name", "raw", "capture", "preview", "capture_frame", "allow_plaintext_credentials",
}


def add_config_argument(parser: argparse.ArgumentParser) -> None:
    parser.add_argument(
        "--config",
        type=Path,
        help="Optional JSON file for non-secret connection settings.",
    )


def apply_config_defaults(parser: argparse.ArgumentParser, allowed: Iterable[str], argv: list[str] | None = None) -> None:
    """Load only explicitly allowed, non-secret JSON settings as CLI defaults."""
    known, _ = parser.parse_known_args(argv)
    if not known.config:
        return
    try:
        config = json.loads(known.config.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError(f"Cannot read configuration file: {exc}") from None
    if not isinstance(config, dict):
        raise ValueError("Configuration must be a JSON object.")
    allowed_keys = set(allowed)
    forbidden = [key for key in config if _SECRET_KEY.search(str(key))]
    unknown = [key for key in config if key not in _NON_SECRET_CONFIG_KEYS]
    if forbidden:
        raise ValueError("Configuration contains a credential field. Remove secrets and use the secure prompt.")
    if unknown:
        raise ValueError("Configuration contains unsupported setting(s): " + ", ".join(map(str, unknown)))
    # A shared printer config can contain settings used by other scripts; each
    # command applies only the fields it understands.
    parser.set_defaults(**{key: value for key, value in config.items() if key in allowed_keys})


def prompt_access_code() -> str:
    """Prompt without echoing the printer LAN access code."""
    return getpass.getpass("Printer LAN access code: ")

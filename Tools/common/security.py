"""Secret-safe output and capture helpers."""

from __future__ import annotations

import json
import re
from typing import Any


_SENSITIVE_KEY = re.compile(r"password|passwd|access.?code|credential|secret|token", re.I)
_URL_USERINFO = re.compile(r"(?P<scheme>[a-z][a-z0-9+.-]*://)[^/@\s]+@", re.I)


def redact_text(value: str, secrets: tuple[str, ...] = ()) -> str:
    result = value
    for secret in secrets:
        if secret:
            result = result.replace(secret, "[REDACTED]")
    return _URL_USERINFO.sub(r"\g<scheme>[REDACTED]@", result)


def sanitize_value(value: Any, secrets: tuple[str, ...] = ()) -> Any:
    """Redact secret-like fields recursively and sanitize all string values."""
    if isinstance(value, dict):
        clean: dict[str, Any] = {}
        for key, item in value.items():
            if _SENSITIVE_KEY.search(str(key)):
                clean[str(key)] = "[REDACTED]"
            else:
                clean[str(key)] = sanitize_value(item, secrets)
        return clean
    if isinstance(value, list):
        return [sanitize_value(item, secrets) for item in value]
    if isinstance(value, str):
        return redact_text(value, secrets)
    if value is None or isinstance(value, (bool, int, float)):
        return value
    return redact_text(str(value), secrets)


def sanitized_json(value: Any, secrets: tuple[str, ...] = ()) -> str:
    return json.dumps(sanitize_value(value, secrets), ensure_ascii=False, separators=(",", ":"))


def safe_topic(topic: str, serial: str | None = None) -> str:
    if serial:
        topic = topic.replace(serial, "[SERIAL]")
    return topic

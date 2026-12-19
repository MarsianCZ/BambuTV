"""Defensive JSON telemetry inspection and human-readable summaries."""

from __future__ import annotations

import json
from typing import Any, Iterator


def parse_payload(payload: bytes | str) -> Any:
    text = payload.decode("utf-8", errors="replace") if isinstance(payload, bytes) else payload
    return json.loads(text)


def flatten(value: Any, prefix: str = "") -> Iterator[tuple[str, Any]]:
    if isinstance(value, dict):
        for key, item in value.items():
            path = f"{prefix}.{key}" if prefix else str(key)
            yield from flatten(item, path)
    elif isinstance(value, list):
        for index, item in enumerate(value):
            yield from flatten(item, f"{prefix}[{index}]")
    else:
        yield prefix or "$", value


class ReportTracker:
    """Describe path changes between reports without claiming snapshot completeness."""

    def __init__(self) -> None:
        self.previous: set[str] | None = None
        self.seen: set[str] = set()

    def observe(self, value: Any) -> str:
        paths = {path for path, _item in flatten(value)}
        if self.previous is None:
            description = "first observed report; snapshot status unknown"
        else:
            new_paths = paths - self.seen
            missing = self.seen - paths
            if not new_paths and missing:
                description = f"incremental-looking subset of prior paths ({len(paths)} present, {len(missing)} omitted); completeness unknown"
            elif new_paths:
                description = f"contains {len(new_paths)} newly observed path(s); snapshot status unknown"
            elif paths == self.previous:
                description = "same path set as previous report; snapshot status unknown"
            else:
                description = f"path set changed ({len(missing)} prior path(s) omitted); snapshot status unknown"
        self.previous = paths
        self.seen.update(paths)
        return description


_LABELS = {
    "gcode_state": "Printer state",
    "mc_percent": "Print progress (%)",
    "mc_remaining_time": "Remaining print time (min)",
    "layer_num": "Current layer",
    "total_layer_num": "Total layers",
    "nozzle_temper": "Nozzle temperature (°C)",
    "nozzle_temper2": "Second nozzle temperature (°C)",
    "bed_temper": "Bed temperature (°C)",
    "chamber_temper": "Chamber temperature (°C)",
    "subtask_name": "Print job name",
    "task_name": "Print job name",
    "ams": "AMS / filament data",
    "ams_status": "AMS status",
    "hms": "Errors / warnings (HMS)",
    "err": "Error data",
}


def summary_lines(value: Any) -> list[str]:
    leaves = list(flatten(value))
    lines = [f"Report fields: {len(leaves)} leaf value(s). Snapshot completeness is not inferred."]
    for path, item in leaves:
        key = path.rsplit(".", 1)[-1].split("[", 1)[0]
        label = _LABELS.get(key)
        if label:
            lines.append(f"  {label}: {item!r}")
    lines.append("Observed fields:")
    for path, item in leaves:
        lines.append(f"  {path} = {item!r}")
    return lines

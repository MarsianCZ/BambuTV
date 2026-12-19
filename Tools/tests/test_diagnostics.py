from __future__ import annotations

import ssl
import tempfile
import unittest
from pathlib import Path

from Tools.common.cli import add_config_argument, apply_config_defaults
from Tools.common.rtsp import _digest_response, describe_sdp
from Tools.common.security import safe_topic, sanitize_value, sanitized_json
from Tools.common.telemetry import ReportTracker, parse_payload, summary_lines
from Tools.common.tls import make_tls_context


class SanitizationTests(unittest.TestCase):
    def test_removes_secret_fields_and_redacts_values_and_urls(self) -> None:
        value = {
            "print": {"state": "RUNNING", "access_code": "12345678"},
            "notes": "camera at rtsps://bblp:12345678@printer.local:322/stream",
            "password": "hidden",
        }
        result = sanitized_json(value, ("12345678",))
        self.assertNotIn("12345678", result)
        self.assertNotIn("hidden", result)
        self.assertIn("[REDACTED]", result)
        self.assertIn("rtsps://[REDACTED]@printer.local", result)

    def test_recursive_sanitization_and_topic_serial_redaction(self) -> None:
        self.assertEqual(sanitize_value({"nested": [{"token": "abc", "ok": 1}]}), {"nested": [{"token": "[REDACTED]", "ok": 1}]})
        self.assertEqual(safe_topic("device/01PABC/report", "01PABC"), "device/[SERIAL]/report")

    def test_config_refuses_secrets(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            config_path = Path(directory) / "local.json"
            config_path.write_text('{"host":"printer.local","access_code":"secret"}', encoding="utf-8")
            import argparse
            parser = argparse.ArgumentParser()
            add_config_argument(parser)
            parser.add_argument("--host")
            with self.assertRaisesRegex(ValueError, "credential field"):
                apply_config_defaults(parser, {"host"}, ["--config", str(config_path)])

    def test_shared_config_ignores_settings_for_other_scripts(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            config_path = Path(directory) / "local.json"
            config_path.write_text('{"host":"printer.local","serial":"synthetic-serial"}', encoding="utf-8")
            import argparse
            parser = argparse.ArgumentParser()
            add_config_argument(parser)
            parser.add_argument("--host")
            apply_config_defaults(parser, {"host"}, ["--config", str(config_path)])
            self.assertEqual(parser.parse_args(["--config", str(config_path)]).host, "printer.local")


class TelemetryTests(unittest.TestCase):
    def test_parses_and_summarizes_synthetic_partial_report(self) -> None:
        data = parse_payload(b'{"print":{"gcode_state":"RUNNING","mc_percent":42,"layer_num":10,"nozzle_temper":219.5}}')
        lines = summary_lines(data)
        joined = "\n".join(lines)
        self.assertIn("Snapshot completeness is not inferred", joined)
        self.assertIn("Printer state: 'RUNNING'", joined)
        self.assertIn("print.layer_num = 10", joined)

    def test_tracker_labels_subset_without_asserting_full_snapshot(self) -> None:
        tracker = ReportTracker()
        first = tracker.observe({"print": {"state": "RUNNING", "percent": 20}})
        second = tracker.observe({"print": {"percent": 21}})
        self.assertIn("snapshot status unknown", first)
        self.assertIn("incremental-looking subset", second)
        self.assertIn("completeness unknown", second)


class RTSPTests(unittest.TestCase):
    def test_sdp_reports_advertised_camera_details(self) -> None:
        sdp = """v=0
m=video 0 RTP/AVP 96
a=rtpmap:96 H264/90000
a=framesize:96 1920-1080
a=framerate:25
a=control:trackID=0
"""
        result = describe_sdp(sdp)
        self.assertEqual(result["codecs_advertised"], ["H264"])
        self.assertEqual(result["resolutions_advertised"], ["1920x1080"])
        self.assertEqual(result["frame_rates_advertised"], ["25"])

    def test_digest_header_does_not_contain_password(self) -> None:
        auth = _digest_response(
            "DESCRIBE", "rtsps://printer.local:322/streaming/live/1", "bblp", "private-code",
            'Digest realm="printer", nonce="nonce-value", qop="auth"', 1,
        )
        self.assertIsNotNone(auth)
        self.assertNotIn("private-code", auth or "")
        self.assertIn("response=", auth or "")

    def test_refuses_track_uri_tls_downgrade_and_foreign_host(self) -> None:
        from Tools.common.rtsp import RTSPClient
        client = RTSPClient("printer.local", 322, "/stream", "bblp", "private-code")
        with self.assertRaisesRegex(ConnectionError, "TLS downgrade"):
            client._video_track_uri("rtsp://printer.local:322/stream/", "m=video 0 RTP/AVP 96\na=control:trackID=0")
        with self.assertRaisesRegex(ConnectionError, "different host"):
            client._video_track_uri("rtsps://other.local:322/stream/", "m=video 0 RTP/AVP 96\na=control:trackID=0")

    def test_tls_server_name_is_separate_from_tcp_host(self) -> None:
        from Tools.common.rtsp import RTSPClient
        client = RTSPClient("printer.local", 322, "/stream", "bblp", "synthetic", tls_server_name="synthetic-serial")
        self.assertEqual(client.host, "printer.local")
        self.assertEqual(client.tls_server_name, "synthetic-serial")


class TLSTests(unittest.TestCase):
    def test_default_tls_context_validates_certificate_and_hostname(self) -> None:
        context = make_tls_context()
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
        self.assertTrue(context.check_hostname)
        self.assertTrue(context.hostname_checks_common_name)


if __name__ == "__main__":
    unittest.main()

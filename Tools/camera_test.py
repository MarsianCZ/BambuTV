"""Probe and monitor a read-only RTSP/RTSPS camera stream."""

from __future__ import annotations

import argparse
import ssl
import socket
import sys
import tempfile
import threading
import time
from pathlib import Path
from typing import Any

from common.cli import add_config_argument, apply_config_defaults, prompt_access_code
from common.rtsp import RTSPClient, describe_sdp
from common.security import redact_text
from common.tls import certificate_summary, print_certificate


class PreviewUnavailableError(RuntimeError):
    """The optional VLC preview cannot be initialized or completed."""


def _resolved_addresses(host: str) -> set[str]:
    try:
        return {result[4][0] for result in socket.getaddrinfo(host, None, type=socket.SOCK_STREAM)}
    except OSError:
        return set()


class VLCPreview:
    """Optional in-process libVLC preview; credentials are passed through its API."""

    def __init__(
        self,
        host: str,
        port: int,
        path: str,
        scheme: str,
        username: str,
        password: str,
        ca_file: str | None = None,
    ) -> None:
        self._trust_directory: tempfile.TemporaryDirectory | None = None
        self.instance = None
        self.player = None
        self.media = None
        try:
            import vlc
        except ImportError:
            raise RuntimeError("python-vlc is missing. Install Tools/requirements.txt and the native VLC ARM64 player.") from None
        except OSError:
            raise PreviewUnavailableError("libVLC could not be loaded. Install a native VLC build matching Python's architecture.") from None
        try:
            self.vlc = vlc
            instance_options = ["--quiet", "--no-video-title-show"]
            if ca_file:
                # libVLC 3.0 accepts trusted certificates from a directory.
                # Keep the trust material temporary and limit it to this instance.
                self._trust_directory = tempfile.TemporaryDirectory(prefix="bambutv-vlc-trust-")
                trust_file = Path(self._trust_directory.name) / "trusted-ca-bundle.pem"
                ca_bytes = Path(ca_file).read_bytes()
                if b"-----BEGIN CERTIFICATE-----" not in ca_bytes:
                    ca_bytes = ssl.DER_cert_to_PEM_cert(ca_bytes).encode("ascii")
                trust_file.write_bytes(ca_bytes)
                instance_options.extend((
                    f"--gnutls-dir-trust={self._trust_directory.name}",
                    "--no-gnutls-system-trust",
                ))
            self.instance = vlc.Instance(*instance_options)
            if self.instance is None:
                if self._trust_directory:
                    raise PreviewUnavailableError("libVLC could not initialize with the temporary GnuTLS trust directory. Check that this VLC build includes GnuTLS TLS support.")
                raise PreviewUnavailableError("libVLC could not be initialized. Check that the native VLC installation matches Python's architecture.")
            self.player = self.instance.media_player_new()
            self.media = self.instance.media_new_location(f"{scheme}://{host}:{port}{path}")
            # Set the actual values in libVLC's in-process API; never put them in a child process command line or URL.
            self.media.add_option(f":rtsp-user={username}")
            self.media.add_option(f":rtsp-pwd={password}")
            # The printer's verified stream uses RTP interleaved over RTSP/TCP.
            self.media.add_option(":rtsp-tcp")
            self.player.set_media(self.media)
            self.started_at = time.monotonic()
        except Exception:
            self.close()
            raise

    def start(self, timeout: float = 15.0) -> float | None:
        if self.player.play() == -1:
            raise RuntimeError("libVLC rejected the playback start request.")
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            state = self.player.get_state()
            if state == self.vlc.State.Playing:
                return round(time.monotonic() - self.started_at, 3)
            if state in (self.vlc.State.Error, self.vlc.State.Ended):
                raise RuntimeError(f"libVLC entered {self._state_name(state)} during preview startup.")
            time.sleep(0.1)
        raise RuntimeError(f"libVLC did not reach Playing before the preview timeout (state: {self._state_name()}).")

    def wait_until(self, deadline: float, stopped: threading.Event) -> None:
        while not stopped.is_set() and time.monotonic() < deadline:
            state = self.player.get_state()
            if state in (self.vlc.State.Error, self.vlc.State.Ended):
                raise RuntimeError(f"libVLC preview stopped in {self._state_name(state)} state.")
            stopped.wait(min(0.25, max(0, deadline - time.monotonic())))

    def _state_name(self, state: Any | None = None) -> str:
        current = self.player.get_state() if state is None else state
        for name in ("NothingSpecial", "Opening", "Buffering", "Playing", "Paused", "Stopped", "Ended", "Error"):
            if current == getattr(self.vlc.State, name):
                return name
        return str(current)

    def video_size(self) -> str:
        try:
            width, height = self.player.video_get_size(0)
            return f"{width}x{height}" if width and height else "not reported by libVLC"
        except Exception:
            return "not reported by libVLC"

    def capture(self, path: str) -> None:
        destination = Path(path)
        destination.parent.mkdir(parents=True, exist_ok=True)
        result = self.player.video_take_snapshot(0, str(destination), 0, 0)
        if result != 0:
            raise RuntimeError("libVLC could not capture a frame. Wait for video to render or try another frame path.")

    def close(self) -> None:
        try:
            if self.player:
                self.player.stop()
                self.player.release()
            if self.media:
                self.media.release()
            if self.instance:
                self.instance.release()
        except Exception:
            pass
        finally:
            if self._trust_directory:
                self._trust_directory.cleanup()
                self._trust_directory = None


def run_camera(
    host: str,
    password: str,
    port: int = 322,
    path: str = "/streaming/live/1",
    scheme: str = "rtsps",
    timeout: float = 5.0,
    ca_file: str | None = None,
    duration: float = 30.0,
    allow_plaintext_credentials: bool = False,
    stop_event: threading.Event | None = None,
    preview: bool = False,
    capture_frame: str | None = None,
    tls_server_name: str | None = None,
) -> bool:
    stopped = stop_event or threading.Event()
    end = time.monotonic() + duration
    attempt = 0
    ever_started = False
    preview_failed = False
    while not stopped.is_set() and time.monotonic() < end:
        attempt += 1
        camera: RTSPClient | None = None
        viewer: VLCPreview | None = None
        try:
            camera = RTSPClient(
                host, port, path, "bblp", password, timeout,
                scheme=scheme, ca_file=ca_file,
                allow_plaintext_credentials=allow_plaintext_credentials,
                tls_server_name=tls_server_name,
            )
            connect_started = time.monotonic()
            camera.connect()
            print(f"Camera transport connected ({time.monotonic() - connect_started:.2f}s); protocol: {scheme.upper()} over TCP.", flush=True)
            if scheme == "rtsps":
                assert hasattr(camera.sock, "getpeercert")
                print_certificate(certificate_summary(camera.sock))
            sdp, session = camera.start_stream()
            ever_started = True
            auth_kind = camera.auth_challenge.split(" ", 1)[0] if camera.auth_challenge else "no challenge observed"
            safe_status = redact_text(session["status"], (password,))
            print(f"RTSP session started; authentication: {auth_kind}; status: {safe_status}; transport: {session['transport']}.", flush=True)
            for key, value in describe_sdp(sdp).items():
                print(f"  {key.replace('_', ' ')}: {value}", flush=True)

            if preview:
                preview_host = host
                if scheme == "rtsps" and tls_server_name and tls_server_name != host:
                    host_addresses = _resolved_addresses(host)
                    name_addresses = _resolved_addresses(tls_server_name)
                    if not host_addresses or name_addresses != host_addresses:
                        raise PreviewUnavailableError(
                            "VLC needs the certificate name to resolve to the configured printer address. "
                            "Add a local DNS or hosts entry for the printer name, then retry."
                        )
                    preview_host = tls_server_name
                # The Python preflight session has already verified RTSP setup.
                # Release it before VLC opens its own session to avoid competing
                # with the preview for a camera that permits only one session.
                camera.close()
                camera = None
                viewer = VLCPreview(preview_host, port, path, scheme, "bblp", password, ca_file)
                try:
                    elapsed = viewer.start()
                except Exception as exc:
                    detail = redact_text(str(exc), (password, host, tls_server_name or "", "bblp"))
                    raise PreviewUnavailableError(f"libVLC preview startup failed: {detail}") from None
                print(f"VLC preview started in {elapsed}s; video size: {viewer.video_size()}.", flush=True)
                if capture_frame:
                    try:
                        viewer.capture(capture_frame)
                    except Exception:
                        raise PreviewUnavailableError("libVLC could not save a rendered frame.") from None
                    print(f"Saved one local frame to {capture_frame}.", flush=True)
                try:
                    viewer.wait_until(end, stopped)
                except Exception as exc:
                    detail = redact_text(str(exc), (password, host, tls_server_name or "", "bblp"))
                    raise PreviewUnavailableError(f"libVLC preview ended unexpectedly: {detail}") from None
                break

            stream_seconds = max(0.1, min(5.0, end - time.monotonic()))
            first_media_sample = True
            while not stopped.is_set() and time.monotonic() < end:
                stats = camera.read_media(stream_seconds)
                if stats["packets"]:
                    message = f"Camera media: {stats['packets']} interleaved RTP packets, {stats['media_bytes']} bytes"
                    if first_media_sample and stats["startup_seconds"] is not None:
                        message += f"; first-packet startup {stats['startup_seconds']}s"
                    print(message + ".", flush=True)
                    first_media_sample = False
                else:
                    raise ConnectionError("Camera session returned no interleaved RTP packets during the observation window.")
                stream_seconds = max(0.1, min(5.0, end - time.monotonic()))
        except Exception as exc:
            print(f"Camera attempt {attempt} failed: {redact_text(str(exc), (password,))}", flush=True)
            if isinstance(exc, PreviewUnavailableError):
                preview_failed = True
                break
            if stopped.is_set() or time.monotonic() >= end:
                break
            delay = min(30.0, float(2 ** min(attempt - 1, 5)))
            remaining = end - time.monotonic()
            if remaining <= 0:
                break
            print(f"Retrying camera independently in {min(delay, remaining):.0f}s.", flush=True)
            stopped.wait(min(delay, remaining))
        finally:
            if viewer:
                viewer.close()
            if camera:
                camera.close()
    return ever_started and not preview_failed


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    add_config_argument(parser)
    parser.add_argument("--host", help="Printer hostname or IP address.")
    parser.add_argument("--serial", help="Optional printer serial; used as TLS server name if --tls-server-name is omitted.")
    parser.add_argument("--tls-server-name", help="TLS certificate name to validate (defaults to --serial, then --host).")
    parser.add_argument("--scheme", choices=("rtsps", "rtsp"), default="rtsps", help="Candidate stream protocol (default: rtsps).")
    parser.add_argument("--port", type=int, default=322)
    parser.add_argument("--path", default="/streaming/live/1")
    parser.add_argument("--timeout", type=float, default=5.0)
    parser.add_argument("--duration", type=float, default=30.0, help="Stream observation duration in seconds.")
    parser.add_argument("--ca-file", help="Explicit CA/certificate file for validated RTSPS trust.")
    parser.add_argument("--allow-plaintext-credentials", action="store_true", help="Explicitly permit credentials over unencrypted RTSP when --scheme rtsp is selected.")
    parser.add_argument("--preview", action="store_true", help="Open an optional live preview using native VLC/libVLC.")
    parser.add_argument("--capture-frame", help="Save one frame locally; requires --preview.")
    apply_config_defaults(parser, {"host", "serial", "tls_server_name", "scheme", "port", "path", "timeout", "duration", "ca_file"})
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not args.host:
        parser.error("--host is required (or set it in --config).")
    if "@" in args.host or "://" in args.host or any(char.isspace() for char in args.host):
        parser.error("--host must be a hostname or IP address, not a URL.")
    if not args.path.startswith("/") or "@" in args.path or any(ord(char) < 32 or char.isspace() for char in args.path):
        parser.error("--path must be an absolute RTSP path without user information, whitespace or control characters.")
    if args.port < 1 or args.port > 65535 or args.timeout <= 0 or args.duration <= 0:
        parser.error("Port and timeout must be valid; duration must be positive.")
    if args.capture_frame and not args.preview:
        parser.error("--capture-frame requires --preview.")
    password = prompt_access_code()
    try:
        connected = run_camera(
            args.host, password, args.port, args.path, args.scheme, args.timeout,
            args.ca_file, args.duration, args.allow_plaintext_credentials,
            preview=args.preview, capture_frame=args.capture_frame,
            tls_server_name=args.tls_server_name or args.serial,
        )
        if not connected:
            return 1
    except KeyboardInterrupt:
        print("\nStopped.")
    except Exception as exc:
        print("Camera diagnostic stopped: " + redact_text(str(exc), (password,)), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ValueError as exc:
        print(f"Configuration error: {exc}", file=sys.stderr)
        raise SystemExit(2)

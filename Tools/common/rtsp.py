"""Minimal read-only RTSP/RTSPS-over-TCP probe for camera discovery."""

from __future__ import annotations

import base64
import hashlib
import re
import socket
import ssl
import time
from dataclasses import dataclass
from urllib.parse import urljoin, urlsplit, urlunsplit

from .security import redact_text
from .tls import make_tls_context


@dataclass
class RTSPResponse:
    status: int
    reason: str
    headers: dict[str, str]
    body: bytes


def _parse_auth_parameters(value: str) -> tuple[str, dict[str, str]]:
    scheme, _, tail = value.partition(" ")
    params: dict[str, str] = {}
    for match in re.finditer(r'([A-Za-z][A-Za-z0-9_-]*)\s*=\s*(?:"([^"]*)"|([^,\s]+))', tail):
        params[match.group(1).lower()] = match.group(2) if match.group(2) is not None else match.group(3)
    return scheme.lower(), params


def _digest_response(method: str, uri: str, username: str, password: str, challenge: str, count: int) -> str | None:
    scheme, params = _parse_auth_parameters(challenge)
    if scheme != "digest" or not all(key in params for key in ("realm", "nonce")):
        return None
    if params.get("algorithm", "MD5").upper() != "MD5":
        return None
    qops = params.get("qop", "").split(",")
    qop = "auth" if "auth" in [item.strip().lower() for item in qops] else ""
    if params.get("qop") and not qop:
        return None
    def md5(text: str) -> str:
        return hashlib.md5(text.encode("utf-8"), usedforsecurity=False).hexdigest()

    ha1 = md5(f"{username}:{params['realm']}:{password}")
    ha2 = md5(f"{method}:{uri}")
    nc = f"{count:08x}"
    cnonce = hashlib.sha256(f"{time.time_ns()}:{uri}".encode()).hexdigest()[:16]
    response = md5(f"{ha1}:{params['nonce']}:{nc}:{cnonce}:{qop}:{ha2}") if qop else md5(f"{ha1}:{params['nonce']}:{ha2}")
    fields = [f'username="{username}"', f'realm="{params["realm"]}"', f'nonce="{params["nonce"]}"', f'uri="{uri}"', f'response="{response}"']
    if params.get("opaque"):
        fields.append(f'opaque="{params["opaque"]}"')
    if params.get("algorithm"):
        fields.append(f'algorithm={params["algorithm"]}')
    if qop:
        fields.extend((f"qop={qop}", f"nc={nc}", f'cnonce="{cnonce}"'))
    return "Digest " + ", ".join(fields)


class RTSPClient:
    def __init__(
        self,
        host: str,
        port: int,
        path: str,
        username: str,
        password: str,
        timeout: float = 5.0,
        scheme: str = "rtsps",
        ca_file: str | None = None,
        allow_plaintext_credentials: bool = False,
        tls_server_name: str | None = None,
    ) -> None:
        self.host = host
        self.port = port
        self.path = path if path.startswith("/") else "/" + path
        if any(ord(char) < 32 or char.isspace() for char in self.path):
            raise ValueError("RTSP path cannot contain whitespace or control characters.")
        self.username = username
        self.password = password
        self.timeout = timeout
        self.scheme = scheme
        self.ca_file = ca_file
        self.allow_plaintext_credentials = allow_plaintext_credentials
        self.tls_server_name = tls_server_name or host
        self.sock: socket.socket | ssl.SSLSocket | None = None
        self.buffer = bytearray()
        self.cseq = 0
        self.session = ""
        self.auth_challenge = ""
        self.auth_count = 0
        uri_host = f"[{host}]" if ":" in host and not host.startswith("[") else host
        self.uri = f"{scheme}://{uri_host}:{port}{self.path}"
        self.track_uri = ""
        self.sdp = ""
        self._closed = False
        self.play_started: float | None = None
        self.rtp_channel = 0

    def connect(self) -> None:
        if self.scheme == "rtsp" and self.password and not self.allow_plaintext_credentials:
            raise RuntimeError("Refusing to send credentials over unencrypted RTSP. Use RTSPS or explicitly pass --allow-plaintext-credentials.")
        raw = socket.create_connection((self.host, self.port), timeout=self.timeout)
        raw.settimeout(self.timeout)
        if self.scheme == "rtsps":
            self.sock = make_tls_context(self.ca_file).wrap_socket(raw, server_hostname=self.tls_server_name)
        else:
            self.sock = raw

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        if self.sock:
            try:
                if self.session:
                    self._request("TEARDOWN", self.uri, extra={"Session": self.session}, allow_auth_retry=False)
            except Exception:
                pass
            try:
                self.sock.close()
            except OSError:
                pass

    def __enter__(self) -> "RTSPClient":
        self.connect()
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def _read_response(self) -> RTSPResponse:
        assert self.sock is not None
        while True:
            # Some printer responses begin with an already-interleaved RTP
            # packet before the RTSP status line. Consume complete `$` frames
            # first so their payload cannot be mistaken for response headers.
            if self.buffer.startswith(b"$"):
                while len(self.buffer) < 4:
                    chunk = self.sock.recv(4096)
                    if not chunk:
                        raise ConnectionError("Camera closed during an interleaved RTSP frame.")
                    self.buffer.extend(chunk)
                frame_size = 4 + int.from_bytes(self.buffer[2:4], "big")
                while len(self.buffer) < frame_size:
                    chunk = self.sock.recv(4096)
                    if not chunk:
                        raise ConnectionError("Camera closed during an interleaved RTSP frame.")
                    self.buffer.extend(chunk)
                del self.buffer[:frame_size]
                continue
            if b"\r\n\r\n" in self.buffer:
                break
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ConnectionError("Camera closed the RTSP connection.")
            self.buffer.extend(chunk)
        split_at = self.buffer.index(b"\r\n\r\n") + 4
        header_bytes = bytes(self.buffer[:split_at])
        header_text = header_bytes.decode("iso-8859-1", errors="replace")
        lines = header_text.split("\r\n")
        match = re.match(r"RTSP/\d\.\d\s+(\d{3})(?:\s+(.*))?", lines[0])
        if not match:
            preview = "".join(char if char.isprintable() else "?" for char in lines[0])[:96]
            preview = redact_text(preview, (self.password, self.host, self.tls_server_name, self.username))
            raise ConnectionError(f"Camera returned an invalid RTSP response status line: {preview!r}.")
        headers: dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                key, value = line.split(":", 1)
                headers[key.strip().lower()] = value.strip()
        length = int(headers.get("content-length", "0") or 0)
        total = split_at + length
        while len(self.buffer) < total:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ConnectionError("Camera closed the RTSP connection before the response body completed.")
            self.buffer.extend(chunk)
        body = bytes(self.buffer[split_at:total])
        del self.buffer[:total]
        return RTSPResponse(int(match.group(1)), match.group(2) or "", headers, body)

    def _request(
        self,
        method: str,
        uri: str,
        extra: dict[str, str] | None = None,
        allow_auth_retry: bool = True,
    ) -> RTSPResponse:
        assert self.sock is not None
        self.cseq += 1
        headers = {"CSeq": str(self.cseq), "User-Agent": "BambuTV-connectivity-poc/0.1"}
        if method == "DESCRIBE":
            headers["Accept"] = "application/sdp"
        if extra:
            headers.update(extra)
        authorization = ""
        if self.auth_challenge:
            self.auth_count += 1
            auth = _digest_response(method, uri, self.username, self.password, self.auth_challenge, self.auth_count)
            if auth:
                authorization = auth
            else:
                scheme, _ = _parse_auth_parameters(self.auth_challenge)
                if scheme == "basic":
                    token = base64.b64encode(f"{self.username}:{self.password}".encode()).decode("ascii")
                    authorization = f"Basic {token}"
                else:
                    raise PermissionError(f"Unsupported camera authentication challenge: {scheme}")
            headers["Authorization"] = authorization
        wire = f"{method} {uri} RTSP/1.0\r\n" + "".join(f"{key}: {value}\r\n" for key, value in headers.items()) + "\r\n"
        self.sock.sendall(wire.encode("ascii"))
        response = self._read_response()
        if response.status == 401 and allow_auth_retry:
            challenge = response.headers.get("www-authenticate", "")
            if not challenge:
                raise PermissionError("Camera rejected access and supplied no supported authentication challenge.")
            self.auth_challenge = challenge
            return self._request(method, uri, extra, allow_auth_retry=False)
        if response.status >= 400:
            detail = f"{response.status} {response.reason}".strip()
            if response.status == 401:
                raise PermissionError("Camera authentication failed (RTSP 401). Check the LAN access code.")
            raise ConnectionError(f"Camera RTSP request failed: {detail}.")
        return response

    def start_stream(self) -> tuple[str, dict[str, str]]:
        describe = self._request("DESCRIBE", self.uri)
        self.sdp = describe.body.decode("utf-8", errors="replace")
        base_uri = describe.headers.get("content-base") or describe.headers.get("content-location") or self.uri
        self.track_uri = self._video_track_uri(base_uri, self.sdp)
        setup = self._request("SETUP", self.track_uri, {"Transport": "RTP/AVP/TCP;unicast;interleaved=0-1"})
        transport = setup.headers.get("transport", "")
        channels = re.search(r"interleaved\s*=\s*(\d+)-(\d+)", transport, flags=re.I)
        if not channels:
            raise ConnectionError("Camera did not accept interleaved RTP over TCP; this diagnostic currently requires TCP transport.")
        self.rtp_channel = int(channels.group(1))
        self.session = setup.headers.get("session", "").split(";", 1)[0]
        if not self.session or any(ord(char) < 33 or ord(char) > 126 for char in self.session):
            raise ConnectionError("Camera SETUP response did not include a session identifier.")
        play = self._request("PLAY", self.uri, {"Session": self.session, "Range": "npt=0.000-"})
        self.play_started = time.monotonic()
        return self.sdp, {"status": f"{play.status} {play.reason}", "transport": transport, "session": "established"}

    def _video_track_uri(self, base_uri: str, sdp: str) -> str:
        parsed_base = urlsplit(base_uri)
        expected = urlsplit(self.uri)
        if parsed_base.scheme and parsed_base.scheme.lower() != self.scheme:
            raise ConnectionError("Camera advertised a track URI using a different protocol; refusing a possible TLS downgrade.")
        if parsed_base.hostname and parsed_base.hostname.lower() != self.host.lower():
            raise ConnectionError("Camera advertised a track on a different host; refusing to send authentication there.")
        if parsed_base.port and parsed_base.port != self.port:
            raise ConnectionError("Camera advertised a track on a different port; refusing to send authentication there.")
        sections = re.split(r"(?=^m=)", sdp, flags=re.M)
        for section in sections:
            if not section.startswith("m=video"):
                continue
            control = re.search(r"^a=control:(.+)$", section, flags=re.M)
            if not control:
                candidate = base_uri
            elif control.group(1).strip() == "*":
                candidate = base_uri
            else:
                control_value = control.group(1).strip()
                relative_base = base_uri if base_uri.endswith("/") else base_uri + "/"
                candidate = urljoin(relative_base, control_value)
            parsed = urlsplit(candidate)
            if parsed.scheme and parsed.scheme.lower() != self.scheme:
                raise ConnectionError("Camera advertised a media track using a different protocol; refusing a possible TLS downgrade.")
            if parsed.hostname and parsed.hostname.lower() != self.host.lower():
                raise ConnectionError("Camera advertised a media track on a different host; refusing to send authentication there.")
            if parsed.port and parsed.port != self.port:
                raise ConnectionError("Camera advertised a media track on a different port; refusing to send authentication there.")
            if parsed.username or parsed.password:
                raise ConnectionError("Camera advertised a credential-bearing media URI; refusing it.")
            path = parsed.path or expected.path
            return urlunsplit((self.scheme, expected.netloc, path, parsed.query, ""))
        raise ConnectionError("Camera SDP did not advertise a video media track.")

    def read_media(self, duration: float) -> dict[str, float | int | None]:
        """Count interleaved packets for duration; no video bytes are written to disk."""
        assert self.sock is not None
        self.sock.settimeout(0.5)
        end = time.monotonic() + duration
        started = self.play_started or time.monotonic()
        first_packet: float | None = None
        media_bytes = 0
        packets = 0
        while time.monotonic() < end:
            try:
                chunk = self.sock.recv(65536)
            except (TimeoutError, socket.timeout):
                continue
            if not chunk:
                raise ConnectionError("Camera stream ended unexpectedly.")
            self.buffer.extend(chunk)
            while len(self.buffer) >= 4:
                try:
                    start = self.buffer.index(b"$")
                except ValueError:
                    self.buffer.clear()
                    break
                if start:
                    del self.buffer[:start]
                packet_length = int.from_bytes(self.buffer[2:4], "big")
                total = 4 + packet_length
                if len(self.buffer) < total:
                    break
                channel = self.buffer[1]
                if channel == self.rtp_channel:
                    packets += 1
                    media_bytes += packet_length
                    if first_packet is None:
                        first_packet = time.monotonic()
                del self.buffer[:total]
        return {
            "packets": packets,
            "media_bytes": media_bytes,
            "startup_seconds": round(first_packet - started, 3) if first_packet is not None else None,
        }


def describe_sdp(sdp: str) -> dict[str, list[str] | str]:
    codecs = sorted(set(re.findall(r"^a=rtpmap:\d+\s+([^/\r\n]+)", sdp, flags=re.M | re.I)))
    resolutions = sorted(set(re.findall(r"^a=framesize:\d+\s+(\d+)-?(\d+)", sdp, flags=re.M)))
    resolutions_text = [f"{width}x{height}" for width, height in resolutions]
    frame_rates = sorted(set(re.findall(r"^a=framerate:([^\r\n]+)", sdp, flags=re.M | re.I)))
    return {
        "codecs_advertised": codecs or "not advertised in SDP",
        "resolutions_advertised": resolutions_text or "not advertised in SDP",
        "frame_rates_advertised": frame_rates or "not advertised in SDP",
    }

"""``plugin.hermes-android.image``: a picture a dashboard names (cover art), fetched for the phone.

The phone never loads a URL a model wrote: that would tell any server the user's address and let a
reply track them. The plugin fetches it instead, and carefully, since Hermes runs next to services
the open internet must not reach (the gateway itself among them):

- https only, the default port, no credentials in the URL;
- every address the host resolves to must be public, and the connection goes to the address that
  was checked, so a DNS answer can't change in between;
- redirects are followed at most three times, each checked the same way;
- at most 1.5 MB, and the bytes must be a PNG, JPEG, GIF or WebP image.

Fetched images are kept under ``$HERMES_HOME/hermes-android/images`` (at most 300) and returned as
base64.
"""
from __future__ import annotations

import base64
import contextlib
import hashlib
import http.client
import ipaddress
import os
import socket
import ssl
import time
from urllib.parse import urljoin, urlsplit

MAX_BYTES = 1_500_000
MAX_REDIRECTS = 3
MAX_STORED = 300
TIMEOUT_S = 10

_KINDS = (
    (b"\x89PNG\r\n\x1a\n", "image/png"),
    (b"\xff\xd8\xff", "image/jpeg"),
    (b"GIF87a", "image/gif"),
    (b"GIF89a", "image/gif"),
)


def sniff(data: bytes) -> str | None:
    """The image type of ``data`` from its first bytes, or None if it isn't one we show."""
    for magic, mime in _KINDS:
        if data.startswith(magic):
            return mime
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return None


def check_url(url: str) -> tuple[str, str]:
    """(host, path) of a URL the fetcher may open, or ValueError."""
    if not isinstance(url, str) or len(url) > 2048:
        raise ValueError("not a URL")
    parts = urlsplit(url)
    if parts.scheme != "https" or not parts.hostname:
        raise ValueError("only https URLs")
    if parts.username or parts.password:
        raise ValueError("no credentials in the URL")
    if parts.port not in (None, 443):
        raise ValueError("only the default https port")
    path = parts.path or "/"
    if parts.query:
        path += "?" + parts.query
    return parts.hostname, path


def public_address(host: str, resolve=socket.getaddrinfo) -> str:
    """An address of ``host`` to connect to, if every address it has is public; else ValueError."""
    with contextlib.suppress(ValueError):
        ipaddress.ip_address(host)
        raise ValueError("a host name, not an address")
    infos = resolve(host, 443, type=socket.SOCK_STREAM)
    addresses = {info[4][0] for info in infos}
    if not addresses:
        raise ValueError("the host doesn't resolve")
    for a in addresses:
        ip = ipaddress.ip_address(a.split("%")[0])
        if not ip.is_global or ip.is_multicast:
            raise ValueError("the host isn't on the public internet")
    return sorted(addresses)[0]


class _PinnedConnection(http.client.HTTPSConnection):
    """HTTPS to an address already checked, with the certificate checked against the host name."""

    def __init__(self, host: str, address: str):
        super().__init__(host, 443, timeout=TIMEOUT_S, context=ssl.create_default_context())
        self._address = address

    def connect(self):
        sock = socket.create_connection((self._address, 443), self.timeout)
        self.sock = self._context.wrap_socket(sock, server_hostname=self.host)


def get(url: str, accept: str, max_bytes: int, resolve=socket.getaddrinfo, connect=_PinnedConnection) -> bytes:
    """Up to ``max_bytes`` + 1 bytes of ``url``, checked as above at every hop, or ValueError saying why
    not. The caller tells a whole answer from one cut short by its length."""
    for _ in range(MAX_REDIRECTS + 1):
        host, path = check_url(url)
        conn = connect(host, public_address(host, resolve))
        try:
            conn.request("GET", path, headers={"Accept": accept, "User-Agent": "hermes-android-images"})
            resp = conn.getresponse()
            if resp.status in (301, 302, 303, 307, 308):
                location = resp.getheader("Location")
                if not location:
                    raise ValueError("a redirect with nowhere to go")
                url = urljoin(url, location)
                continue
            if resp.status != 200:
                raise ValueError(f"the server answered {resp.status}")
            return resp.read(max_bytes + 1)
        finally:
            conn.close()
    raise ValueError("too many redirects")


def fetch(url: str, resolve=socket.getaddrinfo, connect=_PinnedConnection) -> tuple[str, bytes]:
    """(mime type, bytes) of the image at ``url``, or ValueError saying why not."""
    data = get(url, "image/*", MAX_BYTES, resolve, connect)
    if len(data) > MAX_BYTES:
        raise ValueError("the image is over 1.5 MB")
    mime = sniff(data)
    if mime is None:
        raise ValueError("that isn't a PNG, JPEG, GIF or WebP image")
    return mime, data


def get_image(params, folder: str, fetcher=fetch) -> dict:
    """The RPC: ``{url}`` to ``{mime, data_base64}`` or ``{error}``."""
    url = params.get("url") if isinstance(params, dict) else None
    try:
        check_url(url)
    except ValueError as e:
        return {"error": str(e)}
    name = hashlib.sha256(url.encode()).hexdigest()
    path = os.path.join(folder, name)
    with contextlib.suppress(OSError):
        with open(path, "rb") as f:
            data = f.read(MAX_BYTES + 1)
        mime = sniff(data)
        if mime and len(data) <= MAX_BYTES:
            os.utime(path)
            return {"mime": mime, "data_base64": base64.b64encode(data).decode()}
    try:
        mime, data = fetcher(url)
    except (ValueError, OSError, http.client.HTTPException) as e:
        return {"error": str(e) or "couldn't fetch it"}
    with contextlib.suppress(OSError):
        os.makedirs(folder, mode=0o700, exist_ok=True)
        tmp = path + ".tmp"
        with open(tmp, "wb") as f:
            f.write(data)
        os.replace(tmp, path)
        stored = sorted((os.path.join(folder, n) for n in os.listdir(folder) if not n.endswith(".tmp")), key=os.path.getmtime)
        for old in stored[:-MAX_STORED]:
            with contextlib.suppress(OSError):
                os.remove(old)
    return {"mime": mime, "data_base64": base64.b64encode(data).decode(), "fetched_at": time.time()}

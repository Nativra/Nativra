#!/usr/bin/env python3
"""Real cross-browser W3C WebDriver verification for Nativra (Chromium, Firefox, Safari).

Uses Python's standard library only (no pip installs, no external dependencies) to drive:
- Firefox via geckodriver (Linux/macOS)
- Chrome / Chromium via chromedriver (Linux/macOS)
- Safari via macOS built-in safaridriver (macOS)

Verifies:
1. #170 Browser zoom (80%, 100%, 125%, 200%) & iframe alignment/hit-testing/focus/disposal
2. #48 (IO-011) & #49 (IO-012) Compiled saver outcomes and harness Blob URL retention
3. #69 (NATIVE-011) Compiled CookieManager behavior and server-observed HttpOnly logout
4. Live Showcase Web JS & WasmJS bundle load, canvas mount, zero uncaught errors, and input
"""

from __future__ import annotations

import argparse
import hashlib
import http.server
import ipaddress
import json
import mimetypes
import os
import re
import shutil
import socket
import socketserver
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections.abc import Callable
from pathlib import Path
from typing import Any

ZOOM_LEVELS = (0.8, 1.0, 1.25, 2.0)
SAMPLE_ZOOM_LEVELS = (0.5, 1.0, 1.5, 2.0)
HTTP_ONLY_COOKIE = "srv_httponly=opaque; HttpOnly; Path=/"
COOKIE_SCOPE_PATHS = ("/scoped/path-a/", "/scoped/path-b/")
PROBE_QUERY = "nativra_probe=1"
SAVER_FILE_NAME = "nativra-probe.txt"
SAVER_PAYLOAD = b"Nativra-CrossBrowser-Verify-Payload"
LARGE_DOWNLOAD_SIZE = 3 * 1024 * 1024 + 17
# Same byte contract as the compiled JS/Wasm probe, independently hashed here.
LARGE_DOWNLOAD_SHA256 = hashlib.sha256(bytes((i * 37 + 11) % 251 for i in range(LARGE_DOWNLOAD_SIZE))).hexdigest()
SAMPLE_BOOTSTRAP = """
<script>
(() => {
  document.documentElement.style.zoom = String(ZOOM_LEVEL);
  const sample = {errors: [], resizeCount: 0, pointerDowns: 0, canvasPointerDowns: 0, keyDowns: []};
  window.__ncSample = sample;
  window.addEventListener('error', (event) => {
    sample.errors.push(event.message || 'resource error: ' + (event.target.src || event.target.href));
  }, true);
  window.addEventListener('unhandledrejection', (event) => sample.errors.push(String(event.reason)));
  const consoleError = console.error;
  console.error = function(...args) {
    sample.errors.push('console.error: ' + args.map(String).join(' '));
    return consoleError.apply(console, args);
  };
  window.addEventListener('resize', () => sample.resizeCount++);
  window.addEventListener('pointerdown', (event) => {
    if (event.isTrusted) {
      sample.pointerDowns++;
      if (event.composedPath().some(node => node instanceof HTMLCanvasElement)) sample.canvasPointerDowns++;
    }
  }, true);
  window.addEventListener('keydown', (event) => {
    if (event.isTrusted) sample.keyDowns.push(event.key);
  }, true);
})();
</script>
"""

FRAME_HTML = """<!doctype html>
<html>
<head><meta charset="utf-8"><title>Nativra Inner Frame</title></head>
<body style="margin:0;padding:8px;background:#eef;font-family:sans-serif;">
  <input id="frame-input" type="text" value="initial" style="width:120px;height:28px;" />
</body>
</html>
"""

HARNESS_HTML = """<!doctype html>
<html>
<head>
<meta charset="utf-8">
<title>Nativra Cross-Browser Verification Harness</title>
<style>
  html, body { margin: 0; padding: 0; }
  #stage {
    position: relative;
    width: 320px;
    height: 240px;
    background: #fafafa;
    border: 1px solid #ccc;
    transform-origin: 0 0;
  }
  #compose-canvas {
    display: block;
    width: 320px;
    height: 240px;
  }
  #webview-wrapper {
    position: absolute;
    left: 100px;
    top: 80px;
    width: 180px;
    height: 120px;
  }
  #webview-iframe {
    width: 100%;
    height: 100%;
    border: 0;
    display: block;
  }
</style>
</head>
<body>
<div id="stage">
  <canvas id="compose-canvas" width="320" height="240" tabindex="0"></canvas>
  <div id="webview-wrapper">
    <iframe id="webview-iframe" src="/frame.html"></iframe>
  </div>
</div>
<script>
window.__errors = [];
window.addEventListener('error', (e) => window.__errors.push('error:' + (e.message || String(e))));
window.addEventListener('unhandledrejection', (e) => window.__errors.push('rejection:' + String(e.reason)));

window.__runZoomCheck = function(level) {
  const stage = document.getElementById('stage');
  const canvas = document.getElementById('compose-canvas');
  const wrapper = document.getElementById('webview-wrapper');
  const iframe = document.getElementById('webview-iframe');

  // Apply CSS zoom where supported, falling back to transform scale if unsupported.
  stage.style.zoom = '';
  stage.style.transform = '';
  const supportsCssZoom = ('zoom' in stage.style);
  if (supportsCssZoom) {
    stage.style.zoom = String(level);
  }
  const appliedZoom = getComputedStyle(stage).zoom;
  const usedTransformFallback = !supportsCssZoom || !appliedZoom || (level !== 1 && appliedZoom === '1');
  if (usedTransformFallback) {
    stage.style.zoom = '';
    stage.style.transform = 'scale(' + level + ')';
  }

  // Force synchronous layout flush
  const canvasRect = canvas.getBoundingClientRect();
  const wrapperRect = wrapper.getBoundingClientRect();
  const iframeRect = iframe.getBoundingClientRect();

  const centerX = iframeRect.left + iframeRect.width / 2;
  const centerY = iframeRect.top + iframeRect.height / 2;
  const hitEl = document.elementFromPoint(centerX, centerY);
  const hitMatchesIframe = (hitEl === iframe);

  // Focus handoff into iframe input and across resize
  let focusHeld = false;
  let focusReturnedToCanvas = false;
  try {
    const innerDoc = iframe.contentDocument;
    const input = innerDoc && innerDoc.getElementById('frame-input');
    if (input) {
      input.focus();
      input.value = 'zoom-' + level;
      window.dispatchEvent(new Event('resize'));
      focusHeld = (document.activeElement === iframe && innerDoc.activeElement === input);
      canvas.focus();
      focusReturnedToCanvas = (document.activeElement === canvas);
    }
  } catch (err) {
    window.__errors.push('focus:' + String(err));
  }

  const widthRatio = canvasRect.width > 0 ? (iframeRect.width / canvasRect.width) : 0;
  const heightRatio = canvasRect.height > 0 ? (iframeRect.height / canvasRect.height) : 0;
  const leftRatio = canvasRect.width > 0 ? ((iframeRect.left - canvasRect.left) / canvasRect.width) : 0;
  const topRatio = canvasRect.height > 0 ? ((iframeRect.top - canvasRect.top) / canvasRect.height) : 0;

  return {
    level: level,
    dpr: window.devicePixelRatio,
    usedTransformFallback: usedTransformFallback,
    canvasRect: { x: canvasRect.left, y: canvasRect.top, w: canvasRect.width, h: canvasRect.height },
    iframeRect: { x: iframeRect.left, y: iframeRect.top, w: iframeRect.width, h: iframeRect.height },
    aligned: (
      Math.abs(widthRatio - (180 / 320)) < 0.03 &&
      Math.abs(heightRatio - (120 / 240)) < 0.03 &&
      Math.abs(leftRatio - (100 / 320)) < 0.03 &&
      Math.abs(topRatio - (80 / 240)) < 0.03
    ),
    hitMatchesIframe: hitMatchesIframe,
    hitTag: hitEl ? hitEl.tagName : null,
    focusHeld: focusHeld,
    focusReturnedToCanvas: focusReturnedToCanvas
  };
};

window.__runIframeDisposalCheck = function() {
  const wrapper = document.getElementById('webview-wrapper');
  const iframe = document.getElementById('webview-iframe');
  if (!iframe) return { detached: false, reason: 'missing' };
  iframe.remove();
  const stillConnected = iframe.isConnected;
  const remaining = wrapper.querySelectorAll('iframe').length;
  return { detached: (!stillConnected && remaining === 0), remaining: remaining };
};

window.__runBlobDownloadCheck = async function() {
  const payload = 'Nativra-Blob-Retention-Check-20261203';
  const blob = new Blob([payload], { type: 'text/plain;charset=utf-8' });
  const objectUrl = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = objectUrl;
  anchor.download = 'nativra-blob-check.txt';
  anchor.style.display = 'none';
  document.body.appendChild(anchor);
  let clickDispatched = false;
  let immediateReadMatches = false;
  let revokedAfterDelay = false;
  try {
    anchor.click();
    clickDispatched = true;
    // Immediately after click (before deferred revoke), blob URL MUST still be fetchable (#49)
    const resp = await fetch(objectUrl);
    const text = await resp.text();
    immediateReadMatches = (resp.ok && text === payload);
  } finally {
    anchor.remove();
  }
  await new Promise((r) => setTimeout(r, 120));
  URL.revokeObjectURL(objectUrl);
  try {
    await fetch(objectUrl);
    revokedAfterDelay = false;
  } catch (_) {
    revokedAfterDelay = true;
  }
  return {
    clickDispatched: clickDispatched,
    immediateReadMatches: immediateReadMatches,
    revokedAfterDelay: revokedAfterDelay
  };
};

window.__runCookieCheck = async function() {
  document.cookie = 'nc_session=val1; Path=/';
  document.cookie = 'nc_future=val2; Max-Age=3600; Path=/';
  document.cookie = 'nc_delete=val3; Max-Age=3600; Path=/';
  const beforeDelete = document.cookie;
  document.cookie = 'nc_delete=; Max-Age=0; Path=/';
  document.cookie = 'nc_sub=val4; Path=/sub';
  const afterDelete = document.cookie;

  const echoResp = await fetch('/echo-cookies', { credentials: 'include' });
  const echoJson = await echoResp.json();
  const serverSawHttpOnly = String(echoJson.cookieHeader || '').includes('srv_httponly=opaque');
  const jsSawHttpOnly = afterDelete.includes('srv_httponly');

  document.cookie = 'nc_session=; Max-Age=0; Path=/';
  document.cookie = 'nc_future=; Max-Age=0; Path=/';
  document.cookie = 'nc_sub=; Max-Age=0; Path=/sub';

  return {
    hasSession: afterDelete.includes('nc_session=val1'),
    hasFuture: afterDelete.includes('nc_future=val2'),
    createdBeforeDelete: beforeDelete.includes('nc_delete=val3'),
    deletedAfterZeroMaxAge: !afterDelete.includes('nc_delete=val3'),
    subPathHiddenAtRoot: !afterDelete.includes('nc_sub=val4'),
    serverSawHttpOnly: serverSawHttpOnly,
    jsSawHttpOnly: jsSawHttpOnly
  };
};
</script>
</body>
</html>
"""


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class ReusableTCPServer(socketserver.ThreadingMixIn, socketserver.TCPServer):
    allow_reuse_address = True
    daemon_threads = True


def private_interface_ip() -> str:
    # UDP route selection chooses a local address without sending any packets.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.connect(("192.0.2.1", 80))
        address = ipaddress.IPv4Address(sock.getsockname()[0])
    if not any(address in ipaddress.IPv4Network(network) for network in (
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16",
    )):
        raise RuntimeError(f"No private non-loopback IPv4 route for the insecure browser probe: {address}")
    return str(address)


def start_fixture_server(
    js_dist: Path | None, wasm_dist: Path | None, *, bind_ip: str = "127.0.0.1",
) -> tuple[ReusableTCPServer, int]:
    distributions = {"sample-js": js_dist, "sample-wasm": wasm_dist}

    class LocalFixtureServer(ReusableTCPServer):
        def verify_request(self, request: socket.socket, client_address: tuple[str, int]) -> bool:
            return client_address[0] == bind_ip

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            pass

        def _send_bytes(self, status: int, content_type: str, data: bytes, extra_headers: dict[str, str] | None = None) -> None:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            if extra_headers:
                for key, value in extra_headers.items():
                    self.send_header(key, value)
            self.end_headers()
            self.wfile.write(data)

        def _serve_dir(
            self, root: Path, rel_path: str, zoom: str | None, *, base_href: str = ""
        ) -> None:
            clean = rel_path.lstrip("/") or "index.html"
            target = (root / clean).resolve()
            root_resolved = root.resolve()
            if not target.is_relative_to(root_resolved) or not target.is_file():
                self._send_bytes(404, "text/plain; charset=utf-8", b"Not Found")
                return
            if target.suffix == ".wasm":
                mime = "application/wasm"
            elif target.suffix == ".mjs" or target.suffix == ".js":
                mime = "application/javascript; charset=utf-8"
            else:
                mime, _ = mimetypes.guess_type(target.name)
                mime = mime or "application/octet-stream"
            data = target.read_bytes()
            prefix_html = f'<base href="{base_href}">' if base_href else ""
            if clean == "index.html" and zoom in {str(level) for level in SAMPLE_ZOOM_LEVELS}:
                prefix_html += SAMPLE_BOOTSTRAP.replace("ZOOM_LEVEL", zoom)
            if prefix_html:
                # Start collecting errors before the sample's first script runs.
                head = re.search(rb"<head(?:\s[^>]*)?>", data, re.IGNORECASE)
                doctype = re.match(rb"\s*<!doctype[^>]*>", data, re.IGNORECASE)
                prefix = head or doctype
                offset = prefix.end() if prefix else 0
                data = data[:offset] + prefix_html.encode("utf-8") + data[offset:]
            self._send_bytes(200, mime, data)

        def _echo_cookies(self, set_cookie: str | None = None) -> None:
            cookie_header = self.headers.get("Cookie", "")
            cookies = {}
            for entry in cookie_header.split(";"):
                name, separator, value = entry.strip().partition("=")
                if name and separator:
                    cookies.setdefault(name, value)
            payload = json.dumps({"cookieHeader": cookie_header, "cookies": cookies}).encode("utf-8")
            headers = {"Set-Cookie": set_cookie} if set_cookie else None
            self._send_bytes(200, "application/json; charset=utf-8", payload, headers)

        def do_GET(self) -> None:
            path, _, query = self.path.partition("?")
            params = urllib.parse.parse_qs(query)
            zoom = params.get("nc_verify_zoom", [None])[0]
            if path == "/harness.html":
                self._send_bytes(
                    200,
                    "text/html; charset=utf-8",
                    HARNESS_HTML.encode("utf-8"),
                    extra_headers={"Set-Cookie": HTTP_ONLY_COOKIE},
                )
            elif path == "/frame.html":
                self._send_bytes(200, "text/html; charset=utf-8", FRAME_HTML.encode("utf-8"))
            elif path in COOKIE_SCOPE_PATHS and params.get("nativra_probe") == ["1"]:
                bundle = params.get("bundle", [""])[0]
                if (root := distributions.get(bundle)) is not None:
                    # Keep the document at the exact cookie path and namespace its relative assets.
                    self._serve_dir(root, "index.html", None, base_href=f"{path}{bundle}/")
                else:
                    self._send_bytes(404, "text/plain; charset=utf-8", b"Not Found")
            elif path == "/echo-cookies" or path in COOKIE_SCOPE_PATHS:
                self._echo_cookies()
            elif path == "/set-httponly":
                self._echo_cookies(HTTP_ONLY_COOKIE)
            elif path == "/logout-httponly":
                self._echo_cookies("srv_httponly=; HttpOnly; Path=/; Max-Age=0")
            else:
                scope = next((scope for scope in COOKIE_SCOPE_PATHS if path.startswith(scope)), "/")
                bundle, _, asset = path[len(scope):].partition("/")
                if (root := distributions.get(bundle)) is not None:
                    self._serve_dir(root, asset, zoom)
                else:
                    self._send_bytes(404, "text/plain; charset=utf-8", b"Not Found")

    server = LocalFixtureServer((bind_ip, 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, server.server_address[1]


class WebDriverClient:
    """Minimal W3C WebDriver JSON/HTTP client using Python stdlib only."""

    def __init__(self, endpoint: str, timeout: float = 30.0) -> None:
        self.endpoint = endpoint.rstrip("/")
        self.timeout = timeout
        self.session_id: str | None = None
        self.download_directory = Path.home() / "Downloads"

    def _req(self, method: str, path: str, body: dict[str, Any] | None = None) -> Any:
        url = f"{self.endpoint}{path}"
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(
            url,
            data=data,
            method=method,
            headers={"Content-Type": "application/json; charset=utf-8"},
        )
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace")
            raise RuntimeError(f"WebDriver HTTP {exc.code} on {method} {path}: {err_body}") from exc

    def wait_ready(self, deadline_seconds: float = 20.0) -> None:
        deadline = time.monotonic() + deadline_seconds
        last_err: Exception | None = None
        while time.monotonic() < deadline:
            try:
                status = self._req("GET", "/status")
                value = status.get("value", {})
                if value.get("ready", True):
                    return
            except Exception as exc:  # noqa: BLE001
                last_err = exc
            time.sleep(0.25)
        raise RuntimeError(f"WebDriver endpoint {self.endpoint} did not become ready: {last_err}")

    def start_session(self, capabilities: dict[str, Any]) -> dict[str, Any]:
        resp = self._req("POST", "/session", {"capabilities": capabilities})
        value = resp.get("value", {})
        sid = value.get("sessionId") or resp.get("sessionId")
        if not sid:
            raise RuntimeError(f"Missing sessionId in WebDriver response: {resp}")
        self.session_id = str(sid)
        return value.get("capabilities", {})

    def navigate(self, url: str) -> None:
        assert self.session_id is not None
        self._req("POST", f"/session/{self.session_id}/url", {"url": url})

    def set_window_rect(self, width: int, height: int) -> None:
        assert self.session_id is not None
        self._req("POST", f"/session/{self.session_id}/window/rect", {"width": width, "height": height})

    def perform_actions(self, source: dict[str, Any]) -> None:
        assert self.session_id is not None
        self._req("POST", f"/session/{self.session_id}/actions", {"actions": [source]})

    def execute_sync(self, script: str, args: list[Any] | None = None) -> Any:
        assert self.session_id is not None
        return self._req(
            "POST",
            f"/session/{self.session_id}/execute/sync",
            {"script": script, "args": args or []},
        ).get("value")

    def execute_async(self, script: str, args: list[Any] | None = None) -> Any:
        assert self.session_id is not None
        return self._req(
            "POST",
            f"/session/{self.session_id}/execute/async",
            {"script": script, "args": args or []},
        ).get("value")

    def set_timeouts(self, script_ms: int = 20000, page_load_ms: int = 30000) -> None:
        assert self.session_id is not None
        self._req(
            "POST",
            f"/session/{self.session_id}/timeouts",
            {"script": script_ms, "pageLoad": page_load_ms},
        )

    def close(self) -> None:
        if self.session_id is not None:
            try:
                self._req("DELETE", f"/session/{self.session_id}")
            except Exception:  # noqa: BLE001
                pass
            self.session_id = None


def perform_trusted_click(client: WebDriverClient, x: int, y: int) -> None:
    client.perform_actions({
        "type": "pointer", "id": "mouse", "parameters": {"pointerType": "mouse"},
        "actions": [
            {"type": "pointerMove", "origin": "viewport", "duration": 0, "x": int(x), "y": int(y)},
            {"type": "pointerDown", "button": 0},
            {"type": "pointerUp", "button": 0},
        ],
    })


def build_driver_command_and_caps(
    browser: str, port: int, driver_bin: str | None = None, browser_bin: str | None = None,
    *, download_directory: Path | None = None,
) -> tuple[list[str], dict[str, Any]]:
    if browser == "firefox":
        driver = driver_bin or shutil.which("geckodriver")
        if not driver:
            raise RuntimeError("geckodriver not found on PATH")
        ff_args: list[str] = []
        if not os.environ.get("DISPLAY"):
            ff_args.append("-headless")
        ff_opts: dict[str, Any] = {
            "args": ff_args,
            "prefs": {
                "webgl.force-enabled": True,
                "webgl.disabled": False,
                "gfx.webrender.software": True,
            },
        }
        if download_directory is not None:
            ff_opts["prefs"].update({
                "browser.download.folderList": 2, "browser.download.dir": str(download_directory),
                "browser.download.useDownloadDir": True, "browser.download.alwaysOpenPanel": False,
                "browser.helperApps.neverAsk.saveToDisk": "application/octet-stream,text/plain",
            })
        if browser_bin:
            ff_opts["binary"] = browser_bin
        caps = {"alwaysMatch": {"browserName": "firefox", "moz:firefoxOptions": ff_opts}}
        return [driver, "--host", "127.0.0.1", "--port", str(port)], caps

    if browser == "chrome":
        driver = driver_bin or shutil.which("chromedriver")
        if not driver:
            raise RuntimeError("chromedriver not found on PATH")
        chrome_opts: dict[str, Any] = {
            "args": [
                "--headless=new",
                "--no-sandbox",
                "--disable-dev-shm-usage",
                "--use-gl=angle",
                "--use-angle=swiftshader",
                "--enable-unsafe-swiftshader",
                "--window-size=1280,900",
            ]
        }
        if download_directory is not None:
            chrome_opts["prefs"] = {
                "download.default_directory": str(download_directory), "download.prompt_for_download": False,
                "download.directory_upgrade": True,
            }
        if browser_bin:
            chrome_opts["binary"] = browser_bin
        caps = {"alwaysMatch": {"browserName": "chrome", "goog:chromeOptions": chrome_opts}}
        return [driver, f"--port={port}"], caps

    if browser == "safari":
        driver = driver_bin or shutil.which("safaridriver") or "/usr/bin/safaridriver"
        if not Path(driver).exists():
            raise RuntimeError(f"safaridriver not found at {driver}")
        caps = {"alwaysMatch": {"browserName": "safari"}}
        return [driver, "-p", str(port)], caps

    if browser == "webkit":
        driver = driver_bin or shutil.which("WebKitWebDriver") or "/usr/bin/WebKitWebDriver"
        if not Path(driver).exists():
            raise RuntimeError(f"WebKitWebDriver not found at {driver}")
        webkit_opts: dict[str, Any] = {}
        binary = browser_bin or next(
            (
                candidate
                for candidate in (
                    shutil.which("MiniBrowser"),
                    "/usr/lib/x86_64-linux-gnu/webkit2gtk-4.1/MiniBrowser",
                    "/usr/lib/aarch64-linux-gnu/webkit2gtk-4.1/MiniBrowser",
                    "/usr/lib/x86_64-linux-gnu/webkit2gtk-4.0/MiniBrowser",
                    shutil.which("epiphany"),
                )
                if candidate and Path(candidate).exists()
            ),
            None,
        )
        if binary:
            webkit_opts["binary"] = binary
            if Path(binary).name == "MiniBrowser":
                webkit_opts["args"] = ["--automation"]
        caps: dict[str, Any] = {"alwaysMatch": {}}
        if webkit_opts:
            caps["alwaysMatch"]["webkitgtk:browserOptions"] = webkit_opts
        return [driver, f"--port={port}"], caps

    raise ValueError(f"Unsupported browser: {browser}")


SAMPLE_DOM = """
function deepQuery(root, selector) {
  const direct = root.querySelector(selector);
  if (direct) return direct;
  for (const element of root.querySelectorAll('*')) {
    if (element.shadowRoot) {
      const match = deepQuery(element.shadowRoot, selector);
      if (match) return match;
    }
  }
  return null;
}
const canvas = deepQuery(document, 'canvas');
const homeButton = deepQuery(document, '[id="home.entry.Button"]');
"""

SET_SAMPLE_ZOOM = """
const done = arguments[arguments.length - 1];
document.documentElement.style.zoom = String(arguments[0]);
requestAnimationFrame(() => requestAnimationFrame(() => done()));
"""

SCROLL_SAMPLE_HOME = SAMPLE_DOM + """
if (canvas) {
  const rect = canvas.getBoundingClientRect();
  canvas.dispatchEvent(new WheelEvent('wheel', {
    bubbles: true, cancelable: true, composed: true, deltaY: 560,
    clientX: Math.round((Math.max(0, rect.left) + Math.min(innerWidth, rect.right)) / 2),
    clientY: Math.round((Math.max(0, rect.top) + Math.min(innerHeight, rect.bottom)) / 2)
  }));
}
"""

SAMPLE_STATE = SAMPLE_DOM + """
const sample = window.__ncSample;
if (!sample) return {errors: ['Sample verification bootstrap did not run']};
const rect = canvas && canvas.getBoundingClientRect();
const target = homeButton && homeButton.getBoundingClientRect();
const center = target && target.width > 0 && target.height > 0
  ? {x: Math.round(target.left + target.width / 2), y: Math.round(target.top + target.height / 2)}
  : null;
const root = deepQuery(document, '#cmp_a11y_root');
return {
  readyState: document.readyState,
  webgl2: canvas ? (sample.webgl2 ??= Boolean(document.createElement('canvas').getContext('webgl2'))) : false,
  hasCanvas: Boolean(canvas),
  canvasWidth: rect ? rect.width : 0,
  canvasHeight: rect ? rect.height : 0,
  layoutWidth: canvas ? canvas.clientWidth : 0,
  layoutHeight: canvas ? canvas.clientHeight : 0,
  backingWidth: canvas ? canvas.width : 0,
  backingHeight: canvas ? canvas.height : 0,
  devicePixelRatio: window.devicePixelRatio,
  visualViewportScale: window.visualViewport ? window.visualViewport.scale : null,
  viewportWidth: window.innerWidth,
  viewportHeight: window.innerHeight,
  resizeCount: sample.resizeCount,
  hasHomeButtonNode: Boolean(homeButton),
  homeButtonCenter: center,
  targetAligned: Boolean(center && rect &&
    center.x >= Math.max(0, rect.left) && center.x < Math.min(innerWidth, rect.right) &&
    center.y >= Math.max(0, rect.top) && center.y < Math.min(innerHeight, rect.bottom)),
  navigatedToButtons: Boolean(root && (root.textContent || '').includes('Clicked 0 times')),
  pointerDowns: sample.pointerDowns,
  canvasPointerDowns: sample.canvasPointerDowns,
  keyDowns: sample.keyDowns,
  errors: sample.errors
};
"""


def wait_for_sample_state(
    client: WebDriverClient, deadline: float, ready: Callable[[dict[str, Any]], bool]
) -> dict[str, Any]:
    while True:
        state = client.execute_sync(SAMPLE_STATE)
        if state["errors"] or ready(state) or time.monotonic() >= deadline:
            return state
        time.sleep(0.2)


def canvas_is_scaled(state: dict[str, Any], level: float) -> bool:
    return (
        state.get("devicePixelRatio", 0) > 0
        and all(
            state.get(f"layout{axis}", 0) > 0
            and state.get(f"backing{axis}", 0) > 0
            and state.get(f"canvas{axis}", 0) > 0
            and abs(state[f"canvas{axis}"] - level * state[f"layout{axis}"]) <= 2
            for axis in ("Width", "Height")
        )
    )


def canvas_tracks_resize(before: dict[str, Any], after: dict[str, Any], level: float) -> bool:
    if after.get("resizeCount", 0) <= before["resizeCount"] or not canvas_is_scaled(after, level):
        return False
    viewport_changed = False
    for axis in ("Width", "Height"):
        viewport_delta = after[f"viewport{axis}"] - before[f"viewport{axis}"]
        canvas_delta = after[f"canvas{axis}"] - before[f"canvas{axis}"]
        backing_delta = after[f"backing{axis}"] - before[f"backing{axis}"]
        expected_backing = before[f"backing{axis}"] * after[f"layout{axis}"] / before[f"layout{axis}"]
        if (abs(canvas_delta - viewport_delta) > 2
                or (abs(viewport_delta) > 2 and viewport_delta * backing_delta <= 0)
                or abs(after[f"backing{axis}"] - expected_backing) > 3):
            return False
        viewport_changed = viewport_changed or abs(viewport_delta) > 2
    return viewport_changed


def backing_density_matches(state: dict[str, Any], base: dict[str, Any], scale: float) -> bool:
    def density(measurement: dict[str, Any], axis: str) -> float:
        return measurement[f"backing{axis}"] / (measurement[f"layout{axis}"] * measurement["devicePixelRatio"])

    return all(abs(density(state, axis) - density(base, axis) * scale) <= 0.03 for axis in ("Width", "Height"))


def verify_sample_bundle(
    client: WebDriverClient, url: str, label: str, wait_seconds: float = 30.0, *,
    browser: str, focus_canvas: bool = False
) -> dict[str, Any]:
    started = time.monotonic()
    zoom_url = url + "?" + urllib.parse.urlencode({"nc_verify_zoom": 1.0})
    if browser in {"safari", "webkit"}:
        initial_size, resized_size = (1120, 820), (1240, 880)
    else:
        initial_size, resized_size = (1280, 960), (1360, 1020)
    detail: dict[str, Any] = {"attempted": False}
    levels: list[dict[str, Any]] = []
    result: dict[str, Any] = {
        "label": label, "url": url, "interaction_detail": detail, "sample_zoom_levels": levels,
        "canvas_focus_attempted": False, "home_scroll_attempts": 0, "resize_verified": False,
        "consistent_backing": False, "interaction_verified": False, "keyboard_verified": False,
        "neutral_recovery_passed": False, "neutral_recovery_resize_verified": False,
        "zoomed_pointer_passed": False, "geometry_passed": False,
        "known_upstream_compose_css_zoom_limitation_observed": False,
        "passed": False, "errors": [],
    }

    def record(state: dict[str, Any], key: str | None = None) -> dict[str, Any]:
        if key is not None:
            result[key] = state
        result["errors"] = list(dict.fromkeys([*result["errors"], *state["errors"]]))
        return state

    def home_ready(state: dict[str, Any]) -> bool:
        return bool(state.get("targetAligned") and canvas_is_scaled(state, 1.0))

    def wait_for_home(
        deadline: float, base: dict[str, Any] | None = None, *, resize_from: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        canvas_seen_at: float | None = None
        focus_attempted = False
        scroll_attempts = 0
        next_scroll_at = 0.0

        def ready(state: dict[str, Any]) -> bool:
            nonlocal canvas_seen_at, focus_attempted, scroll_attempts, next_scroll_at
            if home_ready(state):
                return ((base is None or backing_density_matches(state, base, 1.0))
                        and (resize_from is None or canvas_tracks_resize(resize_from, state, 1.0)))
            if not canvas_is_scaled(state, 1.0):
                return False
            now = time.monotonic()
            if canvas_seen_at is None:
                canvas_seen_at = now
                next_scroll_at = now + 1.0
            elapsed = now - canvas_seen_at
            if focus_canvas and not focus_attempted and elapsed >= 5:
                client.execute_sync(SAMPLE_DOM + "if (canvas) canvas.focus({preventScroll: true});")
                focus_attempted = True
                result["canvas_focus_attempted"] = True
                return False
            center = state["homeButtonCenter"]
            height = state["viewportHeight"]
            if (scroll_attempts < 5 and now >= next_scroll_at and (not focus_canvas or focus_attempted)
                    and (center is None or (height and center["y"] >= height))):
                client.execute_sync(SCROLL_SAMPLE_HOME)
                scroll_attempts += 1
                result["home_scroll_attempts"] += 1
                next_scroll_at = now + 3.0
            return False

        return wait_for_sample_state(client, deadline, ready)

    def buttons_open(state: dict[str, Any]) -> bool:
        return state.get("navigatedToButtons", False) and not state.get("hasHomeButtonNode", False)

    def click_home(state: dict[str, Any], timeout: float) -> tuple[dict[str, Any], dict[str, Any]]:
        center = state["homeButtonCenter"]
        perform_trusted_click(client, center["x"], center["y"])
        landed = record(wait_for_sample_state(client, time.monotonic() + timeout, buttons_open))
        navigation = {
            "homeStillThere": landed.get("hasHomeButtonNode", False),
            "navigatedToButtons": landed.get("navigatedToButtons", False),
            "trustedPointerDowns": landed.get("pointerDowns", 0),
            "trustedCanvasPointerDowns": landed.get("canvasPointerDowns", 0),
        }
        return landed, navigation

    try:
        client.set_window_rect(*initial_size)
        client.navigate(zoom_url)
        mounted = record(wait_for_home(time.monotonic() + wait_seconds), "mounted")
        if mounted["errors"] or not home_ready(mounted):
            return result

        client.set_window_rect(*resized_size)

        def resize_ready(state: dict[str, Any]) -> bool:
            return canvas_tracks_resize(mounted, state, 1.0)

        resized = record(wait_for_sample_state(client, time.monotonic() + wait_seconds, resize_ready), "resized")
        result["resize_verified"] = not resized["errors"] and resize_ready(resized)
        if not result["resize_verified"]:
            return result

        # Backing density may stay fixed or follow CSS zoom.
        def zoom_ready(state: dict[str, Any], level: float) -> bool:
            return canvas_is_scaled(state, level) and any(
                backing_density_matches(state, resized, scale) for scale in (1.0, level)
            )

        home_left = False
        for level in SAMPLE_ZOOM_LEVELS:
            if home_left:
                client.navigate(zoom_url)
                record(wait_for_home(time.monotonic() + wait_seconds, resized))
            client.execute_async(SET_SAMPLE_ZOOM, [level])
            state = record(wait_for_sample_state(
                client, time.monotonic() + min(wait_seconds, 3), lambda state: zoom_ready(state, level)
            ))
            if zoom_ready(state, level) and not state["errors"] and not state.get("targetAligned"):
                client.execute_sync(SCROLL_SAMPLE_HOME)
                result["home_scroll_attempts"] += 1
                state = record(wait_for_sample_state(
                    client, time.monotonic() + min(wait_seconds, 3),
                    lambda state: zoom_ready(state, level) and state.get("targetAligned"),
                ))
            entry = {
                **state, "level": level, "geometry_passed": False, "passed": False,
                "pointer_click_attempted": False, "pointer_target_reached": False,
                "upstream_compose_css_zoom_misrouting": False,
                "homeStillThere": None, "navigatedToButtons": None, "trustedPointerDowns": 0,
                "trustedCanvasPointerDowns": 0,
            }
            levels.append(entry)
            entry["geometry_passed"] = not state["errors"] and zoom_ready(state, level)
            home_left = not state.get("hasHomeButtonNode", False)
            if not state["errors"] and state.get("targetAligned") and state.get("homeButtonCenter"):
                entry["pointer_click_attempted"] = True
                try:
                    landed, navigation = click_home(state, min(wait_seconds, 8 if level == 1.0 else 3))
                except Exception as exc:
                    entry["pointer_error"] = str(exc)
                    home_left = True  # The pointer may have navigated before the command failed.
                    continue
                entry.update(navigation)
                entry["geometry_passed"] = entry["geometry_passed"] and not landed["errors"]
                entry["pointer_target_reached"] = bool(
                    buttons_open(landed) and navigation["trustedPointerDowns"] > state["pointerDowns"]
                )
                entry["upstream_compose_css_zoom_misrouting"] = bool(
                    level != 1.0 and entry["geometry_passed"] and not entry["pointer_target_reached"]
                    and navigation["trustedCanvasPointerDowns"] > state.get("canvasPointerDowns", 0)
                )
                home_left = not navigation["homeStillThere"]
            entry["passed"] = entry["geometry_passed"] and entry["pointer_target_reached"]
            entry["css_zoom_guard_passed"] = bool(
                entry["geometry_passed"] and (
                    entry["pointer_target_reached"]
                    if level == 1.0
                    else (entry["pointer_target_reached"] or entry["upstream_compose_css_zoom_misrouting"])
                )
            )

        client.execute_async(SET_SAMPLE_ZOOM, [1.0])
        if home_left:
            client.navigate(zoom_url)
        reset = record(wait_for_home(time.monotonic() + wait_seconds, resized), "zoom_reset")
        reset.update(level=1.0, passed=not reset["errors"] and home_ready(reset)
                     and backing_density_matches(reset, resized, 1.0))
        result["consistent_backing"] = canvas_is_scaled(reset, 1.0) and all(
            canvas_is_scaled(state, state["level"]) for state in levels
        ) and backing_density_matches(reset, resized, 1.0) and any(
            all(backing_density_matches(state, resized, state["level"] if follows_zoom else 1.0) for state in levels)
            for follows_zoom in (False, True)
        )

        result["zoomed_pointer_passed"] = all(entry["pointer_target_reached"] for entry in levels)
        result["css_zoom_guard_passed"] = bool(levels) and all(entry["css_zoom_guard_passed"] for entry in levels)
        result["geometry_passed"] = result["consistent_backing"] and all(entry["geometry_passed"] for entry in levels)
        pointer_clean = False

        if reset["passed"]:
            # Reuse the two sizes already shown to yield distinct viewports on this browser.
            client.set_window_rect(*initial_size)
            recovery = record(wait_for_home(
                time.monotonic() + wait_seconds, resize_from=reset
            ), "neutral_recovery_resized")
            result["neutral_recovery_resize_verified"] = (
                not recovery["errors"] and home_ready(recovery) and canvas_tracks_resize(reset, recovery, 1.0)
            )
            if result["neutral_recovery_resize_verified"]:
                detail["attempted"] = True
                pointer, detail["navState"] = click_home(recovery, min(wait_seconds, 8))
                pointer_clean = not pointer["errors"]
                result["interaction_verified"] = bool(
                    buttons_open(pointer) and pointer.get("pointerDowns", 0) > recovery["pointerDowns"]
                )

        client.navigate(zoom_url)
        keyboard_home = record(wait_for_home(time.monotonic() + wait_seconds), "keyboard_mounted")
        if keyboard_home["errors"] or not home_ready(keyboard_home):
            return result
        detail["keyboardTargetFocused"] = client.execute_sync(SAMPLE_DOM + """
            if (!homeButton) return false;
            homeButton.focus({preventScroll: true});
            return homeButton.getRootNode().activeElement === homeButton;
        """)
        if not detail["keyboardTargetFocused"]:
            return result
        client.perform_actions({
            "type": "key", "id": "keyboard",
            "actions": [{"type": "keyDown", "value": "\ue007"}, {"type": "keyUp", "value": "\ue007"}],
        })
        keyboard = record(wait_for_sample_state(client, time.monotonic() + min(wait_seconds, 8), buttons_open))
        detail["keyboardNavState"] = {
            "homeStillThere": keyboard.get("hasHomeButtonNode", False),
            "navigatedToButtons": keyboard.get("navigatedToButtons", False),
            "trustedKeys": keyboard.get("keyDowns", []),
        }
        result["keyboard_verified"] = bool(
            buttons_open(keyboard)
            and detail["keyboardNavState"]["trustedKeys"].count("Enter") > keyboard_home["keyDowns"].count("Enter")
        )
        result["neutral_recovery_passed"] = (
            pointer_clean and not keyboard["errors"] and result["interaction_verified"] and result["keyboard_verified"]
        )
        result["passed"] = (
            not result["errors"] and result["consistent_backing"] and result["geometry_passed"]
            and result["css_zoom_guard_passed"] and result["neutral_recovery_passed"]
        )
    except Exception as exc:  # Preserve partial evidence on a WebDriver command failure.
        detail["error"] = str(exc)
    finally:
        result["known_upstream_compose_css_zoom_limitation_observed"] = any(
            entry["upstream_compose_css_zoom_misrouting"] for entry in levels
        )
        for entry in levels:
            entry["neutral_recovery_passed"] = result["neutral_recovery_passed"]
        result["elapsed_ms"] = round((time.monotonic() - started) * 1000, 1)
    return result


PROBE_RESULT = """
const result = document.getElementById(arguments[0]);
return result && result.textContent ? JSON.parse(result.textContent) : null;
"""

PROBE_BUTTON_CENTER = """
const button = document.getElementById(arguments[0]);
if (!button || button.disabled) return null;
button.scrollIntoView({block: 'center', inline: 'center'});
const rect = button.getBoundingClientRect();
const x = Math.floor(rect.left + rect.width / 2);
const y = Math.floor(rect.top + rect.height / 2);
return button.contains(document.elementFromPoint(x, y)) ? {x, y} : null;
"""


def wait_for_probe_result(
    client: WebDriverClient, probe: str, scenario: str | None, wait_seconds: float, *,
    after_launch_id: int = 0,
) -> dict[str, Any]:
    result_id = f"probe-{probe}-result"
    statuses = {"ready"} if scenario is None else {"done", "error"}
    deadline = time.monotonic() + wait_seconds
    while True:
        result = client.execute_sync(PROBE_RESULT, [result_id])
        if (isinstance(result, dict) and result.get("scenario") == scenario and result.get("status") in statuses
                and (probe != "saver" or scenario is None or result.get("launchId", 0) > after_launch_id)):
            return result
        if time.monotonic() >= deadline:
            raise RuntimeError(f"Timed out waiting for #{result_id} ({scenario or 'ready'}); last result: {result!r}")
        time.sleep(0.2)


def click_probe(
    client: WebDriverClient, probe: str, scenario: str, wait_seconds: float, *,
    after_launch_id: int = 0,
) -> dict[str, Any]:
    button_id = f"probe-{probe}-{scenario}"
    center = client.execute_sync(PROBE_BUTTON_CENTER, [button_id])
    if not center:
        raise RuntimeError(f"#{button_id} is missing, disabled, or outside the clickable viewport")
    perform_trusted_click(client, center["x"], center["y"])
    return wait_for_probe_result(client, probe, scenario, wait_seconds, after_launch_id=after_launch_id)


SETUP_SAVER_PICKER = """
const scenario = arguments[0];
const picker = window.__ncProbePicker = {calls: 0, activated: false, writes: 0, bytes: [], closed: false};
const available = typeof window.showSaveFilePicker === 'function' && window.isSecureContext;
if (scenario === 'missing-picker-fallback') {
  Object.defineProperty(window, 'showSaveFilePicker', {configurable: true, value: undefined});
  return false;
}
if (scenario === 'insecure-context-fallback') {
  window.__ncInsecurePickerCalls = 0;
  Object.defineProperty(window, 'showSaveFilePicker', {configurable: true, value: () => {
    window.__ncInsecurePickerCalls++;
    throw new Error('Save picker called in an insecure context');
  }});
  return false;
}
// Preserve the default capability without opening an unattended OS dialog.
if (scenario === 'download' && !available) return false;
const mock = async ({suggestedName}) => {
  picker.calls++;
  picker.activated = navigator.userActivation?.isActive === true;
  if (scenario === 'chooser-cancel') throw new DOMException('Aborted', 'AbortError');
  const chunks = [];
  return {
    createWritable: async () => ({
      write: async (chunk) => {
        picker.writes++;
        if (scenario === 'chooser-error') throw new Error('probe write failed');
        chunks.push(chunk);
        picker.bytes.push(...new Uint8Array(await chunk.arrayBuffer()));
      },
      close: async () => { picker.closed = true; },
      abort: async () => {},
    }),
    getFile: async () => new File(chunks, suggestedName, {type: chunks[0].type}),
  };
};
Object.defineProperty(window, 'showSaveFilePicker', {configurable: true, value: mock});
return true;
"""

SAVER_PICKER_STATE = """
return {
  isSecureContext: window.isSecureContext,
  pickerCallable: typeof window.showSaveFilePicker === 'function',
  pickerSpyCalls: window.__ncInsecurePickerCalls ?? null,
};
"""


def saver_launch(snapshot: dict[str, Any], launch_id: int) -> dict[str, Any]:
    matches = [receipt for receipt in snapshot.get("launches", []) if receipt.get("launchId") == launch_id]
    return matches[0] if len(matches) == 1 else {}


def verify_compiled_saver(
    client: WebDriverClient, url: str, label: str, browser: str, wait_seconds: float = 30.0, *,
    insecure_base_url: str | None = None,
) -> dict[str, Any]:
    scenarios = ["download", "missing-picker-fallback"]
    if browser in {"chrome", "chromium"}:
        scenarios.extend(["chooser-success", "chooser-cancel", "chooser-error"])
    scenarios.append("insecure-context-fallback")
    evidence: dict[str, Any] = {"label": label, "url": url, "passed": False, "scenarios": {}, "launch_history": {}}
    try:
        client.navigate(url)
        wait_for_probe_result(client, "saver", None, wait_seconds)
    except Exception as exc:
        evidence["error"] = str(exc)
        return evidence

    launch_id = 0
    origin = "secure"
    for scenario in scenarios:
        detail: dict[str, Any] = {"passed": False}
        evidence["scenarios"][scenario] = detail
        try:
            if scenario == "insecure-context-fallback":
                if insecure_base_url is None:
                    raise RuntimeError("Insecure fixture origin was unavailable")
                relative_url = urllib.parse.urlsplit(url)._replace(scheme="", netloc="").geturl()
                insecure_url = urllib.parse.urljoin(insecure_base_url, relative_url)
                detail["url"] = insecure_url
                client.navigate(insecure_url)
                wait_for_probe_result(client, "saver", None, wait_seconds)
                launch_id = 0
                origin = "insecure"
            picker_active = client.execute_sync(SETUP_SAVER_PICKER, [scenario])
            fallback = scenario in {"missing-picker-fallback", "insecure-context-fallback"}
            if fallback:
                detail["picker_before_click"] = client.execute_sync(SAVER_PICKER_STATE)
            terminal = click_probe(client, "saver", scenario, wait_seconds, after_launch_id=launch_id)
            launch_id = terminal["launchId"]
            detail.update(launchId=launch_id, origin=origin)
            time.sleep(0.15)
            snapshot = client.execute_sync(PROBE_RESULT, ["probe-saver-result"])
            evidence["launch_history"][origin] = snapshot.get("launches", [])
            detail["result"] = result = saver_launch(snapshot, launch_id)
            expected_event = {
                "missing-picker-fallback": "DownloadStarted", "insecure-context-fallback": "DownloadStarted",
                "chooser-success": "Saved",
                "chooser-cancel": "Cancelled", "chooser-error": "Failed",
            }.get(scenario, "Saved" if picker_active else "DownloadStarted")
            expected_status = "error" if expected_event == "Failed" else "done"
            expected_capability = "SaveDestination" if picker_active else "DownloadOnly"
            events = result.get("events", [])
            event = events[0] if len(events) == 1 else {}
            checks = {
                "launch_receipt": snapshot.get("launchId") == launch_id and result.get("scenario") == scenario,
                "status": result.get("status") == expected_status,
                "capability": result.get("capability") == expected_capability,
                "callback_count": type(result.get("callbackCount")) is int and result["callbackCount"] == 1,
                "event": event.get("type") == expected_event,
            }
            if fallback:
                before = detail["picker_before_click"]
                detail["picker_state"] = picker_state = client.execute_sync(SAVER_PICKER_STATE)
                insecure = scenario == "insecure-context-fallback"
                checks["secure_context"] = before.get("isSecureContext") is picker_state.get("isSecureContext") is (not insecure)
                checks["picker_callable"] = before.get("pickerCallable") is picker_state.get("pickerCallable") is insecure
                if insecure:
                    checks["picker_spy_unused"] = before.get("pickerSpyCalls") == picker_state.get("pickerSpyCalls") == 0
            if expected_event in {"Saved", "DownloadStarted"}:
                checks["file_name"] = event.get("fileName") == SAVER_FILE_NAME
            if expected_event == "Failed":
                checks["error_metadata"] = bool(event.get("errorType") and event.get("errorMessage"))
            if picker_active or scenario.startswith("chooser-"):
                detail["picker"] = picker = client.execute_sync("return window.__ncProbePicker;")
                checks["picker_called_in_user_activation"] = (
                    picker.get("calls") == 1 and picker.get("activated") is True
                )
            if expected_event == "Saved":
                checks["file_metadata"] = event.get("size") == len(SAVER_PAYLOAD) and event.get("mimeType") == "text/plain"
                checks["written_bytes"] = picker.get("closed") is True and picker.get("bytes") == list(SAVER_PAYLOAD)
            if scenario == "chooser-error":
                checks["write_attempted"] = picker.get("writes") == 1 and picker.get("closed") is False
            detail["checks"] = checks
            detail["passed"] = all(checks.values())
        except Exception as exc:
            detail["error"] = str(exc)
    # Later settled snapshots also retain earlier callbacks on the same page.
    for detail in evidence["scenarios"].values():
        if "checks" in detail:
            history = evidence["launch_history"][detail["origin"]]
            final = saver_launch({"launches": history}, detail["launchId"])
            detail["checks"]["retained_launch_receipt"] = final == detail["result"]
            detail["passed"] = all(detail["checks"].values())
    evidence["blob_lifecycle"] = verify_compiled_blob_lifecycle(client, url, wait_seconds)
    evidence["passed"] = (all(detail["passed"] for detail in evidence["scenarios"].values())
                          and evidence["blob_lifecycle"]["passed"])
    return evidence


# These observers wrap genuine DOM/URL/timer APIs on a fresh compiled-probe page. Capacity
# clicks alone suppress the download dispatch (32 OS downloads would add no cap evidence).
# The integrity scenario calls the actual native anchor click and verifies its on-disk output.
SETUP_BLOB_AUDIT = """
const [mode, name] = arguments;
const descriptors = [Object.getOwnPropertyDescriptor(URL, 'createObjectURL'),
  Object.getOwnPropertyDescriptor(URL, 'revokeObjectURL'),
  Object.getOwnPropertyDescriptor(HTMLAnchorElement.prototype, 'click'),
  Object.getOwnPropertyDescriptor(window, 'setTimeout')];
const create = URL.createObjectURL, revoke = URL.revokeObjectURL;
const click = HTMLAnchorElement.prototype.click, timeout = window.setTimeout;
const audit = window.__ncBlobAudit = {created: [], revoked: [], timers: [], clicks: 0,
  connected: [], names: [], activated: [], mode};
Object.defineProperty(window, 'showSaveFilePicker', {configurable: true, value: undefined});
document.getElementById('nativra-probe').setAttribute('data-download-name', name);
URL.createObjectURL = function(blob) { const url = create.call(URL, blob); audit.created.push(url); return url; };
URL.revokeObjectURL = function(url) { audit.revoked.push(url); return revoke.call(URL, url); };
window.setTimeout = function(callback, delay, ...args) {
  const handle = timeout.call(window, callback, delay, ...args);
  if (delay === 40000) audit.timers.push({callback, handle, args, delay});
  return handle;
};
HTMLAnchorElement.prototype.click = function() {
  if (!this.href.startsWith('blob:')) return click.call(this);
  audit.clicks++; audit.connected.push(this.isConnected); audit.names.push(this.download);
  audit.activated.push(navigator.userActivation?.isActive === true);
  if (mode === 'anchor-failure') throw new window.Error('Owned anchor dispatch failure');
  if (mode === 'large-download') return click.call(this);
};
audit.release = function(index) {
  const timer = audit.timers[index]; clearTimeout(timer.handle);
  timer.callback.apply(window, timer.args);
};
audit.close = function() {
  // Invoke every captured production release, including duplicate callbacks, before restoring.
  try { audit.timers.forEach((_, index) => audit.release(index)); }
  finally {
    [[URL, 'createObjectURL'], [URL, 'revokeObjectURL'], [HTMLAnchorElement.prototype, 'click'],
      [window, 'setTimeout']].forEach(([owner, key], index) => {
      if (descriptors[index]) Object.defineProperty(owner, key, descriptors[index]); else delete owner[key];
    });
  }
};
return true;
"""

BLOB_AUDIT_STATE = """
const a = window.__ncBlobAudit;
return {created: a.created.length, revoked: a.revoked.length, uniqueRevoked: new Set(a.revoked).size,
  live: a.created.filter(url => !a.revoked.includes(url)).length,
  oldestRevoked: a.revoked[0] === a.created[0], clicks: a.clicks,
  connected: a.connected.every(Boolean), activated: a.activated.every(Boolean), names: a.names,
  timers: a.timers.length, delays: a.timers.map(t => t.delay),
  anchors: document.querySelectorAll('a[download][href^="blob:"]').length};
"""
RELEASE_BLOB_URLS = """
const a = window.__ncBlobAudit, index = arguments[0];
if (index === null) a.timers.forEach((_, i) => { a.release(i); a.release(i); });
else { a.release(index); a.release(index); }
return true;
"""
CHECK_REVOKED_BLOB_URLS = """
const done = arguments[arguments.length - 1], a = window.__ncBlobAudit;
Promise.all(a.created.map(url => fetch(url).then(() => false, () => true)))
  .then(results => done({count: results.length, allUnavailable: results.every(Boolean)}),
        error => done({error: String(error)}));
"""
CLOSE_BLOB_AUDIT = "window.__ncBlobAudit?.close(); return true;"


def completed_download_path(client: WebDriverClient, name: str, wait_seconds: float) -> Path:
    # Never scan or remove unrelated downloads. Each compiled launch gets a fresh nonce name.
    if Path(name).name != name or not name.startswith("nativra-large-") or not name.endswith(".bin"):
        raise ValueError("Unexpected integrity download filename")
    path = client.download_directory / name
    deadline = time.monotonic() + wait_seconds
    while True:
        if (path.is_file() and path.stat().st_size == LARGE_DOWNLOAD_SIZE
                and not path.with_suffix(path.suffix + ".part").exists()
                and not path.with_suffix(path.suffix + ".crdownload").exists()):
            return path
        if time.monotonic() >= deadline:
            raise TimeoutError(f"Browser did not complete the owned download: {name}")
        time.sleep(0.05)


def download_integrity(path: Path) -> dict[str, Any]:
    payload = path.read_bytes()
    digest = hashlib.sha256(payload).hexdigest()
    return {"bytes": len(payload), "sha256": digest,
            "passed": len(payload) == LARGE_DOWNLOAD_SIZE and digest == LARGE_DOWNLOAD_SHA256}


def blob_receipt_ok(result: dict[str, Any], scenario: str, events: list[str]) -> bool:
    actual = result.get("events", [])
    return (result.get("scenario") == scenario and result.get("capability") == "DownloadOnly"
            and type(result.get("callbackCount")) is int and result["callbackCount"] == len(events)
            and [event.get("type") for event in actual] == events
            and result.get("status") == ("error" if events[-1] == "Failed" else "done")
            and all(event.get("errorType") and event.get("errorMessage") for event in actual if event.get("type") == "Failed"))


def verify_compiled_blob_lifecycle(client: WebDriverClient, url: str, wait_seconds: float = 30.0) -> dict[str, Any]:
    evidence: dict[str, Any] = {"passed": False, "scenarios": {}}
    for scenario in ("large-download", "capacity-fill", "anchor-failure"):
        detail: dict[str, Any] = {"passed": False}
        evidence["scenarios"][scenario] = detail
        path = None
        base_name = "nativra-large-" + uuid.uuid4().hex
        try:
            scenario_url = f"{url}&blob_scenario={scenario}" if "?" in url else f"{url}?blob_scenario={scenario}"
            client.navigate(scenario_url)
            wait_for_probe_result(client, "saver", None, wait_seconds)
            client.execute_sync(SETUP_BLOB_AUDIT, [scenario, base_name])
            result = click_probe(client, "saver", scenario, wait_seconds)
            detail["result"] = result
            detail["before"] = before = client.execute_sync(BLOB_AUDIT_STATE)
            expected = (["DownloadStarted"] * 32 + ["Failed"] if scenario == "capacity-fill"
                        else ["Failed"] if scenario == "anchor-failure" else ["DownloadStarted"])
            checks = {"compiled_receipt": blob_receipt_ok(result, scenario, expected),
                      "anchor_removed": before.get("anchors") == 0, "anchor_was_attached": before.get("connected") is True,
                      "native_delay_registered": before.get("delays") == [40000] * (32 if scenario == "capacity-fill" else 1)}
            if scenario == "large-download":
                name = base_name + ".bin"
                checks["native_download_requested"] = (before.get("created") == before.get("live") == before.get("clicks") == 1
                    and before.get("revoked") == 0 and before.get("activated") is True and before.get("names") == [name]
                    and result.get("events", [{}])[0].get("fileName") == name)
                path = completed_download_path(client, name, wait_seconds)
                client.execute_sync(RELEASE_BLOB_URLS, [None])
                # Read the completed browser download AFTER revoking its URL, never the source Blob.
                detail["download"] = download_integrity(path)
                checks["completed_file_length_and_sha256_after_revocation"] = detail["download"]["passed"]
            elif scenario == "capacity-fill":
                checks["cap_rejects_33_without_evicting_active_urls"] = (
                    before.get("created") == before.get("live") == before.get("clicks") == before.get("timers") == 32
                    and before.get("revoked") == 0)
                client.execute_sync(RELEASE_BLOB_URLS, [0])
                detail["one_released"] = released = client.execute_sync(BLOB_AUDIT_STATE)
                checks["one_release_is_idempotent"] = (released.get("live") == 31 and released.get("revoked") == 1
                                                        and released.get("oldestRevoked") is True)
                recovery = click_probe(client, "saver", "capacity-recovery", wait_seconds, after_launch_id=result["launchId"])
                detail["recovery"] = recovery
                recovered = client.execute_sync(BLOB_AUDIT_STATE)
                checks["released_capacity_reused"] = (blob_receipt_ok(recovery, "capacity-recovery", ["DownloadStarted"])
                    and recovered.get("created") == recovered.get("clicks") == recovered.get("timers") == 33
                    and recovered.get("live") == 32 and recovered.get("revoked") == 1)
                # The overflow receipt must remain exact-once after a subsequent public launch.
                retained = saver_launch(recovery, result["launchId"])
                checks["overflow_receipt_retained"] = retained == saver_launch(result, result["launchId"])
                client.execute_sync(RELEASE_BLOB_URLS, [None])
            else:
                checks["failed_anchor_immediately_releases_url"] = (
                    before.get("created") == before.get("clicks") == before.get("revoked") == before.get("uniqueRevoked") == 1
                    and before.get("live") == 0)
                client.execute_sync(RELEASE_BLOB_URLS, [None])
            detail["after"] = after = client.execute_sync(BLOB_AUDIT_STATE)
            count = 33 if scenario == "capacity-fill" else 1
            checks["all_urls_revoked_once"] = (after.get("created") == after.get("revoked") == after.get("uniqueRevoked") == count
                                              and after.get("live") == after.get("anchors") == 0)
            detail["revoked_fetch"] = fetched = client.execute_async(CHECK_REVOKED_BLOB_URLS)
            checks["native_urls_unavailable"] = fetched.get("count") == count and fetched.get("allUnavailable") is True
            detail["checks"] = checks
            detail["passed"] = all(checks.values())
        except Exception as exc:
            detail["error"] = str(exc)
        finally:
            try:
                client.execute_sync(CLOSE_BLOB_AUDIT)
            except Exception as exc:
                detail.update(passed=False, cleanup_error=str(exc))
            # Remove only this nonce-owned completed file; no shared Downloads directory cleanup.
            if path is not None:
                path.unlink(missing_ok=True)
    evidence["passed"] = all(detail["passed"] for detail in evidence["scenarios"].values())
    return evidence


FETCH_COOKIE_ENDPOINT = """
const done = arguments[arguments.length - 1];
fetch(arguments[0], {credentials: 'include'}).then(response => {
  if (!response.ok) throw new Error('HTTP ' + response.status);
  return response.json();
}).then(done, error => done({error: String(error)}));
"""


def fetch_cookie_endpoint(client: WebDriverClient, endpoint: str) -> dict[str, Any]:
    result = client.execute_async(FETCH_COOKIE_ENDPOINT, [endpoint])
    if (not isinstance(result, dict) or not isinstance(result.get("cookies"), dict)
            or not isinstance(result.get("cookieHeader"), str)):
        raise RuntimeError(f"{endpoint} did not return a cookie receipt: {result!r}")
    return result


def cookie_header_values(header: str, name: str) -> list[str]:
    entries = [entry.strip().partition("=") for entry in header.split(";")]
    return [value for key, sep, value in entries if sep and key == name]


def cookie_snapshot_matches(steps: dict[str, Any], step: str, expected: dict[str, list[str]]) -> bool:
    snapshot = steps.get(step, {})
    if snapshot.get("status") != "ok" or not isinstance(snapshot.get("value"), dict):
        return False
    value = snapshot["value"]
    cookies, document_cookie = value.get("cookies"), value.get("documentCookie")
    if not isinstance(cookies, list) or not isinstance(document_cookie, str):
        return False
    return all(
        [cookie.get("value") for cookie in cookies if cookie.get("name") == name] == values
        and cookie_header_values(document_cookie, name) == values
        for name, values in expected.items()
    )


def cookie_step_failed(steps: dict[str, Any], step: str, error_type: str) -> bool:
    result = steps.get(step, {})
    return result.get("status") == "error" and result.get("errorType") == error_type


def verify_compiled_cookies(
    client: WebDriverClient,
    base_url: str,
    bundle: str,
    label: str,
    wait_seconds: float = 30.0,
    *,
    domain_base_url: str | None = None,
    subdomain_base_url: str | None = None,
) -> dict[str, Any]:
    url = f"{base_url}/{bundle}/index.html?{PROBE_QUERY}"
    evidence: dict[str, Any] = {"label": label, "url": url, "passed": False, "checks": {}, "paths": {}}
    checks = evidence["checks"]
    server: dict[str, Any] = {}
    evidence["server"] = server
    client_cookie = "nc_session"
    expiry_cookie = "nc_future"
    foreign_cookie = "nc_foreign"
    domain_cookie = "nc_domain"
    scoped_cookie = "nativra_probe_scoped"
    http_only = "srv_httponly"
    round_trip = ["nativra_round_trip"]
    unsupported = "UnsupportedCookieOperationException"
    stage = "round trip"
    try:
        client.navigate(url)
        wait_for_probe_result(client, "cookies", None, wait_seconds)
        server["set"] = fetch_cookie_endpoint(client, "/set-httponly")
        try:
            evidence["run"] = run = click_probe(client, "cookies", "run", wait_seconds)
            server["before_logout"] = fetch_cookie_endpoint(client, "/echo-cookies")
        finally:
            evidence["foreign_cleanup"] = cleanup = click_probe(client, "cookies", "clean-foreign", wait_seconds)
        server["logout"] = fetch_cookie_endpoint(client, "/logout-httponly")
        server["after_logout"] = fetch_cookie_endpoint(client, "/echo-cookies")
        survivor_header = server["before_logout"]["cookieHeader"]
        checks["owned_cookies_removed_on_server"] = not any(
            cookie_header_values(survivor_header, name) for name in (client_cookie, expiry_cookie)
        )
        checks["foreign_cookie_survives_on_server"] = cookie_header_values(survivor_header, foreign_cookie) == ["keep_me"]
        checks["foreign_cookie_cleaned_up"] = (
            cleanup.get("status") == "done"
            and cleanup.get("steps", {}).get("cleanForeign", {}).get("status") == "ok"
            and foreign_cookie not in server["after_logout"]["cookies"]
        )
        checks["http_only_survives_client_removal"] = server["before_logout"]["cookies"].get(http_only) == "opaque"
        checks["http_only_removed_by_server_logout"] = (
            server["logout"]["cookies"].get(http_only) == "opaque" and http_only not in server["after_logout"]["cookies"]
        )
        steps = run.get("steps", {})
        checks.update({
            "run_completed": run.get("status") == "done",
            "beforeSet": cookie_snapshot_matches(
                steps, "beforeSet", {http_only: [], client_cookie: [], expiry_cookie: [], foreign_cookie: []}
            ),
            "setValid": steps.get("setValid", {}).get("status") == "ok",
            "setValidIsSessionCookie": (
                steps.get("setValid", {}).get("status") == "ok"
                and isinstance(steps.get("setValid", {}).get("value"), dict)
                and "expiresDate" in steps["setValid"]["value"]
                and steps["setValid"]["value"]["expiresDate"] is None
            ),
            "setFutureExpiry": steps.get("setFutureExpiry", {}).get("status") == "ok",
            "setFutureExpiryHasDate": (
                steps.get("setFutureExpiry", {}).get("status") == "ok"
                and isinstance(steps.get("setFutureExpiry", {}).get("value"), dict)
                and steps["setFutureExpiry"]["value"].get("expiresDate") is not None
            ),
            "afterSet": cookie_snapshot_matches(steps, "afterSet", {client_cookie: round_trip, expiry_cookie: round_trip}),
            "setPastExpiry": steps.get("setPastExpiry", {}).get("status") == "ok",
            "afterPastExpiry": cookie_snapshot_matches(steps, "afterPastExpiry", {client_cookie: round_trip, expiry_cookie: []}),
            "setMalformed": cookie_step_failed(steps, "setMalformed", "IllegalArgumentException"),
            "setMalformedValue": cookie_step_failed(steps, "setMalformedValue", "IllegalArgumentException"),
            "afterMalformedValue": cookie_snapshot_matches(steps, "afterMalformedValue", {client_cookie: round_trip, expiry_cookie: [], "nc_bad_val": []}),
            "setHttpOnly": cookie_step_failed(steps, "setHttpOnly", unsupported),
            "removeAllCookies": cookie_step_failed(steps, "removeAllCookies", unsupported),
            "afterRemoveAll": cookie_snapshot_matches(steps, "afterRemoveAll", {client_cookie: round_trip, expiry_cookie: []}),
            "foreignSeed": steps.get("foreignSeed", {}).get("status") == "ok",
            "restoreFutureExpiry": steps.get("restoreFutureExpiry", {}).get("status") == "ok",
            "beforeRemoveOwned": cookie_snapshot_matches(
                steps, "beforeRemoveOwned", {client_cookie: round_trip, expiry_cookie: round_trip, foreign_cookie: ["keep_me"]}
            ),
            "removeCookiesSetByThisManager": steps.get("removeCookiesSetByThisManager", {}).get("status") == "ok",
            "afterRemoveOwned": cookie_snapshot_matches(
                steps, "afterRemoveOwned", {client_cookie: [], expiry_cookie: [], http_only: [], foreign_cookie: ["keep_me"]}
            ),
        })

        stage = "seed path cookies"
        # The two bundle runs share a cookie jar. Clear earlier path fixtures before seeding.
        client.execute_sync("""
            for (const path of arguments[1]) {
              document.cookie = arguments[0] + '=; Path=' + path + '; Max-Age=0';
            }
        """, [scoped_cookie, list(COOKIE_SCOPE_PATHS)])
        evidence["seed"] = seed = click_probe(client, "cookies", "seed-paths", wait_seconds)
        checks["seed_paths"] = seed.get("status") == "done" and all(
            seed.get("steps", {}).get(step, {}).get("status") == "ok" for step in ("setPathA", "setPathB")
        )
        for path in COOKIE_SCOPE_PATHS:
            stage = path
            name = path.strip("/").rsplit("/", 1)[-1]
            path_url = f"{base_url}{path}?{PROBE_QUERY}&bundle={bundle}"
            client.navigate(path_url)
            wait_for_probe_result(client, "cookies", None, wait_seconds)
            evidence["paths"][name] = read = click_probe(client, "cookies", "read-path", wait_seconds)
            steps = read.get("steps", {})
            checks[name] = (
                read.get("status") == "done"
                and urllib.parse.urlsplit(read.get("url", "")).path == path
                and cookie_snapshot_matches(steps, "currentPath", {scoped_cookie: [name]})
                and cookie_step_failed(steps, "otherPath", unsupported)
                and cookie_step_failed(steps, "otherOrigin", unsupported)
            )
        if domain_base_url is not None and subdomain_base_url is not None:
            domain_host = urllib.parse.urlsplit(domain_base_url).hostname or ""
            domain_evidence: dict[str, Any] = {"parent_url": f"{domain_base_url}/{bundle}/index.html?{PROBE_QUERY}", "subdomain_url": f"{subdomain_base_url}/{bundle}/index.html?{PROBE_QUERY}"}
            evidence["domain"] = domain_evidence
            stage = "domain seed"
            client.navigate(domain_evidence["parent_url"])
            wait_for_probe_result(client, "cookies", None, wait_seconds)
            domain_evidence["seed"] = dseed = click_probe(client, "cookies", "domain-seed", wait_seconds)
            domain_evidence["parent_echo"] = parent_echo = fetch_cookie_endpoint(client, "/echo-cookies")
            dsteps = dseed.get("steps", {})
            checks["domain_seed"] = (
                dseed.get("status") == "done"
                and dsteps.get("setExplicitDomain", {}).get("status") == "ok"
                and isinstance(dsteps.get("setExplicitDomain", {}).get("value"), dict)
                and dsteps["setExplicitDomain"]["value"].get("domain") == domain_host
                and dsteps["setExplicitDomain"]["value"].get("expiresDate") is None
                and cookie_step_failed(dsteps, "setForeignDomain", "IllegalArgumentException")
                and cookie_snapshot_matches(dsteps, "afterDomainSet", {domain_cookie: ["domain_shared"]})
                and cookie_header_values(parent_echo.get("cookieHeader", ""), domain_cookie) == ["domain_shared"]
            )
            stage = "subdomain read"
            client.navigate(domain_evidence["subdomain_url"])
            wait_for_probe_result(client, "cookies", None, wait_seconds)
            domain_evidence["subdomain_read"] = dread = click_probe(client, "cookies", "domain-read", wait_seconds)
            domain_evidence["subdomain_echo"] = sub_echo = fetch_cookie_endpoint(client, "/echo-cookies")
            checks["subdomain_observes_explicit_domain_cookie"] = (
                dread.get("status") == "done"
                and cookie_snapshot_matches(dread.get("steps", {}), "subdomainSnapshot", {domain_cookie: ["domain_shared"]})
                and cookie_header_values(sub_echo.get("cookieHeader", ""), domain_cookie) == ["domain_shared"]
            )
            stage = "domain remove"
            client.navigate(domain_evidence["parent_url"])
            wait_for_probe_result(client, "cookies", None, wait_seconds)
            domain_evidence["remove"] = dremove = click_probe(client, "cookies", "domain-remove", wait_seconds)
            rsteps = dremove.get("steps", {})
            checks["domain_remove_on_parent"] = (
                dremove.get("status") == "done"
                and rsteps.get("retrackDomain", {}).get("status") == "ok"
                and rsteps.get("removeDomainOwned", {}).get("status") == "ok"
                and cookie_snapshot_matches(rsteps, "afterDomainRemove", {domain_cookie: []})
            )
            stage = "subdomain verify removed"
            client.navigate(domain_evidence["subdomain_url"])
            wait_for_probe_result(client, "cookies", None, wait_seconds)
            domain_evidence["subdomain_after_remove"] = dafter = click_probe(client, "cookies", "domain-read", wait_seconds)
            domain_evidence["subdomain_echo_after_remove"] = sub_after = fetch_cookie_endpoint(client, "/echo-cookies")
            checks["subdomain_observes_domain_cookie_removed"] = (
                dafter.get("status") == "done"
                and cookie_snapshot_matches(dafter.get("steps", {}), "subdomainSnapshot", {domain_cookie: []})
                and not cookie_header_values(sub_after.get("cookieHeader", ""), domain_cookie)
            )
    except Exception as exc:
        evidence["error"] = f"{stage}: {exc}"
        return evidence
    evidence["passed"] = all(checks.values())
    return evidence


def run_suite(
    client: WebDriverClient,
    base_url: str,
    browser: str,
    check_js_sample: bool,
    check_wasm_sample: bool,
    *,
    insecure_base_url: str | None = None,
    domain_base_url: str | None = None,
    subdomain_base_url: str | None = None,
) -> dict[str, Any]:
    client.set_timeouts(script_ms=25000, page_load_ms=30000)
    if browser in {"safari", "webkit"}:
        client.set_window_rect(width=1280, height=900)
    client.navigate(f"{base_url}/harness.html")

    # Wait for iframe to load
    deadline = time.monotonic() + 15.0
    while time.monotonic() < deadline:
        loaded = client.execute_sync(
            """
            const f = document.getElementById('webview-iframe');
            return Boolean(f && f.contentDocument && f.contentDocument.getElementById('frame-input'));
            """
        )
        if loaded:
            break
        time.sleep(0.2)

    user_agent = client.execute_sync("return navigator.userAgent;")

    # 1. #170 Zoom & Focus matrix
    zoom_results = []
    for level in ZOOM_LEVELS:
        res = client.execute_sync("return window.__runZoomCheck(arguments[0]);", [level])
        zoom_results.append(res)

    disposal = client.execute_sync("return window.__runIframeDisposalCheck();")

    # 2. #48 & #49 Web Saver / Blob retention
    blob_check = client.execute_async(
        """
        const done = arguments[arguments.length - 1];
        window.__runBlobDownloadCheck().then(done).catch((e) => done({ error: String(e) }));
        """
    )

    # 3. #69 CookieManager
    cookie_check = client.execute_async(
        """
        const done = arguments[arguments.length - 1];
        window.__runCookieCheck().then(done).catch((e) => done({ error: String(e) }));
        """
    )

    harness_errors = client.execute_sync("return window.__errors || [];")

    # 4. Record both compiled probes before mounting the full Showcase samples.
    bundles = [
        (bundle, label) for enabled, bundle, label in (
            (check_js_sample, "sample-js", "sample:web-js"),
            (check_wasm_sample, "sample-wasm", "sample:web-wasm"),
        ) if enabled
    ]
    compiled_saver: list[dict[str, Any]] = []
    compiled_cookies: list[dict[str, Any]] = []
    for bundle, label in bundles:
        url = f"{base_url}/{bundle}/index.html?{PROBE_QUERY}"
        compiled_saver.append(verify_compiled_saver(client, url, label, browser, insecure_base_url=insecure_base_url))
        compiled_cookies.append(
            verify_compiled_cookies(
                client,
                base_url,
                bundle,
                label,
                domain_base_url=domain_base_url,
                subdomain_base_url=subdomain_base_url,
            )
        )

    samples = [
        verify_sample_bundle(
            client, f"{base_url}/{bundle}/index.html", label,
            browser=browser, focus_canvas=browser in ("safari", "webkit") and bundle == "sample-js",
        )
        for bundle, label in bundles
    ]

    harness_zoom_ok = all(
        r.get("aligned") and r.get("hitMatchesIframe") and r.get("focusHeld") and r.get("focusReturnedToCanvas")
        for r in zoom_results
    ) and bool(disposal.get("detached"))

    blob_ok = (
        bool(blob_check.get("clickDispatched"))
        and bool(blob_check.get("immediateReadMatches"))
        and bool(blob_check.get("revokedAfterDelay"))
    )

    cookie_ok = (
        bool(cookie_check.get("hasSession"))
        and bool(cookie_check.get("hasFuture"))
        and bool(cookie_check.get("createdBeforeDelete"))
        and bool(cookie_check.get("deletedAfterZeroMaxAge"))
        and bool(cookie_check.get("subPathHiddenAtRoot"))
        and bool(cookie_check.get("serverSawHttpOnly"))
        and not bool(cookie_check.get("jsSawHttpOnly"))
    )

    def bundle_check(results: list[dict[str, Any]]) -> dict[str, Any]:
        passed = all(result["passed"] for result in results) if results else None
        return {
            "status": ("passed" if passed else "failed") if results else "skipped",
            "executed_bundles": len(results), "all_passed": passed, "passed": passed, "bundles": results,
        }

    def issue_check(harness_passed: bool, compiled: dict[str, Any]) -> dict[str, Any]:
        return {
            "passed": harness_passed and (not bundles or compiled["passed"] is True),
            "harness_passed": harness_passed, "harness_only": not bundles,
            "compiled_status": compiled["status"],
        }

    saver_check = bundle_check(compiled_saver)
    cookies_check = bundle_check(compiled_cookies)
    showcase = bundle_check(samples)
    showcase.update({
        field: all(sample.get(field) is True for sample in samples) if samples else None
        for field in (
            "geometry_passed", "zoomed_pointer_passed", "css_zoom_guard_passed",
            "neutral_recovery_passed", "consistent_backing",
        )
    })
    limitation = any(sample.get("known_upstream_compose_css_zoom_limitation_observed") for sample in samples)
    showcase["known_upstream_compose_css_zoom_limitation_observed"] = limitation
    checks = {
        "issue_170_zoom_focus": {
            **issue_check(harness_zoom_ok, showcase),
            "levels": zoom_results, "disposal": disposal, "samples_passed": showcase["passed"],
            "samples_geometry_passed": showcase["geometry_passed"],
            "samples_zoomed_pointer_passed": showcase["zoomed_pointer_passed"],
            "samples_css_zoom_guard_passed": showcase["css_zoom_guard_passed"],
            "neutral_recovery_passed": showcase["neutral_recovery_passed"],
            "known_upstream_compose_css_zoom_limitation_observed": limitation,
        },
        "issues_48_49_blob_saver": {**issue_check(blob_ok, saver_check), "result": blob_check},
        "issue_69_cookie_manager": {**issue_check(cookie_ok, cookies_check), "result": cookie_check},
        "showcase_samples": showcase,
        "compiled_saver": saver_check,
        "compiled_cookies": cookies_check,
    }
    return {
        "browser": browser, "user_agent": user_agent,
        "overall_passed": not harness_errors and all(
            check.get("status") == "skipped" or check["passed"] is True for check in checks.values()
        ),
        "checks": checks,
        "harness_errors": harness_errors,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Run real cross-browser W3C WebDriver verification.")
    parser.add_argument("--browser", required=True, choices=("firefox", "chrome", "safari", "webkit"))
    parser.add_argument("--driver-bin", default=None)
    parser.add_argument("--browser-bin", default=None)
    parser.add_argument("--js-dist", type=Path, default=None)
    parser.add_argument("--wasm-dist", type=Path, default=None)
    parser.add_argument("--domain-host", default=None)
    parser.add_argument("--subdomain-host", default=None)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)

    servers: list[ReusableTCPServer] = []
    driver_proc: subprocess.Popen[str] | None = None
    client: WebDriverClient | None = None
    session_caps: dict[str, Any] = {}
    downloads = (
        tempfile.TemporaryDirectory(prefix="nativra-downloads-")
        if args.browser not in {"safari", "webkit"}
        else None
    )
    download_directory = Path(downloads.name) if downloads is not None else Path.home() / "Downloads"
    if downloads is None:
        download_directory.mkdir(parents=True, exist_ok=True)
    try:
        server, http_port = start_fixture_server(args.js_dist, args.wasm_dist)
        servers.append(server)
        insecure_base_url = None
        insecure_fixture_error = None
        if args.js_dist is not None or args.wasm_dist is not None:
            try:
                ip = private_interface_ip()
                insecure_server, insecure_port = start_fixture_server(args.js_dist, args.wasm_dist, bind_ip=ip)
                servers.append(insecure_server)
                insecure_base_url = f"http://{ip}:{insecure_port}"
            except (OSError, RuntimeError) as exc:
                insecure_fixture_error = str(exc)
        driver_port = find_free_port()
        cmd, caps = build_driver_command_and_caps(args.browser, driver_port, args.driver_bin, args.browser_bin,
                                                  download_directory=download_directory)
        driver_proc = subprocess.Popen(cmd, text=True)
        client = WebDriverClient(f"http://127.0.0.1:{driver_port}")
        client.download_directory = download_directory
        client.wait_ready(deadline_seconds=25.0)
        session_caps = client.start_session(caps)
        domain_base_url = f"http://{args.domain_host}:{http_port}" if args.domain_host else None
        subdomain_base_url = f"http://{args.subdomain_host}:{http_port}" if args.subdomain_host else None
        report = run_suite(
            client=client,
            base_url=f"http://127.0.0.1:{http_port}",
            browser=args.browser,
            check_js_sample=args.js_dist is not None,
            check_wasm_sample=args.wasm_dist is not None,
            insecure_base_url=insecure_base_url,
            domain_base_url=domain_base_url,
            subdomain_base_url=subdomain_base_url,
        )
        if insecure_fixture_error is not None:
            report["insecure_fixture_error"] = insecure_fixture_error
    except Exception as exc:
        report = {"browser": args.browser, "overall_passed": False, "error": str(exc)}
    finally:
        if client is not None:
            client.close()
        if driver_proc is not None:
            driver_proc.terminate()
            try:
                driver_proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                driver_proc.kill()
                driver_proc.wait()
        for server in servers:
            server.shutdown()
            server.server_close()
        if downloads is not None:
            downloads.cleanup()
    report["session_capabilities"] = {
        "browserName": session_caps.get("browserName"),
        "browserVersion": session_caps.get("browserVersion"),
        "platformName": session_caps.get("platformName"),
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))
    return 0 if report["overall_passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())

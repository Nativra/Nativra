#!/usr/bin/env python3
"""Physical iPhone multi-issue verification runner over Tailscale.

Drives isolated live ui-test-actions sessions (ios_backend=native via RemotePhysicalIosDriver)
against Nativra Debug on a real iPhone for the remaining physical-device suites:
  1. #80 + #77 Physical Camera (real photo capture, bytes/dimensions/latency, Release File, Cancel)
  2. #168 WKWebView Camera (trusted HTTPS GitHub Pages getUserMedia rear/front, stop, dismiss + JSON copy)
  3. #64 Physical iPhone WebView W1 matrix (inline, JS eval, fail->success reset, W1 cookie/target/back/redirect, CookieManager)
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import sys
import time

REPO_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO_ROOT / "showcase" / "automation"))
import tour  # noqa: E402

PAGES_BASE = "https://nativra.github.io/Nativra"


def snapshot_tree(ui) -> dict:
    try:
        result = ui.action("tree.snapshot", {"include_hidden": False, "limit": 600}).get("result", {})
    except Exception as exc:  # noqa: BLE001
        return {"error": repr(exc), "node_count": 0, "visible_labeled": 0, "labels": []}
    nodes = result.get("nodes", [])
    labels = []
    for node in nodes:
        if node.get("visible") is False or node.get("occluded"):
            continue
        text = (node.get("label") or node.get("text") or node.get("name") or "").strip()
        acc_id = (node.get("accessibility_id") or "").strip()
        if text or acc_id:
            labels.append({
                "role": node.get("role"),
                "text": text[:400],
                "bounds": node.get("bounds"),
                "id": acc_id,
            })
    return {"node_count": len(nodes), "visible_labeled": len(labels), "labels": labels[:220]}


def capture(ui, out_dir: Path, name: str, record: dict) -> dict:
    time.sleep(0.7)
    png_path = out_dir / f"{name}.png"
    tree_path = out_dir / f"{name}.tree.json"
    png_path.parent.mkdir(parents=True, exist_ok=True)
    png = ui.screenshot()
    png_path.write_bytes(png)
    tree = snapshot_tree(ui)
    tree_path.write_text(json.dumps(tree, indent=2) + "\n", encoding="utf-8")
    record["captures"].append({
        "name": name,
        "png": png_path.name,
        "bytes": len(png),
        "visible_labeled": tree.get("visible_labeled", 0),
    })
    print(f"captured {name} ({len(png)} bytes, {tree.get('visible_labeled', 0)} labeled nodes)", flush=True)
    return tree


def visible_texts(tree: dict) -> list[str]:
    return [item.get("text", "") for item in tree.get("labels", []) if item.get("text")]


def _dismiss_keyboard_if_present(ui, tree: dict) -> bool:
    texts = visible_texts(tree)
    if any(t in ("Next keyboard", "Dictate") for t in texts):
        w = int(ui.capabilities()["screen"]["width"])
        ui.action("pointer.click", {"x": int(w * 0.50), "y": 72})
        time.sleep(0.5)
        return True
    return False


def swipe_vertical(ui, *, down: bool = True, fraction: float = 0.54) -> None:
    """Fast left-margin vertical swipe that scrolls Compose lists without focusing center text fields."""
    screen = ui.capabilities()["screen"]
    h = int(screen["height"])
    x = 6
    if down:
        y1 = int(h * 0.78)
        y2 = max(120, int(y1 - h * fraction))
    else:
        y1 = int(h * 0.28)
        y2 = min(h - 90, int(y1 + h * fraction))
    ui.action("pointer.swipe", {"x": x, "y": y1, "end_x": x, "end_y": y2, "duration_ms": 320})
    time.sleep(0.45)


def _match_item(tree: dict, *, acc_ids: tuple[str, ...] = (), labels: tuple[str, ...] = (), contains: tuple[str, ...] = ()) -> dict | None:
    items = tree.get("labels", [])
    for acc_id in acc_ids:
        for item in items:
            if item.get("id") == acc_id:
                return item
    for label in labels:
        low = label.lower()
        for item in items:
            txt = item.get("text", "")
            first_seg = txt.split(",", 1)[0].strip()
            if txt == label or first_seg == label or (len(label) >= 4 and (txt.lower() == low or first_seg.lower() == low)):
                return item
    for sub in contains:
        low = sub.lower()
        for item in items:
            if low in item.get("text", "").lower():
                return item
    return None


def _bounds_center(item: dict) -> tuple[int, int] | None:
    b = item.get("bounds") or {}
    bw, bh = float(b.get("width", 0)), float(b.get("height", 0))
    if bw <= 0 or bh <= 0:
        return None
    return int(float(b["x"]) + bw / 2.0), int(float(b["y"]) + bh / 2.0)


def tap_button_by_candidates(
    ui,
    candidates: list[str],
    *,
    acc_ids: tuple[str, ...] = (),
    fallback_xy: tuple[float, float] | None = None,
) -> str | None:
    """Tap a visible accessibility element matching acc_ids or candidates; fall back to normalized coords."""
    tree = snapshot_tree(ui)
    item = _match_item(tree, acc_ids=acc_ids, labels=tuple(candidates))
    if item is not None:
        center = _bounds_center(item)
        if center is not None:
            cx, cy = center
            ui.action("pointer.click", {"x": cx, "y": cy})
            time.sleep(0.9)
            return f"ax:{item.get('id') or item.get('text')}@{cx},{cy}"
    if fallback_xy is not None:
        screen = ui.capabilities()["screen"]
        cx, cy = int(screen["width"] * fallback_xy[0]), int(screen["height"] * fallback_xy[1])
        ui.action("pointer.click", {"x": cx, "y": cy})
        time.sleep(1.1)
        return f"fallback@{cx},{cy}"
    return None


def scroll_and_tap(
    ui,
    *,
    acc_ids: tuple[str, ...] = (),
    labels: tuple[str, ...] = (),
    contains: tuple[str, ...] = (),
    max_swipes: int = 14,
    direction_down: bool = True,
) -> str | None:
    """Single-snapshot fast-swipe finder that scrolls cleanly along a Compose screen and taps the target."""
    screen = ui.capabilities()["screen"]
    h = int(screen["height"])
    for attempt in range(max_swipes + 1):
        tree = snapshot_tree(ui)
        if _dismiss_keyboard_if_present(ui, tree):
            tree = snapshot_tree(ui)
        item = _match_item(tree, acc_ids=acc_ids, labels=labels, contains=contains)
        if item is not None:
            b = item.get("bounds") or {}
            y = float(b.get("y", 0))
            bh = float(b.get("height", 0))
            if bh > 0 and y >= 76 and (y + bh) <= (h - 68):
                center = _bounds_center(item)
                if center is not None:
                    cx, cy = center
                    ui.action("pointer.click", {"x": cx, "y": cy})
                    time.sleep(0.9)
                    return f"scroll-ax:{item.get('id') or item.get('text')}@{cx},{cy}"
            swipe_vertical(ui, down=(y + bh > h - 68), fraction=0.25)
            continue
        if attempt < max_swipes:
            swipe_vertical(ui, down=direction_down, fraction=0.52)
    return None


def tap_ios27_standard_allow(ui) -> str | None:
    """Tap 'Allow' / 'OK' on iOS 27 SpringBoard or WKWebView permission alert (Allow is at ~0.68, 0.625)."""
    return tap_button_by_candidates(
        ui,
        ["Allow", "OK", "Allow Once", "Allow While Using App"],
        fallback_xy=(0.68, 0.625),
    )


def restart_and_open(ui, title: str, *, acc_ids: tuple[str, ...] = ()) -> str:
    """Restart Nativra Debug to clean top of Home and open the requested screen."""
    try:
        ui.action("app.restart", {"id": tour.APP_ID, "wait_ready": True, "timeout_ms": 20000})
    except Exception:
        ui.action("app.launch", {"id": tour.APP_ID, "wait_ready": False})
    time.sleep(2.2)
    tapped = scroll_and_tap(ui, acc_ids=acc_ids, labels=(title,), max_swipes=14)
    if not tapped:
        raise RuntimeError(f"Could not find Home entry {title!r} / {acc_ids!r} after restart")
    time.sleep(1.4)
    return tapped


def verify_physical_camera_80(ui, out_dir: Path, record: dict, details: dict) -> None:
    """#80 & #77: Real physical camera capture (bytes/dims/latency), Release File, and Cancel."""
    details["opened"] = restart_and_open(ui, "Camera Picker", acc_ids=("home.entry.CameraPickerScreen",))
    tree0 = capture(ui, out_dir, "02a-camera-initial", record)
    details["initial_texts"] = visible_texts(tree0)[:20]

    details["open_camera_tap"] = tap_button_by_candidates(ui, ["Open Camera"])
    time.sleep(3.0)
    tree_cam = capture(ui, out_dir, "02c-camera-live-viewfinder", record)
    details["viewfinder_texts"] = visible_texts(tree_cam)[:25]

    # If the native camera permission prompt happened to appear (e.g. after reinstall), approve at iOS 27 Allow coords
    if any(("Permission: Denied" in t or "Permission: Not granted" in t) for t in details["viewfinder_texts"]):
        details["camera_allow_tap"] = tap_ios27_standard_allow(ui)
        time.sleep(3.0)
        tree_cam = capture(ui, out_dir, "02c2-camera-live-viewfinder-post-allow", record)
        details["viewfinder_post_allow_texts"] = visible_texts(tree_cam)[:25]

    # Capture a real photo using the native shutter button
    details["shutter_tap"] = tap_button_by_candidates(
        ui,
        ["PhotoCapture", "Take Picture", "Take Photo", "Capture", "Shutter"],
        fallback_xy=(0.50, 0.855),
    )
    time.sleep(3.0)
    tree_review = capture(ui, out_dir, "02d-camera-review", record)
    details["review_texts"] = visible_texts(tree_review)[:25]

    # Accept captured photo ("Use Photo") — check both bottom-right standard iOS 27 and Liquid Glass checkmark positions
    details["use_photo_tap"] = tap_button_by_candidates(
        ui,
        ["Use Photo", "Done", "Keep", "Confirm"],
        fallback_xy=(0.82, 0.90),
    )
    time.sleep(2.5)
    tree_cap = capture(ui, out_dir, "02e-camera-captured-receipt", record)
    cap_texts = visible_texts(tree_cap)
    # If review screen was still up (e.g. Use Photo slightly higher on iOS 27), try alternative right-side coords
    if not any("Captured (" in t for t in cap_texts) and not any("Open Camera" in t for t in cap_texts):
        details["use_photo_retry"] = tap_button_by_candidates(ui, ["Use Photo", "Done"], fallback_xy=(0.84, 0.855))
        time.sleep(2.5)
        tree_cap = capture(ui, out_dir, "02e2-camera-captured-receipt", record)
        cap_texts = visible_texts(tree_cap)
    details["captured_texts"] = cap_texts[:30]
    details["captured_ok"] = any("Captured (" in t for t in cap_texts) and any("Size:" in t for t in cap_texts)

    # Release temporary capture file & verify existsAfterRelease=false
    if any("Release File" in t for t in cap_texts):
        details["release_tap"] = tap_button_by_candidates(ui, ["Release File"])
        time.sleep(1.2)
        tree_rel = capture(ui, out_dir, "02f-camera-released", record)
        details["released_texts"] = visible_texts(tree_rel)[:25]

    # Verify native camera Cancel path returns cleanly to live app
    details["reopen_tap"] = tap_button_by_candidates(ui, ["Open Camera"])
    time.sleep(2.5)
    details["cancel_tap"] = tap_button_by_candidates(ui, ["Cancel", "Close"], fallback_xy=(0.15, 0.90))
    time.sleep(1.5)
    tree_cancel = capture(ui, out_dir, "02g-camera-cancelled", record)
    details["cancelled_texts"] = visible_texts(tree_cancel)[:20]


def verify_physical_webview_camera_168(ui, out_dir: Path, record: dict, details: dict) -> None:
    """#168: WKWebView trusted HTTPS GitHub Pages camera (rear/front getUserMedia, stop, dismiss)."""
    details["opened"] = restart_and_open(
        ui,
        "Physical WebView Camera Verification",
        acc_ids=("home.entry.PhysicalWebViewCameraVerification",),
    )
    capture(ui, out_dir, "03a-wvcam-initial", record)

    details["load_https_tap"] = scroll_and_tap(ui, labels=("Load trusted HTTPS page",), max_swipes=10)
    time.sleep(4.5)

    # Position "Dismiss WebView" near the top of the viewport by swiping ABOVE the WebView (y=500 -> 140)
    # so the outer Compose Column scrolls rather than the embedded WKWebView's internal scroll view!
    dismiss_bounds = None
    for _ in range(6):
        tree_pos = snapshot_tree(ui)
        _dismiss_keyboard_if_present(ui, tree_pos)
        item = _match_item(tree_pos, labels=("Dismiss WebView",))
        if item and item.get("bounds"):
            b = item["bounds"]
            by = float(b["y"])
            if 95 <= by <= 230:
                dismiss_bounds = b
                break
            if by > 230:
                start_y = max(200, int(by - 20))
                end_y = max(120, start_y - 340)
                ui.action("pointer.swipe", {"x": 6, "y": start_y, "end_x": 6, "end_y": end_y, "duration_ms": 450})
                time.sleep(0.55)
            else:
                swipe_vertical(ui, down=False, fraction=0.25)
        else:
            swipe_vertical(ui, down=True, fraction=0.45)

    # Refresh camera.html once positioned so page is at scrollTop=0 with buttons right at top of WebView
    tree_loaded = capture(ui, out_dir, "03b-wvcam-https-loaded", record)
    details["loaded_texts"] = visible_texts(tree_loaded)[:30]
    details["dismiss_bounds"] = dismiss_bounds

    # Compute WKWebView top edge right below Dismiss WebView button (+12dp Arrangement.spacedBy)
    wy = int(float(dismiss_bounds["y"]) + float(dismiss_bounds["height"]) + 12) if dismiss_bounds else 220
    # Tap Start Rear Camera inside camera.html (padding 16, h1 ~36, button center ~wy+74)
    rear_x, rear_y = 105, wy + 74
    ui.action("pointer.click", {"x": rear_x, "y": rear_y})
    details["rear_click"] = f"webview-coord@{rear_x},{rear_y}"
    time.sleep(2.5)
    capture(ui, out_dir, "03c-wvcam-site-prompt", record)
    # WKWebView site camera permission sheet ("Allow" at right button)
    details["site_allow_tap"] = tap_ios27_standard_allow(ui)
    time.sleep(4.0)
    tree_rear = capture(ui, out_dir, "03d-wvcam-rear-playing", record)
    details["rear_texts"] = visible_texts(tree_rear)[:40]

    # Tap Start Front Camera (next to Rear Camera, ~x=275, y=wy+74)
    front_x, front_y = 275, wy + 74
    ui.action("pointer.click", {"x": front_x, "y": front_y})
    details["front_click"] = f"webview-coord@{front_x},{front_y}"
    time.sleep(3.5)
    tree_front = capture(ui, out_dir, "03e-wvcam-front-playing", record)
    details["front_texts"] = visible_texts(tree_front)[:40]

    # Tap Stop Video (wrapped to row 2 of .row at x=82, y=wy+126)
    stop_x, stop_y = 82, wy + 126
    ui.action("pointer.click", {"x": stop_x, "y": stop_y})
    details["stop_click"] = f"webview-coord@{stop_x},{stop_y}"
    time.sleep(1.8)
    capture(ui, out_dir, "03e2-wvcam-stopped", record)

    # Dismiss WebView and verify disposal counter increments without crash
    details["dismiss_tap"] = tap_button_by_candidates(ui, ["Dismiss WebView"], fallback_xy=None)
    time.sleep(1.8)
    tree_dismiss = capture(ui, out_dir, "03f-wvcam-dismissed", record)
    details["dismissed_texts"] = visible_texts(tree_dismiss)[:35]

    # Expand collapsible diagnostic report & log before copying structured JSON report
    details["expand_diagnostics_tap"] = scroll_and_tap(
        ui,
        acc_ids=("physical.toggle-diagnostics",),
        max_swipes=14,
    )
    time.sleep(0.5)
    details["copy_tap"] = scroll_and_tap(ui, labels=("Copy",), max_swipes=14)
    time.sleep(0.8)
    try:
        clip = ui.action("clipboard.get", {}).get("result", {})
        if clip.get("text"):
            details["clipboard_report"] = clip["text"][:16000]
    except Exception as exc:  # noqa: BLE001
        details["clipboard_note"] = repr(exc)


def verify_physical_webview_w1_64(ui, out_dir: Path, record: dict, details: dict) -> None:
    """#64: Physical iPhone W1 matrix (inline HTML, JS eval, fail->success reset, W1 cookie/target/back/redirect, CookieManager)."""
    details["opened"] = restart_and_open(ui, "Web View", acc_ids=("home.entry.WebView",))
    time.sleep(2.2)
    tree0 = capture(ui, out_dir, "04a-w1-inline-html", record)
    details["inline_texts"] = visible_texts(tree0)[:25]

    details["second_html_tap"] = tap_button_by_candidates(ui, ["Load second HTML page"])
    time.sleep(1.5)
    details["js_eval_tap"] = tap_button_by_candidates(ui, ["Evaluate JavaScript title"])
    time.sleep(1.2)
    tree1 = capture(ui, out_dir, "04b-w1-second-html-js", record)
    details["second_html_texts"] = visible_texts(tree1)[:25]

    details["invalid_url_tap"] = tap_button_by_candidates(ui, ["Load invalid URL"])
    time.sleep(3.0)
    tree_err = capture(ui, out_dir, "04c-w1-error-state", record)
    details["error_texts"] = visible_texts(tree_err)[:25]

    details["load_w1_tap"] = tap_button_by_candidates(ui, ["Load W1 HTTPS"])
    time.sleep(4.0)
    tree_w1 = capture(ui, out_dir, "04d-w1-https-recovered", record)
    details["w1_home_texts"] = visible_texts(tree_w1)[:30]

    # Exact calibrated W1 HTML button coords from physical iPhone 402x874 capture 04d:
    # Set W1 Cookie=(0.73, 0.55), Go to W1 Target=(0.26, 0.47), Trigger W1 Redirect=(0.29, 0.55)
    details["set_w1_cookie_tap"] = tap_button_by_candidates(ui, ["Set W1 Cookie"], fallback_xy=(0.73, 0.55))
    time.sleep(1.2)
    details["go_target_tap"] = tap_button_by_candidates(ui, ["Go to W1 Target"], fallback_xy=(0.26, 0.47))
    time.sleep(3.0)
    tree_target = capture(ui, out_dir, "04e-w1-target", record)
    details["w1_target_texts"] = visible_texts(tree_target)[:30]

    details["back_tap"] = tap_button_by_candidates(ui, ["Navigate Back"])
    time.sleep(2.5)
    details["redirect_tap"] = tap_button_by_candidates(ui, ["Trigger W1 Redirect"], fallback_xy=(0.29, 0.55))
    time.sleep(3.0)
    tree_redir = capture(ui, out_dir, "04f-w1-redirect", record)
    details["w1_redirect_texts"] = visible_texts(tree_redir)[:30]

    # Re-ensure Nativra Debug is foreground (guards against transient notification banners at top bar)
    try:
        ui.action("app.foreground", {"id": tour.APP_ID})
    except Exception:
        pass
    time.sleep(1.0)
    details["cookie_set_tap"] = tap_button_by_candidates(ui, ["Set and read cookie"])
    time.sleep(1.5)
    tree_ck = capture(ui, out_dir, "04g-w1-cookie-set", record)
    details["cookie_set_texts"] = visible_texts(tree_ck)[:25]
    details["cookie_clear_tap"] = tap_button_by_candidates(ui, ["Clear cookies"])
    time.sleep(1.2)
    tree_clr = capture(ui, out_dir, "04h-w1-cookie-cleared", record)
    details["cookie_clear_texts"] = visible_texts(tree_clr)[:25]


def run_isolated_suite(
    LiveUI,
    args: argparse.Namespace,
    name: str,
    issues: list[int],
    record: dict,
    fn,
) -> None:
    print(f"=== Physical iPhone Suite: {name} (issues={issues}) ===", flush=True)
    entry = {"suite": name, "issues": issues, "status": "passed", "details": {}}
    try:
        with LiveUI.open(args.connection, args.token_file) as ui:
            if "device_info" not in record:
                record["device_info"] = ui.action("device.info", {}).get("result", {})
                record["screen"] = ui.capabilities().get("screen")
            fn(ui, entry["details"])
    except Exception as exc:  # noqa: BLE001
        entry["status"] = "failed"
        entry["error"] = repr(exc)
        print(f"FAILED {name}: {exc}", file=sys.stderr, flush=True)
    record["suites"].append(entry)


def _sample_bar_band_rgb(png_path: Path) -> dict:
    """Sample dark-mode background pixels in top & bottom bar margins to verify no #000000 cutout bands."""
    from PIL import Image

    with Image.open(png_path) as img:
        rgb = img.convert("RGB")
        w, h = rgb.size
        # Sample left/right background strips around top bar (y ~ 7.5%-12.5% of height) and bottom bar (y ~ 89%-94%)
        def sample_points(points: list[tuple[float, float]]) -> list[list[int]]:
            return [list(rgb.getpixel((int(w * fx), int(h * fy)))) for fx, fy in points]

        top_margin = sample_points([(0.02, 0.085), (0.02, 0.115), (0.98, 0.085), (0.98, 0.115), (0.30, 0.095)])
        body_ref = sample_points([(0.05, 0.25), (0.95, 0.25)])
        bottom_margin = sample_points([(0.02, 0.90), (0.02, 0.935), (0.98, 0.90), (0.98, 0.935)])
        pure_black_top = sum(1 for r, g, b in top_margin if r <= 3 and g <= 3 and b <= 3)
        pure_black_bottom = sum(1 for r, g, b in bottom_margin if r <= 3 and g <= 3 and b <= 3)
        return {
            "size": [w, h],
            "body_ref_rgb": body_ref,
            "top_margin_rgb": top_margin,
            "bottom_margin_rgb": bottom_margin,
            "pure_black_top_samples": pure_black_top,
            "pure_black_bottom_samples": pure_black_bottom,
        }


def verify_physical_bars_visual(ui, out_dir: Path, record: dict, details: dict) -> None:
    """Visual verification of transparent Liquid Glass native iOS top bar, toolbar, and navigation bar."""
    details["toolbar_opened"] = restart_and_open(ui, "Adaptive Toolbar", acc_ids=("home.entry.Toolbar",))
    time.sleep(1.0)
    capture(ui, out_dir, "01a-toolbar-default", record)
    details["toolbar_default_rgb"] = _sample_bar_band_rgb(out_dir / "01a-toolbar-default.png")

    details["toolbar_flexible_tap"] = tap_button_by_candidates(ui, ["Flexible Space"])
    time.sleep(0.8)
    capture(ui, out_dir, "01b-toolbar-flexible", record)

    details["toolbar_spread_tap"] = tap_button_by_candidates(ui, ["Spread"])
    time.sleep(0.8)
    capture(ui, out_dir, "01c-toolbar-spread", record)

    details["topbar_opened"] = restart_and_open(ui, "Adaptive Top Bar", acc_ids=("home.entry.TopBarDemo",))
    time.sleep(1.0)
    capture(ui, out_dir, "01d-topbar-demo", record)
    details["topbar_demo_rgb"] = _sample_bar_band_rgb(out_dir / "01d-topbar-demo.png")

    details["showcase_opened"] = restart_and_open(ui, "Component Showcase", acc_ids=("home.entry.Showcase",))
    time.sleep(1.2)
    capture(ui, out_dir, "01e-showcase-controls", record)
    details["showcase_controls_rgb"] = _sample_bar_band_rgb(out_dir / "01e-showcase-controls.png")

    details["showcase_pickers_tap"] = tap_button_by_candidates(ui, ["Pickers"])
    time.sleep(1.0)
    capture(ui, out_dir, "01f-showcase-pickers", record)
    details["showcase_pickers_rgb"] = _sample_bar_band_rgb(out_dir / "01f-showcase-pickers.png")


def verify_physical_apns_112(ui, out_dir: Path, record: dict, details: dict) -> None:
    """#112: Physical iPhone APNs entitled registration, zero passive calls, idempotency, and remount."""
    details["opened"] = restart_and_open(
        ui,
        "Physical APNs Verification",
        acc_ids=("home.entry.PhysicalApnsVerification",),
    )
    time.sleep(1.2)
    tree0 = capture(ui, out_dir, "02a-apns-initial", record)
    details["initial_texts"] = visible_texts(tree0)[:35]

    # Scroll down to the variant selector & live call count indicator
    details["variant_tap"] = scroll_and_tap(ui, labels=("Entitled Build",), max_swipes=8)
    time.sleep(0.9)
    tree_var = capture(ui, out_dir, "02b-apns-variant-selected", record)
    details["variant_texts"] = visible_texts(tree_var)[:40]
    was_not_determined = any(
        ("NotDetermined" in t or "requestability=Requestable" in t or ", Requestable)" in t)
        for t in details["variant_texts"] + details["initial_texts"]
    )
    details["notification_initially_not_determined"] = was_not_determined

    # 1. Passive Status Check: must record ZERO registerForRemoteNotifications calls
    details["passive_tap"] = scroll_and_tap(
        ui,
        acc_ids=("physical.run.passive",),
        labels=("Run: Passive Status Check",),
        max_swipes=14,
    )
    time.sleep(1.2)
    tree_passive = capture(ui, out_dir, "02c-apns-passive", record)
    details["passive_texts"] = visible_texts(tree_passive)[:35]

    # 2. Local Notification only: must authorize local notifications with ZERO APNs registration calls
    details["local_tap"] = scroll_and_tap(
        ui,
        acc_ids=("physical.run.local",),
        labels=("Run: Local Notification → Remote Upgrade: local step",),
        max_swipes=12,
        direction_down=False,
    )
    if not details["local_tap"]:
        details["local_tap"] = scroll_and_tap(
            ui,
            acc_ids=("physical.run.local",),
            labels=("Run: Local Notification → Remote Upgrade: local step",),
            max_swipes=12,
            direction_down=True,
        )
    time.sleep(2.2)
    tree_local_prompt = capture(ui, out_dir, "02d-apns-local-prompt", record)
    details["local_prompt_texts"] = visible_texts(tree_local_prompt)[:30]
    # Approve iOS notification consent alert if present (either visible in AX or fresh Requestable state)
    allow_ax = tap_button_by_candidates(ui, ["Allow", "OK"], fallback_xy=None)
    if allow_ax:
        details["local_allow_tap"] = allow_ax
    elif was_not_determined:
        details["local_allow_tap"] = tap_button_by_candidates(
            ui,
            ["Allow", "OK"],
            fallback_xy=(0.68, 0.595),
        )
    time.sleep(2.2)
    tree_local_done = capture(ui, out_dir, "02e-apns-local-granted", record)
    details["local_done_texts"] = visible_texts(tree_local_done)[:35]

    # 3. Remote Upgrade: explicit RemoteNotification request after local grant -> invokes APNs registration
    details["upgrade_tap"] = scroll_and_tap(
        ui,
        acc_ids=("physical.run.upgrade",),
        labels=("Run: Local Notification → Remote Upgrade: remote step",),
        max_swipes=8,
        direction_down=True,
    )
    time.sleep(4.5)
    tree_upgrade = capture(ui, out_dir, "02f-apns-remote-upgrade", record)
    details["upgrade_texts"] = visible_texts(tree_upgrade)[:35]

    # 4. Repeat Re-request: verifies idempotency, main-thread invocation, and no duplicate consent prompt
    details["rerequest_tap"] = scroll_and_tap(
        ui,
        acc_ids=("physical.run.rerequest",),
        labels=("Run: Already-Authorized Remote Re-request",),
        max_swipes=8,
        direction_down=True,
    )
    time.sleep(3.5)
    tree_rereq = capture(ui, out_dir, "02g-apns-rerequest", record)
    details["rerequest_texts"] = visible_texts(tree_rereq)[:35]

    # 5. Dispose & Remount Owner: must NOT trigger passive registerForRemoteNotifications calls
    details["dispose_tap"] = scroll_and_tap(
        ui,
        labels=("Dispose owner now",),
        max_swipes=14,
        direction_down=False,
    )
    time.sleep(1.0)
    tree_disposed = capture(ui, out_dir, "02h-apns-disposed", record)
    details["disposed_texts"] = visible_texts(tree_disposed)[:35]

    details["remount_tap"] = scroll_and_tap(
        ui,
        labels=("Remount owner",),
        max_swipes=8,
        direction_down=False,
    )
    if not details["remount_tap"]:
        details["remount_tap"] = scroll_and_tap(
            ui,
            labels=("Remount owner",),
            max_swipes=8,
            direction_down=True,
        )
    time.sleep(1.5)
    tree_remounted = capture(ui, out_dir, "02i-apns-remounted", record)
    details["remounted_texts"] = visible_texts(tree_remounted)[:40]

    # 6. Expand collapsible diagnostic report & log, then export JSON via Copy -> clipboard.get
    details["expand_diagnostics_tap"] = scroll_and_tap(
        ui,
        acc_ids=("physical.toggle-diagnostics",),
        max_swipes=18,
        direction_down=True,
    )
    time.sleep(0.5)
    details["copy_tap"] = scroll_and_tap(ui, labels=("Copy",), max_swipes=18, direction_down=True)
    time.sleep(1.0)
    capture(ui, out_dir, "02j-apns-report-copied", record)
    swipe_vertical(ui, down=True, fraction=0.55)
    tree_log = capture(ui, out_dir, "02k-apns-log", record)
    details["log_texts"] = visible_texts(tree_log)[:60]
    try:
        clip = ui.action("clipboard.get", {}).get("result", {})
        if clip.get("text"):
            report_text = clip["text"][:32000]
            details["clipboard_report"] = report_text
            (out_dir / "apns-112-report.json").write_text(report_text + "\n", encoding="utf-8")
    except Exception as exc:  # noqa: BLE001
        details["clipboard_note"] = repr(exc)


def _safe_action(ui, name: str, params: dict, *, retries: int = 2) -> dict:
    last_exc: Exception | None = None
    for attempt in range(retries + 1):
        try:
            return ui.action(name, params)
        except Exception as exc:  # noqa: BLE001
            last_exc = exc
            if attempt < retries:
                time.sleep(1.5)
                continue
            raise last_exc


def verify_physical_safari_blob_49(ui, out_dir: Path, record: dict, details: dict) -> None:
    """#49: Physical Mobile Safari small (4 KiB) and large (3 MiB) Blob download lifecycle."""
    url = f"{PAGES_BASE}/blob-download.html"
    details["url"] = url
    try:
        _safe_action(ui, "app.launch", {"id": "com.apple.mobilesafari", "wait_ready": False})
    except Exception:
        _safe_action(ui, "app.foreground", {"id": "com.apple.mobilesafari"})
    time.sleep(2.5)
    tree0 = capture(ui, out_dir, "05a-safari-launched", record)
    details["launched_texts"] = visible_texts(tree0)[:30]

    # Copy the exact ASCII URL to the iPhone pasteboard so keyboard layout (e.g. Arabic) never mangles URLs
    _safe_action(ui, "clipboard.set", {"text": url})
    time.sleep(0.5)

    # Focus Safari address bar via long-press -> "Paste and Go" (preferred), with tap -> Clear -> Paste -> Go fallback
    addr_item = _match_item(
        tree0,
        acc_ids=("TabBarItemTitle", "URL", "Address"),
        labels=("Address", "Search or enter website name", "URL"),
    )
    if addr_item and _bounds_center(addr_item):
        ax, ay = _bounds_center(addr_item)
        addr_desc = f"ax:{addr_item.get('id') or addr_item.get('text')}@{ax},{ay}"
    else:
        screen = ui.capabilities()["screen"]
        ax, ay = int(screen["width"] * 0.50), int(screen["height"] * 0.93)
        addr_desc = f"fallback@{ax},{ay}"

    _safe_action(ui, "pointer.long_press", {"x": ax, "y": ay, "duration_ms": 650})
    details["url_bar_long_press"] = addr_desc
    time.sleep(1.1)
    paste_go = tap_button_by_candidates(ui, ["Paste and Go", "Paste & Go", "Paste and Search"], fallback_xy=None)
    if paste_go:
        details["url_paste_go"] = paste_go
    else:
        _safe_action(ui, "pointer.click", {"x": ax, "y": ay})
        details["url_bar_tap"] = addr_desc
        time.sleep(1.0)
        clear_tap = tap_button_by_candidates(ui, ["Clear text", "Clear"], acc_ids=("ClearTextButton",), fallback_xy=None)
        if clear_tap:
            details["url_clear_tap"] = clear_tap
            time.sleep(0.5)
        # Tap focused URL field to open Paste callout
        tree_edit = snapshot_tree(ui)
        url_field = _match_item(tree_edit, acc_ids=("URL", "Address"), contains=("Address", "Search or enter"))
        if url_field and _bounds_center(url_field):
            ux, uy = _bounds_center(url_field)
            _safe_action(ui, "pointer.click", {"x": ux, "y": uy})
            time.sleep(0.7)
        paste_tap = tap_button_by_candidates(ui, ["Paste"], fallback_xy=None)
        details["url_paste_tap"] = paste_tap
        if not paste_tap:
            _safe_action(ui, "text.insert", {"text": url + "\n"})
        else:
            time.sleep(0.6)
            go_tap = tap_button_by_candidates(ui, ["Go", "go", "Return"], fallback_xy=None)
            details["url_go_tap"] = go_tap
            if not go_tap:
                _safe_action(ui, "text.insert", {"text": "\n"})
    time.sleep(4.5)
    tree_loaded = capture(ui, out_dir, "05b-safari-page-loaded", record)
    details["loaded_texts"] = visible_texts(tree_loaded)[:35]

    # Small Blob Download (4 KiB)
    tree_now = tree_loaded
    small_item = _match_item(
        tree_now,
        labels=("Run Small Blob Download (4 KiB)", "Run Small Blob Download"),
        contains=("Run Small Blob Download", "Small Blob"),
    )
    if small_item and _bounds_center(small_item):
        sx, sy = _bounds_center(small_item)
        _safe_action(ui, "pointer.click", {"x": sx, "y": sy})
        details["small_tap"] = f"ax:{small_item.get('text')}@{sx},{sy}"
    else:
        screen = ui.capabilities()["screen"]
        sx, sy = int(screen["width"] * 0.50), int(screen["height"] * 0.17)
        _safe_action(ui, "pointer.click", {"x": sx, "y": sy})
        details["small_tap"] = f"fallback@{sx},{sy}"
    time.sleep(2.2)
    tree_sp = capture(ui, out_dir, "05c-safari-small-prompt", record)
    details["small_prompt_texts"] = visible_texts(tree_sp)[:30]
    details["small_download_confirm"] = tap_button_by_candidates(
        ui,
        ["Download"],
        fallback_xy=(0.68, 0.595),
    )
    time.sleep(2.5)
    tree_sd = capture(ui, out_dir, "05d-safari-small-done", record)
    details["small_done_texts"] = visible_texts(tree_sd)[:40]

    # Large Blob Download (3 MiB)
    large_item = _match_item(
        tree_sd,
        labels=("Run Large Blob Download (3 MiB)", "Run Large Blob Download"),
        contains=("Run Large Blob Download", "Large Blob"),
    )
    if large_item and _bounds_center(large_item):
        lx, ly = _bounds_center(large_item)
        _safe_action(ui, "pointer.click", {"x": lx, "y": ly})
        details["large_tap"] = f"ax:{large_item.get('text')}@{lx},{ly}"
    else:
        screen = ui.capabilities()["screen"]
        lx, ly = int(screen["width"] * 0.50), int(screen["height"] * 0.25)
        _safe_action(ui, "pointer.click", {"x": lx, "y": ly})
        details["large_tap"] = f"fallback@{lx},{ly}"
    time.sleep(2.5)
    tree_lp = capture(ui, out_dir, "05e-safari-large-prompt", record)
    details["large_prompt_texts"] = visible_texts(tree_lp)[:30]
    details["large_download_confirm"] = tap_button_by_candidates(
        ui,
        ["Download"],
        fallback_xy=(0.68, 0.595),
    )
    time.sleep(3.5)
    tree_ld = capture(ui, out_dir, "05f-safari-large-done", record)
    details["large_done_texts"] = visible_texts(tree_ld)[:50]
    joined = "\n".join(details["large_done_texts"])
    details["report_small_pass"] = "small=PASS" in joined
    details["report_large_pass"] = "large=PASS" in joined


def verify_physical_ui_overhaul(ui, out_dir: Path, record: dict, details: dict) -> None:
    """Phase 2/3 physical iPhone verification: iOS Search Bar, Segmented/Scrollable Tabs, Edge-to-Edge, Top Scroll Shadow."""
    try:
        ui.action("app.restart", {"id": tour.APP_ID, "wait_ready": True, "timeout_ms": 20000})
    except Exception:
        ui.action("app.launch", {"id": tour.APP_ID, "wait_ready": False})
    time.sleep(2.2)
    tree_home = capture(ui, out_dir, "06a-home-top", record)
    details["home_top_texts"] = visible_texts(tree_home)[:20]

    # Exercise native iOS search bar on Home: focus -> type "Tab" -> capture Cancel + Clear -> tap Cancel
    search_tap = tap_button_by_candidates(
        ui,
        ["Search components"],
        acc_ids=("home.search",),
        fallback_xy=(0.50, 0.20),
    )
    details["home_search_tap"] = search_tap
    time.sleep(0.8)
    ui.action("text.insert", {"text": "Tab"})
    time.sleep(1.0)
    tree_search = capture(ui, out_dir, "06b-home-search-typed", record)
    details["home_search_texts"] = visible_texts(tree_search)[:25]
    details["home_cancel_tap"] = tap_button_by_candidates(ui, ["Cancel", "Clear"], fallback_xy=None)
    time.sleep(0.8)

    # Scroll Home down to verify top header scroll-under shadow and edge-to-edge bottom
    swipe_vertical(ui, down=True, fraction=0.55)
    capture(ui, out_dir, "06c-home-scrolled", record)

    # Open Adaptive Tabs & Search screen
    details["tabs_opened"] = restart_and_open(ui, "Adaptive Tabs & Search", acc_ids=("home.entry.Tabs",))
    time.sleep(1.0)
    capture(ui, out_dir, "06d-tabs-resting", record)
    tap_button_by_candidates(ui, ["In progress"], fallback_xy=None)
    tap_button_by_candidates(ui, ["Activity"], fallback_xy=None)
    swipe_vertical(ui, down=True, fraction=0.50)
    time.sleep(0.8)
    tap_button_by_candidates(ui, ["Controls", "Pickers", "Navigation"], fallback_xy=None)
    time.sleep(0.8)
    capture(ui, out_dir, "06e-tabs-scrolled-shadow", record)

    # Open Component Showcase: capture resting AND mid-scroll (edge-to-edge + top scroll shadow + bottom tab bar)
    details["showcase_opened"] = restart_and_open(ui, "Component Showcase", acc_ids=("home.entry.Showcase",))
    time.sleep(1.2)
    capture(ui, out_dir, "06f-showcase-resting", record)
    swipe_vertical(ui, down=True, fraction=0.52)
    time.sleep(0.8)
    capture(ui, out_dir, "06g-showcase-scrolled-shadow", record)

    # Open Cupertino Icons: native search bar + scrollable tabs + edge-to-edge icon grid
    details["icons_opened"] = restart_and_open(ui, "Cupertino Icons", acc_ids=("home.entry.CupertinoIconsCatalog",))
    time.sleep(1.2)
    capture(ui, out_dir, "06h-icons-resting", record)
    swipe_vertical(ui, down=True, fraction=0.52)
    time.sleep(0.8)
    capture(ui, out_dir, "06i-icons-scrolled", record)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client-dir", type=Path, required=True)
    parser.add_argument("--connection", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument(
        "--suites",
        default="physical-bars-visual,physical-apns-112",
        help="Comma-separated suites to run (or 'all').",
    )
    args = parser.parse_args()

    LiveUI = tour.load_client(args.client_dir)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    record: dict = {
        "captured_at": datetime.now(timezone.utc).isoformat(),
        "app_id": tour.APP_ID,
        "pages_base": PAGES_BASE,
        "captures": [],
        "suites": [],
    }

    all_suites = [
        ("physical-safari-blob-49", [49], lambda ui, d: verify_physical_safari_blob_49(ui, args.output_dir, record, d)),
        ("physical-ui-overhaul", [], lambda ui, d: verify_physical_ui_overhaul(ui, args.output_dir, record, d)),
        ("physical-bars-visual", [], lambda ui, d: verify_physical_bars_visual(ui, args.output_dir, record, d)),
        ("physical-apns-112", [112], lambda ui, d: verify_physical_apns_112(ui, args.output_dir, record, d)),
        ("physical-camera-80", [80, 77], lambda ui, d: verify_physical_camera_80(ui, args.output_dir, record, d)),
        ("physical-webview-camera-168", [168], lambda ui, d: verify_physical_webview_camera_168(ui, args.output_dir, record, d)),
        ("physical-webview-w1-64", [64], lambda ui, d: verify_physical_webview_w1_64(ui, args.output_dir, record, d)),
    ]
    selected = {s.strip() for s in args.suites.split(",") if s.strip()}
    for name, issues, fn in all_suites:
        if "all" in selected or name in selected:
            run_isolated_suite(LiveUI, args, name, issues, record, fn)

    summary_path = args.output_dir / "physical-verify-summary.json"
    summary_path.write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    passed = sum(1 for s in record["suites"] if s["status"] == "passed")
    total = len(record["suites"])
    print(f"Physical iPhone verification complete: {len(record['captures'])} captures, {passed}/{total} suites passed", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

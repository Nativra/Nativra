#!/usr/bin/env python3
"""Comprehensive iOS Sample / Showcase UI & functional audit driver.

Drives the live ui-test-actions session (works identically with Linux darwinkit
x86sim backend and macOS Simulator AXe/XCTest backend) to capture screenshots,
accessibility trees, and interactive checks for Component Showcase (all 3 tabs
+ top bar + overlays) and the extra Sample screens not covered by tour.py.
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


EXTRA_SCREENS = (
    ("Native File Preview", "extra-file-preview", "Preview"),
    ("Contacts Picker & OTP", "extra-contacts-otp", "One-time code"),
    ("Physical Wi-Fi & Local Network", "extra-physical-wifi", "Issue #23"),
    ("Physical Bluetooth Verification", "extra-physical-bluetooth", "Issue #111"),
    ("Physical APNs Verification", "extra-physical-apns", "Issue #112"),
    ("Physical WebView Camera Verification", "extra-physical-webview-camera", "Issue #168"),
)


def summarize_tree(ui) -> dict:
    try:
        result = ui.action("tree.snapshot", {"include_hidden": False, "limit": 600}).get("result", {})
    except Exception as exc:  # noqa: BLE001
        return {"error": repr(exc), "node_count": 0, "labels": []}
    nodes = result.get("nodes", [])
    labels = []
    for node in nodes:
        if node.get("visible") is False or node.get("occluded"):
            continue
        text = (node.get("label") or node.get("text") or node.get("name") or "").strip()
        if text:
            labels.append({
                "role": node.get("role"),
                "text": text[:120],
                "bounds": node.get("bounds"),
                "id": node.get("accessibility_id"),
            })
    return {"node_count": len(nodes), "visible_labeled": len(labels), "labels": labels[:80]}


def capture(ui, out_dir: Path, name: str, record: dict) -> None:
    # Software Metal/Lavapipe frame presentation on Linux x86sim can trail the
    # accessibility tree update by ~1.0-1.5s; wait before grabbing the frame.
    time.sleep(1.8)
    png_path = out_dir / f"{name}.png"
    tree_path = out_dir / f"{name}.tree.json"
    png_path.parent.mkdir(parents=True, exist_ok=True)
    png = ui.screenshot()
    png_path.write_bytes(png)
    tree = summarize_tree(ui)
    tree_path.write_text(json.dumps(tree, indent=2) + "\n", encoding="utf-8")
    record["captures"].append({
        "name": name,
        "png": png_path.name,
        "bytes": len(png),
        "visible_labeled": tree.get("visible_labeled", 0),
    })
    print(f"captured {name} ({len(png)} bytes, {tree.get('visible_labeled', 0)} labeled nodes)", flush=True)


def run_showcase_audit(ui, out_dir: Path, record: dict, platform: str = "ios") -> None:
    print("=== Auditing Component Showcase ===", flush=True)
    if not tour.home_visible(ui):
        tour.restart_to_home(ui)
    tour.scroll_to_top(ui)
    capture(ui, out_dir, "00-home-top", record)

    # Exercise Home search bar (typed query + clear/Cancel) and scrolled Home state
    try:
        search_obs = tour.find_search(ui, timeout_ms=4000)
        if search_obs and search_obs.get("nodes"):
            bounds = search_obs["nodes"][0].get("bounds")
            if bounds:
                cx = int(bounds["x"] + bounds["width"] / 2)
                cy = int(bounds["y"] + bounds["height"] / 2)
                ui.action("pointer.click", {"x": cx, "y": cy})
                # Wait for cold iOS keyboard/search editing activation before inserting text.
                if platform == "ios":
                    tour.soft_find(ui, {"label": "Close"}, timeout_ms=4000)
                    time.sleep(1.0)
                else:
                    time.sleep(0.6)
                ui.action("text.insert", {"text": "Tab"})
                tour.find(ui, {"text_contains": "2 component screens"}, timeout_ms=6000)
                capture(ui, out_dir, "00b-home-search-typed", record)
                try:
                    tour.click_first(ui, ["Close", "Cancel", "Clear"])
                    tour.find(ui, {"text_contains": "33 component screens"}, timeout_ms=5000)
                except Exception:
                    pass
                record["checks"].append({"id": "home-search-check", "status": "passed"})
        tour.scroll_list(ui, 30)
        capture(ui, out_dir, "00c-home-scrolled", record)
        tour.scroll_to_top(ui)
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "home-search-check", "status": "failed", "error": repr(exc)})
        try:
            tour.click_first(ui, ["Close", "Cancel", "Clear"])
            time.sleep(0.8)
        except Exception:
            pass
        tour.scroll_to_top(ui)

    # Open Component Showcase banner
    tour.click_text(ui, "Component Showcase")
    tour.find(ui, {"text_contains": "AdaptiveButton"}, timeout_ms=10000)
    capture(ui, out_dir, "01-showcase-controls-top", record)

    # Interactive test on Controls tab: tap "Clicked 0" button
    try:
        tour.click_text(ui, "Clicked 0")
        tour.find(ui, {"text_contains": "Clicked 1"}, timeout_ms=5000)
        record["checks"].append({"id": "showcase-button-click", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "showcase-button-click", "status": "failed", "error": repr(exc)})

    # Scroll Controls tab to see switches, sliders, progress indicators
    tour.scroll_list(ui, 30)
    tour.scroll_list(ui, 30)
    capture(ui, out_dir, "02-showcase-controls-scrolled", record)

    # Test top bar Share button
    try:
        tour.click_first(ui, ["Share showcase", "Share"])
        tour.find(ui, {"text_contains": "action preview"}, timeout_ms=5000)
        capture(ui, out_dir, "03-showcase-topbar-share-dialog", record)
        tour.click_first(ui, ["OK", "Ok", "Cancel"])
        record["checks"].append({"id": "showcase-topbar-share", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "showcase-topbar-share", "status": "failed", "error": repr(exc)})

    # Switch to Pickers tab
    try:
        tour.click_text(ui, "Pickers")
        tour.find(ui, {"text_contains": "AdaptiveDropDown"}, timeout_ms=8000)
        capture(ui, out_dir, "04-showcase-pickers-top", record)
        # Exercise inline AdaptiveDropDown (Context actions) open + item selection (#187)
        # to verify live UIMenu selection redraws Compose CAMetalLayer without stalling
        # and no opaque interop cutout covers the anchor icon in Light or Dark Mode.
        try:
            nodes = [
                n for n in ui.action("tree.snapshot", {"include_hidden": False, "limit": 600}).get("result", {}).get("nodes", [])
                if (n.get("label") or n.get("text") or n.get("name") or "") == "More options"
                and n.get("bounds") and n["bounds"].get("y", 0) > 150
            ]
            if nodes:
                b = nodes[0]["bounds"]
                ui.action("pointer.click", {"x": int(b["x"] + b["width"] / 2), "y": int(b["y"] + b["height"] / 2)})
                tour.find(ui, {"text_contains": "Copy"}, timeout_ms=4000)
                capture(ui, out_dir, "04b-showcase-pickers-dropdown-open", record)
                tour.click_text(ui, "Copy")
                tour.find(ui, {"text_contains": "Copied!"}, timeout_ms=5000)
                capture(ui, out_dir, "04c-showcase-pickers-dropdown-selected", record)
                record["checks"].append({"id": "showcase-dropdown-select-redraw", "status": "passed"})
        except Exception as exc:  # noqa: BLE001
            record["checks"].append({"id": "showcase-dropdown-select-redraw", "status": "failed", "error": repr(exc)})
            try:
                ui.action("pointer.click", {"x": 24, "y": 140})
                time.sleep(0.5)
            except Exception:
                pass
        tour.scroll_list(ui, 30)
        tour.scroll_list(ui, 30)
        capture(ui, out_dir, "05-showcase-pickers-scrolled", record)
        # Scroll until AdaptiveTimePicker is clearly inside the viewport above the bottom tab bar.
        width, height = tour.screen_size(ui)
        for _ in range(5):
            time_obs = tour.soft_find(ui, {"label_contains": "AdaptiveTimePicker"}, timeout_ms=800)
            if not time_obs.get("nodes"):
                time_obs = tour.soft_find(ui, {"text_contains": "AdaptiveTimePicker"}, timeout_ms=800)
            b = next((n.get("bounds") for n in time_obs.get("nodes", []) if n.get("bounds")), None)
            if b and b.get("y", 9999) < int(height * 0.48):
                break
            if platform == "ios":
                # Swipe along the right margin outside the centered UIDatePicker wheel
                # so scrolling never spins the minute drum incidentally.
                ui.action("pointer.swipe", {
                    "x": width - 24, "y": int(height * 0.72),
                    "end_x": width - 24, "end_y": int(height * 0.30),
                    "duration_ms": 420,
                })
            else:
                tour.scroll_list(ui, 30)
                tour.scroll_list(ui, 30)
            time.sleep(0.6)
        capture(ui, out_dir, "05b-showcase-pickers-time", record)
        record["checks"].append({"id": "showcase-tab-pickers", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "showcase-tab-pickers", "status": "failed", "error": repr(exc)})

    # Switch to Overlays tab
    try:
        tour.click_text(ui, "Overlays")
        tour.find(ui, {"text_contains": "Show Alert Dialog"}, timeout_ms=8000)
        capture(ui, out_dir, "06-showcase-overlays", record)
        tour.click_text(ui, "Show Alert Dialog")
        tour.find(ui, {"text_contains": "Showcase Dialog"}, timeout_ms=5000)
        capture(ui, out_dir, "07-showcase-alert-dialog", record)
        tour.click_first(ui, ["OK", "Ok", "Cancel"])
        time.sleep(0.5)
        tour.click_text(ui, "Show Form Dialog")
        tour.find(ui, {"text_contains": "New Vault Item"}, timeout_ms=5000)
        capture(ui, out_dir, "07b-showcase-form-dialog", record)
        tour.click_first(ui, ["Cancel", "Save"])
        time.sleep(0.5)
        tour.click_text(ui, "Show Bottom Sheet")
        tour.find(ui, {"text_contains": "Adaptive Bottom Sheet"}, timeout_ms=6000)
        capture(ui, out_dir, "08-showcase-bottom-sheet", record)
        # On iOS, drag sheet upward to expand to large detent and verify full-height background.
        # (Material 3 ModalBottomSheet on Android already opens expanded; dragging at fixed iOS
        # coordinates taps the Android scrim and dismisses it prematurely.)
        if platform == "ios":
            try:
                ui.action("pointer.drag", {"x": 200, "y": 480, "end_x": 200, "end_y": 140, "duration_ms": 350})
                time.sleep(0.8)
                capture(ui, out_dir, "08b-showcase-bottom-sheet-large", record)
            except Exception:
                pass
        tour.click_first(ui, ["Dismiss", "Close"])
        record["checks"].append({"id": "showcase-tab-overlays", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "showcase-tab-overlays", "status": "failed", "error": repr(exc)})

    # Return to Home
    try:
        tour.back(ui, platform)
    except Exception as exc:  # noqa: BLE001
        record["errors"].append({"screen": "Component Showcase", "error": f"back failed: {exc!r}"})
        ui.action("app.restart", {"id": tour.APP_ID})
        tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)

    # Also capture Adaptive Buttons in both Light & Dark Mode (#184 & LiquidGlassButton QA)
    try:
        tour.open_screen(ui, "Adaptive Buttons", use_search=(platform == "android"))
        tour.find(ui, {"text_contains": "Filled Button"}, timeout_ms=8000)
        capture(ui, out_dir, "09-buttons-top", record)
        tour.scroll_list(ui, 30)
        capture(ui, out_dir, "09b-buttons-banners", record)
        tour.back(ui, platform)
        record["checks"].append({"id": "showcase-buttons-screen", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "showcase-buttons-screen", "status": "failed", "error": repr(exc)})
        record["errors"].append({"screen": "Adaptive Buttons", "error": repr(exc)})
        try:
            ui.action("app.restart", {"id": tour.APP_ID})
            tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
        except Exception:
            pass

    # Capture standalone Liquid Glass screen in both Light & Dark Mode (#198)
    if platform == "ios":
        try:
            tour.open_screen(ui, "Liquid Glass", use_search=False)
            tour.find(ui, {"text_contains": "LiquidGlassButton"}, timeout_ms=8000)
            capture(ui, out_dir, "10-liquid-glass-top", record)
            tour.scroll_list(ui, 30)
            capture(ui, out_dir, "10b-liquid-glass-scrolled", record)
            tour.back(ui, platform)
            record["checks"].append({"id": "showcase-liquid-glass-screen", "status": "passed"})
        except Exception as exc:  # noqa: BLE001
            record["checks"].append({"id": "showcase-liquid-glass-screen", "status": "failed", "error": repr(exc)})
            record["errors"].append({"screen": "Liquid Glass", "error": repr(exc)})
            try:
                ui.action("app.restart", {"id": tour.APP_ID})
                tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
            except Exception:
                pass


def run_extra_screens(ui, out_dir: Path, record: dict, platform: str = "ios") -> None:
    print("=== Auditing Adaptive Tabs, Search, Determinate Progress & Extra Sample Screens ===", flush=True)
    # Audit Adaptive Tabs & Search (resting + interacted + scrolled top-shadow)
    try:
        opened = False
        last_err = None
        for attempt in range(2):
            time.sleep(0.8)
            tour.open_screen(ui, "Adaptive Tabs & Search", use_search=(platform == "android"))
            try:
                tour.find(ui, {"text_contains": "Selected: Pending"}, timeout_ms=8000)
                opened = True
                break
            except Exception as marker_exc:  # noqa: BLE001
                last_err = marker_exc
                if attempt == 0:
                    tour.back(ui, platform)
        if not opened:
            raise RuntimeError(f"Expected marker 'Selected: Pending' not visible on 'Adaptive Tabs & Search': {last_err}")
        capture(ui, out_dir, "extra-tabs-resting", record)
        try:
            tour.click_text(ui, "In progress")
            tour.click_text(ui, "Activity")
        except Exception:
            pass
        tour.scroll_list(ui, 30)
        capture(ui, out_dir, "extra-tabs-scrolled", record)
        tour.back(ui, platform)
        record["checks"].append({"id": "extra-tabs-search", "screen": "Adaptive Tabs & Search", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "extra-tabs-search", "screen": "Adaptive Tabs & Search", "status": "failed", "error": repr(exc)})
        record["errors"].append({"screen": "Adaptive Tabs & Search", "error": repr(exc)})
        try:
            ui.action("app.restart", {"id": tour.APP_ID})
            tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
        except Exception:
            pass

    # Interactive check for determinate AdaptiveCircularProgressIndicator
    try:
        tour.open_screen(ui, "Adaptive Progress Bar", use_search=(platform == "android"))
        tour.find(ui, {"text_contains": "Determinate Progress (65%)"}, timeout_ms=6000)
        tour.click_text(ui, "+25%")
        tour.find(ui, {"text_contains": "Determinate Progress (90%)"}, timeout_ms=6000)
        capture(ui, out_dir, "extra-progress-determinate-90", record)
        tour.back(ui, platform)
        record["checks"].append({"id": "extra-progress-determinate", "screen": "Adaptive Progress Bar", "status": "passed"})
    except Exception as exc:  # noqa: BLE001
        record["checks"].append({"id": "extra-progress-determinate", "screen": "Adaptive Progress Bar", "status": "failed", "error": repr(exc)})
        record["errors"].append({"screen": "Adaptive Progress Bar", "error": repr(exc)})
        try:
            ui.action("app.restart", {"id": tour.APP_ID})
            tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
        except Exception:
            pass

    for title, slug, expected_marker in EXTRA_SCREENS:
        try:
            opened = False
            last_err = None
            for attempt in range(2):
                time.sleep(0.8)
                tour.open_screen(ui, title, use_search=(platform == "android"))
                try:
                    tour.find(ui, {"text_contains": expected_marker}, timeout_ms=5000)
                    opened = True
                    break
                except Exception as marker_exc:  # noqa: BLE001
                    last_err = marker_exc
                    if attempt == 0:
                        tour.back(ui, platform)
            if not opened:
                raise RuntimeError(f"Expected marker {expected_marker!r} not visible on {title!r}: {last_err}")
            capture(ui, out_dir, slug, record)
            tour.back(ui, platform)
            record["checks"].append({"id": slug, "screen": title, "status": "passed"})
        except Exception as exc:  # noqa: BLE001
            record["checks"].append({"id": slug, "screen": title, "status": "failed", "error": repr(exc)})
            record["errors"].append({"screen": title, "error": repr(exc)})
            print(f"FAILED extra screen {title}: {exc}", file=sys.stderr, flush=True)
            try:
                ui.action("app.restart", {"id": tour.APP_ID})
                tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
            except Exception as restart_exc:  # noqa: BLE001
                record["errors"].append({"screen": title, "recovery": repr(restart_exc)})
                break


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client-dir", type=Path, required=True)
    parser.add_argument("--connection", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--showcase-only", action="store_true")
    parser.add_argument("--continue-on-error", action="store_true")
    args = parser.parse_args()

    LiveUI = tour.load_client(args.client_dir)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    record = {
        "captured_at": datetime.now(timezone.utc).isoformat(),
        "captures": [],
        "checks": [],
        "errors": [],
    }
    with LiveUI.open(args.connection, args.token_file) as ui:
        identity = ui.identify()
        platform = identity.get("target") if identity.get("target") in ("android", "ios") else "ios"
        record["capabilities"] = ui.capabilities()
        try:
            run_showcase_audit(ui, args.output_dir, record, platform=platform)
        except Exception as exc:  # noqa: BLE001
            record["errors"].append({"screen": "Component Showcase", "error": repr(exc)})
            print(f"Showcase audit error: {exc}", file=sys.stderr, flush=True)
            try:
                ui.action("app.restart", {"id": tour.APP_ID})
                tour.find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
            except Exception:
                pass
        if not args.showcase_only:
            run_extra_screens(ui, args.output_dir, record, platform=platform)

    failed_checks = [c for c in record["checks"] if c.get("status") != "passed"]
    record["ok"] = not record["errors"] and not failed_checks
    summary_path = args.output_dir / "audit-summary.json"
    summary_path.write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({
        "ok": record["ok"],
        "captures": len(record["captures"]),
        "checks_passed": len(record["checks"]) - len(failed_checks),
        "checks_failed": len(failed_checks),
        "errors": len(record["errors"]),
    }), flush=True)
    return 0 if record["ok"] or args.continue_on_error else 1


if __name__ == "__main__":
    raise SystemExit(main())

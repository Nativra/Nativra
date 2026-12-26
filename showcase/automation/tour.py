#!/usr/bin/env python3
"""Capture the Nativra showcase screens on a live Android or iOS session.

The tour navigates only through the production Home search and real screens.
It writes canonical PNG paths consumed by screenshots/INDEX.md and the coverage
manifest. A failed screen is reported; it is never replaced with a mock image.

    python3 showcase/automation/tour.py \
      --client-dir /path/to/ui-test-actions \
      --connection live/connection.json --token-file /private/token \
      --platform android \
      --output-root screenshots
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
from datetime import datetime, timezone
from pathlib import Path


# title, component directory, default scenario
SCREENS = [
    ("Adaptive Buttons", "ui-adaptive-button", "overview"),
    ("Adaptive Clickable", "ui-adaptive-clickable", "overview"),
    ("Adaptive Switch", "ui-adaptive-switch", "overview"),
    ("Adaptive Slider", "ui-adaptive-slider", "overview"),
    ("Adaptive Progress Bar", "ui-adaptive-progress", "overview"),
    ("Adaptive Date Picker", "ui-adaptive-date-picker", "overview"),
    ("Adaptive Time Picker", "ui-adaptive-time-picker", "overview"),
    ("Adaptive Alert Dialog", "ui-adaptive-alert-dialog", "overview"),
    ("Adaptive Bottom Sheet", "ui-adaptive-bottom-sheet", "overview"),
    ("Adaptive Drop Down", "ui-adaptive-dropdown", "overview"),
    ("Adaptive Scaffold", "ui-adaptive-scaffold", "overview"),
    ("Adaptive Top Bar", "ui-adaptive-top-bar", "overview"),
    ("Adaptive Tabs & Search", "ui-adaptive-tabs", "overview"),
    ("Adaptive Navigation Bar", "ui-adaptive-navigation-bar", "overview"),
    ("Adaptive Toolbar", "ui-adaptive-toolbar", "overview"),
    ("Cupertino Icons", "ui-cupertino-icons", "overview"),
    ("File Picker", "io-file-picker", "overview"),
    ("Image Picker", "io-image-picker", "overview"),
    ("File Saver", "io-file-saver", "overview"),
    ("Camera Picker", "io-camera-picker", "overview"),
    ("Content Sharing", "share", "overview"),
    ("Web View", "webview", "overview"),
    ("Permissions", "permissions", "overview"),
    ("Geo Maths", "geo-math", "overview"),
    ("Liquid Glass", "ui-liquid-glass", "overview"),
    ("Known Limitations", "limitations", "known-limitations"),
]


APP_ID = os.environ.get("SHOWCASE_APP_ID", "io.github.nativra.sample").strip() or "io.github.nativra.sample"


def load_client(client_dir: Path):
    sys.path.insert(0, str(client_dir))
    from ui_sdk import LiveUI  # type: ignore

    return LiveUI


def find(ui, selector: dict, *, state: str = "present", timeout_ms: int = 8000):
    response = ui.action(
        "element.wait",
        {"selector": selector, "state": state, "timeout_ms": timeout_ms},
    )
    observation = response.get("result", response)
    if not observation.get("satisfied"):
        raise RuntimeError(f"{selector!r} did not become {state} in {timeout_ms} ms")
    return observation


SEARCH_SELECTORS = (
    {"accessibility_id": "home.search"},
    {"properties": {"editable": True}},
    {"role": "textbox"},
    {"text_contains": "Search components"},
    {"name": "Search components"},
)


def find_search(ui, timeout_ms: int = 2500):
    for selector in SEARCH_SELECTORS:
        try:
            observation = find(ui, selector, timeout_ms=timeout_ms)
        except Exception:
            continue
        if observation.get("satisfied") and observation.get("nodes"):
            return observation
    return None


def click_text_scroll(ui, text, scrolls=14):
    _, height = screen_size(ui)
    for _ in range(scrolls):
        observation = soft_find(ui, {"label": text}, timeout_ms=1000)
        if not (observation.get("satisfied") and observation.get("nodes")):
            observation = soft_find(ui, {"text": text}, timeout_ms=1000)
        if not (observation.get("satisfied") and observation.get("nodes")):
            observation = soft_find(ui, {"name": text}, timeout_ms=1000)
        if observation.get("satisfied") and observation.get("nodes"):
            bounds = next((n.get("bounds") for n in observation["nodes"] if n.get("bounds")), None)
            if bounds and bounds.get("y", 0) + bounds.get("height", 0) > height - 110:
                scroll_list(ui, 30)
                time.sleep(0.5)
                continue
            time.sleep(0.6)  # do not click while the list is still decelerating
            click_text(ui, text)
            return
        scroll_list(ui, 30)
        time.sleep(0.45)
    raise RuntimeError(f"could not scroll to {text!r}")


def click_first(ui, labels):
    last = None
    for label in labels:
        try:
            click_text(ui, label)
            return label
        except Exception as error:  # noqa: BLE001 - try the next platform label
            last = error
    raise RuntimeError(f"none of {labels!r} were clickable: {last}")


def click_text(ui, text: str):
    selectors = (
        {"role": "button", "label": text},
        {"properties": {"clickable": True}, "has_child": {"label": text}},
        {"properties": {"clickable": True}, "has_child": {"text": text}},
        {"properties": {"clickable": True}, "has_child": {"name": text}},
        {"role": "button", "name": text},
        {"text": text},
        {"label": text},
        {"name": text},
    )
    last = None
    for selector in selectors:
        try:
            ui.action("element.click", {"selector": selector, "index": 0})
            return
        except Exception as error:  # noqa: BLE001 - try the next shape
            last = error
    observation = soft_find(ui, {"text_contains": text}, timeout_ms=2000)
    nodes = observation.get("nodes", [])
    if not nodes:
        observation = soft_find(ui, {"label_contains": text}, timeout_ms=1500)
        nodes = observation.get("nodes", [])
    bounds = next((node.get("bounds") for node in nodes if node.get("bounds")), None)
    if bounds:
        ui.action("pointer.click", {
            "x": int(bounds["x"] + bounds["width"] / 2),
            "y": int(bounds["y"] + bounds["height"] / 2),
        })
        return
    raise RuntimeError(f"No clickable element for {text!r}: {last}")


def _entry_node(ui, title):
    """Resolve a Home card by its exact comma-separated title segment.

    Home cards expose one concatenated label ("Adaptive Slider, Navigate, Sliders
    with Liquid Glass…"), and Compose Multiplatform on iOS can emit merged card
    children in reversed order ("Sliders with Liquid Glass…, Navigate, Adaptive
    Slider"). Match only an exact comma-separated segment so a substring search
    for "Liquid Glass" never matches the Adaptive Slider card.
    """
    try:
        nodes = ui.action("tree.snapshot")["result"].get("nodes", [])
    except Exception:  # noqa: BLE001 - a snapshot can fail while the list settles
        return None
    fallback = None
    for node in nodes:
        if not node.get("bounds") or node.get("visible") is False or node.get("occluded"):
            continue
        titles = {
            segment.strip()
            for field in ("label", "text", "name")
            for segment in (node.get(field) or "").split(",")
            if segment.strip()
        }
        if title not in titles:
            continue
        if node.get("role") == "button" or node.get("properties", {}).get("clickable"):
            return node
        fallback = fallback or node
    return fallback


def _click_entry(ui, node):
    bounds = node["bounds"]
    ui.action("pointer.click", {
        "x": int(bounds["x"] + bounds["width"] / 2),
        "y": int(bounds["y"] + bounds["height"] / 2),
    })


def soft_find(ui, selector: dict, timeout_ms: int = 2500, *, state: str = "present"):
    try:
        return find(ui, selector, state=state, timeout_ms=timeout_ms)
    except Exception:
        return {"satisfied": False, "nodes": []}


def choose_clickable(observation, nodes):
    by_id = {node.get("id"): node for node in observation.get("nodes", [])}
    for node in nodes:
        current = node
        seen = set()
        while current and current.get("id") not in seen:
            if current.get("properties", {}).get("clickable"):
                return current
            seen.add(current.get("id"))
            current = by_id.get(current.get("parent_id"))
    return nodes[0]


def click_result(ui, text: str):
    observation = soft_find(ui, {"text": text})
    if not observation.get("satisfied"):
        observation = soft_find(ui, {"label": text})
    if not observation.get("satisfied"):
        observation = soft_find(ui, {"name": text})
    nodes = [
        node for node in observation.get("nodes", [])
        if not node.get("properties", {}).get("editable")
        and str(node.get("role", "")).lower() not in ("textbox", "textfield", "edittext")
    ]
    if not nodes:
        raise RuntimeError(f"No non-editable result for {text!r}")
    node = choose_clickable(observation, nodes)
    route_tag = node.get("accessibility_id") or node.get("resource_id", "")
    if route_tag.startswith("home.entry."):
        ui.action("element.click", {"selector": {"accessibility_id": route_tag}})
    else:
        ui.action("element.click", {"id": node["id"], "snapshot_id": observation["snapshot_id"]})


_SCREEN = None
_COMMANDS = None


def has_command(ui, name: str) -> bool:
    global _COMMANDS
    if _COMMANDS is None:
        try:
            _COMMANDS = set((ui.capabilities().get("commands") or {}).keys())
        except Exception:  # noqa: BLE001
            _COMMANDS = set()
    return name in _COMMANDS


def screen_size(ui):
    global _SCREEN
    if _SCREEN is None:
        screen = ui.capabilities()["screen"]
        _SCREEN = (screen["width"], screen["height"])
    return _SCREEN


def scroll_list(ui, dy: int):
    width, height = screen_size(ui)
    if has_command(ui, "pointer.scroll"):
        # ui-test-actions v5.8.2 clamps pointer.scroll dy to [-30, 30] on ios_x86sim.
        clamped_dy = max(-30, min(30, int(dy)))
        ui.action("pointer.scroll", {"x": width // 2, "y": height // 2, "dx": 0, "dy": clamped_dy})
        return
    # ios_x86sim omits pointer.scroll (ui-test-actions#140); synthesize via pointer.swipe.
    if dy >= 0:
        ui.action("pointer.swipe", {
            "x": width // 2, "y": int(height * 0.72),
            "end_x": width // 2, "end_y": int(height * 0.44),
            "duration_ms": 420,
        })
    else:
        ui.action("pointer.swipe", {
            "x": width // 2, "y": int(height * 0.44),
            "end_x": width // 2, "end_y": int(height * 0.72),
            "duration_ms": 420,
        })


def scroll_to_top(ui):
    # Anchor on the banner above the first section: `UI Components` can be
    # visible while the banner (and nothing else) is still above the viewport.
    # A single drag covers most of the viewport, while pointer.scroll is clamped
    # to 30 points per call and needs ~40 calls to cross the list.
    width, height = screen_size(ui)
    for attempt in range(20):
        if attempt % 2 == 0 and soft_find(
                ui, {"text_contains": "All adaptive components in a single view"},
                timeout_ms=500).get("satisfied"):
            return
        ui.action("pointer.swipe", {
            "x": width // 2, "y": int(height * 0.36),
            "end_x": width // 2, "end_y": int(height * 0.85),
            "duration_ms": 400,
        })
        time.sleep(0.35)


def wait_home(ui, attempts: int = 12):
    for _ in range(attempts):
        try:
            if home_visible(ui):
                return True
        except Exception:  # noqa: BLE001 - the agent can reject actions while launching
            pass
        time.sleep(1.5)
    return False


def restart_to_home(ui):
    try:
        ui.action("app.restart", {"id": APP_ID, "wait_ready": True, "timeout_ms": 20000})
    except Exception:
        # The launch can complete even when the driver's readiness probe times out.
        if not home_visible(ui):
            ui.action("app.restart", {"id": APP_ID, "wait_ready": False})
    find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
    # A tap during the launch animation may be consumed before opening a card.
    time.sleep(1.5)


def ensure_home(ui, *, platform):
    if not home_visible(ui):
        back(ui, platform)


def open_screen(ui, title: str, use_search: bool = True):
    platform = "android" if use_search else "ios"
    last = None
    for attempt in range(3):
        try:
            if attempt:
                restart_to_home(ui)
            else:
                ensure_home(ui, platform=platform)
            return _open_screen_once(ui, title, use_search)
        except Exception as error:  # noqa: BLE001 - retry with a clean Home
            last = error
    raise RuntimeError(f"Could not open the Home entry for {title!r}") from last


HOME_MARKERS = (
    "component screens",
    "Reset state",
    "Native components for Compose Multiplatform",
)


def _node_strings(node: dict) -> tuple[str, ...]:
    return tuple(
        str(node.get(field) or "").strip()
        for field in ("label", "text", "name")
        if node.get(field)
    )


def _snapshot_has_home_markers(nodes: list[dict]) -> bool:
    for node in nodes:
        if node.get("visible") is False:
            continue
        for value in _node_strings(node):
            if any(marker in value for marker in HOME_MARKERS):
                return True
    return False


def _snapshot_has_back_button(nodes: list[dict]) -> bool:
    for node in nodes:
        if node.get("visible") is False:
            continue
        if any(value == "Back" for value in _node_strings(node)):
            return True
    return False


def _snapshot_has_destination(nodes: list[dict], title: str) -> bool:
    if _snapshot_has_back_button(nodes):
        return True
    visible_labeled = 0
    title_seen = False
    for node in nodes:
        if node.get("visible") is False or not node.get("bounds"):
            continue
        strings = _node_strings(node)
        if strings:
            visible_labeled += 1
        if any(title == s or s.startswith(title) for s in strings):
            title_seen = True
    return title_seen and visible_labeled >= 2


def _wait_destination_arrived(ui, title: str, *, use_search: bool, timeout_ms: int = 8000) -> None:
    find(ui, {"text_contains": "component screens"}, state="absent", timeout_ms=timeout_ms)
    if use_search:
        return
    # On iOS, a transient AX snapshot during LazyColumn scroll can report
    # "component screens" absent even while the app is still on Home. Require a
    # fresh post-settle snapshot with zero Home markers and a positive arrival
    # signal (Back button or destination title) before accepting navigation (#203).
    deadline = time.monotonic() + max(timeout_ms / 1000.0, 2.0)
    last_reason = "no snapshot captured"
    while True:
        try:
            nodes = ui.action("tree.snapshot")["result"].get("nodes", [])
        except Exception as error:  # noqa: BLE001
            last_reason = f"snapshot error: {error}"
        else:
            if _snapshot_has_home_markers(nodes):
                last_reason = "Home markers still present"
            elif _snapshot_has_destination(nodes, title):
                return
            else:
                last_reason = f"destination {title!r} / Back button not yet visible"
        if time.monotonic() >= deadline:
            raise RuntimeError(f"Did not arrive at destination screen {title!r}: {last_reason}")
        time.sleep(0.4)


def _open_screen_once(ui, title: str, use_search: bool = True):
    scroll_to_top(ui)
    search = find_search(ui) if use_search else None
    if search:
        ui.action("element.click", {"selector": {"properties": {"editable": True}}, "index": 0})
        ui.action("text.insert", {"text": title, "replace": True})
        try:
            click_result(ui, title)
            _wait_destination_arrived(ui, title, use_search=True, timeout_ms=8000)
            return
        except Exception:
            pass
    width, height = screen_size(ui)
    for _ in range(40 if use_search else 28):
        node = _entry_node(ui, title)
        if node is not None:
            # Wait for scroll momentum to stop and keep the card clear of both the
            # sticky Home search/reset header (top < 296 on iOS with UISearchBar)
            # and the bottom home-indicator area.
            safe_top = 0 if use_search else 296
            for _ in range(4):
                bounds = node.get("bounds") or {}
                top = bounds.get("y", 0)
                bottom = top + bounds.get("height", 0)
                if top < safe_top:
                    if use_search:
                        scroll_list(ui, -20)
                    else:
                        ui.action("pointer.swipe", {
                            "x": width // 2, "y": int(height * 0.45),
                            "end_x": width // 2, "end_y": int(height * 0.65),
                            "duration_ms": 360,
                        })
                    time.sleep(0.55)
                elif bottom > height - 140:
                    if use_search:
                        scroll_list(ui, 20)
                    else:
                        ui.action("pointer.swipe", {
                            "x": width // 2, "y": int(height * 0.65),
                            "end_x": width // 2, "end_y": int(height * 0.45),
                            "duration_ms": 360,
                        })
                    time.sleep(0.55)
                else:
                    break
                node = _entry_node(ui, title)
                if node is None:
                    break
            if node is not None:
                time.sleep(0.4)
                _click_entry(ui, node)
                try:
                    _wait_destination_arrived(ui, title, use_search=use_search, timeout_ms=6000)
                    if not use_search:
                        time.sleep(1.8)
                    return
                except Exception:
                    # One retry: a tap that lands exactly as the scroll settles can
                    # be swallowed without navigating.
                    time.sleep(0.8)
                    node = _entry_node(ui, title) or node
                    _click_entry(ui, node)
                    _wait_destination_arrived(ui, title, use_search=use_search, timeout_ms=8000)
                    if not use_search:
                        time.sleep(1.8)
                    return
        if use_search:
            scroll_list(ui, 30)
            time.sleep(0.35)
        else:
            # Overlap viewports and start below Home's fixed search controls.
            ui.action("pointer.swipe", {
                "x": width // 2, "y": int(height * 0.78),
                "end_x": width // 2, "end_y": int(height * 0.42), "duration_ms": 480,
            })
            # Let LazyColumn inertial deceleration finish before snapshotting bounds
            # so _click_entry never taps stale coordinates.
            time.sleep(0.95)
    raise RuntimeError(f"Could not find the Home entry for {title!r}")


def home_visible(ui) -> bool:
    if soft_find(ui, {"text_contains": "component screens"}, timeout_ms=1000).get("satisfied"):
        return True
    try:
        nodes = ui.action("tree.snapshot")["result"].get("nodes", [])
    except Exception:  # noqa: BLE001
        return False
    return _snapshot_has_home_markers(nodes)


def back(ui, platform: str):
    try:
        if platform == "android":
            for _ in range(3):
                ui.action("keyboard.press", {"keys": ["BACK"]})
                if home_visible(ui):
                    return
        else:
            click_text(ui, "Back")
            find(ui, {"text_contains": "component screens"}, timeout_ms=3500)
            return
    except Exception:  # An active native presentation can cover Back.
        pass
    restart_to_home(ui)


def device_identifier(value: str) -> str:
    if value in (".", "..") or re.fullmatch(r"[A-Za-z0-9._-]+", value) is None:
        raise argparse.ArgumentTypeError("device must be a single filename-safe identifier")
    return value


def output_path(root: Path, *parts: str) -> Path:
    path = root.joinpath(*parts)
    resolved_root = root.resolve()
    resolved_path = path.resolve()
    if resolved_path == resolved_root or not resolved_path.is_relative_to(resolved_root):
        raise ValueError(f"output path escapes --output-root: {path}")
    return path


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--client-dir", type=Path, required=True)
    parser.add_argument("--connection", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--access-file", type=Path, help="Private access file if required by the session")
    parser.add_argument("--platform", choices=("android", "ios"), required=True)
    parser.add_argument("--output-root", type=Path, default=Path("screenshots"))
    parser.add_argument("--device", type=device_identifier)
    parser.add_argument("--continue-on-error", action="store_true")
    args = parser.parse_args()

    device = args.device or ("api35-phone" if args.platform == "android" else "iphone-simulator")
    LiveUI = load_client(args.client_dir)
    ui = LiveUI.open(args.connection, args.token_file, args.access_file)
    identity = ui.identify()
    capabilities = ui.capabilities()
    record = {
        "captured_at": datetime.now(timezone.utc).isoformat(),
        "target": identity.get("target"),
        "session": identity.get("id"),
        "device": device,
        "platform": args.platform,
        "commands": sorted(capabilities.get("commands", [])),
        "captures": [],
        "errors": [],
    }

    def shot(component: str, scenario: str) -> str:
        if args.platform == "ios":
            time.sleep(1.4)
            if component != "home" and home_visible(ui):
                raise RuntimeError(f"Refusing to capture Home screen as {component}/{scenario}")
        try:
            result = ui.screenshot(wait_stable_ms=600, bind_snapshot=True)
            png = result["png"] if isinstance(result, dict) else result
        except TypeError:
            png = ui.screenshot()
        except Exception:
            png = ui.screenshot()
        path = output_path(args.output_root, args.platform, component, scenario, f"{device}.png")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(png)
        record["captures"].append(
            {"component": component, "scenario": scenario, "path": path.as_posix(),
             "bytes": path.stat().st_size}
        )
        record["ok"] = not record["errors"]
        out = output_path(args.output_root, args.platform, "tour.json")
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
        print(f"captured {path}")
        return path.as_posix()

    # Home is the index and the reset entry point.
    if not home_visible(ui):
        try:
            ui.action("app.restart", {"id": APP_ID, "wait_ready": True, "timeout_ms": 20000})
        except Exception:
            ui.action("app.restart", {"id": APP_ID})
        if not wait_home(ui):
            find(ui, {"text_contains": "component screens"}, timeout_ms=10000)
    scroll_to_top(ui)
    shot("home", "index")

    for title, component, scenario in SCREENS:
        try:
            open_screen(ui, title, use_search=args.platform == "android")
            if args.platform == "ios" and home_visible(ui):
                time.sleep(0.8)
                open_screen(ui, title, use_search=False)
            if title == "Web View" and args.platform == "ios":
                # Give WKWebView WebContent process time to rasterize initial inline HTML.
                time.sleep(1.5)
            shot(component, scenario)

            if title == "Adaptive Alert Dialog":
                click_text(ui, "Show Alert Dialog")
                shot("ui-adaptive-alert-dialog", "simple")
                if args.platform == "ios":
                    time.sleep(0.4)
                click_text(ui, "Cancel")
                if args.platform == "ios":
                    time.sleep(0.5)
                    click_text_scroll(ui, "Show ActionSheet")
                    shot("ui-adaptive-alert-dialog", "action-sheet")
                    time.sleep(0.4)
                    click_text(ui, "Cancel")
            elif title == "Adaptive Bottom Sheet":
                click_text(ui, "Show Bottom Sheet")
                shot("ui-adaptive-bottom-sheet", "expanded")
                if args.platform == "ios":
                    time.sleep(0.4)
                click_text(ui, "Close")
            elif title == "Adaptive Drop Down":
                click_text(ui, "More options")
                if args.platform == "ios":
                    soft_find(ui, {"text_contains": "Duplicate"}, timeout_ms=4000)
                shot("ui-adaptive-dropdown", "menu")
                if args.platform == "android":
                    ui.action("keyboard.press", {"keys": ["BACK"]})
                else:
                    # ios_x86sim rejects keyboard.press(["ESCAPE"]) (ui-test-actions#140);
                    # dismiss UIMenu popover by tapping outside the menu surface.
                    ui.action("pointer.click", {"x": 16, "y": 130})
                    time.sleep(0.4)
            elif title == "Web View":
                step_errors = []
                try:
                    click_text(ui, "Load second HTML page")
                    find(ui, {"text_contains": "Nativra Second Page"}, timeout_ms=10000)
                    shot("webview", "second-page")
                except Exception as error:  # noqa: BLE001
                    step_errors.append({"step": "second-page", "error": repr(error)})
                for name, labels in (
                    ("Navigate Back", ["Navigate Back", "chevron left", "Back"]),
                    ("Navigate Forward", ["Navigate Forward", "chevron right", "Forward"]),
                ):
                    try:
                        click_first(ui, labels)
                        shot("webview", "after-" + name.split()[-1].lower())
                    except Exception as error:  # noqa: BLE001
                        step_errors.append({"step": name, "error": repr(error)})
                click_text(ui, "Evaluate JavaScript title")
                find(ui, {"text_contains": "JS:"}, timeout_ms=5000)
                shot("webview", "javascript-title")
                click_text(ui, "Set and read cookie")
                find(ui, {"text_contains": "nativra=1"}, timeout_ms=5000)
                shot("webview", "cookie-roundtrip")
                click_text(ui, "Clear cookies")
                find(ui, {"text_contains": "Cookies cleared"}, timeout_ms=5000)
                shot("webview", "cookies-cleared")
                click_text(ui, "Load invalid URL")
                shot("webview", "invalid-destination")
                for failure in step_errors:
                    record["errors"].append({"screen": "Web View", **failure})
            elif title == "Cupertino Icons":
                for category in ("Arrows", "Communication"):
                    click_text(ui, category)
                    shot("ui-cupertino-icons", "category-" + category.lower())

            back(ui, args.platform)
        except Exception as error:  # noqa: BLE001 - the run record must retain the real failure
            record["errors"].append({"screen": title, "error": repr(error)})
            print(f"FAILED {title}: {error}", file=sys.stderr)
            if not args.continue_on_error:
                break
            try:
                back(ui, args.platform)
            except Exception as recovery:  # noqa: BLE001
                record["errors"].append({"screen": title, "recovery": repr(recovery)})
                break

    # A condition timeout can leave the app wedged; restart once and retry the
    # screens that failed outright, so one bad screen does not lose its capture.
    by_title = {title: (component, scenario) for title, component, scenario in SCREENS}
    for failure in list(record["errors"]):
        title = failure.get("screen")
        if title not in by_title or failure.get("retried"):
            continue
        component, scenario = by_title[title]
        try:
            ui.action("app.restart", {"id": APP_ID})
            find(ui, {"text_contains": "component screens"}, timeout_ms=15000)
            open_screen(ui, title, use_search=args.platform == "android")
            shot(component, scenario)
            record["errors"].remove(failure)
            print(f"retried {title}: captured")
        except Exception as error:  # noqa: BLE001
            failure["retried"] = True
            failure["retry_error"] = repr(error)
            print(f"retry failed {title}: {error}", file=sys.stderr)

    record["ok"] = not record["errors"]
    out = output_path(args.output_root, args.platform, "tour.json")
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"ok": record["ok"], "captures": len(record["captures"]), "errors": len(record["errors"])}))
    raise SystemExit(0 if record["ok"] or args.continue_on_error else 1)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Functional (not screenshot-only) UI checks for the live showcase session."""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
import tempfile
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import tour  # noqa: E402

CURRENT_DEVICE = ""


class BlockedFlow(Exception):
    """A flow that the pinned harness/OS cannot drive reliably."""


class SessionInterrupted(BaseException):
    """Escape selector and navigation retries when the session has ended."""


def check_session_error(error):
    if (getattr(error, "status", None) in (410, 530)
            or getattr(error, "code", None) in ("session_ended", "session_disconnected", "session_expired")):
        raise SessionInterrupted(str(error)) from error


def visible_nodes(ui, **params):
    result = ui.action("tree.snapshot", {"include_hidden": False, "limit": 600, **params})["result"]
    return [node for node in result.get("nodes", []) if node.get("visible", True) and not node.get("occluded")]


def node_labels(node):
    return {node.get(field) or "" for field in ("label", "text", "name")}


def wait_for(observe, timeout_ms):
    deadline = time.monotonic() + timeout_ms / 1000
    while True:
        result = observe()
        if result or time.monotonic() >= deadline:
            return result
        time.sleep(0.25)


def tap_bounds(ui, bounds, **params):
    x = int(bounds["x"] + bounds["width"] / 2)
    y = int(bounds["y"] + bounds["height"] / 2)
    hold_ms = params.pop("hold_ms", None)
    if hold_ms is not None and not tour.has_command(ui, "pointer.scroll"):
        # ios_x86sim rejects hold_ms on pointer.click (ui-test-actions#140);
        # route long holds to pointer.long_press and normal taps to plain pointer.click.
        if hold_ms >= 300 and tour.has_command(ui, "pointer.long_press"):
            ui.action("pointer.long_press", {"x": x, "y": y, "duration_ms": int(hold_ms), **params})
            return
        ui.action("pointer.click", {"x": x, "y": y, **params})
        return
    payload = {"x": x, "y": y, **params}
    if hold_ms is not None:
        payload["hold_ms"] = hold_ms
    ui.action("pointer.click", payload)


def usable_bounds(bounds):
    return (isinstance(bounds, dict)
            and all(type(bounds.get(field)) in (int, float) and math.isfinite(bounds[field])
                    for field in ("x", "y", "width", "height"))
            and bounds["width"] > 0 and bounds["height"] > 0)


def dismiss_from_outside(ui, surface, is_same_surface, *, observe=None):
    width, height = tour.screen_size(ui)
    tried = set()
    for _ in range(4):
        bounds = surface.get("bounds")
        if not usable_bounds(bounds):
            raise BlockedFlow("iOS modal has no usable bounds for an outside tap")
        protected = [bounds, *(
            button["bounds"] for button in surface.get("buttons", []) if usable_bounds(button.get("bounds"))
        )]
        suggested = surface.get("outside_tap_point") or {}
        candidates = [(suggested.get("x"), suggested.get("y")), (16, height - 90),
                      (width - 16, height - 90), (width // 2, 80)]
        for x, y in candidates:
            if not (type(x) is int and type(y) is int and 8 <= x < width - 8 and 8 <= y < height - 8):
                continue
            inside = any(
                rect["x"] - 12 <= x <= rect["x"] + rect["width"] + 12
                and rect["y"] - 12 <= y <= rect["y"] + rect["height"] + 12
                for rect in protected
            )
            if not inside and (x, y) not in tried:
                break
        else:
            raise BlockedFlow("verified outside taps could not dismiss the iOS modal")
        tried.add((x, y))
        ui.action("pointer.click", {"x": x, "y": y})
        time.sleep(1.4)
        surface = observe(ui) if observe else ui.action("alert.present")["result"]
        if not surface or not surface.get("present"):
            return
        if not is_same_surface(surface):
            raise BlockedFlow("an outside tap opened a different iOS modal")
    raise BlockedFlow("verified outside taps could not dismiss the iOS modal")


def dismiss_modal(ui):
    present = ui.action("alert.present")["result"]
    if not present.get("present"):
        return
    if present.get("type") == "popover":
        dismiss_from_outside(ui, present, lambda surface: (
            surface.get("type") == "popover" and surface.get("window_id") == present.get("window_id")
        ))
        return
    try:
        ui.action("alert.dismiss", {"timeout_ms": 3000})
    except Exception:
        pass
    for _ in range(3):
        present = ui.action("alert.present")["result"]
        if not present.get("present") or not present.get("has_cancel"):
            return
        try:
            ui.action("alert.deny", {"timeout_ms": 3000})
        except Exception:
            break


IOS_SHARE_OWNERS = {"com.apple.sharingviewservice", "com.apple.uikit.shareui", "com.apple.sharesheet"}
IOS_SHARE_ACTIONS = {"copy", "save to files"}
IOS_MODAL_TYPES = {"popover", "sheet", "dialog", "alert"}


def is_ios_share_surface(surface):
    return (surface.get("present")
            and surface.get("type") in IOS_MODAL_TYPES
            and (
                (surface.get("owner_app") or "").casefold() in IOS_SHARE_OWNERS
                or any(button.get("label", "").casefold() in IOS_SHARE_ACTIONS
                       for button in surface.get("buttons", []))
            ))


def ios_share_surface(ui):
    alert = ui.action("alert.present")["result"]
    if is_ios_share_surface(alert):
        return alert
    # A share extension can be nested in the app's XCUI tree, and the front
    # window can be an unrelated system overlay. Inspect windows and controls
    # from one snapshot so their IDs are correlated.
    tree = ui.action("tree.snapshot", {
        "scope": "all", "include_hidden": False, "limit": 1200,
    })["result"]
    for window in reversed(tree.get("windows", [])):
        owner = (window.get("owner_app") or "").casefold()
        known_owner = owner in IOS_SHARE_OWNERS
        modal = window.get("modal") or window.get("type") in IOS_MODAL_TYPES
        if not (known_owner or modal):
            continue
        window_id = window["id"]
        overlay_id = window_id.removeprefix("ios:overlay:") if window.get("presenting_window_id") else None
        nodes = [
            node for node in tree.get("nodes", [])
            if node.get("visible", True) and not node.get("occluded")
            and (
                node.get("window_id") == window_id
                or (overlay_id and node.get("window_id") == window["presenting_window_id"]
                    and str(node.get("id", "")).startswith(f"{overlay_id}."))
            )
        ]
        labels = {label.casefold() for node in nodes for label in node_labels(node)}
        if not labels.intersection(IOS_SHARE_ACTIONS):
            continue
        if not (known_owner or labels >= IOS_SHARE_ACTIONS):
            continue
        return {
            **window, "present": True, "window_id": window["id"],
            "buttons": [
                {"label": label, "bounds": node.get("bounds"), "enabled": node.get("enabled", True)}
                for node in nodes for label in sorted(node_labels(node))
                if node.get("role") == "button" and label
            ],
            "from_window": True,
        }
    # Single-window backends (e.g. ios_x86sim) flatten UIActivityViewController
    # nodes without marking a separate modal window. Require both native iOS
    # share actions ("Copy" and "Save to Files") to be visibly present together.
    visible = [
        node for node in tree.get("nodes", [])
        if node.get("visible", True) and not node.get("occluded")
    ]
    visible_labels = {label.casefold() for node in visible for label in node_labels(node)}
    if visible_labels >= IOS_SHARE_ACTIONS:
        action_nodes = [
            node for node in visible
            if any(label.casefold() in IOS_SHARE_ACTIONS or label == "Hello from Nativra!"
                   for label in node_labels(node))
            and usable_bounds(node.get("bounds"))
        ]
        bounds = None
        if action_nodes:
            x0 = min(n["bounds"]["x"] for n in action_nodes)
            y0 = min(n["bounds"]["y"] for n in action_nodes)
            x1 = max(n["bounds"]["x"] + n["bounds"]["width"] for n in action_nodes)
            y1 = max(n["bounds"]["y"] + n["bounds"]["height"] for n in action_nodes)
            bounds = {"x": x0, "y": max(80, y0 - 20), "width": max(1, x1 - x0), "height": max(1, y1 - y0 + 20)}
        return {
            "present": True,
            "type": "sheet",
            "window_id": "ios:x86sim:share",
            "bounds": bounds,
            "buttons": [
                {"label": label, "bounds": node.get("bounds"), "enabled": node.get("enabled", True)}
                for node in visible for label in sorted(node_labels(node))
                if node.get("role") == "button" and label
            ],
            "from_window": True,
        }
    return None


def dismiss_ios_share(ui, surface):
    close = next((button for button in surface.get("buttons", [])
                  if button.get("label", "").casefold() in ("close", "cancel", "dismiss popup")
                  and button.get("enabled", True)), None)
    if surface.get("type") != "popover" and close is not None:
        if surface.get("from_window"):
            if not usable_bounds(close.get("bounds")):
                raise BlockedFlow("iOS share close control has no usable bounds")
            tap_bounds(ui, close["bounds"])
        else:
            ui.action("alert.deny", {"label": close["label"], "timeout_ms": 3000})
    else:
        def same_share(remaining):
            return ((remaining.get("from_window") or is_ios_share_surface(remaining))
                    and remaining.get("type") == surface.get("type")
                    and remaining.get("window_id") == surface.get("window_id"))

        bounds = surface.get("bounds")
        if surface.get("type") == "sheet" and usable_bounds(bounds):
            width, height = tour.screen_size(ui)
            x = int(bounds["x"] + bounds["width"] / 2)
            y = int(bounds["y"]) + 12
            if 8 <= x <= width - 8 and 80 <= y <= height - 120:
                ui.action("pointer.swipe", {
                    "x": x, "y": y, "end_x": x, "end_y": height - 12, "duration_ms": 350,
                })
                if wait_for(lambda: not ios_share_surface(ui), timeout_ms=2500):
                    return
                remaining = ios_share_surface(ui)
                if remaining is None:
                    return
                if not same_share(remaining):
                    raise BlockedFlow("a swipe opened a different iOS share surface")
                surface = remaining
        dismiss_from_outside(ui, surface, same_share,
                             observe=ios_share_surface if surface.get("from_window") else None)
    if surface.get("from_window") and not wait_for(lambda: not ios_share_surface(ui), timeout_ms=6000):
        raise AssertionError("the remote iOS share surface is still visible")


def check_share_sheet(ui, platform):
    if platform == "android":
        tour.click_text(ui, "Share Text")
        assert_text(ui, "Sharing text", timeout_ms=10000)
        assert_text(ui, "Copy")
        ui.action("keyboard.press", {"keys": ["BACK"]})
        assert_absent(ui, "Sharing text", timeout_ms=8000)
        return

    assert_no_alert(ui)
    assert_absent(ui, "Last result: Dismissed", timeout_ms=2000)
    click_text_scroll(ui, "Share Text")
    surface = wait_for(lambda: ios_share_surface(ui), timeout_ms=12000)
    if not surface:
        raise AssertionError("the iOS share surface did not appear")
    dismiss_ios_share(ui, surface)
    assert_no_alert(ui)
    assert_text_scroll(ui, "Last result: Dismissed")


def assert_no_alert(ui, timeout_ms=6000):
    deadline = time.monotonic() + timeout_ms / 1000
    while True:
        if not ui.action("alert.present")["result"].get("present"):
            return
        if time.monotonic() >= deadline:
            raise AssertionError("a modal is still present")
        time.sleep(0.25)


def text_matches(ui, text, *, exact=False):
    return [
        node for node in visible_nodes(ui)
        if any(text == label if exact else text in label for label in node_labels(node))
    ]


def assert_text(ui, text: str, timeout_ms: int = 6000):
    matches = wait_for(lambda: text_matches(ui, text), timeout_ms)
    if not matches:
        raise AssertionError(f"missing visible text {text!r}")
    return matches


def assert_absent(ui, text: str, timeout_ms: int = 6000):
    if not wait_for(lambda: not text_matches(ui, text), timeout_ms):
        raise AssertionError(f"could not confirm that {text!r} disappeared")


def text_value(ui, needle: str) -> str:
    observation = tour.soft_find(ui, {"label_contains": needle}, timeout_ms=4000)
    for node in observation.get("nodes", []):
        value = node.get("text") or node.get("label") or node.get("name")
        if value and needle in value:
            return value
    observation = tour.soft_find(ui, {"text_contains": needle}, timeout_ms=2000)
    for node in observation.get("nodes", []):
        value = node.get("text") or node.get("label") or node.get("name")
        if value and needle in value:
            return value
    raise AssertionError(f"no text containing {needle!r}")


def tap_text(ui, text):
    observation = find_any(ui, text, timeout_ms=3000)
    nodes = observation.get("nodes", [])
    bounds = next((node.get("bounds") for node in nodes if node.get("bounds")), None)
    if not bounds:
        raise AssertionError(f"no tappable bounds for {text!r}")
    tap_bounds(ui, bounds, hold_ms=120)


def tap_until(ui, text, expected, tries=2):
    for attempt in range(tries):
        tap_text(ui, text)
        try:
            assert_text(ui, expected, timeout_ms=4000)
            return
        except AssertionError:
            if attempt + 1 == tries:
                raise


def pick_image(ui, platform, device):
    tour.click_text(ui, "Pick Image") if platform == "android" else tap_text(ui, "Pick Image")
    if platform == "android":
        tour.find(ui, {"text_contains": "Photo taken"}, timeout_ms=10000)
        ui.action("element.click", {"selector": {"text_contains": "Photo taken"}, "index": 0})
        assert_absent(ui, "No images selected", timeout_ms=10000)
        return
    # The picker is a separate PhotosUI surface: wait for the sheet header and
    # thumbnail grid to finish loading, then select the seeded fixture or the
    # first visible photo tile and assert the in-app result.
    wait_for(
        lambda: any(
            any(k in label for k in ("Photos", "Collections", "Private Access", "Nativra fixture"))
            for node in visible_nodes(ui, scope="all")
            for label in node_labels(node)
        ),
        timeout_ms=8000,
    )
    time.sleep(1.5)
    try:
        tour.find(ui, {"label_contains": "Nativra fixture"}, timeout_ms=3000)
        ui.action("element.click", {"selector": {"label": "Nativra fixture"}, "index": 0})
    except Exception:
        if "ipad" in device:
            ui.action("pointer.click", {"x": 470, "y": 585})
        else:
            width, height = tour.screen_size(ui)
            # First look for a semantic photo cell in the remote PhotosUI tree.
            photo_nodes = [
                node for node in visible_nodes(ui, scope="all")
                if usable_bounds(node.get("bounds"))
                and height * 0.28 <= node["bounds"]["y"] <= height * 0.72
                and any(
                    "photo," in label.lower() or "image," in label.lower()
                    for label in node_labels(node)
                )
            ]
            if photo_nodes:
                tap_bounds(ui, photo_nodes[0]["bounds"])
            if not wait_for(lambda: text_matches(ui, "1 image picked:"), timeout_ms=4000):
                # Tap dead-center of Row 1 Col 1, Row 1 Col 2, and Row 2 Col 2
                # (avoiding the ~y=0.495 horizontal seam between rows on iOS 26).
                for fx, fy in ((0.17, 0.42), (0.50, 0.42), (0.50, 0.57)):
                    ui.action("pointer.click", {"x": int(width * fx), "y": int(height * fy)})
                    if wait_for(lambda: text_matches(ui, "1 image picked:"), timeout_ms=4000):
                        break
                    add_nodes = [
                        node for node in visible_nodes(ui, scope="all")
                        if usable_bounds(node.get("bounds"))
                        and any(label in ("Add", "Choose", "Done") for label in node_labels(node))
                    ]
                    if add_nodes:
                        tap_bounds(ui, add_nodes[0]["bounds"])
                        if wait_for(lambda: text_matches(ui, "1 image picked:"), timeout_ms=4000):
                            break
    assert_text(ui, "1 image picked:", timeout_ms=15000)


def click_any(ui, labels):
    for label in labels:
        try:
            tour.click_text(ui, label)
            return
        except Exception:
            continue
    raise AssertionError(f"none of {labels!r} were clickable")


def _ios_action_sheet(ui):
    if "ipad" in CURRENT_DEVICE:
        # UIKit presents an action sheet as a popover and intentionally omits
        # the cancel action; v4 exposes the modal and dismisses it natively.
        assert_text(ui, "Ok")
        assert_absent(ui, "Cancel", timeout_ms=2000)
        present = ui.action("alert.present")["result"]
        if not present.get("present"):
            raise AssertionError(f"no modal reported: {present!r}")
        dismiss_modal(ui)
        assert_no_alert(ui)
        return
    assert_text(ui, "Cancel")
    click_modal_action(ui, "ios", "Cancel", absent_text="This is a native alert dialog from Nativra")


def click_modal_action(ui, platform, label, *, absent_text=None):
    """Click a button inside a presented alert/sheet after modal transition settles."""
    if platform == "ios":
        time.sleep(0.8)
    tour.click_text(ui, label)
    if absent_text is None:
        return
    if not wait_for(lambda: not text_matches(ui, absent_text), timeout_ms=2500):
        # Retry once if the first tap landed while the modal transition was finishing.
        if platform == "ios":
            time.sleep(0.5)
        try:
            tour.click_text(ui, label)
        except Exception:
            pass
    assert_absent(ui, absent_text)


def deny_permission_dialogs(ui, platform):
    labels = ["Don't allow", "Don’t allow", "Deny"] if platform == "android" else ["Don’t Allow", "Don't Allow", "Don’t allow"]
    for _ in range(3):
        try:
            present = ui.action("alert.present")["result"]
        except Exception:
            present = {}
        if present.get("present"):
            try:
                ui.action("alert.deny", {"timeout_ms": 5000})
                continue
            except Exception:
                pass
        try:
            click_any(ui, labels)
        except Exception:
            return


def tap_target(ui, label):
    nodes = [node for node in find_any(ui, label)["nodes"] if usable_bounds(node.get("bounds"))]
    if not nodes:
        raise AssertionError(f"no usable bounds for {label!r}")
    return tour.choose_clickable({"nodes": nodes}, nodes)["bounds"]


def click_node(ui, text, *, hold_ms=120):
    tap_bounds(ui, tap_target(ui, text), hold_ms=hold_ms)


def assert_double_tap(ui, platform):
    bounds = tap_target(ui, "Tap me")
    point = {"x": int(bounds["x"] + bounds["width"] / 2), "y": int(bounds["y"] + bounds["height"] / 2)}
    timings = ({}, {"hold_ms": 40, "interval_ms": 100}, {"hold_ms": 25, "interval_ms": 50})
    methods = []
    def observed_double_count():
        for node in text_matches(ui, "Double:"):
            for label in node_labels(node):
                count = re.search(r" · Double: (\d+)$", label)
                if count and int(count[1]):
                    return int(count[1])
        return 0

    # AXe serve adds command round-trip time to the requested gap. Try its
    # minimum gap too, while keeping both touches within a single driver call.
    for timing in timings if platform == "ios" else timings[:1]:
        result = ui.action("pointer.double_tap", {**point, **timing})["result"]
        methods.append((result.get("method"), timing))
        count = wait_for(observed_double_count, timeout_ms=2500)
        if count == 1:
            return
        if count:
            break
    state = text_value(ui, "Double:")
    raise AssertionError(f"double tap did not increment exactly once: {state!r}; driver attempts: {methods!r}")


def find_any(ui, text, timeout_ms=3000):
    nodes = wait_for(lambda: text_matches(ui, text, exact=True), timeout_ms) or []
    return {"nodes": nodes, "satisfied": bool(nodes)}


def click_text_scroll(ui, text, scrolls=14):
    _, height = tour.screen_size(ui)
    last_y = None
    for _ in range(scrolls):
        observation = find_any(ui, text, timeout_ms=1000)
        if observation.get("satisfied") and observation.get("nodes"):
            bounds = next((n.get("bounds") for n in observation["nodes"] if n.get("bounds")), None)
            y = bounds.get("y", 0) if bounds else None
            bottom = (y + bounds.get("height", 0)) if bounds else 0
            if bounds and bottom > height - 110 and (last_y is None or abs(y - last_y) > 2):
                last_y = y
                tour.scroll_list(ui, 30)
                time.sleep(0.5)
                continue
            time.sleep(0.6)
            tour.click_text(ui, text)
            return
        tour.scroll_list(ui, 30)
        time.sleep(0.4)
    raise AssertionError(f"could not scroll to {text!r}")


def assert_text_scroll(ui, text, scrolls=14):
    for _ in range(scrolls):
        matches = wait_for(lambda: text_matches(ui, text), timeout_ms=800)
        if matches:
            return matches
        tour.scroll_list(ui, 30)
        time.sleep(0.3)
    raise AssertionError(f"missing visible text {text!r}")


def count_text(ui, text):
    observation = find_any(ui, text, timeout_ms=3000)
    return sum(
        1 for node in observation.get("nodes", [])
        if node.get("text") == text or node.get("name") == text or node.get("label") == text
    )


def wait_text_count(ui, text, minimum, timeout_ms=6000):
    if not wait_for(lambda: len(text_matches(ui, text, exact=True)) >= minimum, timeout_ms):
        raise AssertionError("tab title did not update")


def nav_restore(ui, platform):
    assert_text(ui, "111.19")
    if platform == "android":
        try:
            ui.action("device.orientation", {"orientation": "landscape", "wait_settled_ms": 1200})
            assert_text(ui, "111.19")
        finally:
            ui.action("device.orientation", {"orientation": "portrait", "wait_settled_ms": 1200})
        return
    if not tour.has_command(ui, "device.rotate"):
        raise BlockedFlow("ios_x86sim backend does not support device.rotate/device.orientation (ui-test-actions#140)")
    try:
        ui.action("device.rotate", {"direction": "left", "wait_settled_ms": 1200})
        tour.find(ui, {"text_contains": "Geo Maths"}, timeout_ms=8000)
        assert_text(ui, "111.19")
    finally:
        ui.action("device.rotate", {"direction": "right", "wait_settled_ms": 1200})


def scroll_top(ui, times=30):
    for _ in range(times):
        tour.scroll_list(ui, -10)


def click_switch(ui):
    selectors = (
        {"role": "switch"}, {"role": "AXSwitch"}, {"role": "togglebutton"},
        {"role": "AXCheckBox"}, {"role": "checkbox"},
        {"properties": {"checkable": True}}, {"properties": {"checked": False}},
    )
    for selector in selectors:
        observation = tour.soft_find(ui, selector, timeout_ms=1500)
        if observation.get("satisfied") and observation.get("nodes"):
            node = tour.choose_clickable(observation, observation["nodes"])
            ui.action("element.click", {"id": node["id"], "snapshot_id": observation["snapshot_id"]})
            return
    raise AssertionError("no switch-like element exposed")


def drag_from_text(ui, text, dy=300):
    observation = find_any(ui, text, timeout_ms=3000)
    if not observation.get("satisfied") or not observation.get("nodes"):
        raise AssertionError(f"no node for {text!r}")
    node = observation["nodes"][0]
    bounds = node.get("bounds")
    if not bounds:
        raise AssertionError(f"no bounds for {text!r}")
    x = int(bounds["x"] + bounds["width"] / 2)
    y = int(bounds["y"] + bounds["height"] / 2)
    width, height = tour.screen_size(ui)
    end_y = int(min(height - 8, y + dy))
    ui.action("pointer.drag", {"x": x, "y": y, "end_x": x, "end_y": end_y, "duration_ms": 500})


def toggle_switch(ui, label, target=None):
    try:
        ui.action("element.scroll_into_view", {"selector": {"label_contains": label}})
    except Exception:
        pass
    label_row = ui.action("element.find", {"selector": {"label_contains": label}})["result"]
    anchor = (label_row.get("nodes") or [{}])[0]
    anchor_bounds = anchor.get("bounds") or {}
    snapshot = ui.action("tree.snapshot")["result"]
    candidates = []
    for node in snapshot.get("nodes", []):
        role = str(node.get("role", "")).lower()
        properties = node.get("properties", {})
        if not (role in ("switch", "checkbox", "axcheckbox", "togglebutton")
                or properties.get("checkable") is True or properties.get("checked") is not None):
            continue
        bounds = node.get("bounds")
        if not bounds or node.get("visible") is False:
            continue
        if anchor_bounds and abs(bounds["y"] - anchor_bounds["y"]) > 80:
            continue
        candidates.append((abs(bounds["x"] - anchor_bounds.get("x", 0)), node))
    if not candidates:
        raise AssertionError(f"no switch-like element near {label!r}")
    candidates.sort(key=lambda item: item[0])
    node = candidates[0][1]
    checked = node.get("properties", {}).get("checked")
    if target is not None and checked is not None and checked == target:
        return
    switch_nodes = [
        item for item in snapshot.get("nodes", [])
        if str(item.get("role", "")).lower() in ("switch", "checkbox", "axcheckbox", "togglebutton")
    ]
    ordinal = next((index for index, item in enumerate(switch_nodes) if item.get("id") == node.get("id")), None)
    params = {"selector": {"role": str(node.get("role"))}}
    if ordinal is not None:
        params["index"] = ordinal
    if target is not None:
        params["target_state"] = target
    ui.action("element.toggle", params)
    time.sleep(0.35)


def click_switch_near(ui, label, expect=None):
    toggle_switch(ui, label)
    if expect:
        try:
            tour.find(ui, {"text_contains": expect}, timeout_ms=3000)
        except Exception as error:  # noqa: BLE001
            raise AssertionError(f"switch did not produce {expect!r}") from error


def drag_slider(ui, needle: str):
    before = text_value(ui, needle)
    candidates = (
        {"label": needle},
        {"label_contains": needle, "role": "genericelement"},
        {"role": "slider"},
    )
    for selector in candidates:
        try:
            ui.action("element.adjust", {"selector": selector, "percent": 82})
            if text_value(ui, needle) != before:
                return
        except Exception:
            continue
    # fallback: drag the visible adjustable/group element
    observation = tour.soft_find(ui, {"properties": {"adjustable": True}}, timeout_ms=1500)
    if not (observation.get("satisfied") and observation.get("nodes")):
        observation = tour.soft_find(ui, {"text_contains": needle}, timeout_ms=2000)
        nodes = observation.get("nodes", [])
    else:
        nodes = observation["nodes"]
    if not nodes or not nodes[0].get("bounds"):
        raise AssertionError("no slider element exposed")
    bounds = nodes[0]["bounds"]
    ui.action("element.drag", {
        "target_selector": {"label": needle},
        "dx": int(bounds["width"] * 0.3), "dy": 0, "duration_ms": 600, "steps": 12,
    })
    if text_value(ui, needle) == before:
        raise AssertionError("slider did not move")


ANDROID_PERMISSION_OWNERS = {"com.android.permissioncontroller", "com.google.android.permissioncontroller"}
ANDROID_DOCUMENT_OWNERS = {"com.android.documentsui", "com.google.android.documentsui"}


def android_control(ui, owners, labels, resource_suffix=None, timeout_ms=10000):
    def observe():
        for node in visible_nodes(ui):
            resource = node.get("resource_id") or ""
            owner = {node.get("owner_app"), resource.partition(":")[0]}
            if (owner & owners and node.get("enabled", True) and usable_bounds(node.get("bounds"))
                    and (node_labels(node) & labels or (resource_suffix and resource.endswith(resource_suffix)))):
                return node

    node = wait_for(observe, timeout_ms)
    if not node:
        raise AssertionError(f"missing system control {sorted(labels)!r} from {sorted(owners)!r}")
    return node["bounds"]


def camera_permission_row(ui):
    nodes = [node for node in visible_nodes(ui) if usable_bounds(node.get("bounds"))]
    heading = next((node for node in nodes if "Camera" in node_labels(node)), None)
    if heading is None:
        return None
    top = heading["bounds"]["y"]
    requests = sorted(
        (node for node in nodes
         if "Request permission" in node_labels(node) and node["bounds"]["y"] > top),
        key=lambda node: node["bounds"]["y"],
    )
    if not requests:
        return None
    request = requests[0]
    row_labels = {label for node in nodes if top < node["bounds"]["y"] < request["bounds"]["y"]
                  for label in node_labels(node)}
    return request["bounds"], row_labels


def _android_permission_dialog_visible(ui):
    return any(
        (node.get("owner_app") in ANDROID_PERMISSION_OWNERS
         or (node.get("resource_id") or "").partition(":")[0] in ANDROID_PERMISSION_OWNERS)
        for node in visible_nodes(ui)
    )


def allow_android_permission_dialog(ui, *, timeout_ms=10000, attempts=3):
    for attempt in range(attempts):
        try:
            allow_bounds = android_control(
                ui,
                ANDROID_PERMISSION_OWNERS,
                {"While using the app"},
                ":id/permission_allow_foreground_only_button",
                timeout_ms=timeout_ms if attempt == 0 else 1500,
            )
        except AssertionError:
            if attempt > 0 and not _android_permission_dialog_visible(ui):
                return
            raise
        time.sleep(0.6 if attempt == 0 else 0.9)
        if attempt == 1:
            try:
                tour.click_text(ui, "While using the app")
            except Exception:
                tap_bounds(ui, allow_bounds)
        else:
            tap_bounds(ui, allow_bounds)
        if wait_for(lambda: not _android_permission_dialog_visible(ui), timeout_ms=3000):
            return


def check_camera_permission(ui, _platform):
    row = None
    for _ in range(5):
        row = wait_for(lambda: camera_permission_row(ui), timeout_ms=800)
        if row:
            break
        tour.scroll_list(ui, 30)
    if not row:
        raise AssertionError("the Camera permission row is missing")
    request, labels = row
    if "Is permission granted: false" not in labels:
        raise AssertionError(f"Camera permission must start ungranted: {sorted(labels)!r}")
    tap_bounds(ui, request)
    deny_bounds = android_control(ui, ANDROID_PERMISSION_OWNERS, {"Don't allow", "Don’t allow"},
                                  ":id/permission_deny_button")
    time.sleep(0.4)
    tap_bounds(ui, deny_bounds)

    def row_with_any(expected_values):
        current = camera_permission_row(ui)
        return current if current and any(v in current[1] for v in expected_values) else None

    def row_with(expected):
        return row_with_any((expected,))

    rationale_labels = ("Status: Denied (rationale recommended)", "Status: Denied(shouldShowRationale=true)")
    denied = wait_for(lambda: row_with_any(rationale_labels), timeout_ms=4000)
    if not denied:
        try:
            retry_deny = android_control(ui, ANDROID_PERMISSION_OWNERS, {"Don't allow", "Don’t allow"},
                                         ":id/permission_deny_button", timeout_ms=1500)
            tap_bounds(ui, retry_deny)
        except AssertionError:
            pass
        denied = wait_for(lambda: row_with_any(rationale_labels), timeout_ms=8000)
    if not denied:
        raise AssertionError("Camera denial did not expose the OS rationale state")
    tap_bounds(ui, denied[0])
    allow_android_permission_dialog(ui)
    if not wait_for(lambda: row_with("Is permission granted: true"), timeout_ms=8000):
        raise AssertionError("Camera grant did not update the Showcase row")


def check_file_saver(ui, _platform):
    tour.click_text(ui, "Choose Photo")

    def fixture():
        nodes = visible_nodes(ui)
        for text in ("nativra-fixture.png", "Photo taken"):
            matches = {
                tuple(node["bounds"][axis] for axis in ("x", "y", "width", "height")): node["bounds"]
                for node in nodes if usable_bounds(node.get("bounds"))
                and any(text in label for label in node_labels(node))
            }
            if len(matches) == 1:
                return next(iter(matches.values()))
        return None

    photo = wait_for(fixture, timeout_ms=10000)
    if not photo:
        raise AssertionError("could not identify the seeded image in the Android picker")
    tap_bounds(ui, photo)
    assert_text(ui, "Ready to export", timeout_ms=15000)

    tour.click_text(ui, "Export Photo")
    android_control(ui, ANDROID_DOCUMENT_OWNERS, {"Save"}, ":id/button1")
    ui.action("keyboard.press", {"keys": ["BACK"]})
    assert_text(ui, "Save cancelled", timeout_ms=10000)

    tour.click_text(ui, "Export Photo")
    save = android_control(ui, ANDROID_DOCUMENT_OWNERS, {"Save"}, ":id/button1")
    tap_bounds(ui, save)
    assert_text(ui, "Saved successfully", timeout_ms=15000)


def swipe_ios_sheet(ui):
    title = tap_target(ui, "Bottom Sheet")
    width, height = tour.screen_size(ui)
    # Start above the first row, in the native sheet's grabber area.
    y = int(title["y"]) - 8
    end_y = height - 12
    if not 0 < y <= end_y - 80:
        raise AssertionError(f"no usable iOS sheet swipe from y={y} to y={end_y}")
    ui.action("pointer.swipe", {
        "x": width // 2, "y": y, "end_x": width // 2, "end_y": end_y,
        "duration_ms": 350,
    })


def check_sheet_veto(ui, platform):
    assert_text(ui, "Sheet dismissals: 0")
    tour.click_text(ui, "Show Bottom Sheet")
    assert_text(ui, "Allow swipe to hide: on")
    if platform == "ios":
        time.sleep(0.8)
    click_node(ui, "Allow swipe to hide: on")
    assert_text(ui, "Allow swipe to hide: off")
    if platform == "ios":
        swipe_ios_sheet(ui)
    else:
        drag_from_text(ui, "Allow swipe to hide: off", dy=520)
    time.sleep(0.6)  # Let the native dismissal or snap-back animation finish.
    assert_text(ui, "Allow swipe to hide: off")
    click_node(ui, "Allow swipe to hide: off")
    assert_text(ui, "Allow swipe to hide: on")
    if platform == "ios":
        swipe_ios_sheet(ui)
    else:
        tour.click_text(ui, "Close")
    assert_absent(ui, "Allow swipe to hide")
    assert_text(ui, "Sheet dismissals: 1")


def check_time_24h(ui, platform):
    readout = "24-hour state: 19:20"
    if platform != "ios":
        assert_text_scroll(ui, readout)
        return
    # Scroll beside the UIDatePicker wheels so the gesture leaves 19:20 intact.
    width, height = tour.screen_size(ui)
    for _ in range(4):
        if wait_for(lambda: text_matches(ui, readout), timeout_ms=800):
            return
        ui.action("pointer.swipe", {
            "x": width - 10, "y": int(height * 0.8),
            "end_x": width - 10, "end_y": int(height * 0.48), "duration_ms": 450,
        })
    assert_text(ui, readout)


def check_webview(ui, platform):
    assert_text(ui, "Nativra WebView")
    click_node(ui, "Load second HTML page")
    assert_text(ui, "Nativra Second Page", timeout_ms=10000)
    if platform != "ios":
        assert_text(ui, "Second deterministic page", timeout_ms=10000)
    tour.click_text(ui, "Evaluate JavaScript title")
    assert_text(ui, "JS:")
    assert_text(ui, "Nativra Second Page · Second deterministic page")
    tour.click_text(ui, "Set and read cookie")
    assert_text(ui, "nativra=1")
    tour.click_text(ui, "Clear cookies")
    assert_text(ui, "Cookies cleared")
    tour.click_text(ui, "Load invalid URL")
    assert_text(ui, "errors 1")


FLOWS = [
    ("buttons", "Adaptive Buttons", lambda ui, p: (
        assert_text(ui, "Clicked 0 times"),
        tour.click_text(ui, "Clicked 0 times"),
        assert_text(ui, "Clicked 1 times"),
    )),
    ("clickable", "Adaptive Clickable", lambda ui, p: (
        tap_until(ui, "Tap me", "Clicks: 1"),
        click_node(ui, "Tap me", hold_ms=800),
        assert_text(ui, "Long: 1"),
        assert_text(ui, "Double: 0"),
        assert_double_tap(ui, p),
    )),
    ("switch", "Adaptive Switch", lambda ui, p: (
        assert_text(ui, "Wi-Fi: off"),
        click_switch(ui),
        assert_text(ui, "Wi-Fi: on"),
    )),
    ("slider", "Adaptive Slider", lambda ui, p: (
        (lambda before: (
            drag_slider(ui, "Brightness"),
            (lambda after: (_ for _ in ()).throw(AssertionError("slider did not move"))
             if after == before else None)(text_value(ui, "Brightness")),
        ))(text_value(ui, "Brightness")),
    )),
    ("dropdown", "Adaptive Drop Down", lambda ui, p: (
        (tour.click_text(ui, "More options"), assert_text(ui, "Duplicate"),
         tour.click_text(ui, "Duplicate"), assert_text(ui, "Duplicated!")) if p == "ios"
        else (tour.click_text(ui, "Simple drop down menu"), assert_text(ui, "Copy"),
              tour.click_text(ui, "Copy"), assert_text(ui, "Copied!")),
    )),
    ("alert-cancel", "Adaptive Alert Dialog", lambda ui, p: (
        tour.click_text(ui, "Show Alert Dialog"),
        assert_text(ui, "This is a native alert dialog from Nativra"),
        click_modal_action(ui, p, "Cancel", absent_text="This is a native alert dialog from Nativra"),
        assert_text(ui, "Alert dismissed"),
    )),
    ("alert-text-field", "Adaptive Alert Dialog", lambda ui, p: (
        click_text_scroll(ui, "Show Text Field Dialog"),
        (assert_text(ui, "Enter Name") if p == "ios" else assert_text(ui, "Confirm")),
        (click_modal_action(ui, p, "Cancel", absent_text="Enter Name") if p == "ios" else tour.click_text(ui, "Confirm")),
    )),
    ("alert-confirm", "Adaptive Alert Dialog", lambda ui, p: (
        tour.click_text(ui, "Show Alert Dialog"),
        assert_text(ui, "This is a native alert dialog from Nativra"),
        click_modal_action(ui, p, "Ok", absent_text="This is a native alert dialog from Nativra"),
        assert_text(ui, "Alert confirmed"),
    )),
    ("alert-progress", "Adaptive Alert Dialog", lambda ui, p: (
        click_text_scroll(ui, "Show Progress Dialog"),
        assert_text(ui, "Please wait"),
        click_modal_action(ui, p, "Close", absent_text="Please wait"),
        assert_text(ui, "Progress dialog dismissed"),
    )),
    ("date-bounds", "Adaptive Date Picker", lambda ui, p: (
        assert_text(ui, "Range: Any date"),
        click_text_scroll(ui, "From today"),
        assert_text(ui, "Range: From today"),
    )),
    ("scaffold-tab", "Adaptive Scaffold", lambda ui, p: (
        tour.click_text(ui, "Favorites"),
        wait_text_count(ui, "Favorites", 2),
        assert_text(ui, "This demonstrates AdaptiveScaffold"),
    )),
    ("action-sheet", "Adaptive Alert Dialog", lambda ui, p: (
        click_text_scroll(ui, "Show ActionSheet"),
        assert_text(ui, "This is a native alert dialog from Nativra") if p == "ios" else assert_text(ui, "Confirm"),
        _ios_action_sheet(ui) if p == "ios" else
        (assert_text(ui, "Confirm"), tour.click_text(ui, "Confirm")),
    )),
    ("permission-camera", "Permissions", check_camera_permission),
    ("file-saver", "File Saver", check_file_saver),
    ("camera", "Camera Picker", lambda ui, p: (
        tour.click_text(ui, "Open Camera"),
        (allow_android_permission_dialog(ui, timeout_ms=4000)
         if tour.soft_find(ui, {"text_contains": "take pictures"}, timeout_ms=8000).get("satisfied") else None),
        tour.find(ui, {"label_contains": "Shutter"}, timeout_ms=12000),
        ui.action("element.click", {"selector": {"label_contains": "Shutter"}, "index": 0}),
        tour.find(ui, {"label": "Done"}, timeout_ms=10000),
        ui.action("element.click", {"selector": {"label": "Done"}, "index": 0}),
        assert_text(ui, "Name:", timeout_ms=20000),
    )),
    ("image-picker", "Image Picker", lambda ui, p: pick_image(ui, p, CURRENT_DEVICE)),
    ("share-sheet", "Content Sharing", check_share_sheet),
    ("file-picker", "File Picker", lambda ui, p: (
        tour.click_text(ui, "Pick Files"),
        tour.find(ui, {"text_contains": "nativra-fixture.txt"}, timeout_ms=10000),
        ui.action("element.click", {"selector": {"text": "nativra-fixture.txt"}, "index": 0}),
        assert_text(ui, "nativra-fixture.txt", timeout_ms=8000),
    )),
    ("time-24h", "Adaptive Time Picker", check_time_24h),
    ("permissions-bulk-deny", "Permissions", lambda ui, p: (
        tour.click_text(ui, "Request permissions"),
        deny_permission_dialogs(ui, p),
        assert_text(ui, "All permissions granted: false"),
    )),
    ("sheet-veto", "Adaptive Bottom Sheet", check_sheet_veto),
    ("date-display", "Adaptive Date Picker", lambda ui, p: (
        (lambda: None)(),
        (_ for _ in ()).throw(BlockedFlow(
            "iOS date display toggle produces no observable state change"))
        if p == "ios"
        else (assert_text(ui, "Inline display: Picker"),
              tour.click_text(ui, "Inline display: Picker"),
              assert_text(ui, "Inline display: Input", timeout_ms=8000)),
    )),
    ("webview-js", "Web View", lambda ui, p: (
        assert_text(ui, "JavaScript: on"),
        tour.click_text(ui, "JavaScript: on"),
        assert_text(ui, "JavaScript: off"),
        tour.click_text(ui, "Evaluate JavaScript title"),
        assert_text(ui, "JS:"),
        (lambda value: (_ for _ in ()).throw(AssertionError("JS result leaked the title"))
         if "Nativra WebView Demo" in value else None)(text_value(ui, "JS:")),
        tour.click_text(ui, "JavaScript: off"),
        assert_text(ui, "JavaScript: on", timeout_ms=6000),
        time.sleep(0.5),
        tour.click_text(ui, "Evaluate JavaScript title"),
        (lambda value: None if "Nativra WebView Demo" in value
         else (_ for _ in ()).throw(AssertionError(f"JS on did not return the title: {value!r}")))(
            (assert_text(ui, "JS:"), text_value(ui, "JS:"))[1]
        ),
    )),
    ("sheet", "Adaptive Bottom Sheet", lambda ui, p: (
        tour.click_text(ui, "Show Bottom Sheet"),
        assert_text(ui, "Bottom Sheet"),
        click_modal_action(ui, p, "Close", absent_text="Allow swipe to hide"),
        assert_text(ui, "Sheet dismissals: 1"),
    )),
    ("topbar", "Adaptive Top Bar", lambda ui, p: (
        tour.click_text(ui, "Share"),
        assert_text(ui, "Last action: Share tapped"),
        (tour.click_text(ui, "Add"), assert_text(ui, "Last action: Add tapped")) if p == "ios" else None,
    )),
    ("toolbar", "Adaptive Toolbar", lambda ui, p: (
        tour.click_text(ui, "Share"),
        assert_text(ui, "Share tapped"),
    )),
    ("navbar", "Adaptive Navigation Bar", lambda ui, p: (
        tour.click_text(ui, "Profile"),
        assert_text(ui, "Profile"),
    )),
    ("icons-category", "Cupertino Icons", lambda ui, p: (
        assert_text(ui, "1322 icons"),
        tour.click_text(ui, "Arrows"),
        assert_absent(ui, "1322 icons"),
        assert_text(ui, "icons"),
    )),
    ("nav-restore", "Geo Maths", lambda ui, p: nav_restore(ui, p)),
    ("geo-math", "Geo Maths", lambda ui, p: (
        assert_text(ui, "111.19"),
        assert_text(ui, "Foreground Location Tracking"),
    )),
    ("limitations", "Known Limitations", lambda ui, p: (
        assert_text(ui, "Buttons have no size or selected state"),
        assert_absent(ui, "Expandable FAB is internal", timeout_ms=2000),
        assert_absent(ui, "No determinate circular progress", timeout_ms=2000),
    )),
    ("liquidglass", "Liquid Glass", lambda ui, p: (
        (find_any(ui, "LiquidGlassButton") if p == "ios" else assert_text(ui, "Liquid Glass is iOS 26 only")),
        (click_text_scroll(ui, "Glass click 0"), assert_text(ui, "Glass click 1")) if p == "ios" else None,
    )),
    ("webview", "Web View", check_webview),
]

PLATFORM_ONLY = {
    "permission-camera": "android",
    "file-saver": "android",
    "alert-text-field": "ios",
    "action-sheet": "ios",
    "camera": "android",
    "file-picker": "android",
    "date-display": "android",
}

FLOW_GROUPS = {
    "controls": ("buttons", "clickable", "switch", "slider", "dropdown",
                 "date-bounds", "time-24h", "date-display"),
    "dialogs": ("alert-cancel", "alert-text-field", "alert-confirm", "alert-progress",
                "action-sheet", "sheet-veto", "sheet"),
    "system": ("permission-camera", "file-saver", "camera", "image-picker", "share-sheet",
               "file-picker", "permissions-bulk-deny"),
    "navigation": ("scaffold-tab", "topbar", "toolbar", "navbar", "icons-category",
                   "nav-restore", "geo-math", "limitations", "liquidglass"),
    "webview": ("webview-js", "webview"),
}


def select_flows(group, requested, resume_from):
    ids = [flow[0] for flow in FLOWS]
    requested_ids = [item.strip() for item in requested.split(",")] if requested is not None else []
    if requested_ids and (unknown := set(requested_ids) - set(ids)):
        raise ValueError(f"unknown flow IDs: {', '.join(repr(item) for item in sorted(unknown))}")
    allowed = set(FLOW_GROUPS[group] if group else ids)
    if outside := set(requested_ids) - allowed:
        raise ValueError(f"flow IDs outside the {group!r} group: {', '.join(sorted(outside))}")
    selected_ids = set(requested_ids) if requested_ids else allowed
    selected = [flow_id for flow_id in ids if flow_id in selected_ids]
    if resume_from is not None:
        if resume_from not in selected:
            raise ValueError(f"resume flow {resume_from!r} is outside the selected flows")
        selected = selected[selected.index(resume_from):]
    return selected


def start_flow(ui, platform, flow_id, no_restart):
    # Clearing the disposable Showcase app restores permission prompt flags, including
    # user-fixed denial. The shared-storage fixtures are outside the app sandbox.
    reset_permissions = platform == "android" and flow_id in ("permission-camera", "permissions-bulk-deny")
    if reset_permissions:
        ui.action("app.reset", {"id": tour.APP_ID})
    if no_restart and not reset_permissions:
        tour.ensure_home(ui, platform=platform)
        return
    tour.restart_to_home(ui)


def save_result(result, args, device):
    out = tour.output_path(args.output_root, args.platform, f"functional-{device}.json")
    out.parent.mkdir(parents=True, exist_ok=True)
    if out.exists() and not args.no_merge and result.get("session"):
        previous = json.loads(out.read_text(encoding="utf-8"))
        if (previous.get("device"), previous.get("session")) == (device, result["session"]):
            merged = {item["id"]: item for item in previous.get("flows", [])}
            merged.update({item["id"]: item for item in result["flows"]})
            result["flows"] = [merged[flow_id] for flow_id, _, _ in FLOWS if flow_id in merged]
    result["summary"] = {
        status: sum(item["status"] == status for item in result["flows"])
        for status in ("passed", "failed", "blocked", "not-applicable")
    }
    result["updated_at"] = datetime.now(timezone.utc).isoformat()
    with tempfile.NamedTemporaryFile(
        dir=out.parent, prefix=f".{out.name}.", suffix=".tmp", mode="w", encoding="utf-8", delete=False,
    ) as stream:
        temporary = Path(stream.name)
        try:
            json.dump(result, stream, indent=2)
            stream.write("\n")
            stream.close()
            temporary.replace(out)
        finally:
            temporary.unlink(missing_ok=True)
    return out


def screenshot(ui):
    try:
        result = ui.screenshot(wait_stable_ms=200)
        return result["png"] if isinstance(result, dict) else result
    except Exception as error:
        check_session_error(error)
    try:
        return ui.screenshot()
    except Exception as error:
        check_session_error(error)
        raise


def save_screenshot(args, device, flow_id, phase, ui):
    path = tour.output_path(args.output_root, args.platform, "functional", flow_id, f"{device}-{phase}.png")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(screenshot(ui))
    return path.as_posix()


def run_flow(ui, args, device, flow, *, recover=False):
    flow_id, screen, action = flow
    entry = {"id": flow_id, "screen": screen, "status": "failed", "before": None, "after": None}
    if flow_id in PLATFORM_ONLY and PLATFORM_ONLY[flow_id] != args.platform:
        entry["status"] = "not-applicable"
        entry["reason"] = f"flow drives {PLATFORM_ONLY[flow_id]}-only UI"
        return entry
    try:
        start_flow(ui, args.platform, flow_id, args.no_restart and not recover)
        tour.open_screen(ui, screen, use_search=args.platform == "android")
        entry["before"] = save_screenshot(args, device, flow_id, "before", ui)
        action(ui, args.platform)
        entry["after"] = save_screenshot(args, device, flow_id, "after", ui)
        entry["status"] = "passed"
    except Exception as error:
        entry["error"] = repr(error)
        if isinstance(error, BlockedFlow):
            entry["status"] = "blocked"
            entry["reason"] = str(error)
        else:
            entry["error_payload"] = getattr(error, "payload", None)
        try:
            entry["after"] = save_screenshot(args, device, flow_id, "failed-after", ui)
        except Exception:
            pass
    return entry


def run_flows(ui, args, device, selected):
    identity = ui.identify()
    if identity.get("target") != args.platform or not identity.get("id"):
        raise ValueError("connection identity does not match the requested platform/session")
    result = {
        "captured_at": datetime.now(timezone.utc).isoformat(),
        "target": identity["target"],
        "session": identity["id"],
        "device": device,
        "platform": args.platform,
        "flows": [],
    }
    unsuccessful = False
    recover = False
    for flow in FLOWS:
        flow_id = flow[0]
        if flow_id not in selected:
            continue
        try:
            entry = run_flow(ui, args, device, flow, recover=recover)
        except SessionInterrupted as error:
            result["interruption"] = {"resume_from": flow_id, "error": str(error)}
            path = save_result(result, args, device)
            print(f"Session interrupted during {flow_id}. Checkpoint {path}", file=sys.stderr)
            print(f"Continue with --resume-from {flow_id} using a fresh session.", file=sys.stderr)
            return 2
        result["flows"].append(entry)
        failed = entry["status"] in ("failed", "blocked")
        unsuccessful |= failed
        if entry["status"] != "not-applicable":
            recover = args.platform == "ios" and failed
        print(f"{entry['status']}: {flow_id} {entry.get('error', '')}", flush=True)
        save_result(result, args, device)

    print(json.dumps(result["summary"]))
    return int(unsuccessful)


def run_session(ui, args, device, selected):
    original_action = ui.action

    def resilient_action(command, params=None, request_id=None, **kwargs):
        rid = request_id or uuid.uuid4().hex
        try:
            try:
                return original_action(command, params, request_id=rid, **kwargs)
            except Exception as error:
                if "response was lost" in str(error).lower():
                    return ui.recover_action(rid)
                raise
        except Exception as error:
            check_session_error(error)
            raise

    ui.action = resilient_action
    try:
        return run_flows(ui, args, device, selected)
    finally:
        ui.action = original_action


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client-dir", type=Path)
    parser.add_argument("--connection", type=Path)
    parser.add_argument("--token-file", type=Path)
    parser.add_argument("--access-file", type=Path, help="Private access file if required by the session")
    parser.add_argument("--platform", choices=("android", "ios"))
    parser.add_argument("--output-root", type=Path, default=Path("screenshots"))
    parser.add_argument("--device", type=tour.device_identifier)
    parser.add_argument("--flows", "--only", metavar="CSV", help="Run the named flows in suite order")
    parser.add_argument("--group", choices=FLOW_GROUPS, help="Run a named subset of the suite")
    parser.add_argument("--resume-from", metavar="FLOW", help="Start at this flow, inclusive, within the selection")
    parser.add_argument("--list-groups", action="store_true", help="List group membership and exit")
    parser.add_argument("--no-merge", action="store_true", help="Replace previous results from this session")
    parser.add_argument("--no-restart", action="store_true",
                        help="Navigate home when a flow does not require repeatable app setup")
    args = parser.parse_args()
    if args.list_groups:
        for group in FLOW_GROUPS:
            print(f"{group}: {', '.join(select_flows(group, None, None))}")
        return
    missing = [flag for flag in ("client-dir", "connection", "token-file", "platform")
               if getattr(args, flag.replace("-", "_")) is None]
    if missing:
        parser.error("required unless --list-groups is supplied: " + ", ".join("--" + flag for flag in missing))
    try:
        selected = select_flows(args.group, args.flows, args.resume_from)
    except ValueError as error:
        parser.error(str(error))

    device = args.device or ("api35-phone" if args.platform == "android" else "iphone-simulator")
    global CURRENT_DEVICE
    CURRENT_DEVICE = device
    LiveUI = tour.load_client(args.client_dir)
    with LiveUI.open(args.connection, args.token_file, args.access_file) as ui:
        raise SystemExit(run_session(ui, args, device, selected))


if __name__ == "__main__":
    main()

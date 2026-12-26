"""Offline checks for migrated routes and evidence handling."""

import argparse
from contextlib import redirect_stderr
from io import StringIO
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, call, patch

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT / "automation"))

import desktop as desktop_automation
import functional
import tour
from functional import BlockedFlow, check_share_sheet, dismiss_modal, save_result
from record_functional import validate_device
from tour import _entry_node, find


class ShowcaseContractTest(unittest.TestCase):
    def test_manifest_has_active_app_entry_point(self):
        manifest = json.loads((ROOT / "coverage.json").read_text())
        app = manifest["app"]
        self.assertEqual("io.github.nativra.sample", app["androidApplicationId"])
        self.assertEqual(app["androidApplicationId"], app["iosBundleId"])
        self.assertTrue((ROOT.parent / app["entryPoint"]).is_file())

    def test_home_lookup_matches_only_the_title(self):
        ui = Mock()
        bounds = {"x": 0, "y": 0, "height": 80, "width": 280}
        expected = {"label": "Liquid Glass, iOS 26 demo", "role": "button", "bounds": bounds}
        ui.action.return_value = {"result": {"nodes": [
            {"label": "Adaptive Slider, Slider with Liquid Glass", "role": "button", "bounds": bounds},
            {"label": "Liquid Glass", "role": "button", "visible": False, "bounds": bounds},
            expected,
        ]}}
        self.assertEqual(expected, _entry_node(ui, "Liquid Glass"))

    def test_home_lookup_matches_reversed_ios_card_segments(self):
        ui = Mock()
        bounds = {"x": 0, "y": 400, "height": 80, "width": 280}
        reversed_slider = {
            "label": "Sliders with Liquid Glass on iOS 26+ and Material3 Slider on other platforms, Navigate, Adaptive Slider",
            "role": "button",
            "bounds": bounds,
        }
        ui.action.return_value = {"result": {"nodes": [reversed_slider]}}
        self.assertEqual(reversed_slider, _entry_node(ui, "Adaptive Slider"))
        self.assertIsNone(_entry_node(ui, "Liquid Glass"))

    def test_required_wait_fails_on_unsatisfied_sdk_response(self):
        ui = Mock()
        ui.action.return_value = {"result": {"satisfied": False, "nodes": []}}
        with self.assertRaisesRegex(RuntimeError, "did not become present"):
            find(ui, {"text": "Expected readout"})

    def test_popover_dismissal_requires_bounds_for_an_outside_tap(self):
        ui = Mock()
        ui.capabilities.return_value = {"screen": {"width": 800, "height": 1000}}
        ui.action.return_value = {"result": {"present": True, "type": "popover", "bounds": None}}
        with self.assertRaisesRegex(BlockedFlow, "no usable bounds"):
            dismiss_modal(ui)
        ui.action.assert_called_once_with("alert.present")

    def test_device_is_validated_before_either_runner_loads_ui(self):
        for main in (tour.main, functional.main):
            for device in ("", ".", "..", "nested/name", r"nested\name", "bad name", "bogusé"):
                with self.subTest(runner=main.__module__, device=device), patch.object(
                    sys, "argv", [
                        main.__module__, "--client-dir", "client", "--connection", "connection",
                        "--token-file", "token", "--platform", "ios", "--device", device,
                    ]
                ), patch.object(tour, "load_client") as load, redirect_stderr(StringIO()) as stderr:
                    with self.assertRaises(SystemExit) as error:
                        main()
                    self.assertEqual(2, error.exception.code)
                    self.assertIn("single filename-safe identifier", stderr.getvalue())
                    load.assert_not_called()
        self.assertEqual("iPad_OS-26.1", tour.device_identifier("iPad_OS-26.1"))

    def test_output_containment_blocks_escaped_directories_and_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "evidence"
            root.mkdir()
            outside = Path(temp) / "outside"
            outside.mkdir()
            (root / "ios").symlink_to(outside, target_is_directory=True)
            with self.assertRaisesRegex(ValueError, "escapes --output-root"):
                tour.output_path(root, "ios", "share", "ipad.png")
            (root / "android").mkdir()
            report = root / "android/functional-phone.json"
            external_report = outside / "report.json"
            external_report.write_text("existing report")
            report.symlink_to(external_report)
            args = argparse.Namespace(output_root=root, platform="android", no_merge=True)
            with self.assertRaisesRegex(ValueError, "escapes --output-root"):
                save_result({"flows": []}, args, "phone")
            self.assertEqual("existing report", external_report.read_text())
            self.assertEqual(root / "android/phone.png", tour.output_path(root, "android", "phone.png"))

    def test_ios_share_requires_native_modal_even_when_the_editable_text_is_visible(self):
        ui = Mock()
        ui.action.return_value = {"result": {"present": False}}
        with patch.object(functional, "click_text_scroll"), patch.object(functional, "assert_absent"), patch.object(
            functional, "assert_text_scroll"
        ) as result, patch.object(functional.time, "monotonic", side_effect=[0, 0, 13]):
            with self.assertRaisesRegex(AssertionError, "share surface did not appear"):
                check_share_sheet(ui, "ios")
        self.assertEqual([call("alert.present"), call("alert.present"), call("tree.snapshot", {
            "scope": "all", "include_hidden": False, "limit": 1200,
        })], ui.action.call_args_list)
        result.assert_not_called()

    def test_ios_share_detects_a_remote_window_even_with_a_front_system_overlay(self):
        ui = Mock()
        window = {"id": "share", "owner_app": "com.apple.ShareSheet", "type": "system_ui", "active": False}
        ui.action.side_effect = [
            {"result": {"present": False}},
            {"result": {"windows": [window, {"id": "front", "active": True}], "nodes": [
                {"label": "Copy", "role": "button", "window_id": "share"},
            ]}},
        ]
        surface = functional.ios_share_surface(ui)
        self.assertEqual("share", surface["window_id"])
        self.assertEqual("Copy", surface["buttons"][0]["label"])
        self.assertTrue(surface["from_window"])
        ui.action.assert_called_with("tree.snapshot", {"scope": "all", "include_hidden": False, "limit": 1200})

    def test_ios_share_correlates_nested_modal_controls_with_their_overlay(self):
        ui = Mock()
        window = {"id": "ios:overlay:0.2", "type": "sheet", "presenting_window_id": "ios:win:0"}
        nodes = [
            {"id": "0.2.1", "window_id": "ios:win:0", "label": "Copy", "role": "button"},
            {"id": "0.2.2", "window_id": "ios:win:0", "label": "Save to Files", "role": "button"},
            {"id": "0.3", "window_id": "ios:win:0", "label": "Close", "role": "button"},
        ]
        ui.action.side_effect = [
            {"result": {"present": False}}, {"result": {"windows": [window], "nodes": nodes}},
            {"result": {"present": False}}, {"result": {"windows": [window], "nodes": nodes[1:]}},
        ]
        self.assertEqual(["Copy", "Save to Files"], [
            button["label"] for button in functional.ios_share_surface(ui)["buttons"]
        ])
        self.assertIsNone(functional.ios_share_surface(ui))

    def test_ios_double_tap_retries_with_a_shorter_timed_touch_sequence(self):
        ui = Mock()
        ui.action.side_effect = [
            {"result": {"method": method}}
            for method in ("xctest_double_tap", "axe_serve_double_tap", "axe_serve_double_tap")
        ]
        bounds = {"x": 10, "y": 20, "width": 100, "height": 40}
        with patch.object(functional, "tap_target", return_value=bounds), patch.object(
            functional, "wait_for", side_effect=lambda observe, timeout_ms: observe()
        ), patch.object(functional, "text_matches", side_effect=[
            [{"label": "Clicks: 2 · Long: 1 · Double: 0"}],
            [{"label": "Clicks: 4 · Long: 1 · Double: 0"}],
            [{"label": "Clicks: 4 · Long: 1 · Double: 1"}],
        ]):
            functional.assert_double_tap(ui, "ios")
        self.assertEqual([
            call("pointer.double_tap", {"x": 60, "y": 40}),
            call("pointer.double_tap", {"x": 60, "y": 40, "hold_ms": 40, "interval_ms": 100}),
            call("pointer.double_tap", {"x": 60, "y": 40, "hold_ms": 25, "interval_ms": 50}),
        ], ui.action.call_args_list)

    def test_ios_double_tap_failure_reports_backend_and_counter(self):
        ui = Mock()
        ui.action.return_value = {"result": {"method": "axe_serve_double_tap"}}
        bounds = {"x": 10, "y": 20, "width": 100, "height": 40}
        with patch.object(functional, "tap_target", return_value=bounds), patch.object(
            functional, "wait_for", return_value=False
        ), patch.object(functional, "text_value", return_value="Clicks: 6 · Long: 1 · Double: 0"):
            with self.assertRaisesRegex(AssertionError, "Double: 0.*axe_serve_double_tap"):
                functional.assert_double_tap(ui, "ios")

    def test_ios_double_tap_fails_on_overcount_without_retrying(self):
        ui = Mock()
        ui.action.return_value = {"result": {"method": "xctest_double_tap"}}
        bounds = {"x": 10, "y": 20, "width": 100, "height": 40}
        state = "Clicks: 0 · Long: 1 · Double: 10"
        with patch.object(functional, "tap_target", return_value=bounds), patch.object(
            functional, "wait_for", side_effect=lambda observe, timeout_ms: observe()
        ), patch.object(functional, "text_matches", return_value=[{"label": state}]), patch.object(
            functional, "text_value", return_value=state
        ):
            with self.assertRaisesRegex(AssertionError, "Double: 10.*xctest_double_tap"):
                functional.assert_double_tap(ui, "ios")
        ui.action.assert_called_once_with("pointer.double_tap", {"x": 60, "y": 40})

    def test_ios_back_verifies_home_and_restarts_if_a_modal_blocks_it(self):
        ui = Mock()
        with patch.object(tour, "home_visible", return_value=False), patch.object(
            tour, "click_text"
        ) as click, patch.object(tour, "find", side_effect=RuntimeError("Home is covered")), patch.object(
            tour, "restart_to_home"
        ) as restart:
            tour.ensure_home(ui, platform="ios")
        click.assert_called_once_with(ui, "Back")
        restart.assert_called_once_with(ui)

    def test_restart_to_home_uses_nonwaiting_restart_after_driver_timeout(self):
        ui = Mock()
        ui.action.side_effect = [RuntimeError("driver not ready"), {}]
        with patch.object(tour, "home_visible", return_value=False), patch.object(
            tour, "find"
        ) as find_home, patch.object(tour.time, "sleep"):
            tour.restart_to_home(ui)
        self.assertEqual([
            call("app.restart", {"id": tour.APP_ID, "wait_ready": True, "timeout_ms": 20000}),
            call("app.restart", {"id": tour.APP_ID, "wait_ready": False}),
        ], ui.action.call_args_list)
        find_home.assert_called_once_with(ui, {"text_contains": "component screens"}, timeout_ms=15000)

    def test_ios_home_scrolls_to_time_picker_without_focusing_search(self):
        ui = Mock()
        bounds = {"x": 10, "y": 320, "width": 350, "height": 52}
        card = {"name": "Adaptive Time Picker, Navigate", "role": "button", "bounds": bounds}
        dest = [
            {"visible": True, "label": "Back", "bounds": {"x": 16, "y": 54, "width": 60, "height": 44}},
            {"visible": True, "label": "Adaptive Time Picker", "bounds": {"x": 120, "y": 54, "width": 160, "height": 44}},
        ]
        ui.action.side_effect = [
            {"result": {"nodes": [{**card, "occluded": True}]}}, {},
            {"result": {"nodes": [card]}}, {},
            {"result": {"satisfied": True}},
            {"result": {"nodes": dest}},
        ]
        with patch.object(tour, "screen_size", return_value=(400, 800)), patch.object(
            tour, "scroll_to_top"
        ), patch.object(tour.time, "sleep"):
            tour._open_screen_once(ui, "Adaptive Time Picker", use_search=False)
        self.assertEqual([
            "tree.snapshot", "pointer.swipe", "tree.snapshot", "pointer.click", "element.wait", "tree.snapshot",
        ], [request.args[0] for request in ui.action.call_args_list])

    def test_ios_recovers_after_failed_share_even_with_no_restart_and_a_skipped_flow(self):
        ui = Mock()
        ui.identify.return_value = {"id": "session", "target": "ios"}
        args = argparse.Namespace(platform="ios", no_restart=True)
        with tempfile.TemporaryDirectory() as temp, patch.object(functional, "run_flow", side_effect=[
            {"id": "share-sheet", "status": "failed"}, {"id": "file-picker", "status": "not-applicable"},
            {"id": "time-24h", "status": "passed"},
        ]) as run, patch("builtins.print"):
            args.output_root = Path(temp)
            args.no_merge = False
            self.assertEqual(1, functional.run_flows(ui, args, "iphone-simulator", [
                "share-sheet", "file-picker", "time-24h",
            ]))
        self.assertEqual([False, True, True], [request.kwargs["recover"] for request in run.call_args_list])
        with patch.object(functional, "start_flow") as start, patch.object(tour, "open_screen"), patch.object(
            functional, "save_screenshot"
        ):
            functional.run_flow(ui, args, "iphone-simulator", ("time-24h", "Time", Mock()), recover=True)
        start.assert_called_once_with(ui, "ios", "time-24h", False)

    def test_ios_time_readout_scrolls_beside_the_picker(self):
        ui = Mock()
        with patch.object(tour, "screen_size", return_value=(400, 800)), patch.object(
            functional, "wait_for", side_effect=lambda observe, timeout_ms: observe()
        ), patch.object(functional, "text_matches", side_effect=[[], [{"label": "24-hour state: 19:20"}]]) as match:
            functional.check_time_24h(ui, "ios")
        ui.action.assert_called_once_with("pointer.swipe", {
            "x": 390, "y": 640, "end_x": 390, "end_y": 384, "duration_ms": 450,
        })
        self.assertEqual([call(ui, "24-hour state: 19:20")] * 2, match.call_args_list)

    def test_ios_sheet_repeats_the_same_swipe_after_turning_the_veto_off(self):
        ui = Mock()
        bounds = {"x": 18, "y": 430, "width": 100, "height": 20}
        timeline = Mock()
        with patch.object(functional, "tap_target", return_value=bounds), patch.object(
            tour, "screen_size", return_value=(400, 800)
        ), patch.object(tour, "click_text", timeline.click), patch.object(
            functional, "click_node", timeline.tap
        ), patch.object(functional, "assert_text", timeline.visible), patch.object(
            functional, "assert_absent", timeline.absent
        ), patch.object(functional.time, "sleep"):
            timeline.attach_mock(ui.action, "action")
            functional.check_sheet_veto(ui, "ios")
        swipe = call.action("pointer.swipe", {"x": 200, "y": 422, "end_x": 200, "end_y": 788, "duration_ms": 350})
        self.assertEqual([
            call.visible(ui, "Sheet dismissals: 0"),
            call.click(ui, "Show Bottom Sheet"),
            call.visible(ui, "Allow swipe to hide: on"),
            call.tap(ui, "Allow swipe to hide: on"),
            call.visible(ui, "Allow swipe to hide: off"),
            swipe,
            call.visible(ui, "Allow swipe to hide: off"),
            call.tap(ui, "Allow swipe to hide: off"),
            call.visible(ui, "Allow swipe to hide: on"),
            swipe,
            call.absent(ui, "Allow swipe to hide"),
            call.visible(ui, "Sheet dismissals: 1"),
        ], timeline.mock_calls)

    def test_ios_webview_checks_the_loaded_heading_and_title_from_webkit(self):
        ui = Mock()
        timeline = Mock()
        with patch.object(functional, "assert_text", timeline.visible), patch.object(
            functional, "click_node", timeline.tap
        ), patch.object(tour, "click_text", timeline.click):
            functional.check_webview(ui, "ios")
        self.assertEqual([
            call.visible(ui, "Nativra WebView"), call.tap(ui, "Load second HTML page"),
            call.visible(ui, "Nativra Second Page", timeout_ms=10000),
            call.click(ui, "Evaluate JavaScript title"), call.visible(ui, "JS:"),
            call.visible(ui, "Nativra Second Page · Second deterministic page"),
            call.click(ui, "Set and read cookie"), call.visible(ui, "nativra=1"),
            call.click(ui, "Clear cookies"), call.visible(ui, "Cookies cleared"),
            call.click(ui, "Load invalid URL"), call.visible(ui, "errors 1"),
        ], timeline.mock_calls)

    def test_ios_share_rejects_stale_dismissal_before_launching(self):
        ui = Mock()
        ui.action.return_value = {"result": {"present": False}}
        with patch.object(functional, "click_text_scroll") as click, patch.object(
            functional, "assert_absent", side_effect=AssertionError("stale result")
        ) as absent:
            with self.assertRaisesRegex(AssertionError, "stale result"):
                check_share_sheet(ui, "ios")
        absent.assert_called_once_with(ui, "Last result: Dismissed", timeout_ms=2000)
        click.assert_not_called()

    def test_ios_share_checks_fresh_result_after_native_popover_disappears(self):
        ui = Mock()
        closed = {"present": False}
        popover = {
            "present": True, "type": "popover", "window_id": "sharing",
            "buttons": [
                {"label": "Save to Files", "bounds": {"x": 10, "y": 900, "width": 90, "height": 30}},
                {"label": "Cancel"},
            ],
            "bounds": {"x": 100, "y": 250, "width": 500, "height": 500},
            "outside_tap_point": {"x": 120, "y": 300},  # Inside: must be ignored.
        }
        ui.action.side_effect = [{"result": item} for item in (closed, popover, {}, closed, closed)]
        with patch.object(functional, "click_text_scroll") as launch, patch.object(functional, "assert_absent") as absent, patch.object(
            functional, "assert_text_scroll"
        ) as result, patch.object(tour, "screen_size", return_value=(800, 1000)), patch.object(functional.time, "sleep"):
            check_share_sheet(ui, "ios")
        launch.assert_called_once_with(ui, "Share Text")
        absent.assert_called_once_with(ui, "Last result: Dismissed", timeout_ms=2000)
        result.assert_called_once_with(ui, "Last result: Dismissed")
        self.assertEqual([
            call("alert.present"), call("alert.present"), call("pointer.click", {"x": 784, "y": 910}),
            call("alert.present"), call("alert.present"),
        ], ui.action.call_args_list)

    def test_ios_share_targets_the_named_close_button_on_a_sheet(self):
        ui = Mock()
        closed = {"present": False}
        sheet = {
            "present": True, "type": "sheet", "owner_app": "com.apple.ShareSheet",
            "buttons": [{"label": "Close"}],
        }
        ui.action.side_effect = [{"result": item} for item in (closed, sheet, {}, closed)]
        with patch.object(functional, "click_text_scroll"), patch.object(functional, "assert_absent"), patch.object(
            functional, "assert_text_scroll"
        ) as result:
            check_share_sheet(ui, "ios")
        self.assertEqual(call("alert.deny", {"label": "Close", "timeout_ms": 3000}), ui.action.call_args_list[2])
        result.assert_called_once_with(ui, "Last result: Dismissed")

    def test_ios_share_swipes_down_from_the_sheet_header_when_there_is_no_close_button(self):
        ui = Mock()
        sheet = {
            "present": True, "from_window": True, "type": "sheet", "window_id": "sharing",
            "bounds": {"x": 0, "y": 350, "width": 400, "height": 450},
            "buttons": [{"label": "Copy"}],
        }
        with patch.object(tour, "screen_size", return_value=(400, 800)), patch.object(
            functional, "ios_share_surface", return_value=None
        ):
            functional.dismiss_ios_share(ui, sheet)
        ui.action.assert_called_once_with("pointer.swipe", {
            "x": 200, "y": 362, "end_x": 200, "end_y": 788, "duration_ms": 350,
        })

    def test_ios_share_has_no_generic_dismiss_fallback_after_outside_taps(self):
        ui = Mock()
        popover = {
            "present": True, "type": "popover", "window_id": "sharing",
            "buttons": [{"label": "Copy"}, {"label": "Cancel"}],
            "bounds": {"x": 100, "y": 250, "width": 500, "height": 500},
        }
        ui.action.side_effect = [
            {"result": {"present": False}}, {"result": popover},
            *[{"result": item} for _ in range(3) for item in ({}, popover)],
        ]
        with patch.object(functional, "click_text_scroll"), patch.object(functional, "assert_absent"), patch.object(
            functional, "assert_text_scroll"
        ) as result, patch.object(tour, "screen_size", return_value=(800, 1000)), patch.object(functional.time, "sleep"):
            with self.assertRaisesRegex(BlockedFlow, "outside taps could not dismiss"):
                check_share_sheet(ui, "ios")
        self.assertEqual(
            ["alert.present", "alert.present"] + ["pointer.click", "alert.present"] * 3,
            [entry.args[0] for entry in ui.action.call_args_list],
        )
        result.assert_not_called()

    def test_recorder_requires_matching_platform_and_window_class(self):
        result = {"platform": "ios", "device": "ipad-simulator"}
        validate_device(result, "ios", tablet=True)
        with self.assertRaisesRegex(SystemExit, "Expected iphone-simulator"):
            validate_device(result, "ios", tablet=False, allow_device=True)
        with self.assertRaisesRegex(SystemExit, "Expected android results"):
            validate_device(result, "android", tablet=True)

    def test_functional_results_are_merged_only_within_one_session(self):
        with tempfile.TemporaryDirectory() as temp:
            args = argparse.Namespace(output_root=Path(temp), platform="android", no_merge=False)
            device = "api35-phone"
            save_result({"session": "one", "device": device, "flows": [
                {"id": "buttons", "status": "passed"},
            ]}, args, device)
            same = {"session": "one", "device": device, "flows": [
                {"id": "switch", "status": "passed"},
            ]}
            save_result(same, args, device)
            self.assertEqual({"buttons", "switch"}, {flow["id"] for flow in same["flows"]})
            new = {"session": "two", "device": device, "flows": [
                {"id": "slider", "status": "passed"},
            ]}
            save_result(new, args, device)
            self.assertEqual(["slider"], [flow["id"] for flow in new["flows"]])

    def test_flow_selection_can_resume_inclusively_within_a_subset(self):
        chosen = functional.select_flows("system", "share-sheet, camera, file-saver", "camera")
        self.assertEqual(["camera", "share-sheet"], chosen)
        with self.assertRaisesRegex(ValueError, "outside the selected"):
            functional.select_flows("system", None, "buttons")
        with self.assertRaisesRegex(ValueError, "outside the 'system' group"):
            functional.select_flows("system", "buttons", None)
        with self.assertRaisesRegex(ValueError, "unknown flow"):
            functional.select_flows(None, "camera,", None)

    def test_session_disconnect_escapes_soft_lookup_and_checkpoints_completed_flows(self):
        ui = Mock()
        ui.identify.return_value = {"id": "session", "target": "ios"}
        error = RuntimeError("HTTP 530")
        error.status = 530
        ui.action.side_effect = error

        def perform(live, args, device, flow, *, recover=False):
            if flow[0] == "buttons":
                return {"id": "buttons", "status": "passed"}
            tour.soft_find(live, {"label": "Tap me"})
            self.fail("a lost session must escape soft lookup")

        with tempfile.TemporaryDirectory() as temp, patch.object(
            functional, "run_flow", side_effect=perform
        ) as executed, redirect_stderr(StringIO()), patch("builtins.print"):
            args = argparse.Namespace(output_root=Path(temp), platform="ios", no_merge=False)
            status = functional.run_session(ui, args, "iphone-simulator", ["buttons", "clickable", "switch"])
            self.assertEqual(2, status)
            self.assertEqual(2, executed.call_count)
            checkpoint = json.loads((Path(temp) / "ios/functional-iphone-simulator.json").read_text())
            self.assertEqual([{"id": "buttons", "status": "passed"}], checkpoint["flows"])
            self.assertEqual("clickable", checkpoint["interruption"]["resume_from"])

    def test_desktop_verified_tests_accepts_kmp_target_suffix(self):
        with tempfile.TemporaryDirectory() as temp:
            report = Path(temp) / f"TEST-{desktop_automation.TEST_CLASS}.xml"
            cls = desktop_automation.TEST_CLASS
            report.write_text(
                f'<testsuite name="{cls}" tests="2" failures="0" errors="0" skipped="0">'
                f'<testcase classname="{cls}" name="homeSearchOpensKnownLimitations[desktop]" time="0.1"/>'
                f'<testcase classname="{cls}" name="progressDialogExposesIndeterminateProgressAndDismissal[desktop]" time="0.1"/>'
                '</testsuite>'
            )
            self.assertEqual(
                ["homeSearchOpensKnownLimitations", "progressDialogExposesIndeterminateProgressAndDismissal"],
                desktop_automation.verified_tests(report, None),
            )

    def test_tour_wait_destination_arrived_rejects_home_markers_and_requires_back_or_title(self):
        home_nodes = [
            {"visible": True, "label": "33 component screens", "bounds": {"x": 16, "y": 180, "width": 200, "height": 20}},
            {"visible": True, "label": "Reset state", "bounds": {"x": 280, "y": 180, "width": 80, "height": 20}},
        ]
        dest_nodes = [
            {"visible": True, "label": "Back", "bounds": {"x": 16, "y": 54, "width": 60, "height": 44}},
            {"visible": True, "label": "Adaptive Switch", "bounds": {"x": 120, "y": 54, "width": 160, "height": 44}},
        ]

        ui_stuck = Mock()
        def stuck_action(cmd, params=None):
            if cmd == "element.wait":
                return {"result": {"satisfied": True, "nodes": []}}
            if cmd == "tree.snapshot":
                return {"result": {"nodes": home_nodes}}
            raise AssertionError(cmd)
        ui_stuck.action.side_effect = stuck_action
        with patch.object(tour.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "Home markers still present"):
                tour._wait_destination_arrived(ui_stuck, "Adaptive Switch", use_search=False, timeout_ms=100)

        ui_ok = Mock()
        snapshots = iter([home_nodes, dest_nodes])
        def ok_action(cmd, params=None):
            if cmd == "element.wait":
                return {"result": {"satisfied": True, "nodes": []}}
            if cmd == "tree.snapshot":
                return {"result": {"nodes": next(snapshots)}}
            raise AssertionError(cmd)
        ui_ok.action.side_effect = ok_action
        with patch.object(tour.time, "sleep"):
            tour._wait_destination_arrived(ui_ok, "Adaptive Switch", use_search=False, timeout_ms=2000)


if __name__ == "__main__":
    unittest.main()

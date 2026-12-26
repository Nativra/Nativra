#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Offline source checks for the platform acceptance workflow."""
import contextlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import textwrap
import unittest
from unittest.mock import call, patch

import run_platform_acceptance_lane as runner

ROOT = runner.ROOT
sys.path.insert(0, str(ROOT / "scripts/migration"))
from verify_migration import read_only_verification_workflow, workflow_action_references

WORKFLOWS = ROOT / ".github/workflows"
WORKFLOW = WORKFLOWS / "platform-acceptance-verify.yml"
LANES = {
    "macos-ios26-libraries": "ubuntu-24.04",
    "macos-desktop-and-appkit": "ubuntu-24.04",
    "macos-ios26-uikit-apps": "ubuntu-24.04",
    "macos-ios26-focused": "ubuntu-24.04",
    "macos15-pre26-ios": "ubuntu-24.04",
    "android-emulator-acceptance": "ubuntu-24.04",
    "windows-webview-and-desktop": "windows-2025",
    "linux-wayland-portal-and-webview": "ubuntu-24.04",
    "build006-api-and-inventory": "ubuntu-24.04",
    "abi-dump": "ubuntu-24.04",
}
ACTION_NAMES = {
    "actions/checkout", "actions/setup-python", "actions/setup-java",
    "gradle/actions/wrapper-validation", "gradle/actions/setup-gradle",
    "android-actions/setup-android", "actions/upload-artifact",
}


class PlatformAcceptanceWorkflowTests(unittest.TestCase):
    def setUp(self):
        self.source = WORKFLOW.read_text(encoding="utf-8")

    def test_manual_dispatch_and_contents_read_are_the_only_trigger_and_scope(self):
        self.assertTrue(read_only_verification_workflow(self.source))
        self.assertEqual(["name", "on", "permissions", "concurrency", "env", "jobs"],
                         re.findall(r"(?m)^([\w-]+):", self.source))
        mapping, = re.findall(r"runs-on: \$\{\{ fromJSON\('(\{[^'\n]+\})'\)\[inputs\.lane\] \}\}", self.source)
        self.assertTrue(all(not runner_label.startswith("macos-") for runner_label in json.loads(mapping).values()))
        trigger = self.source.split("\non:\n", 1)[1].split("\npermissions:", 1)[0]
        self.assertIn("  workflow_dispatch:\n    inputs:\n      lane:\n", trigger)
        for lane in LANES:
            self.assertIn(f"          - {lane}\n", trigger)
        self.assertIn("      android_focus_filter:\n", trigger)
        self.assertIn("      ios_target_filter:\n", trigger)
        self.assertEqual(
            "  contents: read\n  packages: read",
            self.source.split("\npermissions:\n", 1)[1].split("\n\n", 1)[0],
        )
        self.assertIn("persist-credentials: false", self.source)

    def test_runner_map_and_helper_cover_each_dispatch_choice(self):
        mapping, = re.findall(r"runs-on: \$\{\{ fromJSON\('(\{[^'\n]+\})'\)\[inputs\.lane\] \}\}", self.source)
        self.assertEqual(LANES, json.loads(mapping))
        self.assertEqual(
            set(LANES),
            {
                *runner.IOS_LANES,
                *runner.DESKTOP_LANES,
                runner.LINUX_WAYLAND_LANE,
                runner.ANDROID_LANE,
                runner.BUILD_LANE,
                runner.ABI_DUMP_LANE,
            },
        )

    def test_action_pins_match_existing_verification_workflows(self):
        references = workflow_action_references(self.source)
        existing = {
            action
            for name in ("build-native-libs.yml", "cross-browser-verify.yml")
            for action in workflow_action_references((WORKFLOWS / name).read_text(encoding="utf-8"))
        }
        self.assertEqual(ACTION_NAMES, {action.split("@")[0] for action in references})
        for action in references:
            with self.subTest(action=action):
                self.assertRegex(action, r"@[0-9a-f]{40}$")
                self.assertIn(action, existing)

    def test_shell_blocks_parse(self):
        # Parse every bash run block (skip PowerShell steps that declare `shell: pwsh`).
        steps = re.split(r"(?m)^      - ", self.source)[1:]
        checked = 0
        for step in steps:
            if "shell: pwsh" in step:
                continue
            match = re.search(r"(?m)^        run: \|\n((?:^ {10}[^\n]*\n)+)", step)
            if not match:
                continue
            checked += 1
            result = subprocess.run(["bash", "-n"], input=textwrap.dedent(match.group(1)), text=True, capture_output=True)
            self.assertEqual(0, result.returncode, result.stderr)
        self.assertGreater(checked, 0)

    def test_simulator_selection_requires_the_requested_runtime_family(self):
        runtime_prefix = "com.apple.CoreSimulator.SimRuntime.iOS-"
        device_type = "com.apple.CoreSimulator.SimDeviceType.iPhone-16"
        runtimes = []
        devices = {}
        for index, version in enumerate(("18.6", "26.5", "26.6")):
            runtime = runtime_prefix + version.replace(".", "-")
            runtimes.append(dict(identifier=runtime, name=f"iOS {version}", version=version, isAvailable=True))
            devices[runtime] = [dict(udid=f"{index:08d}-0000-0000-0000-000000000000", isAvailable=True,
                                     deviceTypeIdentifier=device_type)]
        for family, runtime in (("pre26", "18-6"), ("26.5", "26-5")):
            with self.subTest(family=family), patch.object(runner.subprocess, "check_output", side_effect=[
                json.dumps({"runtimes": runtimes}), json.dumps({"devices": devices}),
            ]), contextlib.redirect_stdout(io.StringIO()) as output:
                runner.select_template(family)
                self.assertEqual(f"{device_type} {runtime_prefix}{runtime}\n", output.getvalue())

    def test_ios26_library_lane_excludes_uikit_application_suites(self):
        with patch.object(runner, "gradle", return_value=0) as gradle, \
                patch.object(runner, "execute", return_value=0):
            self.assertEqual(0, runner.ios_lane("macos-ios26-libraries", "owned-udid"))
        self.assertEqual(2, gradle.call_count)
        option, *tasks = gradle.call_args_list[0].args
        self.assertEqual("-PnativraSimulatorDevice=owned-udid", option)
        self.assertIn(":nativra-permissions:nativra-permissions-location:iosSimulatorArm64Test", tasks)
        self.assertIn(":nativra-permissions:nativra-permissions-background-location:iosSimulatorArm64Test", tasks)
        for module in ("share", "camera-picker", "webview", "file-picker"):
            self.assertNotIn(f":nativra-{module}:iosSimulatorArm64Test", tasks)
        self.assertEqual(
            ("-PnativraSimulatorDevice=owned-udid", ":nativra-webview:iosSimulatorArm64Test", "--tests", "*CookieManagerMainThreadTest*"),
            gradle.call_args_list[1].args,
        )

    def test_ios26_focused_lane_runs_every_target_even_if_an_earlier_target_fails(self):
        option = "-PnativraSimulatorDevice=owned-udid"
        expected_picker = (
            option, ":nativra-file-picker:iosSimulatorArm64Test",
            "--tests", "*FilePickerSelectionLimitTest*",
            "--tests", "*PickerContractTest*",
            "--tests", "*IosPickerContractTest*",
            "--tests", "*DocumentPickerDelegateTest*",
            "--tests", "*FileSaverStagingTest*",
        )
        for g_status, e_status in ((0, 0), (2, 1), (2, 0), (0, 3)):
            with self.subTest(g_status=g_status, e_status=e_status), \
                    patch.object(runner, "gradle", return_value=g_status) as gradle, \
                    patch.object(runner, "execute", return_value=e_status) as execute:
                rc = runner.ios_lane("macos-ios26-focused", "owned-udid")
                self.assertEqual(g_status or e_status, rc)
                self.assertEqual(expected_picker, gradle.call_args_list[0].args)
                self.assertGreaterEqual(execute.call_count, 1)
                self.assertTrue(
                    any("picker-ios-native-ownership" in c.args for c in execute.call_args_list)
                )

    def test_uikit_launch_uses_the_exact_registered_camera_request(self):
        with patch.object(runner, "gradle", return_value=0) as gradle, \
                patch.object(runner, "execute", return_value=0):
            self.assertEqual(0, runner.ios_lane("macos-ios26-uikit-apps", "owned-udid"))
        calls = [call.args for call in gradle.call_args_list]
        for module in ("webview", "share", "ui", "file-picker"):
            self.assertTrue(any(f":nativra-{module}:iosSimulatorArm64ApplicationTest" in args for args in calls), module)
        camera_calls = [args for args in calls if ":nativra-camera-picker:iosSimulatorArm64ApplicationTest" in args]
        self.assertEqual(2, len(camera_calls))
        camera, camera_extra = camera_calls
        self.assertIn("-PnativraSimulatorDevice=owned-udid", camera)
        self.assertIn("-PnativraCameraIosFocus=ios-camera-ownership-memory-callback", camera)
        self.assertEqual(5, camera.count("--tests"))
        self.assertIn("-PnativraCameraApplication=true", camera_extra)

    def test_desktop_lanes_select_standalone_cookie_classes_and_share_toolchain_environment(self):
        base_selectors = [
            "*StartupTest",
            "*NativeCacheProcessIntegrationTest*",
            "*MimeFilterRegressionTest*",
            "*NativeMimeFilterBoundaryTest*",
            "*NativeParentWindowBoundaryTest*",
            "DesktopCookieManagerTest", "DesktopCookieRequestParityTest",
            "DesktopCookieExpiryParityTest", "DesktopCookieLoopbackParityTest",
            "JavaFxCookieIntegrationTest",
        ]
        host_env = {"PATH": "/tools", "CARGO_HOME": "/rust", "TMPDIR": "/tmp"}
        for lane in runner.DESKTOP_LANES:
            macos = lane == "macos-desktop-and-appkit"
            with self.subTest(lane=lane), patch.dict(os.environ, host_env, clear=True), \
                    patch.object(runner.sys, "platform", "darwin" if macos else "win32"), \
                    patch.object(runner, "gradle", return_value=0) as gradle, \
                    patch.object(runner, "execute", return_value=0) as execute, \
                    patch.object(runner, "run_macos_share_leaks_stress", return_value=0) as leaks, \
                    patch.object(runner.subprocess, "check_output", return_value="/selected-xcode\n") as selected:
                self.assertEqual(0, runner.desktop_lane(lane))
                self.assertEqual(host_env, os.environ)

            desktop_call = gradle.call_args_list[0]
            args, kwargs = desktop_call.args, desktop_call.kwargs
            selectors = [
                *base_selectors,
                *(["*State*", "*Content*", "*MacOsShareCoroutineLifecycleTest*", "*MacOsSelectedServiceOutcomeTest*"] if macos else []),
            ]
            self.assertEqual((":nativra-file-picker:desktopTest", ":nativra-share:desktopTest",
                              ":nativra-webview:desktopTest"), args[:3])
            self.assertEqual(tuple(runner.test_options(selectors)), args[3:])
            env = kwargs["env"]
            self.assertEqual([str(Path("/rust/bin")), "/tools"], env["PATH"].split(os.pathsep))
            self.assertTrue(all(c.kwargs["env"] == env for c in execute.call_args_list))
            if macos:
                selected.assert_called_once()
                leaks.assert_called_once()
                self.assertEqual("/selected-xcode", env["DEVELOPER_DIR"])
                self.assertEqual("true", env["NATIVRA_NATIVE_UI_TESTS"])
                self.assertEqual(("xcrun", "--sdk", "macosx", "--find", "clang"), execute.call_args_list[0].args)
                self.assertEqual(("cc", "--version"), execute.call_args_list[1].args)
                self.assertEqual(("rustc", "--version"), execute.call_args_list[2].args[-2:])
                link = execute.call_args_list[3].args
                self.assertEqual(execute.call_args_list[2].args[:-1], link[:4])
                self.assertEqual("--crate-type=cdylib", link[4])
                self.assertEqual(".dylib", link[-1].suffix)
            else:
                selected.assert_not_called()
                leaks.assert_not_called()
                self.assertNotIn("DEVELOPER_DIR", env)
                self.assertEqual(2, execute.call_count)

    def test_abi_dump_lane_runs_update_and_check_kotlin_abi(self):
        self.assertIn("abi-dump", LANES)
        self.assertIn("--target ios_arm64,ios_simulator_arm64", self.source)
        self.assertIn("abi-dumps-${{ github.run_attempt }}", self.source)


if __name__ == "__main__":
    unittest.main()

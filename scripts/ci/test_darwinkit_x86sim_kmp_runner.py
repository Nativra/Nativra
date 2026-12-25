#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Pure-Python unit tests for darwinkit_x86sim_kmp_runner (no native execution)."""
from pathlib import Path
import json
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
import darwinkit_x86sim_kmp_runner as runner


SAMPLE_TC_OUTPUT = """\
NATIVRA_TEST_SIMULATOR starting
##teamcity[testSuiteStarted name='io.github.nativra.io.KmpFileTest']
##teamcity[testStarted name='readsBytesCorrectly']
##teamcity[testFinished name='readsBytesCorrectly' duration='14']
##teamcity[testStarted name='handlesEscapedQuotes']
##teamcity[testFailed name='handlesEscapedQuotes' message='expected |'ok|' got |'bad|'' details='line1|nline2']
##teamcity[testFinished name='handlesEscapedQuotes' duration='7']
##teamcity[testStarted name='skippedCase']
##teamcity[testIgnored name='skippedCase' message='not applicable']
##teamcity[testFinished name='skippedCase' duration='0']
##teamcity[testSuiteFinished name='io.github.nativra.io.KmpFileTest']
"""


class DarwinKitX86SimKmpRunnerTests(unittest.TestCase):
    def test_unescape_teamcity_handles_standard_escapes(self):
        self.assertEqual(
            runner.unescape_teamcity("a|'b|nc|rd|[e|]f||g"),
            "a'b\nc\rd[e]f|g",
        )

    def test_parse_teamcity_output_tracks_passed_failed_and_skipped(self):
        parsed = runner.parse_teamcity_output(SAMPLE_TC_OUTPUT, default_suite="fallback")
        self.assertEqual(parsed.total, 3)
        self.assertEqual(parsed.passed, 1)
        self.assertEqual(parsed.failed, 1)
        self.assertEqual(parsed.skipped, 1)
        failed = next(c for c in parsed.cases if c.name == "handlesEscapedQuotes")
        self.assertEqual(failed.classname, "io.github.nativra.io.KmpFileTest")
        self.assertEqual(failed.message, "expected 'ok' got 'bad'")
        self.assertEqual(failed.details, "line1\nline2")

    def test_write_junit_xmls_emits_valid_dtd_free_reports(self):
        parsed = runner.parse_teamcity_output(SAMPLE_TC_OUTPUT, default_suite="fallback")
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp)
            files = runner.write_junit_xmls(parsed, out_dir, fallback_suite="fallback")
            self.assertEqual(len(files), 1)
            root = ET.fromstring(files[0].read_text(encoding="utf-8"))
            self.assertEqual(root.tag, "testsuite")
            self.assertEqual(root.attrib["tests"], "3")
            self.assertEqual(root.attrib["failures"], "1")
            self.assertEqual(root.attrib["skipped"], "1")
            self.assertEqual(len(root.findall("testcase")), 3)

    def test_parse_target_spec_with_and_without_filter(self):
        mod, kexe, filt = runner.parse_target_spec("nativra-io=nativra-io/build/bin/iosSimulatorArm64/debugTest/test.kexe")
        self.assertEqual(mod, "nativra-io")
        self.assertEqual(kexe, Path("nativra-io/build/bin/iosSimulatorArm64/debugTest/test.kexe"))
        self.assertIsNone(filt)

        mod2, kexe2, filt2 = runner.parse_target_spec("nativra-webview=bin/test.kexe::*CookieManagerMainThreadTest*")
        self.assertEqual(mod2, "nativra-webview")
        self.assertEqual(kexe2, Path("bin/test.kexe"))
        self.assertEqual(filt2, "*CookieManagerMainThreadTest*")

    def test_main_fails_closed_on_missing_binary_and_stops_simulator(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            receipt = root / "receipt.json"
            with mock.patch.object(runner, "boot_x86sim") as boot, \
                    mock.patch.object(runner, "stop_x86sim") as stop:
                rc = runner.main([
                    "--root", str(root),
                    "--receipt", str(receipt),
                    "--target", "nativra-io=nativra-io/build/bin/iosSimulatorArm64/debugTest/test.kexe",
                ])
            self.assertEqual(rc, 1)
            boot.assert_called_once()
            stop.assert_called_once()
            data = json.loads(receipt.read_text(encoding="utf-8"))
            self.assertFalse(data["overall_passed"])
            self.assertFalse(data["results"][0]["exists"])

    def test_main_passes_and_writes_junit_on_passing_spawn(self):
        tc_pass = (
            "##teamcity[testSuiteStarted name='io.github.nativra.io.OkTest']\n"
            "##teamcity[testStarted name='works']\n"
            "##teamcity[testFinished name='works' duration='5']\n"
            "##teamcity[testSuiteFinished name='io.github.nativra.io.OkTest']\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            kexe = root / "nativra-io/build/bin/iosSimulatorArm64/debugTest/test.kexe"
            kexe.parent.mkdir(parents=True)
            kexe.write_bytes(b"\xcf\xfa\xed\xfe")
            receipt = root / "receipt.json"
            fake_proc = subprocess.CompletedProcess([], 0, stdout=tc_pass, stderr="")
            with mock.patch.object(runner, "boot_x86sim"), \
                    mock.patch.object(runner, "stop_x86sim"), \
                    mock.patch.object(runner.subprocess, "run", return_value=fake_proc) as run_mock:
                rc = runner.main([
                    "--root", str(root),
                    "--receipt", str(receipt),
                    "--target", "nativra-io=nativra-io/build/bin/iosSimulatorArm64/debugTest/test.kexe::*OkTest*",
                ])
            self.assertEqual(rc, 0)
            spawn_cmd = run_mock.call_args.args[0]
            self.assertIn("--ktest_logger=TEAMCITY", spawn_cmd)
            self.assertIn("--ktest_gradle_filter=*OkTest*", spawn_cmd)
            data = json.loads(receipt.read_text(encoding="utf-8"))
            self.assertTrue(data["overall_passed"])
            self.assertEqual(data["totals"]["executed"], 1)
            self.assertEqual(data["totals"]["passed"], 1)
            junit_file = root / data["results"][0]["junit_files"][0]
            self.assertTrue(junit_file.is_file())

    def test_boot_x86sim_disables_reduce_transparency_and_reduce_motion(self):
        cmds = []
        def fake_run(cmd, **kwargs):
            cmds.append(list(cmd))
            return subprocess.CompletedProcess(cmd, 0)
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(runner.subprocess, "run", side_effect=fake_run):
                runner.boot_x86sim("x86sim", "dev1", "iPhone 17 Pro", "24B8117", "1x", Path(tmp))
        fidelity_idx = cmds.index(["x86sim", "--phone", "dev1", "fidelity", "1x"])
        start_idx = cmds.index(["x86sim", "start", "dev1", "--wait", "120"])
        wait_idx = cmds.index(["x86sim", "--phone", "dev1", "wait", "home", "600"])
        rt_cmd = ["x86sim", "--phone", "dev1", "ui", "reduce_transparency", "disabled"]
        rm_cmd = ["x86sim", "--phone", "dev1", "ui", "reduce_motion", "disabled"]
        # Must clear pre-boot Accessibility plist BEFORE `x86sim start` (preventing
        # bootwatch reconcile_preboot_ax from re-enabling them) AND confirm after `wait home`.
        self.assertIn(rt_cmd, cmds[fidelity_idx + 1:start_idx])
        self.assertIn(rm_cmd, cmds[fidelity_idx + 1:start_idx])
        self.assertIn(rt_cmd, cmds[wait_idx + 1:])
        self.assertIn(rm_cmd, cmds[wait_idx + 1:])

    def test_app_mode_bundles_launches_and_writes_application_junit(self):
        tc_app = (
            "io.github.nativra.verification.app.nativraui.abc123: 4242\n"
            "##teamcity[testSuiteStarted name='io.github.nativra.ui.AppTest']\n"
            "##teamcity[testStarted name='rendersInForeground']\n"
            "##teamcity[testFinished name='rendersInForeground' duration='18']\n"
            "##teamcity[testSuiteFinished name='io.github.nativra.ui.AppTest']\n"
            "NATIVRA_UIKIT_COMPLETED runnerExit=0 workerTerminated=true\n"
        )
        calls = []
        def fake_run(cmd, **kwargs):
            calls.append(list(cmd))
            if "ps" in cmd:
                return subprocess.CompletedProcess(cmd, 0, stdout='{"processes": []}', stderr="")
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

        class FakeLaunchPopen:
            def __init__(self, cmd, **kwargs):
                calls.append(list(cmd))
                self.stdout = iter(tc_app.splitlines(keepends=True))
                self.returncode = 0

            def wait(self, timeout=None):
                return 0

            def kill(self):
                pass

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            app_kexe = root / "nativra-ui/build/bin/iosSimulatorArm64/applicationDebugTest/application.kexe"
            app_kexe.parent.mkdir(parents=True)
            app_kexe.write_bytes(b"\xcf\xfa\xed\xfe")
            receipt = root / "receipt.json"
            with mock.patch.object(runner, "boot_x86sim"), \
                    mock.patch.object(runner, "stop_x86sim"), \
                    mock.patch.object(runner, "find_rcodesign", return_value=None), \
                    mock.patch.object(runner.subprocess, "run", side_effect=fake_run), \
                    mock.patch.object(runner.subprocess, "Popen", side_effect=FakeLaunchPopen):
                rc = runner.main([
                    "--root", str(root),
                    "--receipt", str(receipt),
                    "--app", "nativra-ui=nativra-ui/build/bin/iosSimulatorArm64/applicationDebugTest/application.kexe::*AppTest*",
                ])
            self.assertEqual(rc, 0)
            data = json.loads(receipt.read_text(encoding="utf-8"))
            self.assertTrue(data["overall_passed"])
            res = data["results"][0]
            self.assertEqual(res["mode"], "app")
            self.assertTrue(res["worker_completed"])
            self.assertEqual(res["passed"], 1)
            self.assertIn("iosSimulatorArm64ApplicationTest", res["junit_files"][0])
            self.assertTrue((root / res["junit_files"][0]).is_file())
            self.assertTrue(any("install" in c for c in calls))
            self.assertTrue(any("launch" in c and "--console" in c for c in calls))
            self.assertTrue(any("uninstall" in c for c in calls))

    def test_privacy_mode_executes_live_handshake_and_verifies_observations(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            kexe = root / "nativra-permissions/background-location/build/bin/iosSimulatorArm64/debugTest/test.kexe"
            kexe.parent.mkdir(parents=True)
            kexe.write_bytes(b"\xcf\xfa\xed\xfe")
            data_dir = root / "sim-data"
            data_dir.mkdir()
            receipt = root / "receipt.json"
            privacy_cmds = []

            def fake_run(cmd, **kwargs):
                if "get_app_container" in cmd:
                    return subprocess.CompletedProcess(cmd, 0, stdout=str(data_dir) + "\n", stderr="")
                if "privacy" in cmd:
                    privacy_cmds.append(list(cmd))
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

            class FakePopen:
                def __init__(self, cmd, **kwargs):
                    nonce = kwargs["env"]["SIMCTL_CHILD_NATIVRA_PRIVACY_NONCE"]
                    self._lines = [
                        f"NATIVRA_PRIVACY phase=observed step=0 state=when-in-use pid=100 nonce={nonce}\n",
                        f"NATIVRA_PRIVACY phase=ready step=1 state=always pid=100 nonce={nonce}\n",
                        f"NATIVRA_PRIVACY phase=observed step=1 state=always pid=100 nonce={nonce}\n",
                        f"NATIVRA_PRIVACY phase=ready step=2 state=denied pid=100 nonce={nonce}\n",
                        f"NATIVRA_PRIVACY phase=observed step=2 state=denied pid=100 nonce={nonce}\n",
                        "##teamcity[testSuiteStarted name='io.github.nativra.permissions.IosBackgroundLocationPrivacySequenceTest']\n",
                        "##teamcity[testStarted name='sameHelperObservesWhenInUseAlwaysAndRevocation']\n",
                        "##teamcity[testFinished name='sameHelperObservesWhenInUseAlwaysAndRevocation' duration='25']\n",
                        "##teamcity[testSuiteFinished name='io.github.nativra.permissions.IosBackgroundLocationPrivacySequenceTest']\n",
                    ]
                    self.stdout = iter(self._lines)

                def wait(self, timeout=None):
                    return 0

            with mock.patch.object(runner, "boot_x86sim"), \
                    mock.patch.object(runner, "stop_x86sim"), \
                    mock.patch.object(runner, "find_rcodesign", return_value=None), \
                    mock.patch.object(runner.subprocess, "run", side_effect=fake_run), \
                    mock.patch.object(runner.subprocess, "Popen", side_effect=FakePopen):
                rc = runner.main([
                    "--root", str(root),
                    "--receipt", str(receipt),
                    "--privacy", "location-sequence=nativra-permissions/background-location=nativra-permissions/background-location/build/bin/iosSimulatorArm64/debugTest/test.kexe",
                ])
            self.assertEqual(rc, 0)
            data = json.loads(receipt.read_text(encoding="utf-8"))
            self.assertTrue(data["overall_passed"])
            res = data["results"][0]
            self.assertEqual(res["observations"], 3)
            self.assertEqual(res["expected_observations"], 3)
            ack_files = list((data_dir / "Documents").glob("nativra-privacy-*.ack"))
            self.assertEqual(len(ack_files), 2)
            actions = [(c[4], c[5]) for c in privacy_cmds]
            self.assertIn(("grant", "location"), actions)
            self.assertIn(("grant", "location-always"), actions)
            self.assertIn(("revoke", "location"), actions)


if __name__ == "__main__":
    unittest.main()

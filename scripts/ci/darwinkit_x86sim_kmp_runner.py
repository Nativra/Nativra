#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Execute linked Kotlin/Native iosSimulatorArm64 test.kexe & application.kexe binaries on DarwinKit x86sim (Linux).

Supports three execution modes on an owned x86sim iOS Simulator device:
  1. --target <module>=<test.kexe>[::<filter>]
     Runs headless library tests via `x86sim --phone <dev> spawn`.
  2. --app <module>=<application.kexe>[::<filter>]
     Packages a real simulator `.app` bundle (Compose-valid Info.plist + ad-hoc
     `rcodesign sign`), installs it via `x86sim install`, launches it in the
     foreground via `x86sim launch --console`, captures `x86sim ps --json`
     RSS/PSS telemetry, writes Gradle-compatible JUnit XML under
     `<module>/build/test-results/iosSimulatorArm64ApplicationTest/`, and
     uninstalls cleanly.
  3. --privacy <scenario>=<module>=<test.kexe>
     Executes configured iOS privacy scenarios (`calendar-full`,
     `calendar-denied`, `calendar-undetermined`, `location-sequence`,
     `batch-resume`) using `x86sim privacy` + live same-PID `launch --console`
     handshake with `Documents/nativra-privacy-<nonce>-<step>.ack`.

Fails closed on missing binaries, signing/install/launch errors, test failures,
or zero executed tests.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import secrets
import shutil
import struct
import subprocess
import sys
import tempfile
import threading
import time
import uuid
import xml.etree.ElementTree as ET

DEFAULT_IOS_BUILD = "24B8117"
DEFAULT_DEVICE_MODEL = "iPhone 17 Pro"
DEFAULT_DEVICE_NAME = "nativra-kmp-sim"
APP_EXECUTABLE = "NativraLibraryTests"

_TC_LINE_RE = re.compile(r"##teamcity\[(\w+)\s+(.*)\]\s*$")
_TC_ATTR_RE = re.compile(r"(\w+)='((?:[^'|]|\|.)*)'")
_READY_RE = re.compile(r"NATIVRA_PRIVACY\s+.*phase=ready\s+step=(\d+)\b")
_APPEARANCE_REQ_RE = re.compile(r"NATIVRA_SYSTEM_APPEARANCE\s+phase=request\s+step=([12])\s+style=(light|dark)\b")

PRIVACY_USAGE_DESCRIPTIONS = {
    "NSCalendarsFullAccessUsageDescription": "Observe synthetic calendar full access in this disposable test app.",
    "NSCalendarsWriteOnlyAccessUsageDescription": "Observe synthetic calendar write access in this disposable test app.",
    "NSLocationWhenInUseUsageDescription": "Verify foreground location authorization without collecting coordinates.",
    "NSLocationAlwaysAndWhenInUseUsageDescription": "Verify background authorization without collecting coordinates.",
    "NSPhotoLibraryUsageDescription": "Observe Photos authorization without reading any photo assets.",
    "NSCameraUsageDescription": "Verify camera permission state in disposable test app.",
    "NSContactsUsageDescription": "Verify contacts permission state in disposable test app.",
    "NSMicrophoneUsageDescription": "Verify microphone permission state in disposable test app.",
    "NSBluetoothAlwaysUsageDescription": "Verify Bluetooth permission state in disposable test app.",
    "NSLocalNetworkUsageDescription": "Verify local network permission probe in disposable test app.",
    "NSBonjourServices": ["_lnp._tcp"],
}

# Privacy scenarios supported by x86sim v1.2.5 PRIVACY_SERVICES.
PRIVACY_SCENARIOS: dict[str, dict] = {
    "calendar-full": {
        "filter": "io.github.nativra.permissions.helper.IosCalendarConfiguredPrivacyTest.configuredEventKitStateMatchesBothPublicCalendarCapabilities",
        "services": ("calendar",),
        "steps": (
            ("calendar-full", (("grant", "calendar"),)),
        ),
    },
    "calendar-write": {
        "filter": "io.github.nativra.permissions.helper.IosCalendarConfiguredPrivacyTest.configuredEventKitStateMatchesBothPublicCalendarCapabilities",
        "services": ("calendar",),
        "steps": (
            ("calendar-write", (("grant", "calendar-add"),)),
        ),
    },
    "calendar-denied": {
        "filter": "io.github.nativra.permissions.helper.IosCalendarConfiguredPrivacyTest.configuredEventKitStateMatchesBothPublicCalendarCapabilities",
        "services": ("calendar",),
        "steps": (
            ("calendar-denied", (("revoke", "calendar"),)),
        ),
    },
    "calendar-undetermined": {
        "filter": "io.github.nativra.permissions.helper.IosCalendarConfiguredPrivacyTest.configuredEventKitStateMatchesBothPublicCalendarCapabilities",
        "services": ("calendar",),
        "steps": (
            ("calendar-undetermined", (("reset", "calendar"),)),
        ),
    },
    "location-sequence": {
        "filter": "io.github.nativra.permissions.IosBackgroundLocationPrivacySequenceTest.sameHelperObservesWhenInUseAlwaysAndRevocation",
        "services": ("location", "location-always"),
        "steps": (
            ("when-in-use", (("grant", "location"),)),
            ("always", (("grant", "location-always"),)),
            ("denied", (("revoke", "location"),)),
        ),
    },
    "batch-resume": {
        "filter": "io.github.nativra.permissions.IosConfiguredPrivacyFlowTest.configuredBatchCompletesAndResumeRefreshesRevocationInTheSameProcess",
        "services": ("calendar", "location", "location-always", "photos"),
        "steps": (
            ("granted", (("grant", "calendar"), ("grant", "photos"), ("grant", "location"))),
            ("denied", (("revoke", "location"),)),
        ),
    },
}


def unescape_teamcity(value: str) -> str:
    """Decode Kotlin/Native TeamCity message escaping."""
    out: list[str] = []
    i = 0
    n = len(value)
    mapping = {"'": "'", "n": "\n", "r": "\r", "[": "[", "]": "]", "|": "|"}
    while i < n:
        ch = value[i]
        if ch == "|" and i + 1 < n:
            nxt = value[i + 1]
            if nxt in mapping:
                out.append(mapping[nxt])
                i += 2
                continue
        out.append(ch)
        i += 1
    return "".join(out)


def parse_teamcity_attrs(raw: str) -> dict[str, str]:
    return {m.group(1): unescape_teamcity(m.group(2)) for m in _TC_ATTR_RE.finditer(raw)}


@dataclass
class TestCaseResult:
    classname: str
    name: str
    status: str = "passed"  # passed | failed | skipped
    duration_ms: int = 0
    message: str = ""
    details: str = ""


@dataclass
class ParsedTestRun:
    cases: list[TestCaseResult] = field(default_factory=list)

    @property
    def total(self) -> int:
        return len(self.cases)

    @property
    def failed(self) -> int:
        return sum(1 for c in self.cases if c.status == "failed")

    @property
    def skipped(self) -> int:
        return sum(1 for c in self.cases if c.status == "skipped")

    @property
    def passed(self) -> int:
        return sum(1 for c in self.cases if c.status == "passed")


def parse_teamcity_output(text: str, default_suite: str) -> ParsedTestRun:
    """Parse Kotlin/Native `--ktest_logger=TEAMCITY` output into structured test cases."""
    suite_stack: list[str] = []
    active: dict[tuple[str, str], TestCaseResult] = {}
    ordered: list[TestCaseResult] = []

    for line in text.splitlines():
        match = _TC_LINE_RE.search(line)
        if not match:
            continue
        event, raw_attrs = match.group(1), match.group(2)
        attrs = parse_teamcity_attrs(raw_attrs)
        name = attrs.get("name", "")
        if event == "testSuiteStarted":
            suite_stack.append(name or default_suite)
        elif event == "testSuiteFinished":
            if suite_stack:
                suite_stack.pop()
        elif event == "testStarted":
            classname = suite_stack[-1] if suite_stack else default_suite
            case = TestCaseResult(classname=classname, name=name)
            active[(classname, name)] = case
            ordered.append(case)
        elif event == "testFailed":
            classname = suite_stack[-1] if suite_stack else default_suite
            key = (classname, name)
            case = active.get(key)
            if case is None:
                case = TestCaseResult(classname=classname, name=name)
                active[key] = case
                ordered.append(case)
            case.status = "failed"
            case.message = attrs.get("message", "")
            case.details = attrs.get("details", "")
        elif event == "testIgnored":
            classname = suite_stack[-1] if suite_stack else default_suite
            key = (classname, name)
            case = active.get(key)
            if case is None:
                case = TestCaseResult(classname=classname, name=name)
                active[key] = case
                ordered.append(case)
            case.status = "skipped"
            case.message = attrs.get("message", "")
        elif event == "testFinished":
            classname = suite_stack[-1] if suite_stack else default_suite
            key = (classname, name)
            case = active.get(key)
            if case is not None and "duration" in attrs:
                try:
                    case.duration_ms = int(attrs["duration"])
                except ValueError:
                    case.duration_ms = 0

    return ParsedTestRun(cases=ordered)


def _slugify(name: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]+", "_", name).strip("_") or "suite"


def write_junit_xmls(parsed: ParsedTestRun, output_dir: Path, fallback_suite: str) -> list[Path]:
    """Write DTD-free Gradle-compatible JUnit XML reports grouped by classname."""
    output_dir.mkdir(parents=True, exist_ok=True)
    grouped: dict[str, list[TestCaseResult]] = {}
    for case in parsed.cases:
        grouped.setdefault(case.classname or fallback_suite, []).append(case)

    written: list[Path] = []
    for suite_name, cases in sorted(grouped.items()):
        failures = sum(1 for c in cases if c.status == "failed")
        skipped = sum(1 for c in cases if c.status == "skipped")
        total_time = sum(c.duration_ms for c in cases) / 1000.0
        suite_el = ET.Element(
            "testsuite",
            attrib={
                "name": suite_name,
                "tests": str(len(cases)),
                "failures": str(failures),
                "errors": "0",
                "skipped": str(skipped),
                "time": f"{total_time:.3f}",
            },
        )
        for case in cases:
            tc_el = ET.SubElement(
                suite_el,
                "testcase",
                attrib={
                    "classname": case.classname,
                    "name": case.name,
                    "time": f"{case.duration_ms / 1000.0:.3f}",
                },
            )
            if case.status == "failed":
                fail_el = ET.SubElement(tc_el, "failure", attrib={"message": case.message or "test failed"})
                if case.details:
                    fail_el.text = case.details
            elif case.status == "skipped":
                ET.SubElement(tc_el, "skipped")

        xml_path = output_dir / f"TEST-{_slugify(suite_name)}.xml"
        tree = ET.ElementTree(suite_el)
        ET.indent(tree, space="  ")
        tree.write(xml_path, encoding="utf-8", xml_declaration=True)
        written.append(xml_path)
    return written


def parse_target_spec(spec: str) -> tuple[str, Path, str | None]:
    """Parse '<module>=<kexe_path>[::<ktest_gradle_filter>]'."""
    if "=" not in spec:
        raise ValueError(f"Target spec must be '<module>=<kexe_path>[::filter]', got {spec!r}")
    module, rest = spec.split("=", 1)
    module = module.strip()
    if not module:
        raise ValueError(f"Empty module name in target spec {spec!r}")
    if "::" in rest:
        kexe_str, filt = rest.split("::", 1)
        filt = filt.strip() or None
    else:
        kexe_str, filt = rest, None
    return module, Path(kexe_str.strip()), filt


def parse_privacy_spec(spec: str) -> tuple[str, str, Path]:
    """Parse '<scenario>=<module>=<kexe_path>'."""
    parts = spec.split("=", 2)
    if len(parts) != 3:
        raise ValueError(f"Privacy spec must be '<scenario>=<module>=<kexe_path>', got {spec!r}")
    scenario, module, kexe = (p.strip() for p in parts)
    if scenario not in PRIVACY_SCENARIOS:
        raise ValueError(f"Unknown privacy scenario {scenario!r}; expected one of {sorted(PRIVACY_SCENARIOS)}")
    if not module or not kexe:
        raise ValueError(f"Invalid privacy spec {spec!r}")
    return scenario, module, Path(kexe)


WEBVIEW_XCUI_SCENARIOS: dict[str, dict] = {
    "edge-swipes": {
        "filter": "io.github.nativra.ui.web.IosWebViewGestureAndMediaAcceptanceTest.edgeSwipesNavigateRealHistoryOnlyWhileCaptureAndSettingAreEnabled",
        "steps": ("back-1", "forward-2", "back-3", "back-4", "back-5", "back-6", "back-7", "back-8"),
    },
    "inline-media": {
        "filter": "io.github.nativra.ui.web.IosWebViewGestureAndMediaAcceptanceTest.playsinlineVideoPlaysInlineOrFullscreenAndFreshOwnerAppliesChangedConfiguration",
        "steps": ("play-inline-1", "play-fullscreen-2", "play-fullscreen-3", "play-inline-4"),
    },
}


def parse_webview_xcui_spec(spec: str) -> tuple[str, str, Path]:
    """Parse '<scenario>=<module>=<application.kexe>'."""
    parts = spec.split("=", 2)
    if len(parts) != 3:
        raise ValueError(f"WebView XCUI spec must be '<scenario>=<module>=<kexe_path>', got {spec!r}")
    scenario, module, kexe = (p.strip() for p in parts)
    if scenario not in WEBVIEW_XCUI_SCENARIOS:
        raise ValueError(f"Unknown WebView XCUI scenario {scenario!r}; expected one of {sorted(WEBVIEW_XCUI_SCENARIOS)}")
    if not module or not kexe:
        raise ValueError(f"Invalid WebView XCUI spec {spec!r}")
    return scenario, module, Path(kexe)


def parse_env_pairs(entries: list[str] | None) -> dict[str, str]:
    parsed: dict[str, str] = {}
    for entry in entries or ():
        if "=" not in entry:
            raise ValueError(f"--env entry must be KEY=VALUE, got {entry!r}")
        key, value = entry.split("=", 1)
        key = key.strip()
        if not key:
            raise ValueError(f"Empty --env key in {entry!r}")
        parsed[key] = value
    return parsed


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _run_checked(cmd: list[str], *, timeout: int | None = None, env: dict[str, str] | None = None) -> subprocess.CompletedProcess:
    print(f"+ {' '.join(cmd)}", flush=True)
    return subprocess.run(cmd, timeout=timeout, env=env, check=True)


def find_rcodesign() -> str | None:
    for candidate in (
        os.environ.get("RCODESIGN_BIN"),
        shutil.which("rcodesign"),
        str(Path(os.environ.get("RUNNER_TEMP", "/tmp")) / "darwinkit-tools" / "bin" / "rcodesign"),
        "/usr/local/bin/rcodesign",
    ):
        if candidate and Path(candidate).is_file():
            return candidate
    return None


def build_simulator_app_bundle(
    binary: Path,
    dest_dir: Path,
    bundle_id: str,
    *,
    minimum_os: str = "15.0.0",
    use_full_ui_scene: bool = False,
) -> Path:
    """Create a simulator .app bundle with Compose-valid Info.plist and ad-hoc signature."""
    app_dir = dest_dir / f"{APP_EXECUTABLE}.app"
    if app_dir.exists():
        shutil.rmtree(app_dir)
    app_dir.mkdir(parents=True)
    exe_dst = app_dir / APP_EXECUTABLE
    shutil.copy2(binary, exe_dst)
    exe_dst.chmod(0o755)
    compose_res = binary.parent / "compose-resources"
    if compose_res.is_dir():
        shutil.copytree(compose_res, app_dir / "compose-resources")
    info = {
        "CFBundleIdentifier": bundle_id,
        "CFBundleExecutable": APP_EXECUTABLE,
        "CFBundleName": "Nativra library tests",
        "CFBundlePackageType": "APPL",
        "CFBundleVersion": "1",
        "CFBundleShortVersionString": "0.1.0",
        "CFBundleSupportedPlatforms": ["iPhoneSimulator"],
        "LSRequiresIPhoneOS": True,
        "MinimumOSVersion": minimum_os,
        "UIDeviceFamily": [1, 2],
        "CADisableMinimumFrameDurationOnPhone": True,
        "UILaunchScreen": {},
        "UIApplicationSupportsIndirectInputEvents": True,
        "NSAppTransportSecurity": {"NSAllowsLocalNetworking": True},
        **PRIVACY_USAGE_DESCRIPTIONS,
    }
    if use_full_ui_scene:
        info["UIApplicationSceneManifest"] = {
            "UIApplicationSupportsMultipleScenes": False,
            "UISceneConfigurations": {
                "UIWindowSceneSessionRoleApplication": [
                    {
                        "UISceneConfigurationName": "NativraFullUI",
                        "UISceneClassName": "UIWindowScene",
                        "UISceneDelegateClassName": "NativraFullUiSceneDelegate",
                    }
                ]
            },
        }
    with (app_dir / "Info.plist").open("wb") as fh:
        plistlib.dump(info, fh, fmt=plistlib.FMT_XML)
    rcodesign = find_rcodesign()
    if rcodesign:
        _run_checked([rcodesign, "sign", str(app_dir)], timeout=120)
    return app_dir


def capture_x86sim_ps(x86sim_bin: str, device: str) -> dict | None:
    """Capture simulator process RSS/PSS/CPU telemetry via `x86sim ps --json`."""
    proc = subprocess.run(
        [x86sim_bin, "--phone", device, "ps", "--json"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        timeout=30,
        check=False,
    )
    if proc.returncode != 0 or not proc.stdout.strip():
        return None
    try:
        return json.loads(proc.stdout)
    except json.JSONDecodeError:
        return None


def boot_x86sim(x86sim_bin: str, device: str, model: str, ios_build: str, fidelity: str, log_dir: Path) -> None:
    log_dir.mkdir(parents=True, exist_ok=True)
    _run_checked([x86sim_bin, "device", "create", "--model", model, "--ios", ios_build, device], timeout=120)
    _run_checked([x86sim_bin, "--phone", device, "fidelity", fidelity], timeout=60)
    # x86sim fidelity fast/1x writes reduce_transparency=1 & reduce_motion=1 into
    # com.apple.Accessibility.plist before boot. Disable both offline BEFORE `x86sim start`
    # so darwinkit v1.2.1+ bootwatch (`preboot_ax_intent` / `reconcile_preboot_ax`) never
    # races our post-boot toggle and silently re-enables them after `wait home` (issue #201).
    _run_checked([x86sim_bin, "--phone", device, "ui", "reduce_transparency", "disabled"], timeout=60)
    _run_checked([x86sim_bin, "--phone", device, "ui", "reduce_motion", "disabled"], timeout=60)
    boot_log = log_dir / f"x86sim-boot-{device}.log"
    with boot_log.open("wb") as fh:
        print(f"+ {x86sim_bin} start {device} --wait 120 (logging to {boot_log})", flush=True)
        subprocess.run([x86sim_bin, "start", device, "--wait", "120"], stdout=fh, stderr=subprocess.STDOUT, timeout=300, check=True)
    _run_checked([x86sim_bin, "--phone", device, "wait", "home", "600"], timeout=620)
    # Belt-and-suspenders post-boot confirmation so standard UIKit/LiquidGlass rendering &
    # shader tests observe default iOS accessibility settings unless a test opts into reduced effects.
    _run_checked([x86sim_bin, "--phone", device, "ui", "reduce_transparency", "disabled"], timeout=60)
    _run_checked([x86sim_bin, "--phone", device, "ui", "reduce_motion", "disabled"], timeout=60)


def stop_x86sim(x86sim_bin: str, device: str) -> None:
    subprocess.run([x86sim_bin, "stop", device], timeout=30, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def run_kexe_on_x86sim(
    x86sim_bin: str,
    device: str,
    module: str,
    kexe: Path,
    ktest_filter: str | None,
    *,
    timeout: int,
    root: Path,
    log_dir: Path,
    allow_zero_tests: bool = False,
    extra_env: dict[str, str] | None = None,
) -> dict:
    abs_kexe = kexe if kexe.is_absolute() else (root / kexe)
    if not abs_kexe.is_file():
        return {
            "mode": "spawn",
            "module": module,
            "binary": str(kexe),
            "filter": ktest_filter,
            "exists": False,
            "exit_code": 127,
            "executed": 0,
            "passed": 0,
            "failed": 0,
            "skipped": 0,
            "junit_files": [],
            "ok": False,
            "error": f"Missing linked test binary: {abs_kexe}",
        }

    cmd = [
        x86sim_bin, "--phone", device, "spawn",
        "--timeout", str(timeout),
    ]
    for key, value in sorted((extra_env or {}).items()):
        cmd.extend(["--env", f"{key}={value}"])
    cmd.extend([
        str(abs_kexe),
        "--ktest_logger=TEAMCITY",
    ])
    if ktest_filter:
        cmd.append(f"--ktest_gradle_filter={ktest_filter}")

    print(f"+ {' '.join(cmd)}", flush=True)
    proc = subprocess.run(
        cmd,
        cwd=str(root),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        timeout=timeout + 30,
        check=False,
    )
    output = proc.stdout or ""
    log_dir.mkdir(parents=True, exist_ok=True)
    log_path = log_dir / f"{_slugify(module)}.log"
    log_path.write_text(output, encoding="utf-8")

    parsed = parse_teamcity_output(output, default_suite=module)
    junit_dir = root / module / "build" / "test-results" / "iosSimulatorArm64Test"
    junit_files = write_junit_xmls(parsed, junit_dir, fallback_suite=module) if parsed.total > 0 else []

    ok = (
        proc.returncode == 0
        and parsed.failed == 0
        and (parsed.total > 0 or allow_zero_tests)
    )
    print(
        f"[x86sim-kmp] {module}: exit={proc.returncode} total={parsed.total} "
        f"passed={parsed.passed} failed={parsed.failed} skipped={parsed.skipped} ok={ok}",
        flush=True,
    )
    if not ok:
        tail = "\n".join(output.splitlines()[-40:])
        print(f"--- tail of {log_path} ---\n{tail}\n--- end tail ---", flush=True)

    return {
        "mode": "spawn",
        "module": module,
        "binary": str(kexe),
        "binary_sha256": _sha256_file(abs_kexe),
        "filter": ktest_filter,
        "exists": True,
        "exit_code": proc.returncode,
        "executed": parsed.total,
        "passed": parsed.passed,
        "failed": parsed.failed,
        "skipped": parsed.skipped,
        "junit_files": [str(p.relative_to(root)) for p in junit_files],
        "log": str(log_path.relative_to(root)) if log_path.is_relative_to(root) else str(log_path),
        "ok": ok,
    }


def run_app_on_x86sim(
    x86sim_bin: str,
    device: str,
    module: str,
    kexe: Path,
    ktest_filter: str | None,
    *,
    timeout: int,
    root: Path,
    log_dir: Path,
    allow_zero_tests: bool = False,
    extra_env: dict[str, str] | None = None,
    native_input_scope: str | None = None,
) -> dict:
    """Install and execute a linked application.kexe in the foreground via x86sim launch --console."""
    abs_kexe = kexe if kexe.is_absolute() else (root / kexe)
    if not abs_kexe.is_file():
        return {
            "mode": "dropdown-app" if native_input_scope else "app",
            "module": module,
            "binary": str(kexe),
            "filter": ktest_filter,
            "exists": False,
            "exit_code": 127,
            "executed": 0,
            "passed": 0,
            "failed": 0,
            "skipped": 0,
            "junit_files": [],
            "ok": False,
            "error": f"Missing linked application binary: {abs_kexe}",
        }

    needs_webview_request_fixture = (
        module == "nativra-webview"
        and (ktest_filter is None or "IosWebViewRequestAcceptanceTest" in ktest_filter)
    )
    nonce = uuid.uuid4().hex[:12]
    if needs_webview_request_fixture:
        bundle_id = f"io.github.nativra.verification.ui.r{nonce}.t{uuid.uuid4().hex}"
    else:
        bundle_id = f"io.github.nativra.verification.app.{_slugify(module).replace('-', '').replace('/', '')[:24]}.{nonce}"
    ps_before = capture_x86sim_ps(x86sim_bin, device)
    output = ""
    returncode = 1
    installed = False
    appearance_changed = False
    input_events: list[dict] = []
    input_error: list[str] = []

    with tempfile.TemporaryDirectory(prefix="nativra-x86sim-app-") as tmp:
        app_dir = build_simulator_app_bundle(
            abs_kexe, Path(tmp), bundle_id, use_full_ui_scene=(native_input_scope is not None),
        )
        stop_event = threading.Event()
        driver_thread: threading.Thread | None = None
        request_fixture = None
        try:
            _run_checked([x86sim_bin, "--phone", device, "install", str(app_dir)], timeout=180)
            installed = True

            launch_env = os.environ.copy()
            for key, value in (extra_env or {}).items():
                launch_env[f"SIMCTL_CHILD_{key}"] = value

            if needs_webview_request_fixture:
                ci_dir = str(Path(__file__).resolve().parent)
                if ci_dir not in sys.path:
                    sys.path.insert(0, ci_dir)
                import ios_webview_request_fixture
                request_fixture = ios_webview_request_fixture.RequestFixture(
                    root=root,
                    bundle_id=bundle_id,
                    signed_hash=_sha256_file(app_dir / APP_EXECUTABLE),
                    plist_hash=_sha256_file(app_dir / "Info.plist"),
                )
                fixture_env = request_fixture.prepare()
                for key, value in fixture_env.items():
                    if key.startswith("SIMCTL_CHILD_NATIVRA_WEBVIEW_REQUEST_"):
                        launch_env[key] = value

            if native_input_scope is not None:
                token = secrets.token_hex(16)
                launch_env["SIMCTL_CHILD_NATIVRA_OWNED_POPOVER_GEOMETRY"] = "1"
                launch_env["SIMCTL_CHILD_NATIVRA_NATIVE_INPUT_SCOPE"] = native_input_scope
                launch_env["SIMCTL_CHILD_NATIVRA_NATIVE_INPUT_TOKEN"] = token
                container_proc = subprocess.run(
                    [x86sim_bin, "--phone", device, "get_app_container", bundle_id, "data"],
                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=60, check=True,
                )
                data_container = Path(container_proc.stdout.strip().splitlines()[-1].strip())
                rendezvous_dir = data_container / "Documents" / "NativraInput" / token
                rendezvous_dir.mkdir(parents=True, exist_ok=True)
                driver_thread = threading.Thread(
                    target=_native_input_watcher,
                    args=(x86sim_bin, device, rendezvous_dir, stop_event, input_events, input_error),
                    daemon=True,
                )
                driver_thread.start()

            cmd = [
                x86sim_bin, "--phone", device, "launch",
                "--console",
                "--console-secs", str(timeout),
                "--terminate-running-process",
                bundle_id,
                "--",
                "--ktest_logger=TEAMCITY",
            ]
            if ktest_filter:
                cmd.append(f"--ktest_gradle_filter={ktest_filter}")

            print(f"+ {' '.join(cmd)}", flush=True)
            proc = subprocess.Popen(
                cmd,
                cwd=str(root),
                env=launch_env,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
            )
            watchdog = threading.Timer(timeout + 60, proc.kill)
            watchdog.start()
            output_lines: list[str] = []
            applied_appearance_steps: set[tuple[str, str]] = set()
            try:
                assert proc.stdout is not None
                for line in proc.stdout:
                    output_lines.append(line)
                    appearance_req = _APPEARANCE_REQ_RE.search(line)
                    if appearance_req:
                        step_key = (appearance_req.group(1), appearance_req.group(2))
                        if step_key not in applied_appearance_steps:
                            applied_appearance_steps.add(step_key)
                            appearance_changed = True
                            subprocess.run(
                                [x86sim_bin, "--phone", device, "ui", "appearance", appearance_req.group(2)],
                                timeout=30,
                                check=False,
                                stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL,
                            )
                returncode = proc.wait(timeout=30)
            finally:
                watchdog.cancel()
            output = "".join(output_lines)
        finally:
            stop_event.set()
            if driver_thread is not None:
                driver_thread.join(timeout=10)
            if request_fixture is not None:
                request_fixture.close()
            if appearance_changed:
                subprocess.run(
                    [x86sim_bin, "--phone", device, "ui", "appearance", "light"],
                    timeout=30,
                    check=False,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
            if installed:
                subprocess.run(
                    [x86sim_bin, "--phone", device, "uninstall", bundle_id],
                    timeout=60,
                    check=False,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )

    ps_after = capture_x86sim_ps(x86sim_bin, device)
    log_dir.mkdir(parents=True, exist_ok=True)
    suffix = f"-{_slugify(ktest_filter)[:40]}" if ktest_filter else ""
    prefix = f"dropdown-app" if native_input_scope else "app"
    log_path = log_dir / f"{prefix}-{_slugify(module)}{suffix}.log"
    log_path.write_text(output, encoding="utf-8")

    parsed = parse_teamcity_output(output, default_suite=module)
    junit_subdir = "iosSimulatorArm64DropdownApplicationTest" if native_input_scope else "iosSimulatorArm64ApplicationTest"
    junit_dir = root / module / "build" / "test-results" / junit_subdir
    junit_files = write_junit_xmls(parsed, junit_dir, fallback_suite=module) if parsed.total > 0 else []

    worker_completed = "NATIVRA_UIKIT_COMPLETED" in output
    ok = (
        returncode == 0
        and parsed.failed == 0
        and not input_error
        and (parsed.total > 0 or allow_zero_tests)
    )
    print(
        f"[x86sim-{prefix}] {module} (filter={ktest_filter or '*'}): exit={returncode} "
        f"total={parsed.total} passed={parsed.passed} failed={parsed.failed} "
        f"skipped={parsed.skipped} completed_marker={worker_completed} "
        f"native_inputs={len(input_events)} ok={ok}",
        flush=True,
    )
    if not ok:
        if input_error:
            print(f"[x86sim-{prefix}] input_error={input_error}", flush=True)
        tail = "\n".join(output.splitlines()[-50:])
        print(f"--- tail of {log_path} ---\n{tail}\n--- end tail ---", flush=True)

    result = {
        "mode": prefix,
        "module": module,
        "bundle_id": bundle_id,
        "binary": str(kexe),
        "binary_sha256": _sha256_file(abs_kexe),
        "filter": ktest_filter,
        "exists": True,
        "exit_code": returncode,
        "worker_completed": worker_completed,
        "executed": parsed.total,
        "passed": parsed.passed,
        "failed": parsed.failed,
        "skipped": parsed.skipped,
        "ps_before": ps_before,
        "ps_after": ps_after,
        "junit_files": [str(p.relative_to(root)) for p in junit_files],
        "log": str(log_path.relative_to(root)) if log_path.is_relative_to(root) else str(log_path),
        "ok": ok,
    }
    if native_input_scope is not None:
        result["native_input_scope"] = native_input_scope
        result["native_input_events"] = input_events
        if input_error:
            result["native_input_error"] = input_error[0]
    return result


def _x86sim_snapshot(x86sim_bin: str, device: str, timeout: int = 20) -> dict | None:
    env = {**os.environ, "X86SIM_OCR": "0"}
    proc = subprocess.run(
        [x86sim_bin, "--phone", device, "snapshot", "--json"],
        env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=timeout, check=False,
    )
    if proc.returncode != 0 or not proc.stdout.strip():
        return None
    try:
        data = json.loads(proc.stdout)
        return data if isinstance(data, dict) else None
    except json.JSONDecodeError:
        return None


def _x86sim_capture_size(x86sim_bin: str, device: str, fallback: tuple[int, int]) -> tuple[int, int]:
    try:
        with tempfile.NamedTemporaryFile(suffix=".png", delete=False) as fh:
            png_path = Path(fh.name)
        try:
            proc = subprocess.run(
                [x86sim_bin, "--phone", device, "screenshot", str(png_path)],
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=20, check=False,
            )
            if proc.returncode == 0 and png_path.is_file():
                header = png_path.read_bytes()[:24]
                if len(header) >= 24 and header[:8] == b"\x89PNG\r\n\x1a\n":
                    w, h = struct.unpack(">II", header[16:24])
                    if w > 0 and h > 0:
                        return w, h
        finally:
            png_path.unlink(missing_ok=True)
    except Exception:
        pass
    return fallback


def _native_input_watcher(
    x86sim_bin: str,
    device: str,
    rendezvous_dir: Path,
    stop_event: threading.Event,
    events: list[dict],
    errors: list[str],
) -> None:
    """Serve NativeXcuiInput.kt file-rendezvous requests using real x86sim touch input."""
    seq = 1
    screen: tuple[int, int] | None = None
    while not stop_event.is_set() and seq <= 96:
        req_path = rendezvous_dir / f"request-{seq}.json"
        if not req_path.is_file():
            time.sleep(0.05)
            continue
        try:
            raw = req_path.read_text(encoding="utf-8")
            req = json.loads(raw)
        except (OSError, json.JSONDecodeError):
            time.sleep(0.05)
            continue
        op = req.get("operation")
        try:
            if screen is None:
                snap = _x86sim_snapshot(x86sim_bin, device)
                if snap and isinstance(snap.get("screen"), list) and len(snap["screen"]) == 2:
                    screen = (int(snap["screen"][0]), int(snap["screen"][1]))
                else:
                    screen = (402, 874)
            pt_w, pt_h = screen
            if op == "tap":
                nx, ny = float(req["x"]), float(req["y"])
                pt_x = max(1, min(pt_w - 1, round(nx * pt_w)))
                pt_y = max(1, min(pt_h - 1, round(ny * pt_h)))
                _run_checked([x86sim_bin, "--phone", device, "tap", f"{pt_x} {pt_y}", "--after", "none"], timeout=20)
                events.append({"sequence": seq, "operation": op, "x": pt_x, "y": pt_y, "screen": [pt_w, pt_h]})
            else:
                raise ValueError(f"Unsupported x86sim native input operation: {op!r}")
            resp_tmp = rendezvous_dir / f".response-{seq}.tmp"
            resp_dst = rendezvous_dir / f"response-{seq}.json"
            resp_tmp.write_text(json.dumps({"sequence": seq, "status": "delivered"}), encoding="utf-8")
            resp_tmp.replace(resp_dst)
            seq += 1
        except Exception as exc:
            errors.append(f"seq={seq} op={op}: {exc}")
            return


def _find_ax_element(snapshot: dict | None, label: str) -> dict | None:
    if not snapshot:
        return None
    for el in snapshot.get("elements") or ():
        if el.get("ocr") or el.get("covered") or el.get("offscreen"):
            continue
        if el.get("label") == label or el.get("id") == label:
            return el
    return None


def _tap_ax_element(x86sim_bin: str, device: str, el: dict) -> None:
    ref = el.get("ref")
    if ref:
        proc = subprocess.run(
            [x86sim_bin, "--phone", device, "tap", f"@{ref}", "--after", "none"],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=20, check=False,
        )
        if proc.returncode == 0:
            return
    frame = el.get("frame") or [0, 0, 0, 0]
    cx = max(1, round(float(frame[0]) + float(frame[2]) / 2.0))
    cy = max(1, round(float(frame[1]) + float(frame[3]) / 2.0))
    _run_checked([x86sim_bin, "--phone", device, "tap", f"{cx} {cy}", "--after", "none"], timeout=20)


def _webview_xcui_driver(
    x86sim_bin: str,
    device: str,
    scenario: str,
    stop_event: threading.Event,
    steps_log: list[dict],
    errors: list[str],
) -> None:
    """Drive IosWebViewGestureAndMediaAcceptanceTest via real x86sim touch/swipe and AX inspection."""
    spec = WEBVIEW_XCUI_SCENARIOS[scenario]
    cap_size: tuple[int, int] | None = None
    for step_id in spec["steps"]:
        target_label = f"nativra-driver-{step_id}"
        deadline = time.monotonic() + 50.0
        ack_el = None
        snap = None
        while not stop_event.is_set() and time.monotonic() < deadline:
            snap = _x86sim_snapshot(x86sim_bin, device)
            ack_el = _find_ax_element(snap, target_label)
            if ack_el is not None:
                break
            time.sleep(0.2)
        if stop_event.is_set():
            return
        if ack_el is None or snap is None:
            errors.append(f"Timed out waiting for {target_label}")
            return
        try:
            screen = snap.get("screen") or [402, 874]
            pt_w, pt_h = int(screen[0]), int(screen[1])
            if scenario == "edge-swipes":
                if cap_size is None:
                    cap_size = _x86sim_capture_size(x86sim_bin, device, (pt_w * 2, pt_h * 2))
                cap_w, cap_h = cap_size
                forward = step_id.startswith("forward")
                x1 = max(2, int(cap_w * (0.99 if forward else 0.01)))
                x2 = max(2, int(cap_w * (0.10 if forward else 0.90)))
                y = int(cap_h * 0.50)
                _run_checked([x86sim_bin, "--phone", device, "swipe", str(x1), str(y), str(x2), str(y), "500"], timeout=25)
                time.sleep(0.35)
                _tap_ax_element(x86sim_bin, device, ack_el)
                steps_log.append({"step": step_id, "gesture": "swipe", "from": [x1, y], "to": [x2, y]})
            else:
                play_deadline = time.monotonic() + 20.0
                play_el = None
                while not stop_event.is_set() and time.monotonic() < play_deadline:
                    play_snap = _x86sim_snapshot(x86sim_bin, device)
                    play_el = _find_ax_element(play_snap, "Play fixture video")
                    if play_el is not None:
                        break
                    time.sleep(0.2)
                if play_el is None:
                    errors.append(f"Missing 'Play fixture video' button for {step_id}")
                    return
                _tap_ax_element(x86sim_bin, device, play_el)
                play_frame = play_el.get("frame")
                steps_log.append({
                    "step": step_id,
                    "gesture": "tap",
                    "target": "Play fixture video",
                    "ref": play_el.get("ref"),
                    "frame": play_frame,
                })
                # If @ref accessibility tap did not trigger WKWebView DOM click, follow up
                # with a real screen-coordinate touch at the element's center.
                time.sleep(1.5)
                if not stop_event.is_set() and _find_ax_element(_x86sim_snapshot(x86sim_bin, device), target_label) is not None:
                    if isinstance(play_frame, list) and len(play_frame) == 4 and float(play_frame[2]) > 0 and float(play_frame[3]) > 0:
                        cx = max(1, round(float(play_frame[0]) + float(play_frame[2]) / 2.0))
                        cy = max(1, round(float(play_frame[1]) + float(play_frame[3]) / 2.0))
                        _run_checked([x86sim_bin, "--phone", device, "tap", f"{cx} {cy}", "--after", "none"], timeout=20)
                        steps_log.append({"step": step_id, "gesture": "tap-coord", "x": cx, "y": cy})

            gone_deadline = time.monotonic() + 45.0
            while not stop_event.is_set() and time.monotonic() < gone_deadline:
                check_snap = _x86sim_snapshot(x86sim_bin, device)
                if _find_ax_element(check_snap, target_label) is None:
                    break
                time.sleep(0.25)
            else:
                if not stop_event.is_set():
                    errors.append(f"{target_label} did not disappear after driver action")
                    return
        except Exception as exc:
            errors.append(f"step={step_id}: {exc}")
            return


def run_webview_xcui_on_x86sim(
    x86sim_bin: str,
    device: str,
    scenario: str,
    module: str,
    kexe: Path,
    *,
    timeout: int,
    root: Path,
    log_dir: Path,
) -> dict:
    """Run IosWebViewGestureAndMediaAcceptanceTest on x86sim with live touch/swipe driving."""
    abs_kexe = kexe if kexe.is_absolute() else (root / kexe)
    spec = WEBVIEW_XCUI_SCENARIOS[scenario]
    if not abs_kexe.is_file():
        return {
            "mode": "webview-xcui",
            "scenario": scenario,
            "module": module,
            "binary": str(kexe),
            "exists": False,
            "exit_code": 127,
            "executed": 0,
            "passed": 0,
            "failed": 0,
            "skipped": 0,
            "junit_files": [],
            "ok": False,
            "error": f"Missing linked webview application binary: {abs_kexe}",
        }

    nonce = uuid.uuid4().hex[:12]
    bundle_id = f"io.github.nativra.verification.webview.{scenario.replace('-', '')}.{nonce}"
    output = ""
    returncode = 1
    installed = False
    steps_log: list[dict] = []
    driver_errors: list[str] = []

    with tempfile.TemporaryDirectory(prefix="nativra-x86sim-webview-") as tmp:
        app_dir = build_simulator_app_bundle(abs_kexe, Path(tmp), bundle_id)
        stop_event = threading.Event()
        driver_thread: threading.Thread | None = None
        try:
            _run_checked([x86sim_bin, "--phone", device, "install", str(app_dir)], timeout=180)
            installed = True
            launch_env = os.environ.copy()
            launch_env["SIMCTL_CHILD_NATIVRA_WEBVIEW_XCUI"] = "1"
            driver_thread = threading.Thread(
                target=_webview_xcui_driver,
                args=(x86sim_bin, device, scenario, stop_event, steps_log, driver_errors),
                daemon=True,
            )
            driver_thread.start()
            cmd = [
                x86sim_bin, "--phone", device, "launch",
                "--console",
                "--console-secs", str(timeout),
                "--terminate-running-process",
                bundle_id,
                "--",
                "--ktest_logger=TEAMCITY",
                f"--ktest_gradle_filter={spec['filter']}",
            ]
            print(f"+ {' '.join(cmd)}", flush=True)
            proc = subprocess.run(
                cmd, cwd=str(root), env=launch_env,
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                timeout=timeout + 60, check=False,
            )
            output = proc.stdout or ""
            returncode = proc.returncode
        finally:
            stop_event.set()
            if driver_thread is not None:
                driver_thread.join(timeout=15)
            if installed:
                subprocess.run(
                    [x86sim_bin, "--phone", device, "uninstall", bundle_id],
                    timeout=60, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                )

    log_dir.mkdir(parents=True, exist_ok=True)
    log_path = log_dir / f"webview-xcui-{scenario}.log"
    log_path.write_text(output, encoding="utf-8")

    parsed = parse_teamcity_output(output, default_suite=f"{module}.{scenario}")
    junit_dir = root / module / "build" / "test-results" / f"iosSimulatorArm64WebViewXcui-{scenario}"
    junit_files = write_junit_xmls(parsed, junit_dir, fallback_suite=f"{module}.{scenario}") if parsed.total > 0 else []

    completed_steps = len({s.get("step") for s in steps_log if s.get("step")})
    ok = (
        returncode == 0
        and parsed.failed == 0
        and parsed.total == 1
        and completed_steps == len(spec["steps"])
        and not driver_errors
    )
    print(
        f"[x86sim-webview-xcui] {scenario}: exit={returncode} total={parsed.total} "
        f"passed={parsed.passed} failed={parsed.failed} steps={completed_steps}/{len(spec['steps'])} ok={ok}",
        flush=True,
    )
    if not ok:
        if driver_errors:
            print(f"[x86sim-webview-xcui] driver_errors={driver_errors}", flush=True)
        tail = "\n".join(output.splitlines()[-40:])
        print(f"--- tail of {log_path} ---\n{tail}\n--- end tail ---", flush=True)

    return {
        "mode": "webview-xcui",
        "scenario": scenario,
        "module": module,
        "bundle_id": bundle_id,
        "binary": str(kexe),
        "binary_sha256": _sha256_file(abs_kexe),
        "exists": True,
        "exit_code": returncode,
        "executed": parsed.total,
        "passed": parsed.passed,
        "failed": parsed.failed,
        "skipped": parsed.skipped,
        "driver_steps": steps_log,
        "expected_steps": len(spec["steps"]),
        "driver_errors": driver_errors,
        "junit_files": [str(p.relative_to(root)) for p in junit_files],
        "log": str(log_path.relative_to(root)) if log_path.is_relative_to(root) else str(log_path),
        "ok": ok,
    }


def _apply_privacy_commands(x86sim_bin: str, device: str, bundle_id: str, commands: tuple[tuple[str, str], ...]) -> None:
    for action, service in commands:
        _run_checked([x86sim_bin, "--phone", device, "privacy", action, service, bundle_id], timeout=60)


def run_privacy_scenario_on_x86sim(
    x86sim_bin: str,
    device: str,
    scenario: str,
    module: str,
    kexe: Path,
    *,
    timeout: int,
    root: Path,
    log_dir: Path,
) -> dict:
    """Run one configured iOS privacy scenario via x86sim privacy + live same-PID handshake."""
    abs_kexe = kexe if kexe.is_absolute() else (root / kexe)
    spec = PRIVACY_SCENARIOS[scenario]
    if not abs_kexe.is_file():
        return {
            "mode": "privacy",
            "scenario": scenario,
            "module": module,
            "binary": str(kexe),
            "exists": False,
            "exit_code": 127,
            "executed": 0,
            "passed": 0,
            "failed": 0,
            "skipped": 0,
            "observations": 0,
            "junit_files": [],
            "ok": False,
            "error": f"Missing linked privacy test binary: {abs_kexe}",
        }

    nonce = uuid.uuid4().hex
    bundle_id = f"io.github.nativra.verification.privacy.{scenario.replace('-', '')}.{nonce[:12]}"
    output_lines: list[str] = []
    returncode = 1
    installed = False

    with tempfile.TemporaryDirectory(prefix="nativra-x86sim-privacy-") as tmp:
        app_dir = build_simulator_app_bundle(abs_kexe, Path(tmp), bundle_id)
        try:
            _run_checked([x86sim_bin, "--phone", device, "install", str(app_dir)], timeout=180)
            installed = True
            container_proc = subprocess.run(
                [x86sim_bin, "--phone", device, "get_app_container", bundle_id, "data"],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                timeout=60,
                check=True,
            )
            data_container = Path(container_proc.stdout.strip().splitlines()[-1].strip())
            docs_dir = data_container / "Documents"
            docs_dir.mkdir(parents=True, exist_ok=True)

            # Reset touched services and apply step 0 before launch.
            for service in spec["services"]:
                _run_checked([x86sim_bin, "--phone", device, "privacy", "reset", service, bundle_id], timeout=60)
            _apply_privacy_commands(x86sim_bin, device, bundle_id, spec["steps"][0][1])

            launch_env = os.environ.copy()
            launch_env["SIMCTL_CHILD_NATIVRA_SIMCTL_PRIVACY_STATE"] = scenario
            launch_env["SIMCTL_CHILD_NATIVRA_PRIVACY_NONCE"] = nonce
            cmd = [
                x86sim_bin, "--phone", device, "launch",
                "--console",
                "--console-secs", str(timeout),
                "--terminate-running-process",
                bundle_id,
                "--",
                "--ktest_logger=TEAMCITY",
                f"--ktest_gradle_filter={spec['filter']}",
            ]
            print(f"+ {' '.join(cmd)}", flush=True)
            proc = subprocess.Popen(
                cmd,
                cwd=str(root),
                env=launch_env,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
            )
            applied_steps = {0}
            assert proc.stdout is not None
            for line in proc.stdout:
                output_lines.append(line)
                ready = _READY_RE.search(line)
                if ready:
                    step_idx = int(ready.group(1))
                    if step_idx not in applied_steps and 0 < step_idx < len(spec["steps"]):
                        _apply_privacy_commands(x86sim_bin, device, bundle_id, spec["steps"][step_idx][1])
                        ack_tmp = docs_dir / f".nativra-privacy-{nonce}-{step_idx}.tmp"
                        ack_dst = docs_dir / f"nativra-privacy-{nonce}-{step_idx}.ack"
                        ack_tmp.write_text(f"{nonce}:{step_idx}", encoding="utf-8")
                        ack_tmp.replace(ack_dst)
                        applied_steps.add(step_idx)
            returncode = proc.wait(timeout=timeout + 30)
        finally:
            if installed:
                for service in spec["services"]:
                    subprocess.run(
                        [x86sim_bin, "--phone", device, "privacy", "reset", service, bundle_id],
                        timeout=30,
                        check=False,
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                    )
                subprocess.run(
                    [x86sim_bin, "--phone", device, "uninstall", bundle_id],
                    timeout=60,
                    check=False,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )

    output = "".join(output_lines)
    log_dir.mkdir(parents=True, exist_ok=True)
    log_path = log_dir / f"privacy-{scenario}.log"
    log_path.write_text(output, encoding="utf-8")

    parsed = parse_teamcity_output(output, default_suite=f"{module}.{scenario}")
    observations = sum(1 for line in output.splitlines() if "NATIVRA_PRIVACY" in line and "phase=observed" in line and f"nonce={nonce}" in line)
    junit_dir = root / module / "build" / "test-results" / f"iosSimulatorArm64Privacy-{scenario}"
    junit_files = write_junit_xmls(parsed, junit_dir, fallback_suite=f"{module}.{scenario}") if parsed.total > 0 else []

    expected_obs = len(spec["steps"])
    ok = (
        returncode == 0
        and parsed.failed == 0
        and parsed.total == 1
        and observations == expected_obs
    )
    print(
        f"[x86sim-privacy] {scenario}: exit={returncode} total={parsed.total} "
        f"passed={parsed.passed} failed={parsed.failed} observations={observations}/{expected_obs} ok={ok}",
        flush=True,
    )
    if not ok:
        tail = "\n".join(output.splitlines()[-40:])
        print(f"--- tail of {log_path} ---\n{tail}\n--- end tail ---", flush=True)

    return {
        "mode": "privacy",
        "scenario": scenario,
        "module": module,
        "bundle_id": bundle_id,
        "binary": str(kexe),
        "binary_sha256": _sha256_file(abs_kexe),
        "exists": True,
        "exit_code": returncode,
        "executed": parsed.total,
        "passed": parsed.passed,
        "failed": parsed.failed,
        "skipped": parsed.skipped,
        "observations": observations,
        "expected_observations": expected_obs,
        "junit_files": [str(p.relative_to(root)) for p in junit_files],
        "log": str(log_path.relative_to(root)) if log_path.is_relative_to(root) else str(log_path),
        "ok": ok,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", action="append", default=[],
                        help="Spawn target spec '<module_dir>=<test.kexe>[::<filter>]' (repeatable)")
    parser.add_argument("--app", action="append", default=[],
                        help="Foreground UIKit app spec '<module_dir>=<application.kexe>[::<filter>]' (repeatable)")
    parser.add_argument("--dropdown-app", action="append", default=[],
                        help="Foreground UIKit app spec with full UIWindowScene + live x86sim dropdown touch watcher")
    parser.add_argument("--webview-xcui", action="append", default=[],
                        help="WebView gesture/media spec '<scenario>=<module_dir>=<application.kexe>' (repeatable)")
    parser.add_argument("--privacy", action="append", default=[],
                        help="Configured privacy spec '<scenario>=<module_dir>=<test.kexe>' (repeatable)")
    parser.add_argument("--env", action="append", default=[],
                        help="Extra KEY=VALUE passed to spawned/launched test processes (repeatable)")
    parser.add_argument("--x86sim", default=os.environ.get("X86SIM_BIN") or shutil.which("x86sim") or "x86sim")
    parser.add_argument("--device", default=DEFAULT_DEVICE_NAME)
    parser.add_argument("--model", default=DEFAULT_DEVICE_MODEL)
    parser.add_argument("--ios-build", default=os.environ.get("DARWINKIT_IOS_BUILD", DEFAULT_IOS_BUILD))
    parser.add_argument("--fidelity", default="1x")
    parser.add_argument("--timeout", type=int, default=300)
    parser.add_argument("--reuse-booted", action="store_true")
    parser.add_argument("--allow-zero-tests", action="store_true")
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--log-dir", type=Path, default=Path("build/platform-acceptance/x86sim-kmp-logs"))
    parser.add_argument("--receipt", type=Path, default=Path("build/platform-acceptance/darwinkit-x86sim-kmp-receipt.json"))
    args = parser.parse_args(argv)

    if not (args.target or args.app or args.dropdown_app or args.webview_xcui or args.privacy):
        parser.error("At least one --target, --app, --dropdown-app, --webview-xcui, or --privacy specification is required")

    root = args.root.resolve()
    log_dir = args.log_dir if args.log_dir.is_absolute() else (root / args.log_dir)
    receipt_path = args.receipt if args.receipt.is_absolute() else (root / args.receipt)

    targets = [parse_target_spec(spec) for spec in args.target]
    apps = [parse_target_spec(spec) for spec in args.app]
    dropdown_apps = [parse_target_spec(spec) for spec in args.dropdown_app]
    webview_xcuis = [parse_webview_xcui_spec(spec) for spec in args.webview_xcui]
    privacies = [parse_privacy_spec(spec) for spec in args.privacy]
    extra_env = parse_env_pairs(args.env)

    results: list[dict] = []
    booted_here = False
    try:
        if not args.reuse_booted:
            boot_x86sim(args.x86sim, args.device, args.model, args.ios_build, args.fidelity, log_dir)
            booted_here = True
        for module, kexe, filt in targets:
            results.append(
                run_kexe_on_x86sim(
                    args.x86sim,
                    args.device,
                    module,
                    kexe,
                    filt,
                    timeout=args.timeout,
                    root=root,
                    log_dir=log_dir,
                    allow_zero_tests=args.allow_zero_tests,
                    extra_env=extra_env,
                )
            )
        for module, kexe, filt in apps:
            results.append(
                run_app_on_x86sim(
                    args.x86sim,
                    args.device,
                    module,
                    kexe,
                    filt,
                    timeout=args.timeout,
                    root=root,
                    log_dir=log_dir,
                    allow_zero_tests=args.allow_zero_tests,
                    extra_env=extra_env,
                )
            )
        for module, kexe, filt in dropdown_apps:
            results.append(
                run_app_on_x86sim(
                    args.x86sim,
                    args.device,
                    module,
                    kexe,
                    filt,
                    timeout=args.timeout,
                    root=root,
                    log_dir=log_dir,
                    allow_zero_tests=args.allow_zero_tests,
                    extra_env=extra_env,
                    native_input_scope="dropdown",
                )
            )
        for scenario, module, kexe in webview_xcuis:
            results.append(
                run_webview_xcui_on_x86sim(
                    args.x86sim,
                    args.device,
                    scenario,
                    module,
                    kexe,
                    timeout=args.timeout,
                    root=root,
                    log_dir=log_dir,
                )
            )
        for scenario, module, kexe in privacies:
            results.append(
                run_privacy_scenario_on_x86sim(
                    args.x86sim,
                    args.device,
                    scenario,
                    module,
                    kexe,
                    timeout=args.timeout,
                    root=root,
                    log_dir=log_dir,
                )
            )
    finally:
        if booted_here:
            stop_x86sim(args.x86sim, args.device)

    totals = {
        "targets": len(results),
        "targets_passed": sum(1 for r in results if r["ok"]),
        "executed": sum(r["executed"] for r in results),
        "passed": sum(r["passed"] for r in results),
        "failed": sum(r["failed"] for r in results),
        "skipped": sum(r["skipped"] for r in results),
    }
    overall_ok = bool(results) and all(r["ok"] for r in results)
    receipt = {
        "runner": "darwinkit-x86sim-kmp",
        "device": args.device,
        "model": args.model,
        "ios_build": args.ios_build,
        "overall_passed": overall_ok,
        "totals": totals,
        "results": results,
    }
    receipt_path.parent.mkdir(parents=True, exist_ok=True)
    receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(totals, indent=2), flush=True)
    return 0 if overall_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())

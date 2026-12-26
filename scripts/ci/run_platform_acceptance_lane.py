#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Run one platform acceptance lane from an Actions checkout."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import tomllib
import zipfile

from check_module_test_inventory import CONTRACT
from runtime_context import simulator

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = Path("build/platform-acceptance")
ANDROID_RESULTS = Path("build/outputs/androidTest-results/connected/androidMain")
DESKTOP_LANES = ("macos-desktop-and-appkit", "windows-webview-and-desktop")
LINUX_WAYLAND_LANE = "linux-wayland-portal-and-webview"
IOS_LANES = ("macos-ios26-libraries", "macos-ios26-uikit-apps", "macos-ios26-focused", "macos15-pre26-ios")
ANDROID_LANE = "android-emulator-acceptance"
BUILD_LANE = "build006-api-and-inventory"
ABI_DUMP_LANE = "abi-dump"
IOS_LIBRARIES = (
    "io", "file-picker-coil", "cupertino-icons",
    "permissions", "permissions/core", "permissions/location", "permissions/background-location",
    "permissions/bluetooth", "permissions/camera", "permissions/contacts",
    "permissions/calendar", "permissions/gallery", "permissions/microphone",
    "permissions/notifications", "permissions/wifi",
)
IOS_PRIVACY_SCENARIOS = (
    ("calendar-full", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("calendar-write", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("calendar-denied", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("calendar-undetermined", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("location-sequence", "nativra-permissions/background-location/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("batch-resume", "nativra-permissions/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
)


def select_template(family):
    def simctl_list(kind):
        return json.loads(subprocess.check_output(["xcrun", "simctl", "list", kind, "-j"], timeout=120))

    runtimes = simctl_list("runtimes")
    runtimes["runtimes"] = [
        item for item in runtimes["runtimes"]
        if item["name"].startswith("iOS ") and (
            int(item["version"].split(".")[0]) < 26 if family == "pre26"
            else item["version"].split(".")[:2] == ["26", "5"]
        )
    ]
    selected = simulator(simctl_list("devices"), runtimes, kind="iphone")
    print(selected["device_type"], selected["runtime_identifier"])


def execute(*command, cwd=ROOT, env=None):
    print(f"+ {shlex.join(map(str, command))}", flush=True)
    result = subprocess.run(command, cwd=cwd, env=env, check=False)
    print(f"Exit status: {result.returncode}", flush=True)
    return result.returncode


def gradle(*arguments, env=None):
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    extra_args = []
    merged_env = env
    if sys.platform == "linux":
        dk_init = os.environ.get("DARWINKIT_KMP_INIT_SCRIPT", "").strip()
        xtool_work = os.environ.get("XTOOL_WORK", "").strip()
        if dk_init and xtool_work:
            extra_args = [
                "--init-script", dk_init,
                "--dependency-verification=lenient",
                "-Porg.gradle.java.installations.auto-download=false",
                "-Pkotlin.compiler.execution.strategy=in-process",
                "-Pkotlin.native.disableCompilerDaemon=true",
                "-Pkotlin.native.jvmArgs=-Xmx4g",
                "-Pkotlin.native.cacheKind=none",
                "-Pkotlin.native.binary.enableDebugTransparentStepping=false",
                "-Pkotlin.disableSwiftPMImport=true",
                f"-Pkotlin.native.home={Path(xtool_work) / 'kn'}",
            ]
            merged_env = dict(os.environ if env is None else env)
            merged_env["APP"] = "nativecmpkit"
            merged_env["XTOOL_FIXTURE_CENTRAL_MIRROR"] = "1"
    return execute(
        wrapper, "--continue", "--no-daemon", "--no-configuration-cache", "--no-build-cache",
        "--max-workers=1", "--console=plain",
        "--init-script", "scripts/ci/fresh-tests.init.gradle.kts",
        "--init-script", "scripts/ci/daemon-jvm.init.gradle.kts",
        *extra_args,
        *arguments, env=merged_env,
    )


def project_task(module, task):
    if module.startswith("nativra-permissions/"):
        module = module.replace("/", ":nativra-permissions-", 1)
    return f":{module}:{task}"


def task(module, name):
    return project_task(f"nativra-{module}", name)


def test_options(selectors):
    return [argument for selector in selectors for argument in ("--tests", selector)]


def bind_ios_cross_origin_fixture(root, *, bundle_id, signed_hash, plist_hash, inherited):
    """Post-sign/install hook for ios_ui_application's exact cross-origin focus.

    The historical fixture accepts only its complete iOS method envelope when
    binding an app. This fresh supplementary attempt exercises only headers;
    it is validated below as cross-origin evidence, never as that full matrix.
    """
    import webview_content_policy_fixture as wk_content
    fixture = wk_content.OwnedContentPolicyFixture(methods=wk_content.IOS_METHODS)
    try:
        fixture.bind_application(root, bundle_id=bundle_id, signed_hash=signed_hash, plist_hash=plist_hash)
        return fixture, fixture.launch_environment(inherited)
    except BaseException:
        fixture.close()
        raise


def finish_ios_cross_origin_fixture(fixture, *, root, bundle_id, signed_hash, plist_hash, native_pid):
    """Close independently and authenticate the supplementary receipt to the real host."""
    import webview_content_policy_fixture as wk_content
    try:
        fixture.close()
    finally:
        receipt = fixture.receipt()
        output_dir = root / OUTPUT
        output_dir.mkdir(parents=True, exist_ok=True)
        (output_dir / "ios-cross-origin-authorization-receipt.json").write_text(
            json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    binding = receipt.get("native_binding", {})
    expected = {"bundle_id": bundle_id, "signed_application_executable_sha256": signed_hash,
                "application_plist_sha256": plist_hash, "launch_environment_process_local_only": True}
    for key, source in (("fixture_source_sha256", wk_content.SOURCE),
                        ("native_source_sha256", wk_content.NATIVE_SOURCE),
                        ("native_helper_sha256", wk_content.NATIVE_HELPER)):
        expected[key] = hashlib.sha256((root / source).read_bytes()).hexdigest()
    if (type(native_pid) is not int or native_pid <= 0 or binding != expected
            or receipt.get("process_sha256") != wk_content.process_sha256(native_pid)
            or receipt.get("nonce_sha256") != fixture.nonce_sha256
            or receipt.get("closed") is not True or receipt.get("fixture_error") is not False
            or receipt.get("refusals") != 0 or receipt.get("owned_sockets") != 0
            or not receipt.get("cleanup") or any(value is not True for value in receipt["cleanup"].values())):
        raise ValueError("Cross-origin fixture did not retain the actual app/process/nonce and clean shutdown")
    # The native method has strict zero-auth assertions. This independent receipt
    # check is also required; it cannot replace the host's KGP/JUnit testcase gate.
    consumer_path = str(root / "tests/consumer")
    sys.path.insert(0, consumer_path)
    try:
        from verify_cross_origin_authorization import require_zero_cross_origin_authorization
        require_zero_cross_origin_authorization(receipt["methods"])
    finally:
        sys.path.remove(consumer_path)
    return receipt


def create_ios_cookie_fixture(root, *, token, material):
    """Pre-sign hook: caller owns ephemeral DNS and simulator CA trust leases.

    Put fixture.ats_domains into the test-only plist before signing. Never use
    NSAllowsArbitraryLoads or a WK challenge-handler TLS bypass for this test.
    """
    from cookie_native_wire_fixture import OwnedCookieNativeWireFixture
    fixture = OwnedCookieNativeWireFixture(root=root, token=token, certificate=material.certificate,
        private_key=material.private_key, trust_anchor=material.trust_anchor)
    try:
        fixture.start()
    except BaseException:
        fixture.close()
        raise
    return fixture


def bind_ios_cookie_fixture(fixture, *, app, bundle_id, simulator_id, inherited):
    """Post-sign/install hook. The normal host must verify installed bytes first."""
    fixture.bind_native(platform="ios", binary=app / "NativraLibraryTests", plist=app / "Info.plist",
                        bundle_id=bundle_id, simulator_id=simulator_id)
    environment = dict(inherited)
    for name, value in fixture.launch_environment().items():
        child = "SIMCTL_CHILD_" + name
        if environment.get(child) not in (None, value) or environment.get(name) not in (None, value):
            raise ValueError("Inherited cookie fixture environment conflicts with this fresh attempt")
        environment[child] = value
    return environment


def finish_ios_cookie_fixture(fixture, *, native_pid):
    """Host finally hook, before deleting its own DNS/CA/material leases."""
    try:
        fixture.close()
    finally:
        receipt = fixture.receipt()
        output_dir = ROOT / OUTPUT
        output_dir.mkdir(parents=True, exist_ok=True)
        (output_dir / "ios-cookie-wire-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    fixture.assert_complete()
    if (type(native_pid) is not int or native_pid <= 0
            or receipt.get("process_sha256") != hashlib.sha256(str(native_pid).encode("ascii")).hexdigest()):
        raise ValueError("Cookie wire process differs from the actual owned UIKit launch")
    return receipt


def _x86sim_target_spec(module, ktest_filter=None):
    module_dir = f"nativra-{module}"
    kexe = f"{module_dir}/build/bin/iosSimulatorArm64/debugTest/test.kexe"
    return f"{module_dir}={kexe}::{ktest_filter}" if ktest_filter else f"{module_dir}={kexe}"


def _x86sim_app_spec(module, ktest_filter=None):
    module_dir = f"nativra-{module}"
    kexe = f"{module_dir}/build/bin/iosSimulatorArm64/applicationDebugTest/application.kexe"
    return f"{module_dir}={kexe}::{ktest_filter}" if ktest_filter else f"{module_dir}={kexe}"


X86SIM_PRIVACY_SCENARIOS = (
    ("calendar-full", "nativra-permissions/calendar", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("calendar-write", "nativra-permissions/calendar", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("calendar-denied", "nativra-permissions/calendar", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("calendar-undetermined", "nativra-permissions/calendar", "nativra-permissions/calendar/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("location-sequence", "nativra-permissions/background-location", "nativra-permissions/background-location/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
    ("batch-resume", "nativra-permissions", "nativra-permissions/build/bin/iosSimulatorArm64/debugTest/test.kexe"),
)


def darwinkit_x86sim_ios_lane(lane):
    """Link and run iosSimulatorArm64 KMP test.kexe & foreground UIKit application.kexe suites on ubuntu-24.04 via DarwinKit + x86sim."""
    if lane == "macos-ios26-libraries":
        link_modules = (*IOS_LIBRARIES, "webview")
        link_rc = gradle(*(task(m, "linkDebugTestIosSimulatorArm64") for m in link_modules))
        if link_rc:
            return link_rc
        targets = [*(_x86sim_target_spec(m) for m in IOS_LIBRARIES),
                   _x86sim_target_spec("webview", "*CookieManagerMainThreadTest*")]
        privacies = [f"{sc}={mod}={kexe}" for sc, mod, kexe in X86SIM_PRIVACY_SCENARIOS]
        return execute(
            sys.executable, "-B", "scripts/ci/darwinkit_x86sim_kmp_runner.py",
            *(arg for spec in targets for arg in ("--target", spec)),
            *(arg for spec in privacies for arg in ("--privacy", spec)),
            "--receipt", OUTPUT / "darwinkit-x86sim-kmp-receipt.json",
        )

    if lane == "macos-ios26-focused":
        link_rc = gradle(
            task("file-picker", "linkDebugTestIosSimulatorArm64"),
            task("file-picker", "linkApplicationDebugTestIosSimulatorArm64"),
            task("webview", "linkApplicationDebugTestIosSimulatorArm64"),
            task("ui", "linkDebugTestIosSimulatorArm64"),
            task("ui", "linkApplicationDebugTestIosSimulatorArm64"),
        )
        if link_rc:
            return link_rc
        picker_filter = ",".join([
            "*FilePickerSelectionLimitTest*",
            "*PickerContractTest*",
            "*IosPickerContractTest*",
            "*DocumentPickerDelegateTest*",
            "*FileSaverStagingTest*",
        ])
        targets = [
            _x86sim_target_spec("file-picker", picker_filter),
            _x86sim_target_spec("ui"),
        ]
        apps = [
            _x86sim_app_spec("file-picker", "*FileSaverStagingFailurePresentationTest*,*PhotoPickerCancellationTest*"),
            _x86sim_app_spec("ui", "*UIImageMemoryDiagnosticsTest*,*DragAnimationAndHighlightTest*,*DampedDragLifecycleRegressionTest*,*LiquidGlassAccessibilityPolicyTest*,*NativeBarOwnershipTest*,*NativeBarPostSettleTest*,*NativeBarScrollAndKeyboardTest*,*TabBarAppearanceTest*,*TopBarTypographyTest*"),
        ]
        return execute(
            sys.executable, "-B", "scripts/ci/darwinkit_x86sim_kmp_runner.py",
            "--fidelity", "fast",
            *(arg for spec in targets for arg in ("--target", spec)),
            *(arg for spec in apps for arg in ("--app", spec)),
            "--timeout", "600",
            "--receipt", OUTPUT / "darwinkit-x86sim-kmp-receipt.json",
        )

    if lane == "macos15-pre26-ios":
        link_rc = gradle(
            task("ui", "linkApplicationDebugTestIosSimulatorArm64"),
            task("ui", "linkDebugTestIosSimulatorArm64"),
            task("cupertino-icons", "linkDebugTestIosSimulatorArm64"),
            task("permissions/calendar", "linkDebugTestIosSimulatorArm64"),
        )
        if link_rc:
            return link_rc
        import library_tests as lt
        targets = [
            _x86sim_target_spec("cupertino-icons"),
            _x86sim_target_spec("permissions/calendar"),
            _x86sim_target_spec("ui"),
        ]
        apps = [
            _x86sim_app_spec("ui", lt.ui_application_focus_filter("ui-native-adaptive-pre26")),
        ]
        return execute(
            sys.executable, "-B", "scripts/ci/darwinkit_x86sim_kmp_runner.py",
            "--fidelity", "fast",
            *(arg for spec in targets for arg in ("--target", spec)),
            *(arg for spec in apps for arg in ("--app", spec)),
            "--timeout", "600",
            "--receipt", OUTPUT / "darwinkit-x86sim-kmp-receipt.json",
        )

    # macos-ios26-uikit-apps on Linux DarwinKit: link and execute foreground UIKit .app suites on 2x screen.
    import library_tests as lt
    raw_ios_filter = os.environ.get("IOS_TARGET_FILTER", "").strip()
    ios_filter = {item.strip() for item in raw_ios_filter.split(",") if item.strip()} if raw_ios_filter else None

    def want(tag: str) -> bool:
        return ios_filter is None or tag in ios_filter

    link_modules = [
        m for m, tags in (
            ("webview", ("webview", "edge-swipes", "inline-media")),
            ("share", ("share",)),
            ("ui", ("ui", "ui-bars", "dropdown")),
            ("file-picker", ("file-picker",)),
            ("cupertino-icons", ("cupertino-icons",)),
        )
        if any(want(t) for t in tags)
    ]
    if link_modules:
        link_rc = gradle(*(task(m, "linkApplicationDebugTestIosSimulatorArm64") for m in link_modules))
        if link_rc:
            return link_rc
    if want("camera-picker"):
        camera_link_rc = gradle(
            "--init-script", "nativra-camera-picker/verification/camera.init.gradle",
            "-PnativraCameraApplication=true",
            task("camera-picker", "linkCameraVerificationDebugTestIosSimulatorArm64"),
        )
        if camera_link_rc:
            return camera_link_rc
    apps = []
    if want("share"):
        apps.append(_x86sim_app_spec("share"))
    if want("webview"):
        apps.append(_x86sim_app_spec("webview", lt.ui_application_focus_filter(lt.IOS_WEBVIEW_UIKIT_FOCUS)))
    if want("cupertino-icons"):
        apps.append(_x86sim_app_spec("cupertino-icons", "*CupertinoIconNativeAccessibilityTest*"))
    if want("camera-picker"):
        apps.append(
            "nativra-camera-picker=nativra-camera-picker/build/bin/iosSimulatorArm64/cameraVerificationDebugTest/cameraVerification.kexe::*IosCameraThreadingTest*,*IosCameraOutputTest*,*IosCameraAuthorizationAndBoundaryTest*"
        )
    if want("ui"):
        apps.append(_x86sim_app_spec("ui"))
    elif want("ui-bars"):
        apps.append(_x86sim_app_spec("ui", "*NativeBarOwnershipTest*,*NativeBarMeasurementTest*,*NativeBarPostSettleTest*"))
    if want("file-picker"):
        apps.append(_x86sim_app_spec("file-picker"))
    dropdown_apps = []
    if want("dropdown"):
        dropdown_apps.append(_x86sim_app_spec("ui", "*NativeDropDownOutsideInputTest*,*NativeDropDownLifecycleTest*"))
    webview_kexe = "nativra-webview/build/bin/iosSimulatorArm64/applicationDebugTest/application.kexe"
    webview_xcuis = []
    if want("edge-swipes"):
        webview_xcuis.append(f"edge-swipes=nativra-webview={webview_kexe}")
    if want("inline-media"):
        webview_xcuis.append(f"inline-media=nativra-webview={webview_kexe}")
    return execute(
        sys.executable, "-B", "scripts/ci/darwinkit_x86sim_kmp_runner.py",
        "--fidelity", "fast",
        *(arg for spec in apps for arg in ("--app", spec)),
        *(arg for spec in dropdown_apps for arg in ("--dropdown-app", spec)),
        *(arg for spec in webview_xcuis for arg in ("--webview-xcui", spec)),
        "--timeout", "900",
        "--receipt", OUTPUT / "darwinkit-x86sim-kmp-receipt.json",
    )


def ios_lane(lane, udid):
    if udid == "darwinkit-x86sim":
        return darwinkit_x86sim_ios_lane(lane)
    simulator_option = f"-PnativraSimulatorDevice={udid}"
    library_test = "iosSimulatorArm64Test"
    app_test = "iosSimulatorArm64ApplicationTest"
    if lane == "macos-ios26-libraries":
        libraries = gradle(simulator_option, *(task(module, library_test) for module in IOS_LIBRARIES))
        cookies = gradle(simulator_option, task("webview", library_test),
                         "--tests", "*CookieManagerMainThreadTest*")
        privacy = 0
        for scenario, binary in IOS_PRIVACY_SCENARIOS:
            privacy |= execute(
                sys.executable, "-B", "scripts/ci/ios_privacy_simctl_fixture.py",
                "--binary", binary, "--simulator", udid, "--scenario", scenario,
                "--receipt", OUTPUT / f"ios-privacy-{scenario}.json",
            )
        return libraries or cookies or privacy

    if lane == "macos-ios26-focused":
        picker_app = execute(
            sys.executable, "-B", "scripts/ci/library_tests.py", "run", "--suite", "ios",
            "--module", "nativra-file-picker", "--focus", "picker-ios-native-ownership",
            "--simulator", udid, "--timeout", "1800",
            "--output", "build/ci-verification/platform-acceptance-ios-picker",
        )
        saver_failure = execute(
            sys.executable, "-B", "scripts/ci/library_tests.py", "run", "--suite", "ios",
            "--module", "nativra-file-picker", "--focus", "picker-ios-saver-failure-presentation",
            "--simulator", udid, "--timeout", "1800",
            "--output", "build/ci-verification/platform-acceptance-ios-saver-failure",
        )
        photo_cancel = execute(
            sys.executable, "-B", "scripts/ci/library_tests.py", "run", "--suite", "ios",
            "--module", "nativra-file-picker", "--focus", "picker-ios-provider-cancellation",
            "--simulator", udid, "--timeout", "1800",
            "--output", "build/ci-verification/platform-acceptance-ios-photo-cancel",
        )
        picker_lib = gradle(
            simulator_option, task("file-picker", library_test),
            *test_options([
                "*FilePickerSelectionLimitTest*",
                "*PickerContractTest*",
                "*IosPickerContractTest*",
                "*DocumentPickerDelegateTest*",
                "*FileSaverStagingTest*",
            ]),
        )
        # Cold Kotlin/Native linking gets its own --no-daemon JVM, as in pre26.
        # The bounded native fixture run starts only after that JVM has exited.
        webview_link = gradle(simulator_option, task("webview", "linkApplicationDebugTestIosSimulatorArm64"))
        if webview_link:
            return webview_link
        import library_tests as lt
        content_policy = gradle(
            simulator_option, task("webview", app_test),
            *test_options(lt.ui_application_focus_filter(lt.content_policy.IOS_FOCUS).split(",")),
        )
        cross_origin = gradle(
            simulator_option, task("webview", app_test),
            *test_options(lt.ui_application_focus_filter(lt.IOS_WEBVIEW_CROSS_ORIGIN_FOCUS).split(",")),
        )
        # The application host binds/launches/closes the fixture AFTER signing;
        # constructing a fixture in this Gradle parent cannot own the native app.
        cross_origin_verify = execute(
            sys.executable, "-B", "tests/consumer/verify_cross_origin_authorization.py",
            OUTPUT / "ios-cross-origin-authorization-receipt.json",
        ) if cross_origin == 0 else cross_origin
        cookie_wire = gradle(
            simulator_option, "-PnativraCookieWireAcceptance=true", task("webview", app_test),
            *test_options(lt.ui_application_focus_filter(lt.IOS_WEBVIEW_COOKIE_WIRE_FOCUS).split(",")),
        )
        image_darwin = execute(
            sys.executable, "-B", "scripts/ci/library_tests.py", "run", "--suite", "ios",
            "--module", "nativra-ui", "--focus", "ios-native-image-allocation-profile-recovery",
            "--simulator", udid, "--timeout", "1800",
            "--output", "build/ci-verification/platform-acceptance-ios-image-darwin",
        )
        return (
            picker_app or saver_failure or photo_cancel or picker_lib
            or content_policy or cross_origin or cross_origin_verify or cookie_wire or image_darwin
        )

    if lane == "macos15-pre26-ios":
        # Separate cold Kotlin/Native linking from simulator app execution so
        # the --no-daemon linker JVM releases RAM before CoreSimulator and
        # Instruments xctrace run on 3-vCPU macos-15 runners.
        link = gradle(simulator_option, task("ui", "linkApplicationDebugTestIosSimulatorArm64"))
        if link:
            return link
        import library_tests as lt
        app = gradle(
            simulator_option, task("ui", app_test),
            *test_options(lt.ui_application_focus_filter("ui-native-adaptive-pre26").split(",")),
        )
        libs = gradle(simulator_option, *(task(module, library_test) for module in
                      ("cupertino-icons", "permissions/calendar")))
        return app or libs

    # The ordinary UI host already invokes the owned UIImage memory diagnostic
    # harness. It records tool availability, allocation rows and PID-specific
    # leaks in its receipt independently of the Kotlin test outcome.
    import camera_ios_ownership_native_focus as camera_focus

    import library_tests as lt
    webview = gradle(simulator_option, task("webview", app_test),
                     *test_options(lt.ui_application_focus_filter(lt.IOS_WEBVIEW_UIKIT_FOCUS).split(",")))
    webview_xcui = 0
    webview_binary = "nativra-webview/build/bin/iosSimulatorArm64/applicationDebugTest/application.kexe"
    for scenario in ("edge-swipes", "inline-media"):
        webview_xcui |= execute(
            sys.executable, "-B", "scripts/ci/ios_webview_xcui_runner.py",
            "--binary", webview_binary, "--simulator", udid, "--scenario", scenario,
            "--receipt", OUTPUT / f"ios-webview-xcui-{scenario}.json",
        )
    # Separate cold Kotlin/Native linking from UIKit app execution so the
    # --no-daemon linker JVM releases RAM before CoreSimulator launches each
    # ComposeUIViewController app on 3-vCPU macOS runners.
    apps_link = gradle(
        simulator_option,
        *(task(module, "linkApplicationDebugTestIosSimulatorArm64") for module in ("share", "ui", "file-picker")),
    )
    apps = apps_link
    if apps_link == 0:
        for module in ("share", "ui", "file-picker"):
            apps |= gradle(simulator_option, task(module, app_test))
    camera = gradle(
        simulator_option, "--init-script", camera_focus.INIT_SCRIPT,
        f"-P{camera_focus.FOCUS_PROPERTY}={camera_focus.FOCUS}", *camera_focus.native_request(),
    )
    camera_extra = gradle(
        simulator_option, "--init-script", "nativra-camera-picker/verification/camera.init.gradle",
        "-PnativraCameraApplication=true", task("camera-picker", app_test),
    )
    return webview or webview_xcui or apps or camera or camera_extra


def run_macos_share_leaks_stress(env):
    """Build appkit_stress_post_task65 and execute 2,000 live-picker cycles under /usr/bin/leaks."""
    crate_dir = ROOT / "nativra-share/native"
    build = subprocess.run(
        ["cargo", "test", "--locked", "--test", "appkit_stress_post_task65", "--no-run", "--message-format=json"],
        cwd=crate_dir, env=env, capture_output=True, text=True, check=False,
    )
    if build.stderr:
        print(build.stderr, end="", flush=True)
    if build.returncode != 0:
        return build.returncode
    executable = None
    for line in build.stdout.splitlines():
        try:
            record = json.loads(line)
        except json.JSONDecodeError:
            continue
        if (record.get("reason") == "compiler-artifact"
                and record.get("target", {}).get("name") == "appkit_stress_post_task65"
                and record.get("executable")):
            executable = record["executable"]
    if not executable:
        print("Could not locate compiled appkit_stress_post_task65 binary", flush=True)
        return 1
    leaks_env = {
        **env,
        "NATIVRA_STRESS_LIVE_PICKER": "1",
        "NATIVRA_STRESS_LIVE_PICKER_CYCLES": "2000",
        "MallocStackLogging": "1",
        "MallocScribble": "1",
        "MallocPreScribble": "1",
        "MallocGuardEdges": "1",
    }
    command = ["/usr/bin/leaks", "--atExit", "--", executable]
    print(f"+ {shlex.join(command)}", flush=True)
    result = subprocess.run(
        command, cwd=crate_dir, env=leaks_env,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, check=False,
    )
    OUTPUT.mkdir(parents=True, exist_ok=True)
    report = OUTPUT / "macos-share-leaks-report.txt"
    report.write_text(result.stdout, encoding="utf-8")
    print(result.stdout, end="", flush=True)
    print(f"Exit status: {result.returncode}", flush=True)
    zero_leaks = re.search(r"Process\s+\d+:\s+0\s+leaks?\s+for\s+0\s+total\s+leaked\s+bytes", result.stdout)
    if result.returncode != 0 or zero_leaks is None:
        print("macOS share leaks stress failed or did not report 0 leaks for 0 total leaked bytes", flush=True)
        return result.returncode or 1
    return 0


def desktop_lane(lane):
    macos = lane == "macos-desktop-and-appkit"
    selectors = [
        "*StartupTest",
        "*NativeCacheProcessIntegrationTest*",
        "*MimeFilterRegressionTest*",
        "*NativeMimeFilterBoundaryTest*",
        "*NativeParentWindowBoundaryTest*",
        "DesktopCookieManagerTest",
        "DesktopCookieRequestParityTest",
        "DesktopCookieExpiryParityTest",
        "DesktopCookieLoopbackParityTest",
        "JavaFxCookieIntegrationTest",
    ]
    env = os.environ.copy()
    cargo_bin = Path(env.get("CARGO_HOME") or Path.home() / ".cargo") / "bin"
    env["PATH"] = os.pathsep.join(filter(None, (str(cargo_bin), env.get("PATH"))))
    env["NATIVRA_NATIVE_UI_TESTS"] = "true"
    checker_dylib = None
    if macos and sys.platform == "linux":
        # Running on ubuntu-24.04 via DarwinKit (0 macos-* runners): cross-build and verify
        # both macOS JNI crates cleanly; native AppKit/leaks runtime execution requires macOS.
        status = 0
        for target_platform in ("macos-arm64", "macos-x64"):
            for module in ("nativra-file-picker", "nativra-share"):
                out_dir = Path("build/platform-acceptance/darwinkit-jni") / module / target_platform
                status |= execute(
                    sys.executable, "-B", "scripts/native/artifacts.py", "build",
                    "--module", module,
                    "--platform", target_platform,
                    "--output", str(out_dir),
                    "--version", "0.1.0-SNAPSHOT",
                    "--allow-darwinkit-cross",
                    env=env,
                )
        return status
    if macos:
        selectors += ["*State*", "*Content*", "*MacOsShareCoroutineLifecycleTest*", "*MacOsSelectedServiceOutcomeTest*"]
        if not env.get("DEVELOPER_DIR"):
            env["DEVELOPER_DIR"] = subprocess.check_output(
                ["xcode-select", "--print-path"], env=env, text=True, timeout=30,
            ).strip()
        candidate = Path(env["DEVELOPER_DIR"]) / "usr/lib/libMainThreadChecker.dylib"
        if candidate.is_file():
            checker_dylib = str(candidate)
        with (ROOT / "rust-toolchain.toml").open("rb") as config:
            channel = tomllib.load(config)["toolchain"]["channel"]
        rustc = ("rustup", "run", channel, "rustc")
        for command in (
            ("xcrun", "--sdk", "macosx", "--find", "clang"),
            ("cc", "--version"),
            (*rustc, "--version"),
        ):
            status = execute(*command, env=env)
            if status:
                return status
        # The JNI cache tests invoke rustc directly, so check the Darwin linker
        # through the same entry point instead of relying on Cargo's settings.
        with tempfile.TemporaryDirectory(prefix="nativra-rust-link-") as directory:
            source = Path(directory) / "link_probe.rs"
            source.write_text('pub extern "C" fn probe() {}\n', encoding="utf-8")
            status = execute(*rustc, "--crate-type=cdylib", source, "-o", source.with_suffix(".dylib"), env=env)
            if status:
                return status
    checker = 0
    if macos and checker_dylib is not None:
        checker = gradle(
            "--init-script", "scripts/ci/macos-main-thread-checker.init.gradle.kts",
            f"-PnativraMainThreadChecker={checker_dylib}",
            task("file-picker", "desktopTest"),
            *test_options(["*NativeParentWindowBoundaryTest*"]),
            env=env,
        )
        checker_xml = next(
            (ROOT / "nativra-file-picker/build/test-results/desktopTest").glob(
                "*NativeParentWindowBoundaryTest*.xml"
            ),
            None,
        )
        if checker_xml is not None:
            OUTPUT.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(checker_xml, OUTPUT / f"macos-main-thread-checker-{checker_xml.name}")
    desktop = gradle(task("file-picker", "desktopTest"), task("share", "desktopTest"),
                     task("webview", "desktopTest"), *test_options(selectors), env=env)
    sample = gradle(":sample:common:desktopTest", env=env)
    picker = execute("cargo", "test", "--locked", cwd=ROOT / "nativra-file-picker/native", env=env)
    if macos:
        share = run_macos_share_leaks_stress(env)
    else:
        share = execute("cargo", "test", "--locked", cwd=ROOT / "nativra-share/native", env=env)
    return checker or desktop or sample or picker or share


def linux_wayland_lane():
    """Run WebView & picker witnesses on Weston Wayland/XWayland, plus live GTK FileChooser portal tests on owned Xvfb."""
    import picker_dialog_context as portal_context
    import time

    env = os.environ.copy()
    cargo_bin = Path(env.get("CARGO_HOME") or Path.home() / ".cargo") / "bin"
    env["PATH"] = os.pathsep.join(filter(None, (str(cargo_bin), env.get("PATH"))))
    webview = gradle(
        task("webview", "desktopTest"),
        *test_options(["*DesktopWebViewStartupTest*"]),
        env=env,
    )
    wayland_picker = gradle(
        task("file-picker", "desktopTest"),
        *test_options([
            "*LinuxPickerBackendWitnessTest*",
            "*MimeFilterRegressionTest*",
            "*NativeMimeFilterBoundaryTest*",
            "*DocumentFilterBoundaryAcceptanceTest*",
        ]),
        env=env,
    )
    wayland_xml_dir = OUTPUT / "wayland-picker-junit"
    wayland_xml_dir.mkdir(parents=True, exist_ok=True)
    for xml_file in sorted((ROOT / "nativra-file-picker/build/test-results/desktopTest").glob("TEST-*.xml")):
        shutil.copyfile(xml_file, wayland_xml_dir / xml_file.name)
    # Run the interactive xdotool/XTEST GTK FileChooser portal tests on an owned Xvfb
    # display so XSetInputFocus / getwindowfocus / XTEST work deterministically without
    # disturbing the Weston Wayland compositor used by the Wayland witnesses above.
    portal_output = ROOT / "build/ci-verification/platform-acceptance-linux-wayland-portal"
    portal_output.mkdir(parents=True, exist_ok=True)
    plan = {
        "suite": "desktop",
        "explicit_test_focus": "picker-linux-portal-functionality",
        "expected": [{"module": "nativra-file-picker", "test_source_files": [portal_context.SOURCE]}],
    }
    xvfb_display = ":99"
    xvfb_proc = subprocess.Popen(
        ["Xvfb", xvfb_display, "-screen", "0", "1280x800x24", "-nolisten", "tcp"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    prior_display = os.environ.get("DISPLAY")
    prior_gdk = os.environ.get("GDK_BACKEND")
    picker_status = 1
    portal = None
    try:
        for _ in range(100):
            if subprocess.run(["xdpyinfo", "-display", xvfb_display], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                break
            time.sleep(0.05)
        os.environ["DISPLAY"] = xvfb_display
        os.environ["GDK_BACKEND"] = "x11"
        portal = portal_context.OwnedPickerPortal(ROOT, portal_output, plan)
        portal.start()
        portal_env = dict(portal.environment or env)
        portal_env["PATH"] = env["PATH"]
        portal_env["DISPLAY"] = xvfb_display
        portal_env["NATIVRA_NATIVE_UI_TESTS"] = "true"
        picker_status = gradle(
            task("file-picker", "desktopTest"),
            *test_options([
                "*NativeLinuxPortalFunctionalityTest*",
                "*NativePickerComposeLifetimeTest*",
            ]),
            env=portal_env,
        )
    finally:
        try:
            if portal is not None:
                portal.close()
        finally:
            if prior_display is None:
                os.environ.pop("DISPLAY", None)
            else:
                os.environ["DISPLAY"] = prior_display
            if prior_gdk is None:
                os.environ.pop("GDK_BACKEND", None)
            else:
                os.environ["GDK_BACKEND"] = prior_gdk
            xvfb_proc.terminate()
            try:
                xvfb_proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                xvfb_proc.kill()
                xvfb_proc.wait(timeout=5)
        if portal is not None and portal.receipt is not None:
            OUTPUT.mkdir(parents=True, exist_ok=True)
            (OUTPUT / "linux-wayland-portal-receipt.json").write_text(
                json.dumps(portal.receipt, indent=2) + "\n", encoding="utf-8",
            )
    picker_rust = execute("cargo", "test", "--locked", cwd=ROOT / "nativra-file-picker/native", env=env)
    share_rust = execute("cargo", "test", "--locked", cwd=ROOT / "nativra-share/native", env=env)
    return webview or wayland_picker or picker_status or picker_rust or share_rust


def retain_android_reports(module, selection, status):
    root = Path(f"nativra-{module}")
    reports = sorted((root / ANDROID_RESULTS).rglob("TEST-*.xml"))
    destination = root / "build/test-results/connectedAndroidDeviceTest" / selection
    for report in reports:
        copy = destination / report.relative_to(root / ANDROID_RESULTS)
        copy.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(report, copy)
    if not reports:
        print(f"{module}/{selection}: no Android instrumentation XML found", flush=True)
    return status or (0 if reports else 1)


def android_lane(api):
    device_task = "connectedAndroidDeviceTest"
    raw_filter = os.environ.get("ANDROID_FOCUS_FILTER", "").strip()
    focus_filter = {item.strip() for item in raw_filter.split(",") if item.strip()} if raw_filter else None
    if api == 34:
        serial = os.environ["ANDROID_SERIAL"]
        status = 0
        # These classes own their fixtures on API 34. Camera and Share's device
        # tests require the repository's signed helper APKs on API 35.
        for module, selection, classname in (
            ("io", "api-34-kmpfile", "io.github.nativra.io.KmpFileDeviceTest"),
            ("io", "api-34-cloudtree", "io.github.nativra.io.AndroidIoCloudTreeMetadataTest"),
            ("webview", "api-34", "io.github.nativra.ui.web.AndroidWebViewHistoryDeviceTest"),
            ("webview", "api-34-cross-origin-auth", "io.github.nativra.ui.web.AndroidCrossOriginAuthorizationTest"),
            ("file-picker", "api-34-saver-activity", "io.github.nativra.picker.FileSaverActivityDeviceTest"),
            ("file-picker", "api-34-save-destination", "io.github.nativra.picker.SaveDestinationDeviceTest"),
            ("file-picker", "api-34-photo-selection-limits", "io.github.nativra.picker.AndroidPhotoSelectionLimitDeviceTest"),
            ("permissions/core", "api-34-request-plan", "io.github.nativra.permissions.AndroidPermissionPlanDeviceTest"),
            ("navigation", "api-34-nav-back", "io.github.nativra.navigation.AndroidAdaptiveNavigationBackTest"),
            ("share", "api-34-chooser-outcome", "io.github.nativra.share.AndroidShareChooserOutcomeTest"),
            ("geo", "api-34-location-ownership", "io.github.nativra.geo.AndroidLocationOwnershipTest"),
            ("ui", "api-34-date-transaction", "io.github.nativra.ui.datepicker.CompactDateTransactionAcceptanceTest"),
            ("ui", "api-34-dropdown", "io.github.nativra.ui.dropdown.MaterialDropdownAcceptanceTest"),
        ):
            if focus_filter is not None and selection not in focus_filter:
                continue
            result = gradle(f"-PnativraAndroidDeviceSerial={serial}",
                            f"-Pandroid.testInstrumentationRunnerArguments.class={classname}",
                            task(module, device_task))
            status |= retain_android_reports(module, selection, result)
        if focus_filter is None or "api-34-scenario" in focus_filter:
            camera_scenario = gradle(
                "-I", "nativra-camera-picker/verification/camera.init.gradle",
                "-PnativraCameraScenario=true",
                f"-PnativraAndroidDeviceSerial={serial}",
                "-Pandroid.testInstrumentationRunnerArguments.class=io.github.nativra.camerapicker.AndroidCameraScenarioTest",
                f":nativra-camera-picker:{device_task}",
            )
            status |= retain_android_reports("camera-picker", "api-34-scenario", camera_scenario)
        return status

    status = 0
    for module, focus in (
        ("camera-picker", "android-camera-provider-contracts"),
        ("camera-picker", "android-camera-real-restoration-dont-keep"),
        ("camera-picker", "android-camera-callback-substitution"),
        ("share", "android-share-uri-grants"),
        ("io", "android-io-provider-lifecycle"),
        ("io", "android-io-named-external-storage"),
        ("io", "android-io-controlled-remote"),
        ("permissions/core", "android-permission-lifecycle-grant-api35"),
        ("permissions/core", "android-permission-lifecycle-revoke-api35"),
        ("permissions/core", "android-storage-api35-normal"),
        ("permissions/core", "android-storage-api35-all-files"),
        ("permissions/core", "android-permission-location-api35"),
        ("permissions/core", "android-media-selection"),
        ("webview", "webview-content-policy-android"),
        ("webview", "android-cross-origin-authorization"),
        ("webview", "android-webview-request-state"),
        ("webview", "android-webview-stop-redirect-recovery"),
        ("file-picker", "android-photo-selection-limits"),
    ):
        if focus_filter is not None and focus not in focus_filter:
            continue
        from android_device_tests import wait_for_owned_ports_release
        if not wait_for_owned_ports_release():
            print("Owned emulator ports did not release; stop the sequential lane", flush=True)
            return 1
        safe_module = module.replace("/", "-")
        result = execute(sys.executable, "-B", "scripts/ci/android_device_tests.py", "run", "--api-level", "35",
                         "--module", f"nativra-{module}", "--focus", focus,
                         "--output", f"build/ci-verification/platform-acceptance-android-{safe_module}-{focus}")
        status |= retain_android_reports(module, f"api-35-{focus}", result)
    if focus_filter is not None and "android-host-tests" not in focus_filter:
        return status
    host_task, modules = CONTRACT["androidHostTest"]
    host = gradle(
        *(project_task(module, host_task) for module in modules
          if module.startswith("nativra-permissions/")),
        ":sample:common:testAndroidHostTest",
    )
    return status or host


def build006():
    repo = Path("build/verification-repo")
    version = "0.1.0-preview.1"
    desktop_task, modules = CONTRACT["desktop"]
    desktop_args = [project_task(module, desktop_task) for module in modules] + [":sample:common:desktopTest"]
    if sys.platform == "linux" and not os.environ.get("NATIVRA_PICKER_PORTAL_PID"):
        # Interactive GTK FileChooser portal tests require OwnedPickerPortal (verified in linux-wayland-portal-and-webview),
        # and headless stock-OpenJFX Linux runners lack a GStreamer audio sink / adopted OpenJFX socket cancel patch.
        desktop_args.append("-PnativraExcludeLinuxPortalTests=true")
        desktop_args.append("-PnativraBuild006LinuxHeadless=true")
    tests = gradle(*desktop_args)
    env = os.environ.copy()
    cargo_home = Path(env.get("CARGO_HOME") or Path.home() / ".cargo")
    env["PATH"] = os.pathsep.join(filter(None, (str(cargo_home / "bin"), env.get("PATH"))))
    for native_dir in ("nativra-file-picker/native", "nativra-share/native"):
        fetched = execute("cargo", "fetch", "--locked", cwd=ROOT / native_dir, env=env)
        if fetched:
            return fetched
    cache_roots = sorted((cargo_home / "registry/cache").glob("*")) if (cargo_home / "registry/cache").is_dir() else []
    if not cache_roots:
        print("Missing public Cargo registry cache for native license collection", flush=True)
        return 1
    notices_dir = ROOT / "build/native-notices"
    if notices_dir.exists() and not notices_dir.is_symlink():
        shutil.rmtree(notices_dir)
    prepare_cmd = [sys.executable, "-B", "tests/consumer/stage_verification_publications.py", "--prepare-only"]
    for cache_root in cache_roots:
        prepare_cmd += ["--registry-cache", str(cache_root)]
    notices = execute(*prepare_cmd, env=env)
    if notices:
        return notices
    staged = gradle("stageVerificationPublications", ":sample:common:linkDebugFrameworkIosSimulatorArm64",
                    "-PnativraVerification=true", "-PnativraVerificationTargets=desktop",
                    f"-Pnativra.version={version}")
    if staged:
        return staged

    header = Path("sample/common/build/bin/iosSimulatorArm64/debugFramework/Nativra.framework/Headers/Nativra.h")
    shutil.copyfile(header, OUTPUT / header.name)
    sys.path.insert(0, str(ROOT / "tests/consumer"))
    from verify_artifacts import GROUP, native_filename

    if sys.platform == "linux":
        platform = {"ARM64": "linux-arm64", "X64": "linux-x64"}[os.environ["RUNNER_ARCH"]]
    else:
        platform = {"ARM64": "macos-arm64", "X64": "macos-x64"}[os.environ["RUNNER_ARCH"]]
    inventory = execute(sys.executable, "tests/consumer/verify_artifacts.py", "--repository", repo,
                        "--version", version, "--target", "desktop", "--native-platform", platform,
                        "--expected-native-revision", os.environ["GITHUB_SHA"],
                        "--output", OUTPUT / "publication-artifacts.json")
    arguments = ["--framework-header", header]
    for module in ("core", "io", "file-picker", "share"):
        coordinate = f"nativra-{module}-desktop"
        jar = repo.joinpath(*GROUP.split("."), coordinate, version, f"{coordinate}-{version}.jar")
        arguments += [f"--{module}-jar", jar]
        if module in ("file-picker", "share"):
            filename = native_filename(f"nativra-{module}", platform)
            exports = OUTPUT / f"{module}-jni-exports.txt"
            with tempfile.TemporaryDirectory() as directory, zipfile.ZipFile(jar) as archive:
                binary = Path(directory) / filename
                binary.write_bytes(archive.read(f"native/{platform}/{filename}"))
                nm_cmd = ["nm", "-D", "--defined-only", binary] if sys.platform == "linux" else ["xcrun", "nm", "-gU", binary]
                symbols = subprocess.check_output(nm_cmd, timeout=30)
                exports.write_bytes(symbols)
            arguments += [f"--{module}-exports", exports]
    api = execute(sys.executable, "tests/consumer/check_public_api_contract.py", *arguments)
    abi_check = gradle("checkKotlinAbi")
    return tests or inventory or api or abi_check


def abi_dump_lane():
    update = gradle("updateKotlinAbi")
    if update:
        return update
    identity = json.loads((ROOT / "docs/migration/current-identity.json").read_text(encoding="utf-8"))
    modules = identity["modules"]
    summary = []
    missing = []
    for module in modules:
        api_dir = ROOT / module["source_directory"] / "api"
        files = sorted(str(p.relative_to(ROOT)) for p in api_dir.rglob("*") if p.is_file()) if api_dir.is_dir() else []
        if not files:
            missing.append(module["source_directory"])
        summary.append({"module": module["new_artifact"], "directory": module["source_directory"], "files": files})
    OUTPUT.mkdir(parents=True, exist_ok=True)
    (OUTPUT / "abi-dump-inventory.json").write_text(
        json.dumps({"module_count": len(modules), "missing": missing, "modules": summary}, indent=2) + "\n",
        encoding="utf-8",
    )
    if missing:
        print(f"Missing generated ABI dumps for publishable modules: {missing}", flush=True)
        return 1
    maps_api = ROOT / "nativra-maps/api"
    if maps_api.exists():
        print("Non-publishable :nativra-maps unexpectedly produced an api/ directory", flush=True)
        return 1
    return gradle("checkKotlinAbi")


def main():
    os.chdir(ROOT)
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="lane", required=True)
    commands.add_parser("simulator-template").add_argument("family", choices=("26.5", "pre26"))
    for lane in IOS_LANES:
        commands.add_parser(lane).add_argument("--simulator", required=True)
    commands.add_parser(ANDROID_LANE).add_argument("--android-api", required=True, type=int, choices=(34, 35))
    for lane in (*DESKTOP_LANES, LINUX_WAYLAND_LANE, BUILD_LANE, ABI_DUMP_LANE):
        commands.add_parser(lane)
    args = parser.parse_args()

    if args.lane == "simulator-template":
        select_template(args.family)
        return 0
    OUTPUT.mkdir(parents=True, exist_ok=True)
    if args.lane in IOS_LANES:
        return ios_lane(args.lane, args.simulator)
    if args.lane in DESKTOP_LANES:
        return desktop_lane(args.lane)
    if args.lane == LINUX_WAYLAND_LANE:
        return linux_wayland_lane()
    if args.lane == ANDROID_LANE:
        return android_lane(args.android_api)
    if args.lane == ABI_DUMP_LANE:
        return abi_dump_lane()
    return build006()


if __name__ == "__main__":
    raise SystemExit(main())

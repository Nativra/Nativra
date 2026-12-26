import json
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

import workflow_matrix as m


class WorkflowMatrixTests(unittest.TestCase):
    def test_read_only_cli_preflights_each_host_and_refuses_unowned_android_discovery(self):
        results = [m.preflight_plans(profile) for profile in ("core", "browser", "apple", "windows", "extended")]
        planned = {row["slot"] for result in results for row in result["slots"]}
        declared = {row["slot"] for row in m.matrix("all")["include"]}
        self.assertEqual(declared - {"android-device-api35"}, planned)
        for profile in ("android-camera-callback-substitution", "android-io-controlled-remote"):
            result = m.preflight_plans(profile)
            self.assertEqual(["android-device-api35"], [row["slot"] for row in result["slots"]])
            results.append(result)
        for result in results:
            self.assertTrue(result["source_only"])
            self.assertEqual(0, result["Gradle_builds_executed"])
            self.assertEqual(0, result["library_tests_executed"])
            for row in result["slots"]:
                self.assertEqual("plan", row["command"][3])
                self.assertNotIn("run", row["command"])
                self.assertEqual(0, row["exit_code"])
        for profile in ("all", "android-device"):
            with self.subTest(profile=profile), self.assertRaisesRegex(
                ValueError, r"preflight failed for android-device-api35; exit 2",
            ):
                m.preflight_plans(profile)

    def test_related_slider_cli_preflight_keeps_exact_focus_and_module_selection(self):
        for profile in ("ios-slider-remaining", "ios-slider-structure"):
            result = m.preflight_plans(profile)
            slot, = result["slots"]
            matrix_row, = m.matrix(profile)["include"]
            command = slot["command"]
            self.assertEqual("nativra-ui", command[command.index("--module") + 1])
            self.assertEqual(matrix_row["test-focus"], command[command.index("--focus") + 1])
            self.assertEqual("ios", command[command.index("--suite") + 1])

    def test_tooling_and_consumer_only_profiles_never_request_library_preflight_or_builds(self):
        with patch.object(m.subprocess, "run", side_effect=AssertionError("must not execute")):
            for profile in ("tooling", "consumer-core-io", "consumer-webview"):
                self.assertEqual([], m.preflight_plans(profile)["slots"])

    def test_invalid_cli_or_empty_wrong_suite_plan_fails_before_host_outputs(self):
        for code, stdout in ((2, ""), (0, "{}"), (0, json.dumps({"suite": "desktop", "expected": [1]}))):
            with self.subTest(code=code, stdout=stdout), patch.object(m.subprocess, "run",
                    return_value=subprocess.CompletedProcess([], code, stdout, "private diagnostic")):
                with self.assertRaises(ValueError) as failure:
                    m.preflight_plans("ios-slider-remaining")
                self.assertNotIn("private diagnostic", str(failure.exception))
        workflow = (Path(m.__file__).resolve().parents[2] / ".github/workflows/gradle.yml").read_text()
        self.assertLess(workflow.index('preflight = workflow_matrix.preflight_plans(os.environ["PROFILE"])'),
                        workflow.index('with open(os.environ["GITHUB_OUTPUT"], "a")'))

    def test_all_has_exact_eleven_distinct_slots_including_native_android(self):
        rows = m.matrix("all")["include"]
        self.assertEqual(11, len(rows))
        self.assertEqual(11, len({row["slot"] for row in rows}))
        self.assertEqual({"desktop", "android-host", "android-device", "ios", "js", "wasm"}, {row["suite"] for row in rows})

    def test_incremental_profiles_cover_all_without_repeating_slots(self):
        slots = [row["slot"] for profile in ("core", "browser", "apple", "windows", "extended", "android-device")
                 for row in m.matrix(profile)["include"]]
        self.assertEqual(len(slots), len(set(slots)))
        self.assertEqual(set(m.PROFILES["all"]), set(slots))

    def test_core_is_bounded_and_not_an_android_device_claim(self):
        self.assertEqual(["desktop", "android-host"], [row["suite"] for row in m.matrix("core")["include"]])

    def test_native_android_has_one_fixed_api_abi_and_runner_not_user_input(self):
        rows = m.matrix("android-device")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("android-device", rows[0]["suite"])
        self.assertEqual("ubuntu-24.04", rows[0]["runner"])
        self.assertEqual("x64", rows[0]["arch"])
        self.assertEqual("35", rows[0]["emulator-api"])

    def test_android_webview_diagnostic_does_not_repeat_passing_io_or_known_picker_failure(self):
        rows = m.matrix("android-webview")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("android-device-api35", rows[0]["slot"])
        self.assertEqual("android-device", rows[0]["suite"])
        self.assertEqual("nativra-webview", rows[0]["test-modules"])
        self.assertNotIn("test-modules", m.matrix("android-device")["include"][0])

    def test_tooling_selects_no_library_execution(self):
        self.assertEqual({"include": []}, m.matrix("tooling"))

    def test_partial_consumer_selects_no_duplicate_library_or_other_host_suites(self):
        self.assertEqual({"include": []}, m.matrix("consumer-core-io"))
        self.assertNotIn("consumer-core-io", m.MODULE_SUBSETS)

    def test_targeted_native_profiles_do_not_repeat_successful_other_hosts(self):
        self.assertEqual(["ios-iphone"], [row["slot"] for row in m.matrix("ios")["include"]])
        self.assertEqual("nativra-ui", m.matrix("ios-ui")["include"][0]["test-modules"])
        cache = m.matrix("windows-cache")["include"]
        self.assertEqual(1, len(cache))
        self.assertEqual("desktop-windows-x64", cache[0]["slot"])
        self.assertEqual("nativra-file-picker,nativra-share", cache[0]["test-modules"])

    def test_windows_share_loader_recovery_never_repeats_the_accepted_picker_or_other_hosts(self):
        rows = m.matrix("windows-share-loader")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("desktop-windows-x64", rows[0]["slot"])
        self.assertEqual("nativra-share", rows[0]["test-modules"])
        rows[0]["test-modules"] = "nativra-file-picker"
        self.assertEqual("nativra-share", m.matrix("windows-share-loader")["include"][0]["test-modules"])
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_windows_share_boundaries_are_five_fixed_methods_not_unrelated_bridge_replay(self):
        rows = m.matrix("windows-share-boundaries")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("desktop-windows-x64", rows[0]["slot"])
        self.assertEqual("nativra-share", rows[0]["test-modules"])
        self.assertEqual("native-share-boundaries", rows[0]["test-focus"])
        for profile in ("all", "windows-cache", "windows-share-loader"):
            self.assertTrue(all("test-focus" not in r for r in m.matrix(profile)["include"]))
        rows[0]["test-focus"] = "arbitrary"
        self.assertEqual("native-share-boundaries", m.matrix("windows-share-boundaries")["include"][0]["test-focus"])

    def test_date_transactions_select_only_required_browser_or_device_slots_and_four_methods(self):
        for profile, slots in (("ui-date-browser", ["browser-js", "browser-wasm"]),
                               ("ui-date-js", ["browser-js"]),
                               ("ui-date-platforms", ["browser-js", "browser-wasm", "android-device-api35"]),
                               ("ui-date-wasm", ["browser-wasm"]),
                               ("ui-date-android", ["android-device-api35"])):
            rows = m.matrix(profile)["include"]
            self.assertEqual(slots, [r["slot"] for r in rows])
            self.assertTrue(all(r["test-modules"] == "nativra-ui" and
                                r["test-focus"] == "material-date-transaction" for r in rows))
        self.assertTrue(all("test-focus" not in r for r in m.matrix("all")["include"]))

    def test_browser_picker_acceptance_runs_only_both_changed_browser_targets(self):
        rows = m.matrix("browser-picker")["include"]
        self.assertEqual(["browser-js", "browser-wasm"], [row["slot"] for row in rows])
        self.assertTrue(all(row["test-modules"] == "nativra-file-picker" for row in rows))
        rows[0]["test-modules"] = "nativra-io"
        self.assertEqual("nativra-file-picker", m.matrix("browser-picker")["include"][0]["test-modules"])
        for profile in ("browser", "all"):
            self.assertTrue(all("test-modules" not in row for row in m.matrix(profile)["include"]))
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_public_browser_webview_acceptance_does_not_repeat_other_modules_or_native_hosts(self):
        rows = m.matrix("webview-browser")["include"]
        self.assertEqual(["browser-js", "browser-wasm"], [row["slot"] for row in rows])
        self.assertEqual(["js", "wasm"], [row["suite"] for row in rows])
        self.assertTrue(all(row["test-modules"] == "nativra-webview" for row in rows))
        rows[0]["test-modules"] = "nativra-share"
        self.assertEqual("nativra-webview", m.matrix("webview-browser")["include"][0]["test-modules"])
        self.assertEqual("nativra-webview", m.matrix("webview-desktop")["include"][0]["test-modules"])
        for profile in ("browser", "all"):
            self.assertTrue(all("test-modules" not in row for row in m.matrix(profile)["include"]))
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_wasm_only_webview_recovery_preserves_accepted_js_and_complete_profiles(self):
        rows = m.matrix("webview-wasm")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("browser-wasm", rows[0]["slot"])
        self.assertEqual("wasm", rows[0]["suite"])
        self.assertEqual("nativra-webview", rows[0]["test-modules"])
        rows[0]["test-modules"] = "nativra-share"
        self.assertEqual("nativra-webview", m.matrix("webview-wasm")["include"][0]["test-modules"])
        self.assertEqual(["browser-js", "browser-wasm"],
                         [row["slot"] for row in m.matrix("webview-browser")["include"]])
        for profile in ("core", "browser", "apple", "all"):
            self.assertTrue(all("test-modules" not in row for row in m.matrix(profile)["include"]))

    def test_browser_share_callback_scope_does_not_replay_unchanged_android_or_other_libraries(self):
        rows = m.matrix("share-browser")["include"]
        self.assertEqual(["browser-js", "browser-wasm"], [row["slot"] for row in rows])
        self.assertTrue(all(row["test-modules"] == "nativra-share" for row in rows))
        rows[0]["test-modules"] = "nativra-webview"
        self.assertEqual("nativra-share", m.matrix("share-browser")["include"][0]["test-modules"])
        self.assertTrue(all("test-modules" not in row for row in m.matrix("browser")["include"]))
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_navigation_geo_profile_requests_only_the_two_browser_slots(self):
        rows = m.matrix("navigation-geo")["include"]
        self.assertEqual(["browser-js", "browser-wasm"], [row["slot"] for row in rows])
        self.assertEqual(["js", "wasm"], [row["suite"] for row in rows])
        self.assertTrue(all(row["test-modules"] == "nativra-navigation,nativra-geo" for row in rows))
        self.assertTrue(all(row["runner"] == "ubuntu-24.04" for row in rows))

    def test_jvm_navigation_probe_does_not_repeat_unchanged_browser_native_or_geo_suites(self):
        rows = m.matrix("navigation-desktop")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("desktop-linux-x64", rows[0]["slot"])
        self.assertEqual("desktop", rows[0]["suite"])
        self.assertEqual("ubuntu-24.04", rows[0]["runner"])
        self.assertEqual("nativra-navigation", rows[0]["test-modules"])

    def test_desktop_data_safety_runs_only_the_changed_owners_on_three_os_families(self):
        rows = m.matrix("desktop-data-safety")["include"]
        self.assertEqual(["desktop-linux-x64", "desktop-macos-arm64", "desktop-windows-x64"], [r["slot"] for r in rows])
        self.assertTrue(all(r["suite"] == "desktop" and r["test-modules"] == "nativra-file-picker,nativra-share" for r in rows))
        rows[0]["test-modules"] = "nativra-ui"
        self.assertEqual("nativra-file-picker,nativra-share", m.matrix("desktop-data-safety")["include"][0]["test-modules"])
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_android_resource_safety_is_a_single_host_owner_subset_not_a_device_claim(self):
        rows = m.matrix("android-resource-safety")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("android-host", rows[0]["slot"])
        self.assertEqual("android-host", rows[0]["suite"])
        self.assertEqual("nativra-io,nativra-file-picker-coil", rows[0]["test-modules"])
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_android_coil_fixture_repair_does_not_replay_the_unchanged_io_suite(self):
        rows = m.matrix("android-coil-resource")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("android-host", rows[0]["slot"])
        self.assertEqual("nativra-file-picker-coil", rows[0]["test-modules"])
        self.assertEqual("nativra-io,nativra-file-picker-coil", m.matrix("android-resource-safety")["include"][0]["test-modules"])
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_android_permission_alias_acceptance_runs_only_the_changed_core_host(self):
        rows = m.matrix("android-permission-alias")["include"]
        self.assertEqual(1, len(rows))
        self.assertEqual("android-host", rows[0]["slot"])
        self.assertEqual("android-host", rows[0]["suite"])
        self.assertEqual("nativra-permissions/core", rows[0]["test-modules"])
        rows[0]["test-modules"] = "nativra-io"
        self.assertEqual("nativra-permissions/core", m.matrix("android-permission-alias")["include"][0]["test-modules"])
        self.assertEqual(11, len(m.matrix("all")["include"]))
        self.assertTrue(all("test-modules" not in row for row in m.matrix("all")["include"]))

    def test_jvm_navigation_subset_cannot_mutate_full_or_future_profiles(self):
        selected = m.matrix("navigation-desktop")
        selected["include"][0]["test-modules"] = "nativra-ui"
        self.assertEqual("nativra-navigation", m.matrix("navigation-desktop")["include"][0]["test-modules"])
        for profile in ("core", "browser", "apple", "all"):
            self.assertTrue(all("test-modules" not in row for row in m.matrix(profile)["include"]))
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_navigation_geo_subset_never_reduces_complete_browser_or_all_coverage(self):
        selected = m.matrix("navigation-geo")
        selected["include"][0]["test-modules"] = "nativra-io"
        self.assertEqual("nativra-navigation,nativra-geo", m.matrix("navigation-geo")["include"][0]["test-modules"])
        for profile in ("browser", "all"):
            self.assertTrue(all("test-modules" not in row for row in m.matrix(profile)["include"]))
        self.assertEqual(11, len(m.matrix("all")["include"]))

    def test_changed_navigation_geo_tests_get_all_four_required_runtimes_without_unrelated_suites(self):
        rows = m.matrix("navigation-geo-matrix")["include"]
        self.assertEqual(["desktop-linux-x64", "browser-js", "browser-wasm", "ios-iphone"],
                         [row["slot"] for row in rows])
        self.assertEqual({"desktop", "js", "wasm", "ios"}, {row["suite"] for row in rows})
        self.assertTrue(all(row["test-modules"] == "nativra-navigation,nativra-geo" for row in rows))
        self.assertNotIn("consumer-core-io", {row["slot"] for row in rows})
        self.assertTrue(all(row["suite"] != "android-device" for row in rows))
        for profile in ("core", "browser", "apple", "all"):
            self.assertTrue(all("test-modules" not in row for row in m.matrix(profile)["include"]))

    def test_new_matrix_does_not_mutate_the_browser_only_continuation(self):
        selected = m.matrix("navigation-geo-matrix")
        selected["include"][0]["test-modules"] = "nativra-ui"
        self.assertEqual("nativra-navigation,nativra-geo", m.matrix("navigation-geo-matrix")["include"][0]["test-modules"])
        self.assertEqual(["browser-js", "browser-wasm"],
                         [row["slot"] for row in m.matrix("navigation-geo")["include"]])

    def test_complete_profiles_never_silently_select_a_module_subset(self):
        for profile in set(m.PROFILES) - set(m.MODULE_SUBSETS):
            for row in m.matrix(profile)["include"]:
                with self.subTest(profile=profile, slot=row["slot"]):
                    self.assertNotIn("test-modules", row)

    def test_both_macos_hosts_require_real_native_ui(self):
        rows = [row for row in m.matrix("all")["include"] if row["suite"] == "desktop" and row["slot"].startswith("desktop-macos-")]
        self.assertEqual({"arm64", "x64"}, {row["arch"] for row in rows})
        self.assertTrue(all(row["native-ui"] == "true" and row["runner"] == "ubuntu-24.04" for row in rows))

    def test_ios_never_silently_substitutes_intel_or_ipad_for_iphone(self):
        rows = [row for row in m.matrix("all")["include"] if row["suite"] == "ios"]
        self.assertEqual({"iphone", "ipad"}, {row["simulator-kind"] for row in rows})
        self.assertTrue(all(row["arch"] == "arm64" and row["runner"] == "ubuntu-24.04" for row in rows))

    def test_unknown_or_shell_shaped_profiles_are_rejected(self):
        for profile in ("", "Core", "all; echo unsafe", "${{ inputs.runner }}", "self-hosted"):
            with self.subTest(profile=profile), self.assertRaises(ValueError):
                m.matrix(profile)

    def test_callers_cannot_mutate_future_matrix_results(self):
        selected = m.matrix("core")
        selected["include"][0]["runner"] = "self-hosted"
        self.assertEqual("ubuntu-24.04", m.matrix("core")["include"][0]["runner"])


if __name__ == "__main__":
    unittest.main()

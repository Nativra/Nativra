import json
import tempfile
import unittest
from pathlib import Path

import maven_publish_waves as waves

ROOT = Path(__file__).resolve().parents[2]


class MavenPublishWavesTest(unittest.TestCase):
    def test_waves_partition_current_identity_and_respect_dependencies(self):
        waves.validate_waves(ROOT)
        self.assertEqual(5, len(waves.PUBLISH_WAVES))
        self.assertEqual(23, sum(len(entries) for _, entries in waves.PUBLISH_WAVES))

    def test_gradle_tasks_for_all_and_each_wave(self):
        self.assertEqual(["publishToMavenCentral"], waves.gradle_tasks_for_wave("all"))
        wave1 = waves.gradle_tasks_for_wave("wave1-foundation")
        self.assertEqual(5, len(wave1))
        self.assertIn(":nativra-core:publishToMavenCentral", wave1)
        self.assertTrue(all(t.endswith(":publishToMavenCentral") for t in wave1))
        with self.assertRaises(ValueError):
            waves.gradle_tasks_for_wave("nonexistent-wave")

    def test_preflight_artifact_for_wave_uses_wave_representative(self):
        self.assertEqual("nativra-core", waves.preflight_artifact_for_wave("all"))
        self.assertEqual("nativra-core", waves.preflight_artifact_for_wave("wave1-foundation"))
        self.assertEqual("nativra-permissions-core", waves.preflight_artifact_for_wave("wave2-permissions-a"))
        self.assertEqual("nativra-permissions-bluetooth", waves.preflight_artifact_for_wave("wave3-permissions-b"))
        self.assertEqual("nativra-permissions-wifi", waves.preflight_artifact_for_wave("wave4-platform"))
        self.assertEqual("nativra-share", waves.preflight_artifact_for_wave("wave5-ui"))
        with self.assertRaises(ValueError):
            waves.preflight_artifact_for_wave("nonexistent-wave")

    def test_measure_staged_repository_computes_per_wave_and_before_after_metrics(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            version = "0.1.0-alpha.3"
            group_dir = repo / waves.GROUP.replace(".", "/")
            for _wave, entries in waves.PUBLISH_WAVES:
                for _gp, artifact in entries:
                    for suffix in waves.TARGET_SUFFIXES.values():
                        coord = artifact + suffix
                        d = group_dir / coord / version
                        d.mkdir(parents=True, exist_ok=True)
                        (d / f"{coord}-{version}.pom").write_bytes(b"p" * 2048)
                        (d / f"{coord}-{version}.module").write_bytes(b"m" * 4096)
                        (d / f"{coord}-{version}-sources.jar").write_bytes(b"s" * 25_000)
                        (d / f"{coord}-{version}-javadoc.jar").write_bytes(b"j" * 1024)
                        ext = ".jar" if suffix in ("", "-desktop") else ".aar" if suffix == "-android" else ".klib"
                        (d / f"{coord}-{version}{ext}").write_bytes(b"a" * 50_000)
                        # Signature/checksum sidecars should not double-count base_files
                        (d / f"{coord}-{version}.pom.sha1").write_text("0" * 40, encoding="utf-8")

            report = waves.measure_staged_repository(repo, version)
            # 23 modules * 7 targets * 5 base files = 805 base files => 3220 estimated Central upload files
            self.assertEqual(805, report["totals"]["base_files"])
            self.assertEqual(3220, report["totals"]["estimated_central_upload_files"])
            self.assertTrue(report["totals"]["all_waves_under_80mib"])
            self.assertTrue(report["totals"]["all_waves_under_1000_files"])
            self.assertGreater(report["totals"]["size_reduction_vs_alpha2_pct"], 98.0)
            self.assertEqual(5, len(report["waves"]))
            self.assertEqual(5 * 7 * 5 * 4, report["waves"][0]["estimated_central_upload_files"])
            self.assertEqual(3 * 7 * 5 * 4, report["waves"][4]["estimated_central_upload_files"])

            md = waves.render_markdown(report)
            self.assertIn("0.1.0-alpha.3", md)
            self.assertIn("wave1-foundation", md)
            self.assertIn("wave5-ui", md)


if __name__ == "__main__":
    unittest.main()

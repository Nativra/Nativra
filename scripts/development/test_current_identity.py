"""Current branding guards; not compilation, ABI or publication evidence."""
from pathlib import Path
import json
import plistlib
import unittest

from verify_namespace import OLD_IDENTITY


ROOT = Path(__file__).resolve().parents[2]


class CurrentIdentityTest(unittest.TestCase):
    def test_legacy_detection_covers_compiler_and_publication_spellings(self):
        old_jni = 'Java_' + '_'.join(('com', 'mohamedrejeb', 'calf', 'picker', 'abiVersion'))
        alternate_namespace = '.'.join(('io', 'github', 'apdelrahman1911', 'kira', 'picker'))
        alternate_artifact = '-'.join(('kira', 'file', 'picker'))
        old_repository_path = '/'.join(('', 'Apdelrahman1911', 'nativra', 'blob', 'main'))
        for obsolete in (old_jni, alternate_namespace, alternate_artifact, old_repository_path):
            with self.subTest(value=obsolete):
                self.assertIsNotNone(OLD_IDENTITY.search(obsolete))
        for current in ('Java_io_github_nativra_picker_abiVersion',
                        'io.github.nativra.picker', 'nativra-file-picker'):
            with self.subTest(value=current):
                self.assertIsNone(OLD_IDENTITY.search(current))

    def test_library_and_exact_producer_root_use_the_owner_requested_name(self):
        identity = json.loads((ROOT / "docs/migration/current-identity.json").read_bytes())
        self.assertEqual("Nativra", identity["project"])
        self.assertIn('rootProject.name = "Nativra"', (ROOT / "settings.gradle.kts").read_text())
        self.assertIn('check(root.name == "Nativra")', (ROOT / "scripts/ci/stage-core-io.init.gradle.kts").read_text())

    def test_current_docs_and_publication_display_use_the_same_brand(self):
        for name in ("README.md", "docs/index.md", "AGENTS.md"):
            with self.subTest(path=name):
                self.assertTrue((ROOT / name).read_text().startswith("# Nativra"))
        self.assertIn("site_name: 'Nativra'", (ROOT / "mkdocs.yml").read_text())
        self.assertIn('name.set("Nativra - "', (ROOT / "convention-plugins/src/main/kotlin/module.publication.gradle.kts").read_text())

    def test_sample_display_names_and_packages_use_the_current_identity(self):
        self.assertIn('title = "Nativra"', (ROOT / "sample/desktop/src/jvmMain/kotlin/io/github/nativra/sample/desktop/Main.kt").read_text())
        self.assertIn('android:label="Nativra"', (ROOT / "sample/android/src/main/AndroidManifest.xml").read_text())
        for name in ("sample/web-js/src/jsMain/resources/index.html", "sample/web-wasm/src/wasmJsMain/resources/index.html"):
            with self.subTest(path=name):
                self.assertIn("<title>Nativra Demo</title>", (ROOT / name).read_text())
        info = plistlib.loads((ROOT / "sample/ios/Nativra/Info.plist").read_bytes())
        self.assertEqual("Nativra", info["CFBundleDisplayName"])
        show = (ROOT / "sample/common/src/commonMain/kotlin/io.github.nativra.sample/screens/ShowcaseScreen.kt").read_text()
        self.assertIn('title = "About Nativra"', show)

    def test_coordinates_and_public_names_share_the_current_identity(self):
        identity = json.loads((ROOT / "docs/migration/current-identity.json").read_bytes())
        self.assertEqual("io.github.nativra", identity["maven_group"])
        self.assertEqual("io.github.nativra", identity["public_kotlin_namespace"])
        self.assertEqual(23, len(identity["modules"]))
        self.assertLessEqual({"nativra-geo", "nativra-navigation"},
                             {module["new_artifact"] for module in identity["modules"]})
        self.assertTrue(all(m["new_artifact"].startswith("nativra-") and m["gradle_project"].startswith(":nativra-")
                            for m in identity["modules"]))
        self.assertTrue(identity["binary_compatibility_verified"])
        for module in identity["modules"]:
            api_dir = ROOT / module["source_directory"] / "api"
            artifact = module["new_artifact"]
            with self.subTest(module=artifact):
                self.assertTrue((api_dir / "android" / f"{artifact}.api").is_file())
                self.assertTrue((api_dir / "desktop" / f"{artifact}.api").is_file())
                self.assertTrue((api_dir / f"{artifact}.klib.api").is_file())
        self.assertFalse((ROOT / "nativra-maps" / "api").exists())
        build = (ROOT / "build.gradle.kts").read_text()
        self.assertIn('gradleProperty("nativra.version")', build)
        self.assertIn('gradleProperty("nativra.allowPublishing")', build)
        resources = (ROOT / "nativra-cupertino-icons/build.gradle.kts").read_text()
        self.assertIn('packageOfResClass = "io.github.nativra.nativra_cupertino_icons.generated.resources"', resources)

    def test_original_upstream_attribution_is_present(self):
        notice = (ROOT / "NOTICE").read_text()
        self.assertIn("Mohamed Rejeb", notice)
        self.assertIn("Nativra", notice)
        self.assertIn('publish = false', (ROOT / "nativra-share/native/Cargo.toml").read_text())
        self.assertIn('publish = false', (ROOT / "nativra-file-picker/native/Cargo.toml").read_text())


if __name__ == "__main__":
    unittest.main()

import os
from pathlib import Path
import plistlib
import sys
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import darwinkit_linux_env as dk


class DarwinKitLinuxEnvTests(unittest.TestCase):
    def test_extract_mobileprovision_plist_parses_embedded_xml(self):
        sample = {
            "UUID": "11111111-2222-3333-4444-555555555555",
            "TeamIdentifier": ["7CGZ2343AA"],
            "Entitlements": {
                "application-identifier": "7CGZ2343AA.io.github.nativra.sample.debug",
                "get-task-allow": True,
            },
        }
        xml = plistlib.dumps(sample, fmt=plistlib.FMT_XML)
        blob = b"\x30\x82\x01\x00CMSHEADER" + xml + b"\x00\x01CMSTRAILER"
        parsed = dk.extract_mobileprovision_plist(blob)
        self.assertEqual(parsed["TeamIdentifier"], ["7CGZ2343AA"])
        self.assertTrue(parsed["Entitlements"]["get-task-allow"])

    def test_extract_mobileprovision_plist_rejects_corrupt_blob(self):
        with self.assertRaises(ValueError):
            dk.extract_mobileprovision_plist(b"not-a-provisioning-profile")

    def test_extract_macho_embedded_entitlements_parses_aps_environment(self):
        ent = {
            "application-identifier": "7CGZ2343AA.io.github.nativra.sample.debug",
            "aps-environment": "development",
            "get-task-allow": True,
        }
        xml = plistlib.dumps(ent, fmt=plistlib.FMT_XML, sort_keys=True)
        blob = b"\xfa\xde\x71\x71" + (len(xml) + 8).to_bytes(4, "big") + xml
        parsed = dk.extract_macho_embedded_entitlements(b"\xcf\xfa\xed\xfe" + blob + b"\x00\x00")
        self.assertEqual(parsed["aps-environment"], "development")
        self.assertEqual(parsed["application-identifier"], "7CGZ2343AA.io.github.nativra.sample.debug")

    def test_extract_macho_embedded_entitlements_rejects_missing_blob(self):
        with self.assertRaises(ValueError):
            dk.extract_macho_embedded_entitlements(b"\xcf\xfa\xed\xfeNO_ENTITLEMENTS")

    def test_require_ghcr_token_fails_closed_when_missing(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            with self.assertRaises(SystemExit) as ctx:
                dk.require_ghcr_token("ios-kmp")
            self.assertEqual(ctx.exception.code, 1)

    def test_require_ghcr_token_accepts_github_or_ghcr_token(self):
        with mock.patch.dict(os.environ, {"GITHUB_TOKEN": "tok-1"}, clear=True):
            self.assertEqual(dk.require_ghcr_token("ios-kmp"), "tok-1")
        with mock.patch.dict(os.environ, {"GHCR_TOKEN": "tok-2"}, clear=True):
            self.assertEqual(dk.require_ghcr_token("x86sim"), "tok-2")

    def test_default_ghcr_ref_is_private_nativra_package(self):
        self.assertEqual(dk.DEFAULT_GHCR_SDK_REF, "ghcr.io/nativra/darwinkit-apple-sdk:xcode-26")

    def test_pinned_constants_match_darwinkit_v1_2_1_multi_target(self):
        self.assertEqual(dk.PINNED_DARWINKIT_VERSION, "v1.2.1")
        self.assertEqual(dk.PINNED_DARWINKIT_SHA, "cc37c50d2b5fa94e712577b8f4c5a5c4c0f994f0")
        self.assertEqual(dk.PINNED_APPIMAGE_NAME, "darwinkit-1.2.1-x86_64.AppImage")
        self.assertEqual(
            dk.PINNED_APPIMAGE_SHA256,
            "28b2cb24b24df2a680f9b2d402a67a191e6e5ff4cfb8808f75d00ed55aee6e78",
        )
        self.assertEqual(dk.PINNED_KOTLIN_VERSION, "2.4.20")
        self.assertEqual(len(dk.PINNED_APPIMAGE_SHA256), 64)
        self.assertEqual(dk._parse_targets("ios_arm64,ios_simulator_arm64"), ["ios_arm64", "ios_simulator_arm64"])
        self.assertEqual(dk._parse_targets("all_ios"), ["ios_arm64", "ios_simulator_arm64", "ios_x64"])


if __name__ == "__main__":
    unittest.main()

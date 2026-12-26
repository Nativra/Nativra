# SPDX-License-Identifier: Apache-2.0
"""Unit tests for verify_maven_central_preflight.py (offline mocked HTTP, zero live calls)."""
from __future__ import annotations

import base64
from io import BytesIO
import json
from pathlib import Path
import sys
import tempfile
import unittest
from urllib.error import HTTPError, URLError

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_maven_central_preflight as preflight


class _FakeResponse:
    def __init__(self, status: int, body: str):
        self.status = status
        self._body = body.encode("utf-8")

    def read(self) -> bytes:
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class MavenCentralPreflightTest(unittest.TestCase):
    def test_validate_coordinates_accepts_current_repo_group_and_alpha_version(self):
        preflight.validate_coordinates("io.github.nativra", "nativra-core", "0.1.0-alpha.1")

    def test_validate_coordinates_rejects_snapshot_and_mismatched_group(self):
        with self.assertRaisesRegex(preflight.PreflightError, "non-SNAPSHOT"):
            preflight.validate_coordinates("io.github.nativra", "nativra-core", "0.1.0-SNAPSHOT")
        with self.assertRaisesRegex(preflight.PreflightError, "does not declare"):
            preflight.validate_coordinates("io.github.wrongorg", "nativra-core", "0.1.0-alpha.1")

    def test_verify_central_portal_success_uses_bearer_base64_and_unpublished_state(self):
        seen = {}

        def fake_opener(req, timeout=30.0):
            seen["url"] = req.full_url
            seen["method"] = req.get_method()
            seen["auth"] = req.get_header("Authorization")
            return _FakeResponse(200, '{"published": false}')

        receipt = preflight.verify_central_portal(
            namespace="io.github.nativra",
            artifact="nativra-core",
            version="0.1.0-alpha.1",
            username="tok-user",
            password="tok-secret-value",
            opener=fake_opener,
        )
        expected_auth = "Bearer " + base64.b64encode(b"tok-user:tok-secret-value").decode("ascii")
        self.assertEqual(seen["auth"], expected_auth)
        self.assertEqual(seen["method"], "GET")
        self.assertIn("namespace=io.github.nativra", seen["url"])
        self.assertIn("name=nativra-core", seen["url"])
        self.assertIn("version=0.1.0-alpha.1", seen["url"])
        self.assertTrue(receipt["credentials_valid"])
        self.assertTrue(receipt["namespace_authorized"])
        self.assertFalse(receipt["already_published"])
        self.assertNotIn("tok-secret-value", json.dumps(receipt))

    def test_verify_central_portal_fails_fast_on_401_without_leaking_credentials(self):
        def fake_opener(req, timeout=30.0):
            raise HTTPError(req.full_url, 401, "Unauthorized", {}, BytesIO(b'{"error":{"message":"Invalid auth"}}'))

        with self.assertRaises(preflight.PreflightError) as ctx:
            preflight.verify_central_portal(
                namespace="io.github.nativra",
                artifact="nativra-core",
                version="0.1.0-alpha.1",
                username="bad-user",
                password="super-secret-password",
                opener=fake_opener,
            )
        self.assertIn("HTTP 401", str(ctx.exception))
        self.assertNotIn("super-secret-password", str(ctx.exception))

    def test_verify_central_portal_fails_fast_on_403_namespace_refusal(self):
        def fake_opener(req, timeout=30.0):
            raise HTTPError(req.full_url, 403, "Forbidden", {}, BytesIO(b'{"error":{"message":"Namespace not verified"}}'))

        with self.assertRaises(preflight.PreflightError) as ctx:
            preflight.verify_central_portal(
                namespace="io.github.nativra",
                artifact="nativra-core",
                version="0.1.0-alpha.1",
                username="good-user",
                password="secret-password",
                opener=fake_opener,
            )
        self.assertIn("HTTP 403", str(ctx.exception))
        self.assertIn("io.github.nativra", str(ctx.exception))
        self.assertNotIn("secret-password", str(ctx.exception))

    def test_verify_central_portal_rejects_already_published_version(self):
        def fake_opener(req, timeout=30.0):
            return _FakeResponse(200, '{"published": true}')

        with self.assertRaisesRegex(preflight.PreflightError, "already published"):
            preflight.verify_central_portal(
                namespace="io.github.nativra",
                artifact="nativra-core",
                version="0.1.0-alpha.1",
                username="user",
                password="pw",
                opener=fake_opener,
            )

        receipt = preflight.verify_central_portal(
            namespace="io.github.nativra",
            artifact="nativra-core",
            version="0.1.0-alpha.1",
            username="user",
            password="pw",
            allow_published=True,
            opener=fake_opener,
        )
        self.assertTrue(receipt["already_published"])
        self.assertTrue(receipt["namespace_authorized"])

    def test_verify_central_portal_rejects_missing_credentials_and_network_errors(self):
        with self.assertRaisesRegex(preflight.PreflightError, "CENTRAL_USERNAME"):
            preflight.verify_central_portal(
                namespace="io.github.nativra",
                artifact="nativra-core",
                version="0.1.0-alpha.1",
                username="",
                password="pw",
            )
        with self.assertRaisesRegex(preflight.PreflightError, "Could not reach"):
            preflight.verify_central_portal(
                namespace="io.github.nativra",
                artifact="nativra-core",
                version="0.1.0-alpha.1",
                username="user",
                password="pw",
                opener=lambda req, timeout=30.0: (_ for _ in ()).throw(URLError("dns failure")),
            )

    def test_verify_gpg_rejects_missing_or_malformed_material(self):
        with self.assertRaisesRegex(preflight.PreflightError, "SIGNING_KEY"):
            preflight.verify_gpg_signing_material("", "pass")
        with self.assertRaisesRegex(preflight.PreflightError, "SIGNING_PASSPHRASE"):
            preflight.verify_gpg_signing_material("-----BEGIN PGP PRIVATE KEY BLOCK-----", "")
        with self.assertRaisesRegex(preflight.PreflightError, "ASCII-armored"):
            preflight.verify_gpg_signing_material("not-a-pgp-key", "pass")

    def test_main_writes_secret_free_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "preflight.json"
            old_opener = preflight.urlopen
            old_user = preflight.os.environ.get("CENTRAL_USERNAME")
            old_pass = preflight.os.environ.get("CENTRAL_PASSWORD")
            try:
                preflight.urlopen = lambda req, timeout=30.0: _FakeResponse(200, '{"published": false}')
                preflight.os.environ["CENTRAL_USERNAME"] = "u"
                preflight.os.environ["CENTRAL_PASSWORD"] = "p"
                rc = preflight.main([
                    "--namespace", "io.github.nativra",
                    "--version", "0.1.0-alpha.1",
                    "--output", str(out),
                ])
                self.assertEqual(rc, 0)
                data = json.loads(out.read_text(encoding="utf-8"))
                self.assertEqual(data["namespace"], "io.github.nativra")
                self.assertEqual(data["version"], "0.1.0-alpha.1")
                self.assertTrue(data["namespace_authorized"])
            finally:
                preflight.urlopen = old_opener
                if old_user is None:
                    preflight.os.environ.pop("CENTRAL_USERNAME", None)
                else:
                    preflight.os.environ["CENTRAL_USERNAME"] = old_user
                if old_pass is None:
                    preflight.os.environ.pop("CENTRAL_PASSWORD", None)
                else:
                    preflight.os.environ["CENTRAL_PASSWORD"] = old_pass


if __name__ == "__main__":
    unittest.main()

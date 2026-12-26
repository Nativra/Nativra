#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Preflight verification for Sonatype Maven Central Portal credentials, namespace, and GPG key.

Read-only against Sonatype Central Portal: queries only
`GET /api/v1/publisher/published` using HTTP Bearer auth derived from
`CENTRAL_USERNAME:CENTRAL_PASSWORD`. Never uploads artifacts, never modifies
remote state, and never prints credentials, tokens, passphrases, or private keys.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[2]
CENTRAL_PUBLISHED_URL = "https://central.sonatype.com/api/v1/publisher/published"
NAMESPACE_RE = re.compile(r"^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$")
ARTIFACT_RE = re.compile(r"^[a-z][a-z0-9-]+$")
VERSION_RE = re.compile(
    r"^(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?$"
)


class PreflightError(RuntimeError):
    """Actionable preflight failure with zero secret material."""


def validate_coordinates(namespace: str, artifact: str, version: str, *, root: Path = ROOT) -> None:
    if not NAMESPACE_RE.fullmatch(namespace):
        raise PreflightError(f"Invalid Maven namespace format: {namespace!r}")
    if not ARTIFACT_RE.fullmatch(artifact):
        raise PreflightError(f"Invalid Maven artifact format: {artifact!r}")
    if not VERSION_RE.fullmatch(version) or version.upper().endswith("-SNAPSHOT"):
        raise PreflightError(
            f"Invalid non-SNAPSHOT Maven version: {version!r}. "
            "Expected major.minor.patch[-prerelease] without -SNAPSHOT."
        )
    build_gradle = (root / "build.gradle.kts").read_text(encoding="utf-8")
    expected_group_line = f'group = "{namespace}"'
    if expected_group_line not in build_gradle:
        raise PreflightError(
            f"Root build.gradle.kts does not declare {expected_group_line}; "
            "refusing to publish under a mismatched Maven namespace."
        )
    identity_path = root / "docs/migration/current-identity.json"
    if identity_path.is_file():
        identity = json.loads(identity_path.read_text(encoding="utf-8"))
        if identity.get("maven_group") != namespace:
            raise PreflightError(
                f"docs/migration/current-identity.json maven_group={identity.get('maven_group')!r} "
                f"does not match requested namespace {namespace!r}."
            )


def build_bearer_header(username: str, password: str) -> str:
    if not username or not username.strip():
        raise PreflightError("Missing required environment variable CENTRAL_USERNAME.")
    if not password or not password.strip():
        raise PreflightError("Missing required environment variable CENTRAL_PASSWORD.")
    raw = f"{username.strip()}:{password.strip()}".encode("utf-8")
    return "Bearer " + base64.b64encode(raw).decode("ascii")


def verify_central_portal(
    *,
    namespace: str,
    artifact: str,
    version: str,
    username: str,
    password: str,
    allow_published: bool = False,
    endpoint: str = CENTRAL_PUBLISHED_URL,
    timeout: float = 30.0,
    opener=None,
) -> dict:
    if opener is None:
        opener = urlopen
    auth_header = build_bearer_header(username, password)
    query = urlencode({"namespace": namespace, "name": artifact, "version": version})
    url = f"{endpoint}?{query}"
    request = Request(
        url,
        method="GET",
        headers={
            "Authorization": auth_header,
            "Accept": "application/json",
            "User-Agent": "Nativra-Central-Preflight/1.0",
        },
    )
    try:
        with opener(request, timeout=timeout) as response:
            status = response.status if hasattr(response, "status") else response.getcode()
            body = response.read().decode("utf-8", errors="replace")
    except HTTPError as error:
        detail = _safe_error_summary(error.read().decode("utf-8", errors="replace"))
        if error.code == 401:
            raise PreflightError(
                "Sonatype Central Portal authentication failed (HTTP 401): "
                "CENTRAL_USERNAME / CENTRAL_PASSWORD user token is invalid or revoked."
                + (f" Portal detail: {detail}" if detail else "")
            ) from None
        if error.code == 403:
            raise PreflightError(
                f"Sonatype Central Portal namespace authorization failed (HTTP 403): "
                f"namespace {namespace!r} is not verified or not authorized for the configured "
                "CENTRAL_USERNAME / CENTRAL_PASSWORD token."
                + (f" Portal detail: {detail}" if detail else "")
            ) from None
        raise PreflightError(
            f"Sonatype Central Portal preflight returned unexpected HTTP {error.code}."
            + (f" Portal detail: {detail}" if detail else "")
        ) from None
    except URLError as error:
        raise PreflightError(f"Could not reach Sonatype Central Portal API: {error.reason}") from None

    if status != 200:
        raise PreflightError(f"Sonatype Central Portal preflight returned unexpected HTTP {status}.")
    try:
        payload = json.loads(body)
    except json.JSONDecodeError as error:
        raise PreflightError(f"Sonatype Central Portal returned non-JSON response: {error.msg}") from None

    if not isinstance(payload, dict) or not isinstance(payload.get("published"), bool):
        raise PreflightError(
            "Sonatype Central Portal response did not include boolean 'published' field; "
            "cannot confirm namespace authorization."
        )
    if payload["published"] and not allow_published:
        raise PreflightError(
            f"Coordinate '{namespace}:{artifact}:{version}' is already published on Maven Central "
            "(immutable). Choose a new version before publishing."
        )
    return {
        "endpoint": endpoint,
        "namespace": namespace,
        "artifact": artifact,
        "version": version,
        "http_status": status,
        "credentials_valid": True,
        "namespace_authorized": True,
        "already_published": payload["published"],
    }


def _safe_error_summary(body: str) -> str:
    text = body.strip()
    if not text:
        return ""
    try:
        parsed = json.loads(text)
        if isinstance(parsed, dict):
            if isinstance(parsed.get("error"), dict) and isinstance(parsed["error"].get("message"), str):
                return parsed["error"]["message"][:200]
            if isinstance(parsed.get("message"), str):
                return parsed["message"][:200]
    except json.JSONDecodeError:
        pass
    first_line = text.splitlines()[0].strip()
    return first_line[:200]


def verify_gpg_signing_material(signing_key: str, passphrase: str) -> dict:
    if not signing_key or not signing_key.strip():
        raise PreflightError("Missing required environment variable SIGNING_KEY.")
    if not passphrase:
        raise PreflightError("Missing required environment variable SIGNING_PASSPHRASE.")
    if "BEGIN PGP PRIVATE KEY BLOCK" not in signing_key:
        raise PreflightError(
            "SIGNING_KEY does not contain an ASCII-armored PGP private key block "
            "('-----BEGIN PGP PRIVATE KEY BLOCK-----')."
        )
    gpg = shutil.which("gpg")
    if not gpg:
        raise PreflightError("Required 'gpg' executable not found on PATH for signing preflight.")

    with tempfile.TemporaryDirectory(prefix="nck-gpg-preflight-") as home:
        os.chmod(home, 0o700)
        env = {**os.environ, "GNUPGHOME": home}
        imp = subprocess.run(
            [gpg, "--batch", "--yes", "--import"],
            input=signing_key.encode("utf-8"),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            timeout=30,
            check=False,
        )
        if imp.returncode != 0:
            raise PreflightError("Failed to import SIGNING_KEY into ephemeral GPG keyring.")
        listed = subprocess.run(
            [gpg, "--batch", "--with-colons", "--list-secret-keys"],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            timeout=30,
            check=False,
        )
        fingerprints = [
            line.split(":")[9]
            for line in listed.stdout.decode("utf-8", errors="replace").splitlines()
            if line.startswith("fpr:") and len(line.split(":")) > 9 and line.split(":")[9]
        ]
        if listed.returncode != 0 or not fingerprints:
            raise PreflightError("Imported SIGNING_KEY did not yield a usable GPG secret key.")

        probe = Path(home) / "probe.txt"
        sig = Path(home) / "probe.txt.asc"
        probe.write_text("nativra-gpg-preflight\n", encoding="utf-8")
        signed = subprocess.run(
            [
                gpg,
                "--batch",
                "--yes",
                "--pinentry-mode",
                "loopback",
                "--passphrase-fd",
                "0",
                "--armor",
                "--detach-sign",
                "--output",
                str(sig),
                str(probe),
            ],
            input=(passphrase + "\n").encode("utf-8"),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            timeout=30,
            check=False,
        )
        if signed.returncode != 0 or not sig.is_file():
            raise PreflightError(
                "GPG test signature failed — verify SIGNING_KEY and SIGNING_PASSPHRASE match."
            )
        verified = subprocess.run(
            [gpg, "--batch", "--verify", str(sig), str(probe)],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            timeout=30,
            check=False,
        )
        if verified.returncode != 0:
            raise PreflightError("GPG verification of the test signature failed.")
        return {
            "gpg_verified": True,
            "key_fingerprint_suffix": fingerprints[0][-8:],
        }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--namespace", required=True, help="Target Maven Central namespace (groupId).")
    parser.add_argument("--version", required=True, help="Target non-SNAPSHOT publication version.")
    parser.add_argument("--artifact", default="nativra-core", help="Representative artifact ID to check.")
    parser.add_argument(
        "--allow-published",
        action="store_true",
        help="Do not fail if the checked coordinate is already published (useful for quota diagnostics).",
    )
    parser.add_argument("--verify-gpg", action="store_true", help="Also verify SIGNING_KEY + SIGNING_PASSPHRASE.")
    parser.add_argument("--output", type=Path, help="Optional JSON receipt path (contains no secrets).")
    args = parser.parse_args(argv)

    try:
        validate_coordinates(args.namespace, args.artifact, args.version)
        receipt = verify_central_portal(
            namespace=args.namespace,
            artifact=args.artifact,
            version=args.version,
            username=os.environ.get("CENTRAL_USERNAME", ""),
            password=os.environ.get("CENTRAL_PASSWORD", ""),
            allow_published=args.allow_published,
        )
        if args.verify_gpg:
            receipt.update(
                verify_gpg_signing_material(
                    os.environ.get("SIGNING_KEY", ""),
                    os.environ.get("SIGNING_PASSPHRASE", ""),
                )
            )
    except PreflightError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1

    encoded = json.dumps(receipt, indent=2) + "\n"
    if args.output is not None:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(encoded, encoding="utf-8")
    print(encoded, end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

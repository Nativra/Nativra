#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Diagnose Sonatype Central Portal deployment state, quota headers, and optionally drop stale deployments.

Safety guarantees:
- Never prints or writes credentials, bearer tokens, or authorization headers.
- Never attempts to delete or alter any deployment in PUBLISHED or PUBLISHING state.
- With --cleanup-stale, only deletes deployments explicitly confirmed as FAILED or
  unreleased VALIDATED (USER_MANAGED).
"""
from __future__ import annotations

import argparse
import base64
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

PUBLISHER_API = "https://central.sonatype.com/api/v1/publisher"
KNOWN_DEPLOYMENTS = (
    ("0.1.0-alpha.1", "e4912922-c3b7-4395-9dfe-8fad42bf7e9d"),
    ("0.1.0-alpha.2", "68adc400-8494-40d1-8224-1adbedba6402"),
)
DELETABLE_STATES = frozenset({"FAILED", "VALIDATED"})
PROTECTED_STATES = frozenset({"PUBLISHED", "PUBLISHING", "VALIDATING", "PENDING"})
SAFE_HEADER_PREFIXES = (
    "content-type",
    "x-ratelimit",
    "retry-after",
    "x-quota",
    "x-central",
    "x-sonatype",
    "date",
)


def build_bearer(username: str, password: str) -> str:
    if not username or not username.strip():
        raise ValueError("Missing CENTRAL_USERNAME")
    if not password or not password.strip():
        raise ValueError("Missing CENTRAL_PASSWORD")
    raw = f"{username.strip()}:{password.strip()}".encode("utf-8")
    return "Bearer " + base64.b64encode(raw).decode("ascii")


def _safe_headers(headers) -> dict[str, str]:
    if not headers:
        return {}
    out: dict[str, str] = {}
    for key, value in headers.items():
        lk = key.lower()
        if any(lk.startswith(prefix) for prefix in SAFE_HEADER_PREFIXES):
            out[lk] = str(value)[:200]
    return out


def _safe_body(raw: str) -> object:
    text = raw.strip()
    if not text:
        return None
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return text[:400]


def api_request(
    url: str,
    *,
    method: str,
    auth_header: str,
    timeout: float = 30.0,
    opener=None,
) -> dict:
    if opener is None:
        opener = urlopen
    req = Request(
        url,
        method=method,
        headers={
            "Authorization": auth_header,
            "Accept": "application/json",
            "User-Agent": "Nativra-Quota-Diagnostics/1.0",
        },
        data=b"" if method == "POST" else None,
    )
    try:
        with opener(req, timeout=timeout) as resp:
            status = getattr(resp, "status", None) or resp.getcode()
            body = resp.read().decode("utf-8", errors="replace")
            return {
                "url": url,
                "method": method,
                "http_status": status,
                "headers": _safe_headers(getattr(resp, "headers", None)),
                "body": _safe_body(body),
            }
    except HTTPError as err:
        body = err.read().decode("utf-8", errors="replace")
        return {
            "url": url,
            "method": method,
            "http_status": err.code,
            "headers": _safe_headers(getattr(err, "headers", None)),
            "body": _safe_body(body),
        }
    except URLError as err:
        return {
            "url": url,
            "method": method,
            "http_status": None,
            "error": str(err.reason)[:200],
        }


def diagnose(
    *,
    namespace: str,
    artifact: str,
    versions: list[str],
    deployment_ids: list[str],
    username: str,
    password: str,
    cleanup_stale: bool = False,
    api_base: str = PUBLISHER_API,
    opener=None,
) -> dict:
    auth = build_bearer(username, password)
    report: dict = {
        "diagnosed_at_utc": datetime.now(timezone.utc).isoformat(),
        "namespace": namespace,
        "artifact": artifact,
        "published_checks": [],
        "deployment_statuses": [],
        "discovery_probes": [],
        "cleanup_stale_requested": cleanup_stale,
        "cleanup_actions": [],
    }

    for version in versions:
        qs = urlencode({"namespace": namespace, "name": artifact, "version": version})
        res = api_request(
            f"{api_base}/published?{qs}",
            method="GET",
            auth_header=auth,
            opener=opener,
        )
        res["version"] = version
        report["published_checks"].append(res)

    seen_ids: list[str] = []
    for dep_id in deployment_ids:
        dep_id = dep_id.strip()
        if dep_id and dep_id not in seen_ids:
            seen_ids.append(dep_id)

    # Probe read-only deployment listing / usage endpoints if exposed by Central Portal API.
    for method, suffix in (
        ("GET", "deployments"),
        ("GET", "deployments/files"),
        ("POST", "deployments/files"),
        ("GET", "status"),
    ):
        probe = api_request(
            f"{api_base}/{suffix}",
            method=method,
            auth_header=auth,
            opener=opener,
        )
        report["discovery_probes"].append(probe)
        body = probe.get("body")
        if isinstance(body, dict):
            for key in ("deployments", "items", "content"):
                items = body.get(key)
                if isinstance(items, list):
                    for item in items:
                        if isinstance(item, dict):
                            did = item.get("deploymentId") or item.get("id")
                            if isinstance(did, str) and did and did not in seen_ids:
                                seen_ids.append(did)
        elif isinstance(body, list):
            for item in body:
                if isinstance(item, dict):
                    did = item.get("deploymentId") or item.get("id")
                    if isinstance(did, str) and did and did not in seen_ids:
                        seen_ids.append(did)

    for dep_id in seen_ids:
        qs = urlencode({"id": dep_id})
        status_res = api_request(
            f"{api_base}/status?{qs}",
            method="POST",
            auth_header=auth,
            opener=opener,
        )
        status_res["deployment_id"] = dep_id
        body = status_res.get("body")
        state = body.get("deploymentState") if isinstance(body, dict) else None
        status_res["deployment_state"] = state
        report["deployment_statuses"].append(status_res)

        if cleanup_stale:
            if state in DELETABLE_STATES:
                drop_res = api_request(
                    f"{api_base}/deployment/{dep_id}",
                    method="DELETE",
                    auth_header=auth,
                    opener=opener,
                )
                drop_res["deployment_id"] = dep_id
                drop_res["previous_state"] = state
                drop_res["action"] = "deleted"
                report["cleanup_actions"].append(drop_res)
            else:
                report["cleanup_actions"].append({
                    "deployment_id": dep_id,
                    "state": state,
                    "action": "skipped_protected",
                })

    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--namespace", default="io.github.nativra")
    parser.add_argument("--artifact", default="nativra-core")
    parser.add_argument("--version", action="append", dest="versions", default=[])
    parser.add_argument("--deployment-id", action="append", dest="deployment_ids", default=[])
    parser.add_argument("--cleanup-stale", action="store_true")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args(argv)

    versions = args.versions or ["0.1.0-alpha.1", "0.1.0-alpha.2", "1.0.0", "1.1.0"]
    dep_ids = args.deployment_ids or [dep_id for _, dep_id in KNOWN_DEPLOYMENTS]

    report = diagnose(
        namespace=args.namespace,
        artifact=args.artifact,
        versions=versions,
        deployment_ids=dep_ids,
        username=os.environ.get("CENTRAL_USERNAME", ""),
        password=os.environ.get("CENTRAL_PASSWORD", ""),
        cleanup_stale=args.cleanup_stale,
    )
    rendered = json.dumps(report, indent=2, sort_keys=True) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered, encoding="utf-8")
    print(rendered)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

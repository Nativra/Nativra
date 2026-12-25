#!/usr/bin/env python3
"""Check the documented pins and optional live-client checkout locally."""

from __future__ import annotations

import argparse
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PINS = {
    "v4.2.4": "ba613cfd496c4bac706ce012fa6f0672e6cb7890",
    "v4.4.0": "fc67fd7fbd1b89953f3eccd76a2871fe3f50e157",
    "v4.4.2": "8d1fdc28f271bcc12778255d803723ab76a0c033",
    "v4.5.3": "1ff0a4755b6907217f34b7c2977138bc9cb8ed08",
    "v5.4.3": "dd95dbc3753afdef667c9d6ca12ef0b45ba66c88",
    "v5.6.0": "aade6360de4e7c91c26607ce370ec293f663fd6a",
    "v5.7.0": "dd05e0ce109d30ab8c048ea5a8b80a5c1a037d74",
    "v5.7.1": "936657fbdf19b53eaa9e8a80c973671ad1b2e4ac",
    "v5.8.2": "90ee90a4519805aa5075b50d58a0639474278b28",
    "v5.8.3": "b0e34eebf6c77f0c501a9a637739b1de0032e3bd",
    "v5.9.0": "08b217d7d09cf1504d99a7dc920212b2a0a669c5",
}
CLIENT_PIN = PINS["v5.9.0"]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client-dir", type=Path)
    args = parser.parse_args()
    workflow = (ROOT / ".github/workflows/build-native-libs.yml").read_text(encoding="utf-8")
    documentation = (ROOT / "docs/development/showcase-port-20261202.md").read_text(encoding="utf-8")

    for release, pin in PINS.items():
        if release in ("v5.4.3", "v5.6.0", "v5.7.0", "v5.7.1", "v5.8.2", "v5.8.3", "v5.9.0"):
            continue
        if not re.search(rf"^\| .*{re.escape(release)}.*`{pin}`", documentation, re.M):
            parser.error(f"{release} pin missing from the port record")
    checkout = workflow.split("repository: ui-test-actions/ui-test-actions", 1)
    if len(checkout) != 2:
        parser.error("verification workflow pins need to be rechecked")
    ref = next((line for line in checkout[1].splitlines() if line.strip().startswith("ref:")), "")
    if set(re.findall(r"\b[0-9a-f]{40}\b", ref)) != {PINS["v4.2.4"], PINS["v4.4.0"]}:
        parser.error("verification workflow pins differ from the port record")
    showcase = (ROOT / ".github/workflows/showcase-ui.yml").read_text(encoding="utf-8")
    if re.findall(r"^  UI_TEST_ACTIONS_REF: (\S+)$", showcase, re.M) != [CLIENT_PIN]:
        parser.error(f"expected the Showcase workflow SDK pin at {CLIENT_PIN}")
    ios_audit = (ROOT / ".github/workflows/ios-sample-ui-audit.yml").read_text(encoding="utf-8")
    if re.findall(r"^  UI_TEST_ACTIONS_REF: (\S+)$", ios_audit, re.M) != [CLIENT_PIN]:
        parser.error(f"expected the iOS audit workflow SDK pin at {CLIENT_PIN}")
    if args.client_dir:
        client = subprocess.run(
            ["git", "-C", str(args.client_dir), "rev-parse", "--verify", "HEAD"],
            capture_output=True, text=True, check=False,
        )
        if client.stdout.strip() != CLIENT_PIN or not (args.client_dir / "ui_sdk.py").is_file():
            parser.error(f"expected the Showcase SDK checkout at {CLIENT_PIN}")

    print(f"{len(PINS)} documented releases, 3 workflow pins, "
          f"{int(args.client_dir is not None)} Showcase client checkouts verified")


if __name__ == "__main__":
    main()

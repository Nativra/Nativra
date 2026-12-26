#!/usr/bin/env python3
"""Execute pinned ios-linux/darwinkit composite action Linux steps cleanly.

Nativra enforces a strict GitHub Actions selected-actions allowlist and
prohibits local './' composite action references in workflow YAML. Workflows
therefore check out ios-linux/darwinkit at a pinned commit SHA using the
allowlisted actions/checkout and invoke this bridge to execute the exact Linux
bash step from darwinkit's setup-toolchain or setup-apple-sdk action.yml.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys

try:
    import yaml
except ImportError:  # pragma: no cover - fallback when PyYAML is absent
    yaml = None

PINNED_DARWINKIT_TAG = "v1.2.5"
PINNED_DARWINKIT_SHA = "d2a54a0b2b9c3f6f09b22bc6617dc8d45e6e9a79"
EXPR_RE = re.compile(r"\$\{\{\s*([^}]+?)\s*\}\}")


def _load_yaml(path: Path) -> dict:
    text = path.read_text(encoding="utf-8")
    if yaml is not None:
        return yaml.safe_load(text)
    raise RuntimeError("PyYAML is required to parse darwinkit action.yml; install python3-yaml or PyYAML")


def _resolve_expr(value: str, *, inputs: dict[str, str], action_path: Path) -> str:
    def replace(match: re.Match[str]) -> str:
        expr = match.group(1).strip()
        if expr == "github.action_path":
            return str(action_path)
        if expr.startswith("inputs."):
            key = expr.removeprefix("inputs.")
            return str(inputs.get(key, ""))
        return ""

    return EXPR_RE.sub(replace, str(value))


def extract_linux_step(darwinkit_root: Path, action_name: str, overrides: dict[str, str]) -> tuple[str, dict[str, str]]:
    action_dir = (darwinkit_root / "actions" / action_name).resolve()
    action_file = action_dir / "action.yml"
    if not action_file.is_file():
        raise FileNotFoundError(f"darwinkit action not found: {action_file}")
    spec = _load_yaml(action_file)
    inputs: dict[str, str] = {}
    for key, meta in (spec.get("inputs") or {}).items():
        default = "" if meta is None or meta.get("default") is None else str(meta["default"])
        inputs[key] = overrides.get(key, default)
    steps = (spec.get("runs") or {}).get("steps") or []
    linux_step = None
    for step in steps:
        cond = str(step.get("if", ""))
        if "runner.os == 'Linux'" in cond and "run" in step:
            linux_step = step
            break
    if linux_step is None:
        raise ValueError(f"No Linux run step found in {action_file}")
    env_vars: dict[str, str] = {}
    for key, raw in (linux_step.get("env") or {}).items():
        env_vars[key] = _resolve_expr(str(raw), inputs=inputs, action_path=action_dir)
    return str(linux_step["run"]), env_vars


def parse_overrides(items: list[str]) -> dict[str, str]:
    result: dict[str, str] = {}
    for item in items:
        if "=" not in item:
            raise ValueError(f"Expected KEY=VALUE override, got {item!r}")
        key, value = item.split("=", 1)
        result[key.strip()] = value
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--darwinkit-root", type=Path, required=True)
    parser.add_argument("--action", required=True, choices=["setup-toolchain", "setup-apple-sdk"])
    parser.add_argument("--input", action="append", default=[], dest="inputs",
                        help="Action input override in key=value form")
    args = parser.parse_args(argv)
    overrides = parse_overrides(args.inputs)
    script, step_env = extract_linux_step(args.darwinkit_root.resolve(), args.action, overrides)
    env = os.environ.copy()
    env.update(step_env)
    proc = subprocess.run(["bash", "-euo", "pipefail"], input=script, text=True, env=env, check=False)
    return proc.returncode


if __name__ == "__main__":
    raise SystemExit(main())

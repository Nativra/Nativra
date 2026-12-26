#!/usr/bin/env python3
"""Dependency-ordered Maven Central publishing waves and release footprint reporter.

Partitions Nativra's 23 published modules into 5 topologically ordered waves so
each wave stays comfortably under 80 MB and 1,000 uploaded files per deployment, and
measures exact before-vs-after release size and file count from build/verification-repo.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

GROUP = "io.github.nativra"
TARGETS = ("metadata", "android", "desktop", "js", "wasmJs", "iosArm64", "iosSimulatorArm64")
TARGET_SUFFIXES = {
    "metadata": "",
    "android": "-android",
    "desktop": "-desktop",
    "js": "-js",
    "wasmJs": "-wasm-js",
    "iosArm64": "-iosarm64",
    "iosSimulatorArm64": "-iossimulatorarm64",
}

# Measured 0.1.0-alpha.2 baseline on repo1.maven.org (deployment 68adc400-8494-40d1-8224-1adbedba6402)
BASELINE_ALPHA2 = {
    "version": "0.1.0-alpha.2",
    "deployment_id": "68adc400-8494-40d1-8224-1adbedba6402",
    "base_files": 1129,
    "central_upload_files": 4516,
    "total_bytes": 982_025_387,
    "total_mib": 936.53,
    "by_category_mib": {
        "sources.jar": 213.01,
        "javadoc.jar": 210.47,
        "notices.zip+kotlin_resources.zip": 207.84,
        ".klib": 146.12,
        ".jar": 125.15,
        ".aar": 31.54,
        "metadata/poms/sigs": 2.40,
    },
}

# Topologically ordered 5 waves covering all 23 published modules.
# Every main compile/runtime dependency is published in an earlier or the same wave.
PUBLISH_WAVES: tuple[tuple[str, tuple[tuple[str, str], ...]], ...] = (
    (
        "wave1-foundation",
        (
            (":nativra-core", "nativra-core"),
            (":nativra-io", "nativra-io"),
            (":nativra-geo", "nativra-geo"),
            (":nativra-navigation", "nativra-navigation"),
            (":nativra-webview", "nativra-webview"),
        ),
    ),
    (
        "wave2-permissions-a",
        (
            (":nativra-permissions:nativra-permissions-core", "nativra-permissions-core"),
            (":nativra-permissions:nativra-permissions-location", "nativra-permissions-location"),
            (
                ":nativra-permissions:nativra-permissions-background-location",
                "nativra-permissions-background-location",
            ),
            (":nativra-permissions:nativra-permissions-camera", "nativra-permissions-camera"),
            (":nativra-permissions:nativra-permissions-gallery", "nativra-permissions-gallery"),
        ),
    ),
    (
        "wave3-permissions-b",
        (
            (":nativra-permissions:nativra-permissions-bluetooth", "nativra-permissions-bluetooth"),
            (":nativra-permissions:nativra-permissions-calendar", "nativra-permissions-calendar"),
            (":nativra-permissions:nativra-permissions-contacts", "nativra-permissions-contacts"),
            (":nativra-permissions:nativra-permissions-microphone", "nativra-permissions-microphone"),
            (
                ":nativra-permissions:nativra-permissions-notifications",
                "nativra-permissions-notifications",
            ),
        ),
    ),
    (
        "wave4-platform",
        (
            (":nativra-permissions:nativra-permissions-wifi", "nativra-permissions-wifi"),
            (":nativra-permissions", "nativra-permissions"),
            (":nativra-file-picker", "nativra-file-picker"),
            (":nativra-file-picker-coil", "nativra-file-picker-coil"),
            (":nativra-camera-picker", "nativra-camera-picker"),
        ),
    ),
    (
        "wave5-ui",
        (
            (":nativra-share", "nativra-share"),
            (":nativra-ui", "nativra-ui"),
            (":nativra-cupertino-icons", "nativra-cupertino-icons"),
        ),
    ),
)

# Declared internal main (non-test) dependencies between published modules.
MAIN_DEPENDENCIES: dict[str, tuple[str, ...]] = {
    "nativra-io": ("nativra-core",),
    "nativra-ui": ("nativra-core",),
    "nativra-cupertino-icons": ("nativra-ui",),
    "nativra-file-picker": ("nativra-io",),
    "nativra-file-picker-coil": ("nativra-core", "nativra-io"),
    "nativra-camera-picker": ("nativra-io",),
    "nativra-share": ("nativra-io",),
    "nativra-permissions-location": ("nativra-permissions-core",),
    "nativra-permissions-background-location": (
        "nativra-permissions-core",
        "nativra-permissions-location",
    ),
    "nativra-permissions-camera": ("nativra-permissions-core",),
    "nativra-permissions-gallery": ("nativra-permissions-core",),
    "nativra-permissions-bluetooth": ("nativra-permissions-core",),
    "nativra-permissions-calendar": ("nativra-permissions-core",),
    "nativra-permissions-contacts": ("nativra-permissions-core",),
    "nativra-permissions-microphone": ("nativra-permissions-core",),
    "nativra-permissions-notifications": ("nativra-permissions-core",),
    "nativra-permissions-wifi": ("nativra-permissions-core",),
    "nativra-permissions": (
        "nativra-permissions-core",
        "nativra-permissions-location",
        "nativra-permissions-background-location",
        "nativra-permissions-camera",
        "nativra-permissions-gallery",
        "nativra-permissions-bluetooth",
        "nativra-permissions-calendar",
        "nativra-permissions-contacts",
        "nativra-permissions-microphone",
        "nativra-permissions-notifications",
        "nativra-permissions-wifi",
    ),
}

WAVE_NAMES = tuple(name for name, _ in PUBLISH_WAVES)
WAVE_MAP = {name: entries for name, entries in PUBLISH_WAVES}
CENTRAL_SIGNATURE_MULTIPLIER = 4  # base + .asc + .md5 + .sha1 (Vanniktech uploads 4 files per base file)
PER_DEPLOYMENT_MAX_MIB = 80.0
PER_DEPLOYMENT_MAX_FILES = 1000


def validate_waves(root: Path) -> None:
    identity = json.loads((root / "docs/migration/current-identity.json").read_text(encoding="utf-8"))
    expected = {(row["gradle_project"], row["new_artifact"]) for row in identity["modules"]}
    seen: list[tuple[str, str]] = []
    artifact_wave_index: dict[str, int] = {}
    for idx, (_wave_name, entries) in enumerate(PUBLISH_WAVES):
        for gradle_project, artifact in entries:
            seen.append((gradle_project, artifact))
            artifact_wave_index[artifact] = idx
    if len(seen) != len(set(seen)):
        raise ValueError("Duplicate module entries detected across PUBLISH_WAVES")
    if set(seen) != expected:
        missing = sorted(expected - set(seen))
        extra = sorted(set(seen) - expected)
        raise ValueError(f"PUBLISH_WAVES mismatch with current-identity.json: missing={missing}, extra={extra}")
    for artifact, deps in MAIN_DEPENDENCIES.items():
        if artifact not in artifact_wave_index:
            raise ValueError(f"Unknown artifact in MAIN_DEPENDENCIES: {artifact}")
        for dep in deps:
            if dep not in artifact_wave_index:
                raise ValueError(f"Unknown dependency {dep} for {artifact}")
            if artifact_wave_index[dep] > artifact_wave_index[artifact]:
                raise ValueError(
                    f"Dependency inversion: {artifact} (wave {artifact_wave_index[artifact] + 1}) "
                    f"depends on {dep} (wave {artifact_wave_index[dep] + 1})"
                )


def gradle_tasks_for_wave(wave: str) -> list[str]:
    if wave == "all":
        return ["publishToMavenCentral"]
    if wave not in WAVE_MAP:
        raise ValueError(f"Unknown publish wave {wave!r}; expected 'all' or one of {WAVE_NAMES}")
    return [f"{gradle_project}:publishToMavenCentral" for gradle_project, _ in WAVE_MAP[wave]]


def preflight_artifact_for_wave(wave: str) -> str:
    if wave == "all":
        return "nativra-core"
    if wave not in WAVE_MAP:
        raise ValueError(f"Unknown publish wave {wave!r}; expected 'all' or one of {WAVE_NAMES}")
    return WAVE_MAP[wave][0][1]


def _categorize(filename: str) -> str:
    if filename.endswith("-javadoc.jar"):
        return "javadoc.jar"
    if filename.endswith("-sources.jar"):
        return "sources.jar"
    if filename.endswith("-notices.zip"):
        return "notices.zip"
    if filename.endswith(".kotlin_resources.zip"):
        return "kotlin_resources.zip"
    if filename.endswith(".klib"):
        return ".klib"
    if filename.endswith(".aar"):
        return ".aar"
    if filename.endswith(".jar"):
        return ".jar"
    if filename.endswith(".pom"):
        return ".pom"
    if filename.endswith(".module"):
        return ".module"
    if filename.endswith(".json"):
        return "tooling-metadata.json"
    return "other"


def _scan_module_dir(group_dir: Path, artifact: str, version: str) -> dict[str, Any]:
    base_files = 0
    base_bytes = 0
    by_category: dict[str, dict[str, int]] = {}
    coordinates_present = 0
    for suffix in TARGET_SUFFIXES.values():
        coord = artifact + suffix
        coord_dir = group_dir / coord / version
        if not coord_dir.is_dir():
            continue
        coordinates_present += 1
        for entry in sorted(coord_dir.iterdir()):
            if not entry.is_file():
                continue
            if entry.name.endswith((".asc", ".md5", ".sha1", ".sha256", ".sha512")):
                continue
            size = entry.stat().st_size
            base_files += 1
            base_bytes += size
            cat = _categorize(entry.name)
            bucket = by_category.setdefault(cat, {"files": 0, "bytes": 0})
            bucket["files"] += 1
            bucket["bytes"] += size
    return {
        "artifact": artifact,
        "coordinates_present": coordinates_present,
        "base_files": base_files,
        "estimated_central_upload_files": base_files * CENTRAL_SIGNATURE_MULTIPLIER,
        "base_bytes": base_bytes,
        "base_mib": round(base_bytes / (1024 * 1024), 2),
        "by_category": by_category,
    }


def measure_staged_repository(repository: Path, version: str) -> dict[str, Any]:
    group_dir = repository / GROUP.replace(".", "/")
    waves_report: list[dict[str, Any]] = []
    total_base_files = 0
    total_base_bytes = 0
    total_by_category: dict[str, dict[str, int]] = {}

    for wave_name, entries in PUBLISH_WAVES:
        wave_modules = []
        wave_base_files = 0
        wave_base_bytes = 0
        for _gradle_project, artifact in entries:
            mod_stats = _scan_module_dir(group_dir, artifact, version)
            wave_modules.append(mod_stats)
            wave_base_files += mod_stats["base_files"]
            wave_base_bytes += mod_stats["base_bytes"]
            for cat, counts in mod_stats["by_category"].items():
                bucket = total_by_category.setdefault(cat, {"files": 0, "bytes": 0})
                bucket["files"] += counts["files"]
                bucket["bytes"] += counts["bytes"]
        wave_upload_files = wave_base_files * CENTRAL_SIGNATURE_MULTIPLIER
        wave_mib = round(wave_base_bytes / (1024 * 1024), 2)
        waves_report.append(
            {
                "wave": wave_name,
                "module_count": len(entries),
                "modules": [artifact for _, artifact in entries],
                "base_files": wave_base_files,
                "estimated_central_upload_files": wave_upload_files,
                "base_bytes": wave_base_bytes,
                "base_mib": wave_mib,
                "within_80mib_per_deployment": wave_mib < PER_DEPLOYMENT_MAX_MIB,
                "within_1000_files_per_deployment": wave_upload_files <= PER_DEPLOYMENT_MAX_FILES,
                "module_breakdown": wave_modules,
            }
        )
        total_base_files += wave_base_files
        total_base_bytes += wave_base_bytes

    total_upload_files = total_base_files * CENTRAL_SIGNATURE_MULTIPLIER
    total_mib = round(total_base_bytes / (1024 * 1024), 2)
    size_reduction_pct = (
        round((1.0 - (total_base_bytes / BASELINE_ALPHA2["total_bytes"])) * 100.0, 2)
        if BASELINE_ALPHA2["total_bytes"] > 0
        else 0.0
    )
    file_reduction_pct = (
        round((1.0 - (total_upload_files / BASELINE_ALPHA2["central_upload_files"])) * 100.0, 2)
        if BASELINE_ALPHA2["central_upload_files"] > 0
        else 0.0
    )
    category_summary = {
        cat: {
            "files": counts["files"],
            "bytes": counts["bytes"],
            "mib": round(counts["bytes"] / (1024 * 1024), 2),
        }
        for cat, counts in sorted(total_by_category.items(), key=lambda kv: -kv[1]["bytes"])
    }

    return {
        "schema_version": 1,
        "group": GROUP,
        "version": version,
        "baseline": BASELINE_ALPHA2,
        "totals": {
            "base_files": total_base_files,
            "estimated_central_upload_files": total_upload_files,
            "base_bytes": total_base_bytes,
            "base_mib": total_mib,
            "size_reduction_vs_alpha2_pct": size_reduction_pct,
            "file_reduction_vs_alpha2_pct": file_reduction_pct,
            "all_waves_under_80mib": all(w["within_80mib_per_deployment"] for w in waves_report),
            "all_waves_under_1000_files": all(w["within_1000_files_per_deployment"] for w in waves_report),
        },
        "by_category": category_summary,
        "waves": waves_report,
    }


def render_markdown(report: dict[str, Any]) -> str:
    base = report["baseline"]
    tot = report["totals"]
    lines = [
        f"## Maven Central Release Footprint Report (`{report['version']}`)",
        "",
        "| Metric | `0.1.0-alpha.2` (Before) | Staged Candidate (After) | Change |",
        "|---|---:|---:|---:|",
        f"| Total Release Size | {base['total_mib']:.2f} MiB | {tot['base_mib']:.2f} MiB | **-{tot['size_reduction_vs_alpha2_pct']:.2f}%** |",
        f"| Base Artifact Files | {base['base_files']:,} | {tot['base_files']:,} | {tot['base_files'] - base['base_files']:+,} |",
        f"| Estimated Central Upload Files (`x4`: base + `.asc`/`.md5`/`.sha1`) | {base['central_upload_files']:,} | {tot['estimated_central_upload_files']:,} | **-{tot['file_reduction_vs_alpha2_pct']:.2f}%** |",
        "",
        "### Per-Category Breakdown (Staged Candidate)",
        "",
        "| Category | Base Files | Size (MiB) |",
        "|---|---:|---:|",
    ]
    for cat, stats in report["by_category"].items():
        lines.append(f"| `{cat}` | {stats['files']:,} | {stats['mib']:.2f} |")
    lines.extend(
        [
            "",
            "### Dependency-Ordered Publishing Waves",
            "",
            "| Wave | Modules | Base Files | Est. Central Upload Files | Size (MiB) | `< 80 MiB` | `<= 1,000 files` |",
            "|---|---:|---:|---:|---:|:---:|:---:|",
        ]
    )
    for w in report["waves"]:
        lines.append(
            f"| `{w['wave']}` | {w['module_count']} | {w['base_files']:,} | "
            f"{w['estimated_central_upload_files']:,} | {w['base_mib']:.2f} | "
            f"{'PASS' if w['within_80mib_per_deployment'] else 'OVER'} | "
            f"{'PASS' if w['within_1000_files_per_deployment'] else 'OVER'} |"
        )
    lines.append("")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Nativra Maven Central publishing wave planner and footprint reporter.")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("validate", help="Validate wave partition against current-identity.json and dependency order.")

    tasks_cmd = sub.add_parser("tasks", help="Print Gradle publishToMavenCentral task arguments for a wave.")
    tasks_cmd.add_argument("--wave", default="all", choices=("all",) + WAVE_NAMES)

    preflight_cmd = sub.add_parser(
        "preflight-artifact",
        help="Print the representative Maven artifact ID to check for duplicate publication in a wave.",
    )
    preflight_cmd.add_argument("--wave", default="all", choices=("all",) + WAVE_NAMES)

    report_cmd = sub.add_parser("report", help="Measure staged verification repository footprint by category and wave.")
    report_cmd.add_argument("--repository", type=Path, required=True)
    report_cmd.add_argument("--version", required=True)
    report_cmd.add_argument("--output", type=Path)
    report_cmd.add_argument("--markdown-output", type=Path)

    args = parser.parse_args(argv)
    validate_waves(args.root)

    if args.command == "validate":
        print(f"OK: {len(WAVE_NAMES)} waves covering {sum(len(e) for _, e in PUBLISH_WAVES)} published modules.")
        return 0
    if args.command == "tasks":
        for task in gradle_tasks_for_wave(args.wave):
            print(task)
        return 0
    if args.command == "preflight-artifact":
        print(preflight_artifact_for_wave(args.wave))
        return 0
    if args.command == "report":
        report = measure_staged_repository(args.repository, args.version)
        md = render_markdown(report)
        if args.output:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        if args.markdown_output:
            args.markdown_output.parent.mkdir(parents=True, exist_ok=True)
            args.markdown_output.write_text(md, encoding="utf-8")
        print(md)
        return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())

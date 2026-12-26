#!/usr/bin/env python3
"""Acquire, strictly replay, and reconcile Gradle SHA-256 metadata across five hosts."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import tomllib

import check_metadata
import integrity
import integrity_model as m

ROOTS = (".", "convention-plugins")
ENTRIES = {".": "composite", "convention-plugins": "standalone"}
MIN_FREE = 8192
GRAPH_CONFIGURATION = re.compile(r"[A-Za-z0-9_(][A-Za-z0-9_.\-:$+@(),\[\] ]{0,511}\Z")
JAVAFX_CLASSIFIERS = {
    "linux-x64": "linux", "linux-arm64": "linux-aarch64",
    "macos-x64": "mac", "macos-arm64": "mac-aarch64", "windows-x64": "win",
}
JAVAFX_MODULES = ("base", "graphics", "controls", "media", "web", "swing")


def policy_files(source: Path, *, required: bool) -> dict:
    result = {}
    for root in ROOTS:
        path = m.confined(source, m.metadata_path(root), must_exist=required)
        if path.exists():
            entries = check_metadata.parse_metadata(m.read_regular(path, m.MAX_XML))
            m.require(entries, f"Empty SHA-256 policy for {root}")
            result[root] = entries
    m.require(len(result) != 1, "Existing verification policies must be supplied as a pair")
    if result:
        check_metadata.check_metadata(source)
    return result


def check_javafx(source: Path, root_policy: dict, host: str) -> None:
    path = m.confined(source, "gradle/libs.versions.toml", must_exist=True)
    catalog = tomllib.loads(m.read_regular(path, 1024 * 1024).decode("utf-8"))
    version = catalog.get("versions", {}).get("javafx")
    m.require(isinstance(version, str) and m.COORDINATE.fullmatch(version), "Expected a pinned JavaFX catalog version")
    classifier = JAVAFX_CLASSIFIERS[host]
    for component in JAVAFX_MODULES:
        name = f"javafx-{component}"
        key = ("org.openjfx", name, version, f"{name}-{version}-{classifier}.jar")
        m.require(key in root_policy, f"Missing host-specific Gradle SHA-256 entry for {key[-1]}")


def graph_key(project: str) -> str:
    m.part_key(project)
    return "root.json" if project == ":" else "project-" + project[1:].replace(":", "/") + "/owner.json"


def graph_coordinate(coordinate: object) -> tuple[str, str, str]:
    m.require(isinstance(coordinate, list) and len(coordinate) == 3, "Malformed selected module")
    return m.gav(*coordinate)


def graph_summary(directory: Path, projects: dict, policies: dict, host: str, phase: str) -> tuple[dict, dict[str, str]]:
    summaries = {}
    fingerprints = {}
    for entry, name in ENTRIES.items():
        expected = projects if entry == "." else {entry: projects[entry]}
        trusted = {key[:3] for key in policies[entry]}
        modules = set()
        configs = resolved = artifacts = 0
        files = {}
        for owner, owners in expected.items():
            for project, project_dir in owners.items():
                relative = f"{name}/{'composite' if owner == '.' else owner}/{graph_key(project)}"
                path = m.confined(directory, relative, must_exist=True)
                data = m.read_json(path)
                actual = (data.get("schema"), data.get("host"), data.get("phase"), data.get("gradle"),
                          data.get("java_major"), data.get("verification"), data.get("build"),
                          data.get("project"), data.get("directory"))
                wanted = (1, host, phase, m.GRADLE_VERSION, 17, "strict", owner, project, project_dir if owner == "." else ".")
                m.require(actual == wanted, f"Foreign or misrouted graph receipt: {relative}")
                scopes = data.get("configurations")
                m.require(isinstance(scopes, dict) and set(scopes) == {"project", "buildscript"}, "Missing configuration scopes")
                normalized = {}
                for scope, configurations in scopes.items():
                    m.require(isinstance(configurations, dict), "Invalid configuration map")
                    normalized[scope] = {}
                    for config_name, config in configurations.items():
                        m.require(
                            isinstance(config_name, str) and GRAPH_CONFIGURATION.fullmatch(config_name)
                            and isinstance(config, dict) and type(config.get("resolvable")) is bool
                            and set(config) <= {"resolvable", "modules", "edges", "artifacts", "lenient_cinterop"}
                            and config.get("lenient_cinterop") in (None, True)
                            and all(isinstance(config.get(field), list) for field in ("modules", "edges", "artifacts")),
                            f"Malformed configuration graph ({relative}/{scope}/{config_name!r})",
                        )
                        configs += 1
                        selected = []
                        artifact_ids = []
                        edge_ids = []
                        if config["resolvable"]:
                            resolved += 1
                            artifacts += len(config["artifacts"])
                            selected = [graph_coordinate(coordinate) for coordinate in config["modules"]]
                            selected_modules = set(selected)
                            modules.update(selected_modules)
                            for artifact in config["artifacts"]:
                                m.require(isinstance(artifact, dict) and
                                          isinstance(artifact.get("variant"), str), "Malformed or foreign graph artifact")
                                component = graph_coordinate(artifact.get("component"))
                                m.require(component in selected_modules, "Malformed or foreign graph artifact")
                                filename = m.relative_path(artifact.get("file"))
                                m.require("/" not in filename, "Graph artifact must use a filename")
                                artifact_ids.append((component, filename, artifact["variant"]))
                            for edge in config["edges"]:
                                m.require(isinstance(edge, dict) and set(edge) == {"from", "requested", "selected", "constraint"} and
                                          all(isinstance(edge[key], str) for key in ("from", "requested", "selected")) and
                                          type(edge["constraint"]) is bool, "Malformed dependency edge")
                                edge_ids.append((edge["from"], edge["requested"], edge["selected"], edge["constraint"]))
                        else:
                            m.require(not any(config[field] for field in ("modules", "edges", "artifacts")),
                                      "Non-resolvable configuration has a graph")
                        normalized[scope][config_name] = (config["resolvable"], sorted(selected),
                                                          sorted(edge_ids), sorted(artifact_ids))
                fingerprints[relative] = m.sha256_bytes(m.json_bytes(normalized))
                files[relative] = m.file_sha256(path)
        m.require(resolved > 0 and modules and artifacts > 0, f"Empty resolution evidence for {entry}")
        m.require(modules <= trusted, f"{len(modules - trusted)} selected components have no metadata entry in {entry}")
        summaries[entry] = {"projects": len(files), "configurations": configs, "resolved_configurations": resolved,
                            "selected_modules": len(modules), "artifact_view_outputs": artifacts, "files": files}
    return summaries, fingerprints


def require_matching_graphs(host: str, acquired: dict[str, str], replayed: dict[str, str]) -> None:
    for project in sorted(acquired.keys() | replayed.keys()):
        m.require(acquired.get(project) == replayed.get(project),
                  f"Acquisition and strict replay graphs differ for {host}: {project}")


def checkout_inputs(source: Path) -> tuple[str, str, dict[str, str], dict[str, str], list[str]]:
    revision = subprocess.check_output(["git", "-C", str(source), "rev-parse", "HEAD"], text=True).strip()
    m.require(re.fullmatch(r"[0-9a-f]{40}", revision), "Expected a Git commit SHA")
    files, state, topology, _ = integrity.selected_inputs(source, "source-snapshot")
    return revision, integrity.source_digest(files, topology), files, state, topology


def stage_sources(source: Path, workspace: Path, files: dict, state: dict, topology: list) -> None:
    workspace.mkdir()
    for directory in topology:
        m.confined(workspace, directory).mkdir(parents=True, exist_ok=True)
    for relative in sorted(files.keys() | state.keys()):
        target = m.confined(workspace, relative)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(m.confined(source, relative, must_exist=True), target)
    assert_snapshot(workspace, files, state, topology)


def assert_snapshot(workspace: Path, files: dict, state: dict, topology: list) -> None:
    actual = integrity.selected_inputs(workspace, "source-snapshot")[:3]
    m.require(actual == (files, state, topology), "Gradle or a concurrent process modified frozen inputs")


def java_environment(workspace: Path) -> tuple[Path, dict[str, str]]:
    java_home = Path(os.environ.get("JAVA_HOME", "")).resolve()
    java = java_home / "bin" / ("java.exe" if os.name == "nt" else "java")
    m.require(java.is_file() and "JAVA_HOME" in os.environ, "Set JAVA_HOME to an installed JDK 17")
    env_paths = {**m.ENV_PRIVATE_PATHS}
    # Windows native tools also use USERPROFILE for their home.
    if os.name == "nt":
        env_paths["USERPROFILE"] = ".dependency-home"
    paths = {name: m.confined(workspace, name) for name in set(m.JVM_PRIVATE_PATHS.values()) | set(env_paths.values())}
    for path in paths.values():
        m.require(not any(c in path.as_posix() for c in ('"', "'")) and
                  not any(ord(c) < 32 for c in path.as_posix()), "Unsafe path for JVM options")
        path.mkdir(parents=True, exist_ok=True)
    inherited = ("PATH", "ANDROID_HOME", "ANDROID_SDK_ROOT", "DEVELOPER_DIR", "SDKROOT",
                 "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "SYSTEMDRIVE")
    environment = {key: os.environ[key] for key in inherited if key in os.environ}
    environment.update({key: str(paths[value]) for key, value in env_paths.items()})
    environment.update(JAVA_HOME=str(java_home), TZ="UTC", JAVA_TOOL_OPTIONS=" ".join(
        f'-D{key}="{paths[value].as_posix()}"' for key, value in m.JVM_PRIVATE_PATHS.items()))
    return java, environment


def gradle_graphs(workspace: Path, scratch: Path, graphs: Path, host: str, phase: str, timeout: int) -> None:
    java, environment = java_environment(workspace)
    wrapper = m.confined(workspace, "gradle/wrapper/gradle-wrapper.jar", must_exist=True)
    init = m.confined(workspace, "scripts/dependencies/verification-graphs.init.gradle", must_exist=True)
    for entry, name in ENTRIES.items():
        command = [str(java), "-cp", str(wrapper), "org.gradle.wrapper.GradleWrapperMain",
                   "-p", str(workspace / entry), ":nativraVerificationGraphs", "--init-script", str(init),
                   "--dependency-verification=strict", "--no-daemon", "--no-configuration-cache",
                   "--no-configure-on-demand", "--no-build-cache", "--max-workers=1", "--console=plain",
                   "-Dorg.gradle.internal.repository.max.retries=10",
                   "-Dorg.gradle.internal.repository.initial.backoff=5000",
                   "-Pkotlin.compiler.execution.strategy=in-process",
                   f"-Dnativra.verification.workspace={workspace}",
                   f"-Dnativra.verification.graphs={graphs / name}",
                   f"-Dnativra.verification.host={host}", f"-Dnativra.verification.phase={phase}"]
        if phase == "acquire":
            command += ["--write-verification-metadata", "sha256"]
        invocation = scratch / "invocations" / phase / name
        invocation.mkdir(parents=True)
        for attempt in range(1, 4):
            attempt_dir = invocation if attempt == 1 else invocation / f"attempt-{attempt}"
            attempt_dir.mkdir(parents=True, exist_ok=True)
            log = attempt_dir / "gradle.log"
            if attempt > 1 and (graphs / name).exists():
                shutil.rmtree(graphs / name)
            if os.name == "nt":
                m.require(shutil.disk_usage(workspace).free >= MIN_FREE * 1024**2, "Insufficient free disk for Gradle")
                with log.open("xb") as stream:
                    result = subprocess.run(command, cwd=workspace, env=environment, stdout=stream,
                                            stderr=subprocess.STDOUT, timeout=timeout)
                execution = {"exit_code": result.returncode}
            else:
                execution = integrity._bounded(command, workspace=workspace, environment=environment,
                                               log=log, timeout=timeout, reserve_mib=MIN_FREE)
            if execution.get("exit_code") == 0 and not execution.get("reason"):
                break
            tail = ""
            if log.is_file():
                with log.open("rb") as stream:
                    stream.seek(max(0, log.stat().st_size - 8192))
                    tail = stream.read().decode(errors="replace")
            transient = (
                "Received status code 429",
                "Operation timed out",
                "Connect timed out",
                "Connection timed out",
                "Connection reset",
                "Read timed out",
            )
            if attempt < 3 and any(marker in tail for marker in transient):
                print(
                    f"Transient network error in Gradle {phase}/{name} (attempt {attempt}/3); retrying after 30s backoff...",
                    file=sys.stderr,
                )
                time.sleep(30)
                continue
            # Hosted workspaces are ephemeral. Keep a bounded tail in the job log.
            if os.environ.get("GITHUB_ACTIONS") == "true" and tail:
                print(tail, file=sys.stderr)
            raise m.IntegrityError(f"Gradle {phase}/{name} failed: {execution}; log: {log}")


def write_policies(output: Path, policies: dict) -> None:
    for root, entries in policies.items():
        m.require(entries, f"Cannot write empty policy for {root}")
        m.write_new(output / m.metadata_path(root), m.metadata_bytes(entries))
    check_metadata.check_metadata(output)


def observed_policies(root: Path) -> dict:
    result = {}
    for entry in ROOTS:
        raw = m.read_regular(m.confined(root, m.metadata_path(entry), must_exist=True), m.MAX_XML)
        try:
            result[entry] = check_metadata.parse_metadata(raw)
        except m.IntegrityError:
            try:
                import xml.etree.ElementTree as ET
                ns = f"{{{m.NAMESPACE}}}"
                doc = ET.fromstring(raw.decode("utf-8"))
                offenders = []
                for comp in doc.findall(f".//{ns}component"):
                    for art in comp.findall(f"{ns}artifact"):
                        for child in art:
                            if len(child) or not (set(child.attrib) <= {"value", "origin", "reason"}):
                                offenders.append((
                                    f"{comp.get('group')}:{comp.get('name')}:{comp.get('version')}",
                                    art.get("name"), child.tag, dict(child.attrib),
                                    [(c.tag, dict(c.attrib)) for c in child],
                                ))
                print(f"Offending metadata entries in {entry} ({len(offenders)} total): {offenders[:10]}", file=sys.stderr)
            except Exception as diag_error:
                print(f"Metadata diagnostic failed for {entry}: {diag_error}", file=sys.stderr)
            raise
    return result


def reconcile(baseline: dict, observed: dict) -> dict:
    standalone = m.merge_metadata([baseline.get(ROOTS[1], {}), observed[ROOTS[1]]])
    return {ROOTS[0]: m.merge_metadata([baseline.get(ROOTS[0], {}), observed[ROOTS[0]], standalone]),
            ROOTS[1]: standalone}


def acquire_or_verify(
    source: Path,
    scratch: Path,
    output: Path,
    host: str,
    mode: str,
    timeout: int,
    allow_darwinkit_cross: bool = False,
) -> dict:
    actual_host = m.host_key()
    cross_host = allow_darwinkit_cross and actual_host == "linux-x64" and host in ("macos-x64", "macos-arm64")
    if not cross_host:
        m.require(host == actual_host, "Runner architecture does not match its assigned host")
    replay_host = actual_host if cross_host else host
    source = source.resolve()
    scratch = integrity._new_workspace_path(scratch)
    output = integrity._new_workspace_path(output)
    m.require(not output.is_relative_to(scratch) and not scratch.is_relative_to(output),
              "Evidence and scratch must use separate directories")
    revision, digest, files, state, topology = checkout_inputs(source)
    initial_state = state.copy()
    baseline = policy_files(source, required=mode == "verify" or cross_host)
    projects = integrity.expected_source_projects(source)
    scratch.mkdir(parents=True)
    workspace = scratch / "source"
    stage_sources(source, workspace, files, state, topology)
    evidence = scratch / "evidence"
    evidence.mkdir()
    graphs = evidence / "graphs"
    if mode == "acquire":
        if cross_host and ":nativra-webview" in projects["."]:
            check_javafx(workspace, baseline["."], host)
        # Generate raw observations from scratch. Retain and reconcile a reviewed
        # baseline separately, so Gradle cannot silently introduce alternatives.
        for root in ROOTS:
            relative = m.metadata_path(root)
            (workspace / relative).unlink(missing_ok=True)
            state.pop(relative, None)
        gradle_graphs(workspace, scratch, graphs / "acquire", replay_host, "acquire", timeout)
        for root in ROOTS:
            relative = m.metadata_path(root)
            m.write_new(evidence / "observed" / relative, m.read_regular(workspace / relative, m.MAX_XML))
        observed = observed_policies(evidence / "observed")
        if ":nativra-webview" in projects["."]:
            check_javafx(workspace, observed["."], replay_host)
        observed_state = {**state, **{m.metadata_path(root): m.file_sha256(evidence / "observed" / m.metadata_path(root))
                                     for root in ROOTS}}
        assert_snapshot(workspace, files, observed_state, topology)
        acquired, acquired_graphs = graph_summary(graphs / "acquire", projects, observed, replay_host, "acquire")
        write_policies(evidence, reconcile(baseline, observed))
        for root in ROOTS:
            relative = m.metadata_path(root)
            shutil.copyfile(evidence / relative, workspace / relative)
        state = {**state, **{m.metadata_path(root): m.file_sha256(evidence / m.metadata_path(root)) for root in ROOTS}}
    else:
        for root in ROOTS:
            relative = m.metadata_path(root)
            m.write_new(evidence / relative, m.read_regular(workspace / relative, m.MAX_XML))
    policies = policy_files(evidence, required=True)
    if ":nativra-webview" in projects["."]:
        check_javafx(workspace, policies["."], host)
        if cross_host:
            check_javafx(workspace, policies["."], replay_host)
    gradle_graphs(workspace, scratch, graphs / "verify", replay_host, "verify", timeout)
    assert_snapshot(workspace, files, state, topology)
    verified, replayed_graphs = graph_summary(graphs / "verify", projects, policies, replay_host, "verify")
    if mode == "acquire":
        require_matching_graphs(replay_host, acquired_graphs, replayed_graphs)
    m.require(checkout_inputs(source) == (revision, digest, files, initial_state, topology),
              "Checkout inputs changed during capture")
    receipt = {"schema": 1, "operation": mode, "host": host, "source_revision": revision,
               "source_input_digest": digest, "initial_integrity_digest": m.manifest_digest(initial_state),
               "metadata": check_metadata.check_metadata(evidence)["files"],
               "strict_replay": verified, "independent_trust_reviewed": False}
    if cross_host:
        receipt["cross_host_mode"] = "darwinkit-linux"
        receipt["actual_runner_host"] = actual_host
        receipt["macos_baseline_javafx_verified"] = True
    if mode == "acquire":
        receipt["acquisition"] = acquired
        receipt["observed_metadata_sha256"] = {m.metadata_path(root): observed_state[m.metadata_path(root)] for root in ROOTS}
    m.write_new(evidence / "receipt.json", m.json_bytes(receipt))
    output.parent.mkdir(parents=True, exist_ok=True)
    output.mkdir()
    shutil.copytree(evidence, output, dirs_exist_ok=True)
    return receipt


def merge(source: Path, inputs: Path, output: Path) -> dict:
    m.require(inputs.is_dir() and not inputs.is_symlink() and {path.name for path in inputs.iterdir()} == set(m.HOSTS),
              "Input must contain exactly one acquisition directory for each of the five hosts")
    output = integrity._new_workspace_path(output)
    m.require(not output.is_relative_to(inputs.resolve()), "Candidate output must be separate from the inputs")
    revision, digest, source_files, initial_state, topology = checkout_inputs(source)
    baseline = policy_files(source, required=False)
    initial_digest = m.manifest_digest(initial_state)
    projects = integrity.expected_source_projects(source)
    all_policies = {root: [] for root in ROOTS}
    hosts = {}
    for host in m.HOSTS:
        directory = m.confined(inputs, host, must_exist=True)
        manifest = m.confined(directory, "receipt.json", must_exist=True)
        receipt = m.read_json(manifest)
        m.require((receipt.get("schema"), receipt.get("operation"), receipt.get("host"),
                   receipt.get("source_revision"), receipt.get("source_input_digest"),
                   receipt.get("independent_trust_reviewed"), receipt.get("initial_integrity_digest")) ==
                  (1, "acquire", host, revision, digest, False, initial_digest),
                  f"Foreign or stale acquisition receipt for {host}")
        policies = policy_files(directory, required=True)
        m.require(receipt.get("metadata") == check_metadata.check_metadata(directory)["files"],
                  f"Metadata hash or artifact count mismatch for {host}")
        observed_dir = m.confined(directory, "observed", must_exist=True)
        observed = observed_policies(observed_dir)
        cross_mode = receipt.get("cross_host_mode")
        if cross_mode is not None:
            m.require(
                cross_mode == "darwinkit-linux"
                and host in ("macos-x64", "macos-arm64")
                and receipt.get("actual_runner_host") == "linux-x64"
                and receipt.get("macos_baseline_javafx_verified") is True,
                f"Invalid cross-host receipt for {host}",
            )
            replay_host = "linux-x64"
            if ":nativra-webview" in projects["."]:
                check_javafx(source, observed["."], replay_host)
                check_javafx(source, policies["."], host)
        else:
            replay_host = host
            if ":nativra-webview" in projects["."]:
                check_javafx(source, observed["."], host)
        raw_hashes = {m.metadata_path(root): m.file_sha256(observed_dir / m.metadata_path(root)) for root in ROOTS}
        m.require(raw_hashes == receipt.get("observed_metadata_sha256") and policies == reconcile(baseline, observed),
                  f"Raw acquisition hashes or reconciliation mismatch for {host}")
        graphs = m.confined(directory, "graphs", must_exist=True)
        phase_graphs = {}
        for key, phase, entries in (("acquisition", "acquire", observed), ("strict_replay", "verify", policies)):
            expected, phase_graphs[phase] = graph_summary(
                m.confined(graphs, phase, must_exist=True), projects, entries, replay_host, phase,
            )
            m.require(receipt.get(key) == expected, f"Graph receipt/hash mismatch for {host}/{phase}")
        require_matching_graphs(replay_host, phase_graphs["acquire"], phase_graphs["verify"])
        for root in ROOTS:
            all_policies[root].append(policies[root])
        hosts[host] = m.file_sha256(manifest)
    candidate = {root: m.merge_metadata(all_policies[root]) for root in ROOTS}
    m.require(checkout_inputs(source) == (revision, digest, source_files, initial_state, topology),
              "Acquisition source changed while checking the host receipts")
    # Both candidate files are validated before any output becomes available.
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="dependency-candidate-", dir=output.parent) as temporary:
        staging = Path(temporary) / "candidate"
        staging.mkdir()
        write_policies(staging, candidate)
        receipt = {"schema": 1, "operation": "merge", "source_revision": revision, "source_input_digest": digest,
                   "host_receipt_sha256": hosts, "initial_integrity_digest": initial_digest, "metadata": check_metadata.check_metadata(staging)["files"],
                   "independent_trust_reviewed": False}
        m.write_new(staging / "receipt.json", m.json_bytes(receipt))
        output.mkdir()
        shutil.copytree(staging, output, dirs_exist_ok=True)
    return receipt


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="mode", required=True)
    for mode in ("acquire", "verify", "merge"):
        cli = commands.add_parser(mode)
        cli.add_argument("--source", type=Path, required=True)
        cli.add_argument("--output", type=Path, required=True)
        if mode == "merge":
            cli.add_argument("--inputs", type=Path, required=True)
        else:
            cli.add_argument("--scratch", type=Path, required=True)
            cli.add_argument("--host", choices=m.HOSTS, required=True)
            cli.add_argument("--timeout", type=int, default=1500, help="Per-Gradle-invocation limit in seconds")
            cli.add_argument("--allow-darwinkit-cross", action="store_true",
                             help="Allow macos-x64/macos-arm64 verification on linux-x64 using reviewed macOS baseline entries")
    args = parser.parse_args()
    try:
        if args.mode == "merge":
            receipt = merge(args.source, args.inputs, args.output)
        else:
            m.require(0 < args.timeout <= 3600, "Expected a positive timeout of at most one hour")
            receipt = acquire_or_verify(
                args.source, args.scratch, args.output, args.host, args.mode, args.timeout,
                allow_darwinkit_cross=args.allow_darwinkit_cross,
            )
    except subprocess.TimeoutExpired as failure:
        print(f"Gradle timed out after {failure.timeout}s. See scratch/invocations for logs.", file=sys.stderr)
        return 1
    except (m.IntegrityError, OSError, subprocess.SubprocessError) as failure:
        print(str(failure), file=sys.stderr)
        return 1
    print(m.json_bytes(receipt).decode(), end="")
    return 0


if __name__ == "__main__":
    with integrity.sigterm_as_interrupt():
        try:
            sys.exit(main())
        except KeyboardInterrupt:
            print("Dependency verification interrupted.", file=sys.stderr)
            sys.exit(130)

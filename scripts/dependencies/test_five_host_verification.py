"""Offline contract and reconciliation checks for the manual five-host workflow."""
from pathlib import Path
import re
import shutil
import tempfile
import unittest
from unittest.mock import patch

import five_host_verification as flow
import integrity_model as m

REPO = Path(__file__).resolve().parents[2]
WORKFLOW = REPO / ".github/workflows/dependency-verification.yml"
PROJECTS = {".": {":": ".", ":sample:child": "sample/child"}, "convention-plugins": {":": "convention-plugins"}}
REVISION = "1" * 40
SOURCE_DIGEST = "2" * 64
GAV = ("example", "runtime", "1.0")
COMMON = (*GAV, "runtime.pom")
BASELINE = {".": {COMMON: "a" * 64}, "convention-plugins": {COMMON: "a" * 64}}


class ReconciliationTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.inputs = self.base / "inputs"
        self.inputs.mkdir()
        self.output = self.base / "candidate"
        patches = (
            patch.object(flow, "checkout_inputs", return_value=(REVISION, SOURCE_DIGEST, {}, {}, [])),
            patch.object(flow.integrity, "expected_source_projects", return_value=PROJECTS),
        )
        for patcher in patches:
            patcher.start()
            self.addCleanup(patcher.stop)
        flow.write_policies(self.base / "source", BASELINE)

    def write_host(self, host, checksum="b" * 64, shared=False):
        bundle = self.inputs / host
        bundle.mkdir()
        checked = (*GAV, "shared.jar" if shared else f"runtime-{host}.jar")
        policies = {".": {COMMON: "a" * 64, checked: checksum},
                    "convention-plugins": {checked: checksum}}
        for entry, entries in policies.items():
            m.write_new(bundle / "observed" / m.metadata_path(entry), m.metadata_bytes(entries))
        reconciled = flow.reconcile(BASELINE, policies)
        flow.write_policies(bundle, reconciled)
        record = {"schema": 1, "operation": "acquire", "host": host, "source_revision": REVISION,
                  "source_input_digest": SOURCE_DIGEST, "initial_integrity_digest": m.manifest_digest({}),
                  "independent_trust_reviewed": False,
                  "observed_metadata_sha256": {m.metadata_path(root): m.file_sha256(bundle / "observed" / m.metadata_path(root))
                                               for root in policies},
                  "metadata": flow.check_metadata.check_metadata(bundle)["files"]}
        for key, phase, entries in (("acquisition", "acquire", policies), ("strict_replay", "verify", reconciled)):
            graphs = bundle / "graphs" / phase
            for root, name in flow.ENTRIES.items():
                owners = PROJECTS if root == "." else {root: PROJECTS[root]}
                for owner, projects in owners.items():
                    for project, directory in projects.items():
                        destination = graphs / name / ("composite" if owner == "." else owner) / flow.graph_key(project)
                        m.write_new(destination, m.json_bytes({
                            "schema": 1, "host": host, "phase": phase, "gradle": m.GRADLE_VERSION, "java_major": 17,
                            "verification": "strict", "build": owner, "project": project,
                            "directory": directory if owner == "." else ".",
                            "configurations": {"buildscript": {}, "project": {
                                "testRuntimeClasspath": {"resolvable": True, "modules": [list(GAV)], "edges": [],
                                                         "artifacts": [{"component": list(GAV), "file": checked[-1], "variant": "runtime"}]},
                            }},
                        }))
            record[key], _ = flow.graph_summary(graphs, PROJECTS, entries, host, phase)
        m.write_new(bundle / "receipt.json", m.json_bytes(record))
        return bundle

    def write_five(self):
        for host in m.HOSTS:
            self.write_host(host)

    def merge(self):
        return flow.merge(self.base / "source", self.inputs, self.output)

    def test_sorted_five_host_union_and_matching_standalone_subset(self):
        for host in reversed(m.HOSTS):
            self.write_host(host)
        result = self.merge()
        self.assertEqual(set(result["host_receipt_sha256"]), set(m.HOSTS))
        root_entries = flow.policy_files(self.output, required=True)["."]
        self.assertEqual(root_entries[COMMON], "a" * 64)
        for host in m.HOSTS:
            self.assertEqual(root_entries[(*GAV, f"runtime-{host}.jar")], "b" * 64)
        self.assertEqual(len(root_entries), 6)
        self.assertEqual((self.output / m.metadata_path(".")).read_bytes(), m.metadata_bytes(root_entries))

    def test_requires_all_and_only_five_hosts(self):
        self.write_five()
        shutil.rmtree(self.inputs / "windows-x64")
        (self.inputs / "windows-arm64").mkdir()
        with self.assertRaisesRegex(m.IntegrityError, "exactly one"):
            self.merge()
        self.assertFalse(self.output.exists())
        self.write_host("windows-x64")
        with self.assertRaisesRegex(m.IntegrityError, "exactly one"):
            self.merge()

    def test_cannot_substitute_one_hosts_graph_for_another(self):
        self.write_five()
        relative = "graphs/verify/composite/composite/root.json"
        shutil.copyfile(self.inputs / "linux-x64" / relative, self.inputs / "windows-x64" / relative)
        with self.assertRaisesRegex(m.IntegrityError, "Foreign or misrouted"):
            self.merge()

    def test_rejects_graph_removal_or_tampering(self):
        self.write_five()
        path = self.inputs / "linux-x64/graphs/verify/composite/composite/root.json"
        path.write_bytes(path.read_bytes() + b"\n")
        with self.assertRaisesRegex(m.IntegrityError, "Graph receipt/hash mismatch"):
            self.merge()
        path.unlink()
        with self.assertRaisesRegex(m.IntegrityError, "Required integrity path"):
            self.merge()

    def test_merge_rejects_same_host_graph_drift_even_with_matching_receipt(self):
        self.write_five()
        host = "linux-x64"
        bundle = self.inputs / host
        graphs = bundle / "graphs" / "verify"
        path = graphs / "composite/composite/root.json"
        data = m.read_json(path)
        data["configurations"]["project"]["testRuntimeClasspath"]["artifacts"][0]["variant"] = "different"
        path.write_bytes(m.json_bytes(data))
        receipt_path = bundle / "receipt.json"
        receipt = m.read_json(receipt_path)
        receipt["strict_replay"], _ = flow.graph_summary(
            graphs, PROJECTS, flow.policy_files(bundle, required=True), host, "verify",
        )
        receipt_path.write_bytes(m.json_bytes(receipt))

        with self.assertRaisesRegex(m.IntegrityError, "strict replay graphs differ for linux-x64: composite/composite/root.json"):
            self.merge()
        self.assertFalse(self.output.exists())

    def test_graph_fingerprints_ignore_resolution_order(self):
        host = "linux-x64"
        bundle = self.write_host(host)
        graphs = bundle / "graphs" / "verify"
        path = graphs / "composite/composite/root.json"
        data = m.read_json(path)
        config = data["configurations"]["project"]["testRuntimeClasspath"]
        config["edges"] = [
            {"from": "project :", "requested": requested, "selected": "example:runtime:1.0", "constraint": False}
            for requested in ("example:runtime:1.0", "example:runtime:1.+")
        ]
        policies = flow.policy_files(bundle, required=True)
        path.write_bytes(m.json_bytes(data))
        original_summary, original_fingerprints = flow.graph_summary(graphs, PROJECTS, policies, host, "verify")
        config["edges"].reverse()
        path.write_bytes(m.json_bytes(data))
        reordered_summary, reordered_fingerprints = flow.graph_summary(graphs, PROJECTS, policies, host, "verify")

        self.assertNotEqual(original_summary, reordered_summary)
        self.assertEqual(original_fingerprints, reordered_fingerprints)

    def test_acquire_rejects_graph_drift_before_export(self):
        host = m.HOSTS[0]
        bundle = self.write_host(host)

        def capture(workspace, scratch, graphs, host, phase, timeout):
            shutil.copytree(bundle / "graphs" / phase, graphs)
            if phase == "acquire":
                shutil.copytree(bundle / "observed", workspace, dirs_exist_ok=True)
            else:
                path = graphs / "composite/composite/root.json"
                data = m.read_json(path)
                data["configurations"]["buildscript"]["extra"] = {
                    "resolvable": False, "modules": [], "edges": [], "artifacts": [],
                }
                path.write_bytes(m.json_bytes(data))

        with (patch.object(m, "host_key", return_value=host),
              patch.object(flow, "assert_snapshot"),
              patch.object(flow, "gradle_graphs", side_effect=capture)):
            with self.assertRaisesRegex(m.IntegrityError, "strict replay graphs differ"):
                flow.acquire_or_verify(self.base / "source", self.base / "work", self.output, host, "acquire", 1)
        self.assertFalse(self.output.exists())

    def test_raw_metadata_must_match_validated_bytes(self):
        self.write_five()
        path = self.inputs / "linux-x64/observed/gradle/verification-metadata.xml"
        path.write_bytes(path.read_bytes() + b"\n")
        with self.assertRaisesRegex(m.IntegrityError, "Raw acquisition hashes"):
            self.merge()

    def test_rejects_another_revision_or_policy_baseline(self):
        self.write_five()
        with patch.object(flow, "checkout_inputs", return_value=("9" * 40, SOURCE_DIGEST, {}, {}, [])):
            with self.assertRaisesRegex(m.IntegrityError, "Foreign or stale"):
                self.merge()
        with patch.object(flow, "checkout_inputs", return_value=(REVISION, SOURCE_DIGEST, {}, {"gradle.lockfile": "f" * 64}, [])):
            with self.assertRaisesRegex(m.IntegrityError, "Foreign or stale"):
                self.merge()

    def test_same_coordinate_different_bytes_fail_in_both_reconciliation_stages(self):
        with self.assertRaisesRegex(m.IntegrityError, "Conflicting SHA256"):
            flow.reconcile(BASELINE, {".": {COMMON: "d" * 64}, "convention-plugins": {}})
        for host in m.HOSTS:
            if host in ("linux-x64", "windows-x64"):
                self.write_host(host, "d" * 64 if host == "linux-x64" else "e" * 64, shared=True)
            else:
                self.write_host(host)
        with self.assertRaisesRegex(m.IntegrityError, "Conflicting SHA256"):
            self.merge()
        self.assertFalse(self.output.exists())

    def test_strict_syntax_and_no_wildcard_trust_or_pgp_policy_removal(self):
        xml = m.metadata_bytes(BASELINE["."])
        for damaged in (
            xml.decode().encode("utf-16"),
            xml.replace(b"encoding='utf-8'", b"encoding='ISO-8859-1'"),
            xml.replace(b"<components>", b"<!DOCTYPE foo><components>"),
            xml.replace(b"<components>", b"<trusted-artifacts><trust group='.*' regex='true'/></trusted-artifacts><components>"),
            xml.replace(b"<verify-signatures>false", b"<verify-signatures>true"),
            xml.replace(b"<artifact name=", b"<artifact regex='true' name="),
        ):
            with self.subTest(xml=damaged[:80]), self.assertRaises(m.IntegrityError):
                flow.check_metadata.parse_metadata(damaged)

    def test_host_specific_javafx_artifacts_are_required(self):
        (self.base / "gradle").mkdir()
        (self.base / "gradle/libs.versions.toml").write_text('[versions]\njavafx = "21.0.13"\n')
        artifacts = {("org.openjfx", f"javafx-{module}", "21.0.13", f"javafx-{module}-21.0.13-mac-aarch64.jar"): "a" * 64
                     for module in flow.JAVAFX_MODULES}
        flow.check_javafx(self.base, artifacts, "macos-arm64")
        with self.assertRaisesRegex(m.IntegrityError, "javafx-base-21.0.13-mac.jar"):
            flow.check_javafx(self.base, artifacts, "macos-x64")
        del artifacts[("org.openjfx", "javafx-swing", "21.0.13", "javafx-swing-21.0.13-mac-aarch64.jar")]
        with self.assertRaisesRegex(m.IntegrityError, "javafx-swing-21.0.13-mac-aarch64.jar"):
            flow.check_javafx(self.base, artifacts, "macos-arm64")

    def test_verify_requires_metadata_pair_before_gradle(self):
        with patch.object(flow, "gradle_graphs") as runtime:
            with self.assertRaisesRegex(m.IntegrityError, "Required integrity path"):
                flow.acquire_or_verify(self.base, self.base / "work", self.output, m.host_key(), "verify", 1)
        runtime.assert_not_called()


class WorkflowContractTests(unittest.TestCase):
    def test_workflow_is_manual_and_reuses_only_existing_pins(self):
        source = WORKFLOW.read_text()
        self.assertRegex(source, r"(?m)^on:\n  workflow_dispatch:\n")
        self.assertNotRegex(source, r"(?m)^  (push|pull_request|schedule|workflow_call):")
        self.assertRegex(source, r"(?m)^permissions:\n  contents: read\n")
        self.assertEqual(source.count("actions: read"), 1)
        self.assertRegex(source, r"(?ms)^  merge:.*?^    permissions:\n      contents: read\n      actions: read\n")
        pins = re.findall(r"(?m)^ +(?:- )?uses: (\S+)", source)
        self.assertTrue(pins)
        allowed = "\n".join((WORKFLOW.parent / file).read_text() for file in ("gradle.yml", "build-native-libs.yml"))
        for pin in pins:
            self.assertRegex(pin, r"@[0-9a-f]{40}$")
            self.assertIn(f"uses: {pin}", allowed)

    def test_five_expected_runners_and_same_attempt_merge(self):
        source = WORKFLOW.read_text()
        runners = ("ubuntu-24.04", "ubuntu-24.04-arm", "ubuntu-24.04", "ubuntu-24.04", "windows-2025")
        for host, runner in zip(m.HOSTS, runners, strict=True):
            self.assertRegex(source, rf"(?m)^  {host}:\n(?:    [^\n]+\n)*?    runs-on: {re.escape(runner)}\n")
            self.assertIn(f"      VERIFY_HOST: {host}\n", source)
        for mac_host in ("macos-x64", "macos-arm64"):
            self.assertRegex(source, rf"(?ms)^  {mac_host}:.*?DARWINKIT_CROSS: 'true'")
        self.assertIn("--allow-darwinkit-cross", source)
        self.assertNotIn("runs-on: macos-", source)
        for predecessor, host in zip(m.HOSTS[:-1], m.HOSTS[1:], strict=True):
            self.assertIn(f"  {host}:\n    needs: {predecessor}\n    runs-on:", source)
        self.assertIn("needs: [" + ", ".join(m.HOSTS) + "]", source)
        self.assertIn("if: inputs.mode == 'acquire'", source)
        self.assertIn('gh run download "$GITHUB_RUN_ID"', source)
        self.assertIn('"dependency-acquire-$GITHUB_RUN_ATTEMPT-$host"', source)
        self.assertEqual(source.count("steps: *resolve"), 4)

    def test_sf_export_is_independent_and_uses_runner_temp(self):
        source = WORKFLOW.read_text()
        before, export_and_merge = source.split("\n  sf-symbols-export:\n")
        export, merge = export_and_merge.split("\n  merge:\n")
        self.assertNotIn("--import-sf-availability", before + merge)
        self.assertIn("    needs: windows-x64\n", export)
        self.assertIn("    runs-on: ubuntu-24.04\n", export)
        self.assertIn("    if: ${{ inputs.mode == 'acquire' && !cancelled() }}\n", export)
        self.assertIn("    continue-on-error: true\n", export)
        self.assertIn("generate_icon_catalogues.py --check", export)
        self.assertIn("$RUNNER_TEMP/sf-symbols-availability", export)
        self.assertIn("name: sf-symbols-availability-${{ github.run_attempt }}", export)
        self.assertNotIn("sf-symbols-export", merge)

    def test_darwinkit_cross_flag_rejects_non_macos_hosts(self):
        with patch.object(m, "host_key", return_value="linux-x64"):
            with self.assertRaisesRegex(m.IntegrityError, "Runner architecture does not match"):
                flow.acquire_or_verify(
                    WORKFLOW.parents[1],
                    Path("/tmp/nonexistent-scratch-dk"),
                    Path("/tmp/nonexistent-out-dk"),
                    "windows-x64",
                    "verify",
                    1,
                    allow_darwinkit_cross=True,
                )


if __name__ == "__main__":
    unittest.main()

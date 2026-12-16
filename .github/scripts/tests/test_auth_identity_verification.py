import importlib.util
from pathlib import Path
import tempfile
import time
import unittest
import hashlib
import json
import os
from datetime import datetime, timezone
import xml.etree.ElementTree as ET

p = Path(__file__).resolve().parents[1] / "verify_auth_identity_results.py"
spec = importlib.util.spec_from_file_location("identity_verifier", p)
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)

class IdentityXmlVerificationTest(unittest.TestCase):
    def test_batch_two_providers_require_every_method_and_fresh_cleanup(self):
        import json
        import xml.etree.ElementTree as ET
        for task in ("auth-service:staffLoginProvidersTest", "auth-service:platformTenantProvidersTest"):
            cls, methods = verifier.TASKS[task]
            with self.subTest(task=task), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / "auth-service/build/test-results" / task.split(":")[1]
                output.mkdir(parents=True)
                report = output / "TEST-batch-two.xml"
                run_id = "c" * 32
                cleanup = Path(directory) / "build/qip-d02/providers" / run_id / "process-cleanup.json"
                cleanup.parent.mkdir(parents=True)
                cleanup.write_text(json.dumps({"runId": run_id, "allStopped": True, "processIds": [1, 2, 3, 4]}))
                for missing in methods:
                    node = ET.Element("testsuite", name=cls, tests=str(len(methods)-1), errors="0", failures="0", skipped="0")
                    for method in methods - {missing}:
                        ET.SubElement(node, "testcase", name=method+"()", classname=cls)
                    ET.ElementTree(node).write(report)
                    with self.assertRaisesRegex(ValueError, "methods missing"):
                        verifier.verify(directory, task, 0, "All", run_id)
                node = ET.Element("testsuite", name=cls, tests=str(len(methods)), errors="0", failures="0", skipped="0")
                for method in methods:
                    ET.SubElement(node, "testcase", name=method+"()", classname=cls)
                ET.ElementTree(node).write(report)
                # Shared raw cleanup no longer establishes task attribution. Preserve the
                # Batch 2 positive/cleanup regression using the CP2 execution receipt protocol.
                helper = StaffLoginCoverageTest()
                helper.setUp()
                self.addCleanup(helper.doCleanups)
                fixture = helper.emit(task)
                self.assertEqual(helper.check(fixture), len(methods))
                (fixture[2].parent / "process-cleanup.json").unlink()
                with self.assertRaisesRegex(ValueError, "cleanup evidence missing"):
                    helper.check(fixture)

    def test_each_staff_scenario_is_required_in_both_provider_slices(self):
        import json
        import xml.etree.ElementTree as ET
        staff = {
            "staffPublicLoginIssuesPersistedIdentityThroughActualProviders",
            "staffSameUsernameCredentialsRemainIsolatedAcrossTenants",
            "staffSpoofedIdentityHeadersNeverEstablishAuthority",
            "staffAssignedAndUnassignedBranchSelectionStaysTenantBound",
            "staffInvalidCredentialsAndContextsNeverIssueTokens",
            "staffAuthenticatedFollowupCannotReadForeignTenantViaSpoofing",
        }
        self.assertTrue(staff <= verifier.PROVIDERS)
        task = "auth-service:identityProvidersTest"
        cls, base = verifier.TASKS[task]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "auth-service/build/test-results/identityProvidersTest"
            output.mkdir(parents=True)
            run_id = "b" * 32
            cleanup = Path(directory) / "build/qip-d02/providers" / run_id / "process-cleanup.json"
            cleanup.parent.mkdir(parents=True)
            cleanup.write_text(json.dumps({"runId": run_id, "allStopped": True, "processIds": [1, 2, 3, 4]}))
            report = output / "TEST-staff.xml"
            for slice_name in ("Registration", "All"):
                required = base | (verifier.MFA_PROVIDERS if slice_name == "All" else set())
                for missing in staff:
                    with self.subTest(slice=slice_name, missing=missing):
                        node = ET.Element("testsuite", name=cls, tests=str(len(required)-1), errors="0", failures="0", skipped="0")
                        for name in required - {missing}:
                            ET.SubElement(node, "testcase", name=name+"()", classname=cls)
                        ET.ElementTree(node).write(report)
                        with self.assertRaisesRegex(ValueError, "methods missing"):
                            verifier.verify(directory, task, 0, slice_name, run_id)
                # Duplicate staff observations cannot pad mandatory discovery.
                node = ET.Element("testsuite", name=cls, tests=str(len(required)+1), errors="0", failures="0", skipped="0")
                for name in sorted(required) + [sorted(staff)[0]]:
                    ET.SubElement(node, "testcase", name=name+"()", classname=cls)
                ET.ElementTree(node).write(report)
                with self.assertRaisesRegex(ValueError, "Duplicate"):
                    verifier.verify(directory, task, 0, slice_name, run_id)

    def test_missing_and_unknown_reports_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError):
                verifier.verify(directory, "auth-service:identityProvidersTest", time.time(), "Registration")
            with self.assertRaises(ValueError):
                verifier.verify(directory, "unknown", time.time(), "Registration")

    def test_manifest_stale_skips_and_wrong_class_are_rejected(self):
        import xml.etree.ElementTree as ET
        task = "auth-service:registrationLifecyclePostgresTest"
        cls, methods = verifier.TASKS[task]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "auth-service/build/test-results/registrationLifecyclePostgresTest"
            output.mkdir(parents=True)
            node = ET.Element("testsuite", name=cls, tests=str(len(methods)), errors="0", failures="0", skipped="0")
            for name in methods:
                ET.SubElement(node, "testcase", name=name+"()", classname=cls)
            report = output / ("TEST-"+cls+".xml")
            ET.ElementTree(node).write(report)
            self.assertEqual(verifier.verify(directory, task, 0, "Registration"), len(methods))
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, time.time()+100, "Registration")
            node.set("skipped", "1")
            ET.ElementTree(node).write(report)
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "Registration")
            node.set("skipped", "0")
            node.remove(node.find("testcase"))
            node.set("tests", str(len(methods)-1))
            ET.ElementTree(node).write(report)
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "Registration")

    def test_provider_manifest_requires_full_mode_and_fresh_process_cleanup(self):
        import json
        import xml.etree.ElementTree as ET
        task = "auth-service:identityProvidersTest"
        cls, methods = verifier.TASKS[task]
        run_id = "a" * 32
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "auth-service/build/test-results/identityProvidersTest"
            output.mkdir(parents=True)
            node = ET.Element("testsuite", name=cls, tests=str(len(methods)), errors="0", failures="0", skipped="0")
            for name in methods:
                ET.SubElement(node, "testcase", name=name+"()", classname=cls)
            report = output / ("TEST-"+cls+".xml")
            ET.ElementTree(node).write(report)
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "Registration", run_id)
            cleanup = Path(directory) / "build/qip-d02/providers" / run_id / "process-cleanup.json"
            cleanup.parent.mkdir(parents=True)
            data = {"runId": run_id, "allStopped": True, "processIds": [1, 2, 3, 4]}
            cleanup.write_text(json.dumps(data))
            self.assertEqual(verifier.verify(directory, task, 0, "Registration", run_id), len(methods))
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "All", run_id)
            for name in verifier.MFA_PROVIDERS:
                ET.SubElement(node, "testcase", name=name+"()", classname=cls)
            node.set("tests", str(len(methods | verifier.MFA_PROVIDERS)))
            ET.ElementTree(node).write(report)
            verifier.verify(directory, task, 0, "All", run_id)
            data["allStopped"] = False
            cleanup.write_text(json.dumps(data))
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "All", run_id)

    def test_wrong_class_and_error_counts_fail(self):
        import xml.etree.ElementTree as ET
        task = "auth-service:mfaLifecyclePostgresTest"
        cls, methods = verifier.TASKS[task]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "auth-service/build/test-results/mfaLifecyclePostgresTest"
            output.mkdir(parents=True)
            node = ET.Element("testsuite", name=cls, tests=str(len(methods)), errors="1", failures="0", skipped="0")
            for name in methods:
                ET.SubElement(node, "testcase", name=name+"()", classname=cls)
            report = output / "TEST-fixture.xml"
            ET.ElementTree(node).write(report)
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "All")
            node.set("errors", "0")
            node.find("testcase").set("classname", "unrelated.Class")
            ET.ElementTree(node).write(report)
            with self.assertRaises(ValueError):
                verifier.verify(directory, task, 0, "All")

    def test_duplicate_methods_cannot_pad_required_discovery(self):
        import xml.etree.ElementTree as ET
        task = "auth-service:mfaLifecyclePostgresTest"
        cls, methods = verifier.TASKS[task]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "auth-service/build/test-results/mfaLifecyclePostgresTest"
            output.mkdir(parents=True)
            node = ET.Element("testsuite", name=cls, tests=str(len(methods)+1), errors="0", failures="0", skipped="0")
            for name in list(methods)+[next(iter(methods))]:
                ET.SubElement(node, "testcase", name=name+"()", classname=cls)
            ET.ElementTree(node).write(output / "TEST-duplicate.xml")
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                verifier.verify(directory, task, 0, "All")

    def test_each_review_regression_is_mandatory_in_full_provider_mode(self):
        import json
        import xml.etree.ElementTree as ET
        regressions = {"mfaPendingSetupRetryExpiresAfterBootstrapGrantLockWait",
                       "mfaEmailFirstCollisionAndUsernameOnlyResolveTheCorrectAccount"}
        self.assertTrue(regressions <= verifier.MFA_PROVIDERS)
        task = "auth-service:identityProvidersTest"
        cls, base = verifier.TASKS[task]
        required = base | verifier.MFA_PROVIDERS
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "auth-service/build/test-results/identityProvidersTest"
            output.mkdir(parents=True)
            run_id = "a" * 32
            cleanup = Path(directory) / "build/qip-d02/providers" / run_id / "process-cleanup.json"
            cleanup.parent.mkdir(parents=True)
            cleanup.write_text(json.dumps({"runId": run_id, "allStopped": True, "processIds": [1, 2, 3, 4]}))
            for missing in regressions:
                node = ET.Element("testsuite", name=cls, tests=str(len(required)-1), errors="0", failures="0", skipped="0")
                for name in required - {missing}:
                    ET.SubElement(node, "testcase", name=name+"()", classname=cls)
                ET.ElementTree(node).write(output / "TEST-missing-regression.xml")
                with self.assertRaisesRegex(ValueError, "methods missing"):
                    verifier.verify(directory, task, 0, "All", run_id)


class StaffLoginCoverageTest(unittest.TestCase):
    """Synthetic XML/cleanup controls for the verifier, not provider acceptance evidence."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.output = self.root / "build/qip-d02/all/fixture"
        self.output.mkdir(parents=True)
        self.run = "c" * 32
        self.base = round(time.time() - 100, 6)

    @staticmethod
    def iso(value):
        return datetime.fromtimestamp(value, timezone.utc).isoformat()

    def emit(self, task, slice_name="All", index=0):
        cls, methods = verifier.TASKS[task]
        if task == "auth-service:identityProvidersTest" and slice_name == "All":
            methods = methods | verifier.MFA_PROVIDERS
        started = self.base + index * 10
        ended = started + 5
        module, name = task.split(":")
        raw = self.root / module / "build/test-results" / name / ("TEST-" + cls + ".xml")
        raw.parent.mkdir(parents=True, exist_ok=True)
        node = ET.Element("testsuite", name=cls, tests=str(len(methods)), errors="0", failures="0", skipped="0")
        for method in sorted(methods):
            ET.SubElement(node, "testcase", name=method + "()", classname=cls)
        ET.ElementTree(node).write(raw)
        os.utime(raw, (started + 1, started + 1))
        archive = self.output / "reports" / task.replace(":", "-") / raw.name
        archive.parent.mkdir(parents=True, exist_ok=True)
        archive.write_bytes(raw.read_bytes())
        digest = hashlib.sha256(raw.read_bytes()).hexdigest()
        result = {"task": task, "startUtc": self.iso(started), "endUtc": self.iso(ended),
                  "exitCode": 0, "validation": "PASS", "reports": [
                      {"source": raw.name, "sourceSha256": digest, "archiveSha256": digest}]}
        evidence = None
        if task in verifier.PROVIDER_TASKS:
            result["taskEvidence"] = "evidence/" + task.replace(":", "-") + "/execution.json"
            evidence = self.output / result["taskEvidence"]
            evidence.parent.mkdir(parents=True, exist_ok=True)
            cleanup = evidence.parent / "process-cleanup.json"
            cleanup.write_text(json.dumps({"runId": self.run, "allStopped": True,
                                           "processIds": [index * 10 + i for i in range(1, 5)]}))
            os.utime(cleanup, (started + 2, started + 2))
            receipt = {"task": task, "runId": self.run, "startUtc": self.iso(started),
                       "endUtc": self.iso(ended), "cleanupSha256": hashlib.sha256(cleanup.read_bytes()).hexdigest(),
                       "reportSha256": {raw.name: digest}}
            evidence.write_text(json.dumps(receipt))
        return result, raw, evidence, started, ended

    def check(self, fixture, task=None):
        _, _, evidence, started, ended = fixture
        task = task or fixture[0]["task"]
        return verifier.verify(self.root, task, started, "All", self.run, evidence, ended)

    @staticmethod
    def rewrite_xml(fixture, change):
        _, raw, evidence, started, _ = fixture
        node = ET.parse(raw).getroot()
        change(node)
        ET.ElementTree(node).write(raw)
        os.utime(raw, (started + 1, started + 1))
        if evidence:
            receipt = json.loads(evidence.read_text())
            receipt["reportSha256"][raw.name] = hashlib.sha256(raw.read_bytes()).hexdigest()
            evidence.write_text(json.dumps(receipt))

    def test_complete_staff_report_and_unchanged_java_manifest(self):
        java = Path(__file__).resolve().parents[3] / "auth-service/src/test/java/com/bf/auth/identity/StaffLoginProvidersPostgresTest.java"
        import re
        methods = set(re.findall(r"@Test\s+void\s+(\w+)\(", java.read_text(encoding="utf-8")))
        self.assertEqual(methods, verifier.STAFF_LOGIN)
        self.assertEqual(len(methods), 16)
        self.assertEqual(self.check(self.emit(verifier.STAFF_TASK)), 16)

    def test_each_of_sixteen_methods_is_required(self):
        for missing in verifier.STAFF_LOGIN:
            with self.subTest(missing=missing):
                f = self.emit(verifier.STAFF_TASK)
                def remove(node):
                    node.remove(next(x for x in node if x.get("name") == missing + "()"))
                    node.set("tests", "15")
                self.rewrite_xml(f, remove)
                with self.assertRaisesRegex(ValueError, "methods missing"):
                    self.check(f)

    def test_missing_staff_xml_and_missing_attributed_cleanup_fail(self):
        f = self.emit(verifier.STAFF_TASK)
        f[1].unlink()
        with self.assertRaisesRegex(ValueError, "XML missing"):
            self.check(f)
        f = self.emit(verifier.STAFF_TASK)
        f[2].parent.joinpath("process-cleanup.json").unlink()
        with self.assertRaises(ValueError):
            self.check(f)
        with self.assertRaises(ValueError):
            verifier.verify(self.root, verifier.STAFF_TASK, f[3], "All", self.run)

    def test_failures_errors_skips_and_wrong_class_fail(self):
        for marker in ("failure", "error", "skipped"):
            for level in ("suite", "case"):
                with self.subTest(marker=marker, level=level):
                    f = self.emit(verifier.STAFF_TASK)
                    def mark(node):
                        if level == "suite":
                            node.set({"failure": "failures", "error": "errors", "skipped": "skipped"}[marker], "1")
                        else:
                            ET.SubElement(node.find("testcase"), marker)
                    self.rewrite_xml(f, mark)
                    with self.assertRaises(ValueError):
                        self.check(f)
        for level in ("suite", "case"):
            f = self.emit(verifier.STAFF_TASK)
            self.rewrite_xml(f, lambda n: n.set("name", "foreign.Class") if level == "suite"
                             else n.find("testcase").set("classname", "foreign.Class"))
            with self.assertRaises(ValueError):
                self.check(f)

    def test_duplicate_cannot_replace_missing_method_or_pad_discovery(self):
        f = self.emit(verifier.STAFF_TASK)
        def duplicate(node):
            cases = node.findall("testcase")
            cases[-1].set("name", cases[0].get("name"))
        self.rewrite_xml(f, duplicate)
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            self.check(f)

    def test_stale_xml_and_cleanup_from_previous_provider_fail(self):
        f = self.emit(verifier.STAFF_TASK, index=1)
        os.utime(f[1], (self.base, self.base))
        with self.assertRaisesRegex(ValueError, "Stale"):
            self.check(f)
        provider = self.emit("auth-service:identityProvidersTest")
        staff = self.emit(verifier.STAFF_TASK, index=1)
        # Same fixture run ID is insufficient: the provider task ended before staff started.
        borrowed = provider[2].parent / "process-cleanup.json"
        target = staff[2].parent / "process-cleanup.json"
        target.write_bytes(borrowed.read_bytes())
        os.utime(target, (self.base + 2, self.base + 2))
        with self.assertRaisesRegex(ValueError, "Fresh"):
            self.check(staff)
        staff = self.emit(verifier.STAFF_TASK, index=1)
        staff[2].write_bytes(provider[2].read_bytes())
        with self.assertRaisesRegex(ValueError, "attribution"):
            self.check(staff)

    def test_wrong_run_unstopped_duplicate_pids_and_tampered_receipt_fail(self):
        for field, value in [("runId", "d" * 32), ("allStopped", False),
                             ("processIds", [1, 2, 3]), ("processIds", [1, 1, 2, 3])]:
            with self.subTest(field=field, value=value):
                f = self.emit(verifier.STAFF_TASK)
                cleanup = f[2].parent / "process-cleanup.json"
                data = json.loads(cleanup.read_text())
                data[field] = value
                cleanup.write_text(json.dumps(data))
                os.utime(cleanup, (f[3] + 2, f[3] + 2))
                with self.assertRaises(ValueError):
                    self.check(f)
        for field, value in [("task", "auth-service:identityProvidersTest"),
                             ("runId", "d" * 32), ("startUtc", self.iso(self.base - 5)),
                             ("cleanupSha256", "0" * 64), ("reportSha256", {})]:
            f = self.emit(verifier.STAFF_TASK)
            receipt = json.loads(f[2].read_text())
            receipt[field] = value
            f[2].write_text(json.dumps(receipt))
            with self.assertRaises(ValueError):
                self.check(f)

    def suite(self, slice_name="All"):
        tasks = [self.emit(task, slice_name, i)[0]
                 for i, task in enumerate(verifier.expected_tasks(slice_name))]
        ledger = {"runId": self.run, "slice": slice_name, "status": "VERIFIED_TASKS", "cleanup": "PASS", "tasks": tasks}
        path = self.output / "ledger.json"
        path.write_text(json.dumps(ledger))
        return path, ledger

    def test_suite_completeness_and_registration_policy(self):
        for mode, count in [("All", 77), ("Registration", 20)]:
            path, ledger = self.suite(mode)
            self.assertEqual(verifier.verify_suite(self.root, path, mode, self.run), count)
        self.assertNotIn(verifier.STAFF_TASK, verifier.expected_tasks("Registration"))
        self.assertNotIn(verifier.PLATFORM_TASK, verifier.expected_tasks("Registration"))
        with self.assertRaises(ValueError):
            verifier.verify(self.root, verifier.STAFF_TASK, self.base, "Registration", self.run)

    def test_suite_rejects_omitted_task_even_when_all_recorded_tasks_pass(self):
        for missing in (verifier.STAFF_TASK, verifier.PLATFORM_TASK, verifier.BRANCH_TASK,
                        "auth-service:ownerMfaPostgresTest"):
            path, ledger = self.suite()
            ledger["tasks"] = [t for t in ledger["tasks"] if t["task"] != missing]
            path.write_text(json.dumps(ledger))
            with self.subTest(missing=missing), self.assertRaisesRegex(ValueError, "Incomplete"):
                verifier.verify_suite(self.root, path, "All", self.run)
        path, ledger = self.suite()
        ledger["tasks"][-1] = ledger["tasks"][-2]
        path.write_text(json.dumps(ledger))
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            verifier.verify_suite(self.root, path, "All", self.run)

    def test_suite_rechecks_xml_archives_attribution_and_cleanup(self):
        for alteration in ("validation", "archive", "cleanup", "taskEvidence"):
            path, ledger = self.suite()
            staff = next(t for t in ledger["tasks"] if t["task"] == verifier.STAFF_TASK)
            if alteration == "validation":
                staff["validation"] = "NOT_RUN"
            elif alteration == "archive":
                (self.output / "reports" / verifier.STAFF_TASK.replace(":", "-") / staff["reports"][0]["source"]).write_text("tampered")
            elif alteration == "cleanup":
                ledger["cleanup"] = "PENDING"
            else:
                staff["taskEvidence"] = next(t for t in ledger["tasks"] if t["task"] == "auth-service:identityProvidersTest")["taskEvidence"]
            path.write_text(json.dumps(ledger))
            with self.assertRaises(ValueError):
                verifier.verify_suite(self.root, path, "All", self.run)

    def test_platform_manifest_pins_every_approved_method(self):
        import re
        java = Path(__file__).resolve().parents[3] / "auth-service/src/test/java/com/bf/auth/identity/PlatformTenantProvidersPostgresTest.java"
        methods = set(re.findall(r"@Test\s+void\s+(\w+)\(", java.read_text(encoding="utf-8")))
        self.assertEqual(methods, verifier.PLATFORM_TENANTS)
        self.assertEqual(len(methods), 9)
        self.assertEqual(self.check(self.emit(verifier.PLATFORM_TASK)), 9)
        for missing in methods:
            f = self.emit(verifier.PLATFORM_TASK)
            def remove(node):
                node.remove(next(x for x in node if x.get("name") == missing + "()"))
                node.set("tests", "8")
            self.rewrite_xml(f, remove)
            with self.subTest(missing=missing), self.assertRaisesRegex(ValueError, "methods missing"):
                self.check(f)

    def test_platform_report_controls_reject_bad_evidence(self):
        for fault in ("missing", "class", "stale", "duplicate", "failure", "error", "skipped"):
            f = self.emit(verifier.PLATFORM_TASK)
            if fault == "missing":
                f[1].unlink()
            elif fault == "stale":
                os.utime(f[1], (self.base - 1, self.base - 1))
            else:
                def corrupt(node):
                    if fault == "class":
                        node.set("name", "foreign.Class")
                    elif fault == "duplicate":
                        cases = node.findall("testcase")
                        cases[-1].set("name", cases[0].get("name"))
                    else:
                        ET.SubElement(node.find("testcase"), fault)
                self.rewrite_xml(f, corrupt)
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.check(f)

    def test_all_provider_tasks_require_their_own_completed_cleanup(self):
        tasks = ("auth-service:identityProvidersTest", verifier.STAFF_TASK, verifier.PLATFORM_TASK, verifier.BRANCH_TASK)
        for index, task in enumerate(tasks):
            for fault in ("missing", "unfinished", "run", "borrow-receipt", "borrow-cleanup"):
                other = self.emit(tasks[(index + 1) % len(tasks)], index=0)
                f = self.emit(task, index=1)
                cleanup = f[2].parent / "process-cleanup.json"
                if fault == "missing":
                    cleanup.unlink()
                elif fault == "borrow-receipt":
                    f[2].write_bytes(other[2].read_bytes())
                elif fault == "borrow-cleanup":
                    borrowed = other[2].parent / "process-cleanup.json"
                    cleanup.write_bytes(borrowed.read_bytes())
                    os.utime(cleanup, (self.base + 2, self.base + 2))
                else:
                    data = json.loads(cleanup.read_text())
                    data["allStopped" if fault == "unfinished" else "runId"] = False if fault == "unfinished" else "d" * 32
                    cleanup.write_text(json.dumps(data))
                    os.utime(cleanup, (f[3] + 2, f[3] + 2))
                with self.subTest(task=task, fault=fault), self.assertRaises(ValueError):
                    self.check(f)


class BranchContextCoverageTest(unittest.TestCase):
    """Synthetic verifier controls only; actual branch acceptance remains the frozen Java suite."""

    def setUp(self):
        self.helper = StaffLoginCoverageTest()
        self.helper.setUp()
        self.addCleanup(self.helper.doCleanups)

    def emit(self, index=0):
        return self.helper.emit(verifier.BRANCH_TASK, index=index)

    def check(self, fixture):
        return self.helper.check(fixture)

    def test_frozen_twelve_methods_and_registration_exclusion(self):
        import re
        java = Path(__file__).resolve().parents[3] / "auth-service/src/test/java/com/bf/auth/identity/BranchContextProvidersPostgresTest.java"
        methods = set(re.findall(r"@Test\s+void\s+(\w+)\(", java.read_text(encoding="utf-8")))
        self.assertEqual(methods, verifier.BRANCH_CONTEXT)
        self.assertEqual(len(methods), 12)
        self.assertEqual(self.check(self.emit()), 12)
        self.assertNotIn(verifier.BRANCH_TASK, verifier.expected_tasks("Registration"))
        with self.assertRaises(ValueError):
            verifier.verify(self.helper.root, verifier.BRANCH_TASK, self.helper.base, "Registration", self.helper.run)

    def test_each_required_method_is_mandatory(self):
        for missing in verifier.BRANCH_CONTEXT:
            f = self.emit()
            def remove(node):
                node.remove(next(c for c in node if c.get("name") == missing + "()"))
                node.set("tests", "11")
            self.helper.rewrite_xml(f, remove)
            with self.subTest(missing=missing), self.assertRaisesRegex(ValueError, "methods missing"):
                self.check(f)

    def test_duplicate_extra_wrong_class_and_missing_xml_fail(self):
        for fault in ("duplicate", "extra", "suite-class", "case-class", "missing", "count"):
            f = self.emit()
            if fault == "missing":
                f[1].unlink()
            else:
                def corrupt(node):
                    if fault == "duplicate":
                        cases = node.findall("testcase")
                        cases[-1].set("name", cases[0].get("name"))
                    elif fault == "extra":
                        ET.SubElement(node, "testcase", name="unapprovedExtra()", classname=node.get("name"))
                        node.set("tests", "13")
                    elif fault == "suite-class":
                        node.set("name", "foreign.Class")
                    elif fault == "case-class":
                        node.find("testcase").set("classname", "foreign.Class")
                    else:
                        node.set("tests", "13")
                self.helper.rewrite_xml(f, corrupt)
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.check(f)

    def test_stale_late_failed_error_skipped_xml_fail(self):
        for fault in ("stale", "late", "failure", "error", "skipped"):
            for level in ("suite", "case"):
                f = self.emit()
                if fault in ("stale", "late"):
                    when = f[3] - 1 if fault == "stale" else f[4] + 1
                    os.utime(f[1], (when, when))
                else:
                    def mark(node):
                        if level == "suite":
                            node.set({"failure": "failures", "error": "errors", "skipped": "skipped"}[fault], "1")
                        else:
                            ET.SubElement(node.find("testcase"), fault)
                    self.helper.rewrite_xml(f, mark)
                with self.subTest(fault=fault, level=level), self.assertRaises(ValueError):
                    self.check(f)

    def test_task_run_interval_and_hash_attribution_fail_closed(self):
        for field, value in (("task", verifier.PLATFORM_TASK), ("runId", "d" * 32),
                             ("startUtc", self.helper.iso(self.helper.base - 1)),
                             ("endUtc", self.helper.iso(self.helper.base + 6)),
                             ("cleanupSha256", "0" * 64), ("reportSha256", {})):
            f = self.emit()
            data = json.loads(f[2].read_text()); data[field] = value; f[2].write_text(json.dumps(data))
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.check(f)

    def test_missing_and_other_provider_cleanup_fail(self):
        other = self.helper.emit(verifier.PLATFORM_TASK)
        for fault in ("missing", "stale", "late", "borrow-receipt", "borrow-cleanup", "unstopped", "wrong-run"):
            f = self.emit(index=1); cleanup = f[2].parent / "process-cleanup.json"
            if fault == "missing":
                cleanup.unlink()
            elif fault in ("stale", "late"):
                when = f[3] - 1 if fault == "stale" else f[4] + 1
                os.utime(cleanup, (when, when))
            elif fault == "borrow-receipt":
                f[2].write_bytes(other[2].read_bytes())
            elif fault == "borrow-cleanup":
                borrowed = other[2].parent / "process-cleanup.json"
                cleanup.write_bytes(borrowed.read_bytes()); os.utime(cleanup, (self.helper.base + 2, self.helper.base + 2))
            else:
                data = json.loads(cleanup.read_text()); data["allStopped" if fault == "unstopped" else "runId"] = False if fault == "unstopped" else "d" * 32
                cleanup.write_text(json.dumps(data)); os.utime(cleanup, (f[3] + 2, f[3] + 2))
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.check(f)

    def test_branch_task_cannot_be_missing_or_not_run_at_suite_level(self):
        for fault in ("missing", "not-run", "wrong-receipt", "archive-hash"):
            path, ledger = self.helper.suite()
            branch = next(t for t in ledger["tasks"] if t["task"] == verifier.BRANCH_TASK)
            if fault == "missing":
                ledger["tasks"].remove(branch)
            elif fault == "not-run":
                branch["validation"] = "NOT_RUN"
            elif fault == "wrong-receipt":
                branch["taskEvidence"] = next(t for t in ledger["tasks"] if t["task"] == verifier.PLATFORM_TASK)["taskEvidence"]
            else:
                branch["reports"][0]["archiveSha256"] = "0" * 64
            path.write_text(json.dumps(ledger))
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                verifier.verify_suite(self.helper.root, path, "All", self.helper.run)


class PosDeviceCoverageTest(unittest.TestCase):
    """Synthetic controls: not substitutes for the actual required provider suite."""
    def setUp(self):
        self.helper = StaffLoginCoverageTest()
        self.helper.setUp()
        self.addCleanup(self.helper.doCleanups)

    def check(self, fixture):
        _, _, evidence, started, ended = fixture
        return verifier.verify(self.helper.root, verifier.POS_DEVICE_TASK, started, "PosDevice",
                               self.helper.run, evidence, ended)

    def emit(self):
        return self.helper.emit(verifier.POS_DEVICE_TASK, slice_name="PosDevice")

    def test_exact_eight_source_methods_and_separate_routing(self):
        import re
        source = Path(__file__).resolve().parents[3] / "auth-service/src/test/java/com/bf/auth/identity/PosDeviceProvidersPostgresTest.java"
        methods = set(re.findall(r"@Test\s+void\s+(\w+)\(", source.read_text(encoding="utf-8")))
        self.assertEqual(methods, verifier.POS_DEVICE_METHODS)
        self.assertEqual(len(methods), 8)
        self.assertEqual(self.check(self.emit()), 8)
        self.assertEqual(verifier.expected_tasks("PosDevice"), [verifier.POS_DEVICE_TASK])
        self.assertNotIn(verifier.POS_DEVICE_TASK, verifier.expected_tasks("All"))
        workflow = (Path(__file__).resolve().parents[3] / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        job = workflow.split("  required-pos-device-context:\n", 1)[1].split("  order-tenant-isolation:\n", 1)[0]
        self.assertIn("-Slice PosDevice", job)
        self.assertIn("docker pull postgres:15-alpine", job)
        self.assertIn("docker pull redis:7-alpine", job)
        self.assertLess(job.index("docker pull redis:7-alpine"), job.index("-Slice PosDevice"))
        self.assertIn("'\"auth-service\"'", job)
        self.assertIn("'\"api-gateway\"'", job)
        self.assertIn("build/qip-d02/posdevice/", job)
        self.assertNotIn("github.event_name ==", job)

    def test_every_device_method_is_required_and_duplicates_are_rejected(self):
        for missing in verifier.POS_DEVICE_METHODS:
            for duplicate in (False, True):
                fixture = self.emit()
                def mutate(node):
                    case = next(x for x in node if x.get("name") == missing + "()")
                    if duplicate:
                        import copy
                        node.append(copy.deepcopy(case))
                    else:
                        node.remove(case)
                    node.set("tests", str(len(node.findall("testcase"))))
                self.helper.rewrite_xml(fixture, mutate)
                with self.assertRaisesRegex(ValueError, "methods missing|Duplicate identity"):
                    self.check(fixture)

    def test_device_xml_needs_its_own_completed_cleanup(self):
        fixture = self.emit()
        (fixture[2].parent / "process-cleanup.json").unlink()
        with self.assertRaises(ValueError):
            self.check(fixture)

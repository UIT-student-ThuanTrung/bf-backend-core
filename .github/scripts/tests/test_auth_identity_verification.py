import importlib.util
from pathlib import Path
import tempfile
import time
import unittest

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
                self.assertEqual(verifier.verify(directory, task, 0, "All", run_id), len(methods))
                cleanup.unlink()
                with self.assertRaisesRegex(ValueError, "cleanup evidence missing"):
                    verifier.verify(directory, task, 0, "All", run_id)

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

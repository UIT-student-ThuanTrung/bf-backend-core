import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github/scripts/verify_postgres_results.py"
spec = importlib.util.spec_from_file_location("verify_postgres_results", SCRIPT)
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class RequiredXmlTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.start = time.time() - 2

    def xml(self, task, cls, names=None, **attributes):
        module, name = task.split(":")
        path = self.root / module / "build/test-results" / name / ("TEST-" + cls + ".xml")
        path.parent.mkdir(parents=True, exist_ok=True)
        names = ["works()"] if names is None else names
        attrs = dict(name=cls, tests=str(len(names)), failures="0", errors="0", skipped="0")
        attrs.update(attributes)
        suite = ET.Element("testsuite", attrs)
        for method in names:
            ET.SubElement(suite, "testcase", classname=cls, name=method)
        ET.ElementTree(suite).write(path, encoding="utf-8")
        return path

    def valid(self, suite, task):
        for cls in verifier.TASKS[suite][task]:
            names = sorted(verifier.RECIPE_METHODS) if cls.endswith(".VersionedRecipeIntegrationTest") else verifier.RECEIPT_METHODS.get(task, {}).get(cls)
            if cls.endswith(".VietQrOrderPostgresTest"):
                names = ["revokedCounterRequiresManagerReviewAtAnotherActivePos"]
            if cls.endswith(".OrderBusinessPostgresTest"):
                names = ["closingBlocksOnDraftAndSerializesLateCreatesPerBranch",
                         "itemApprovalIsScopedBoundExpiresAndCanOnlyCommitOnce",
                         "cancellationReportReadsCommittedScopeAndHidesLegacyReasons"]
            if cls.endswith(".CashbookPostgresTest"):
                names = sorted(verifier.CASHBOOK_METHODS)
            self.xml(task, cls, names)
        return verifier.verify(self.root, suite, task, self.start)

    def test_all_eight_manifest_tasks_accept_fresh_complete_results(self):
        count = 0
        for suite, tasks in verifier.TASKS.items():
            for task in tasks:
                with self.subTest(suite=suite, task=task):
                    self.assertGreater(self.valid(suite, task)["tests"], 0)
                    count += 1
        self.assertEqual(count, 8)

    def test_missing_batch_and_wrong_task_fail(self):
        for suite, task in (("order", "order-service:tenantIsolationTest"),
                            ("catalog", "catalog-service:test"), ("unknown", "x:y")):
            with self.subTest(suite=suite, task=task):
                with self.assertRaises(ValueError):
                    verifier.verify(self.root, suite, task, self.start)

    def test_stale_or_partial_class_manifest_fails(self):
        task = "order-service:tenantIsolationTest"
        tenant, business, vietqr = verifier.TASKS["order"][task]
        self.xml(task, tenant)
        self.xml(task, business)
        with self.assertRaises(ValueError):
            verifier.verify(self.root, "order", task, self.start)
        path = self.xml(task, vietqr)
        os.utime(path, (self.start - 60, self.start - 60))
        with self.assertRaises(ValueError):
            verifier.verify(self.root, "order", task, self.start)

    def test_missing_conditional_recipe_method_fails(self):
        task = "recipe-service:postgresTest"
        self.valid("inventory-receipts-recipe", task)
        cls = "com.bf.recipe.versioned.VersionedRecipeIntegrationTest"
        self.xml(task, cls, sorted(verifier.RECIPE_METHODS)[1:])
        with self.assertRaises(ValueError):
            verifier.verify(self.root, "inventory-receipts-recipe", task, self.start)

    def test_each_required_receipt_method_cannot_be_silently_omitted(self):
        for task, classes in verifier.RECEIPT_METHODS.items():
            for cls, names in classes.items():
                for missing in names:
                    with self.subTest(task=task, method=missing):
                        self.valid("inventory-receipts-recipe", task)
                        self.xml(task, cls, [n for n in names if n != missing])
                        with self.assertRaisesRegex(ValueError, "receipt acceptance"):
                            verifier.verify(self.root, "inventory-receipts-recipe", task, self.start)

    def test_receipt_duplicate_mandatory_method_is_not_complete_coverage(self):
        for task, classes in verifier.RECEIPT_METHODS.items():
            for cls, names in classes.items():
                self.valid("inventory-receipts-recipe", task)
                self.xml(task, cls, names + [names[0]])
                with self.assertRaisesRegex(ValueError, "receipt acceptance"):
                    verifier.verify(self.root, "inventory-receipts-recipe", task, self.start)

    def test_receipt_cases_skipped_even_with_green_summary_fail(self):
        for task, classes in verifier.RECEIPT_METHODS.items():
            for cls in classes:
                self.valid("inventory-receipts-recipe", task)
                path=self.root / task.split(":")[0] / "build/test-results" / task.split(":")[1] / ("TEST-"+cls+".xml")
                tree=ET.parse(path);ET.SubElement(tree.getroot().find("testcase"), "skipped");tree.write(path)
                with self.assertRaises(ValueError):
                    verifier.verify(self.root, "inventory-receipts-recipe", task, self.start)

    def test_zero_inconsistent_and_unsuccessful_counts_fail(self):
        task, cls = "catalog-service:evidencePostgresTest", "com.bf.catalog.evidence.EvidencePostgresTest"
        for names, attrs in (([], {}), (["works"], {"tests": "2"}),
                              (["works"], {"skipped": "1"}), (["works"], {"errors": "1"}),
                              (["works"], {"failures": "1"})):
            with self.subTest(attrs=attrs, names=names):
                self.xml(task, cls, names, **attrs)
                with self.assertRaises(ValueError):
                    verifier.verify(self.root, "catalog", task, self.start)

    def test_testcase_skip_error_failure_rejected_even_if_summary_claims_zero(self):
        task, cls = "catalog-service:evidencePostgresTest", "com.bf.catalog.evidence.EvidencePostgresTest"
        for tag in ("skipped", "error", "failure"):
            with self.subTest(tag=tag):
                path = self.xml(task, cls)
                tree = ET.parse(path)
                ET.SubElement(tree.getroot().find("testcase"), tag)
                tree.write(path)
                with self.assertRaises(ValueError):
                    verifier.verify(self.root, "catalog", task, self.start)

    def test_wrong_class_malformed_xml_and_incomplete_attributes_fail(self):
        task, cls = "catalog-service:evidencePostgresTest", "com.bf.catalog.evidence.EvidencePostgresTest"
        path = self.xml(task, cls)
        for text in ("<", "<testsuites/>", '<testsuite name="unknown"><testcase/></testsuite>'):
            with self.subTest(text=text):
                path.write_text(text, encoding="utf-8")
                with self.assertRaises((ValueError, KeyError, ET.ParseError)):
                    verifier.verify(self.root, "catalog", task, self.start)
        self.xml(task, cls, name="wrong")
        with self.assertRaises(ValueError):
            verifier.verify(self.root, "catalog", task, self.start)

    def test_cli_invalid_and_missing_results_fail_without_payload_dump(self):
        args = [sys.executable, "-B", str(SCRIPT), "--root", str(self.root),
                "--suite", "catalog", "--task", "catalog-service:evidencePostgresTest"]
        for start in ("bad", "2026-01-01T00:00:00", "2026-01-01T00:00:00Z"):
            with self.subTest(start=start):
                result = subprocess.run(args + ["--started", start], capture_output=True, text=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, "")
                self.assertIn("validation failed", result.stderr)

    def test_cli_returns_only_json_for_a_fresh_required_task(self):
        from datetime import datetime, timezone
        self.valid("catalog", "catalog-service:evidencePostgresTest")
        result = subprocess.run([
            sys.executable, "-B", str(SCRIPT), "--root", str(self.root),
            "--suite", "catalog", "--task", "catalog-service:evidencePostgresTest",
            "--started", datetime.fromtimestamp(self.start, timezone.utc).isoformat(),
        ], capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr, "")
        self.assertEqual(json.loads(result.stdout)["tests"], 1)

    def test_each_cashbook_acceptance_method_cannot_be_omitted_or_duplicated(self):
        task, cls = "cashflow-service:orderPaymentPostgresTest", "com.bf.cashflow.CashbookPostgresTest"
        for name in verifier.CASHBOOK_METHODS:
            for invalid in ([n for n in verifier.CASHBOOK_METHODS if n != name],
                            sorted(verifier.CASHBOOK_METHODS) + [name]):
                self.valid("cashflow-income", task)
                self.xml(task, cls, invalid)
                with self.assertRaisesRegex(ValueError, "cashbook acceptance"):
                    verifier.verify(self.root, "cashflow-income", task, self.start)

    def test_cashbook_required_methods_exist_in_actual_source(self):
        path = ROOT / "cashflow-service/src/test/java/com/bf/cashflow/CashbookPostgresTest.java"
        text = path.read_text(encoding="utf-8")
        import re
        self.assertEqual(set(re.findall(r"@Test\s+void (\w+)\(", text)), verifier.CASHBOOK_METHODS)

    def test_source_manifest_still_names_existing_classes_and_recipe_methods(self):
        for tasks in verifier.TASKS.values():
            for task, classes in tasks.items():
                module, name = task.split(":")
                source = "financialIntegration" if name == "orderCashflowPostgresTest" else "test"
                for cls in classes:
                    path = ROOT / module / "src" / source / "java" / (cls.replace(".", "/") + ".java")
                    self.assertTrue(path.is_file(), path)
                    if cls.endswith(".VersionedRecipeIntegrationTest"):
                        text = path.read_text(encoding="utf-8")
                        for method in verifier.RECIPE_METHODS:
                            self.assertIn("void " + method + "(", text)


if __name__ == "__main__":
    unittest.main()

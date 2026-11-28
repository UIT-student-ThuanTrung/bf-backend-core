import importlib.util
import json
from pathlib import Path
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET

spec = importlib.util.spec_from_file_location("reset_results", Path(__file__).resolve().parents[1] / "verify_auth_reset_results.py")
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class ResetEvidenceGuards(unittest.TestCase):
    def fixture(self, root):
        folder = Path(root) / "auth-service/build/test-results/passwordResetProvidersPostgresTest"
        folder.mkdir(parents=True)
        xml = ET.Element("testsuite", name=verifier.CLASS, tests="10", failures="0", errors="0", skipped="0")
        for method in sorted(verifier.METHODS):
            ET.SubElement(xml, "testcase", classname=verifier.CLASS, name=method + "()")
        path = folder / "TEST-provider.xml"
        ET.ElementTree(xml).write(path)
        cleanup = Path(root) / "build/qip-d02/providers" / ("a" * 32) / "process-cleanup.json"
        cleanup.parent.mkdir(parents=True)
        data = {"runId": "a" * 32, "allStopped": True, "processIds": [101, 102, 103, 104]}
        cleanup.write_text(json.dumps(data))
        return path, xml, cleanup, data

    def verify(self, root, started=0, run="a" * 32):
        return verifier.verify(root, verifier.TASK, started, run)

    def test_exact_fresh_providers(self):
        with tempfile.TemporaryDirectory() as root:
            self.fixture(root)
            self.assertEqual(self.verify(root), 10)

    def test_missing_or_stale_report(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaises(ValueError): self.verify(root)
            self.fixture(root)
            with self.assertRaises(ValueError): self.verify(root, time.time() + 10)

    def test_failure_error_and_skip(self):
        for flag in ("failures", "errors", "skipped"):
            with self.subTest(flag=flag), tempfile.TemporaryDirectory() as root:
                path, xml, _, _ = self.fixture(root)
                xml.set(flag, "1")
                ET.ElementTree(xml).write(path)
                with self.assertRaises(ValueError): self.verify(root)

    def test_duplicate_missing_extra_or_unknown_method(self):
        for mode in ("duplicate", "missing", "extra", "unknown"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as root:
                path, xml, _, _ = self.fixture(root)
                if mode == "duplicate": xml[0].set("name", xml[1].get("name"))
                elif mode == "missing": xml.remove(xml[0])
                elif mode == "extra": ET.SubElement(xml, "testcase", classname=verifier.CLASS, name="extra()")
                else: xml[0].set("name", "unknown()")
                ET.ElementTree(xml).write(path)
                with self.assertRaises(ValueError): self.verify(root)

    def test_class_and_nested_failure(self):
        for mode in ("class", "failure"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as root:
                path, xml, _, _ = self.fixture(root)
                if mode == "class": xml[0].set("classname", "wrong")
                else: ET.SubElement(xml[0], "failure")
                ET.ElementTree(xml).write(path)
                with self.assertRaises(ValueError): self.verify(root)

    def test_multiple_reports(self):
        with tempfile.TemporaryDirectory() as root:
            path, _, _, _ = self.fixture(root)
            path.with_name("TEST-extra.xml").write_bytes(path.read_bytes())
            with self.assertRaises(ValueError): self.verify(root)

    def test_cleanup_missing_stale_or_wrong_run(self):
        for mode in ("missing", "stale", "run", "running", "duplicate", "count", "pid"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as root:
                _, _, cleanup, data = self.fixture(root)
                if mode == "missing": cleanup.unlink()
                else:
                    if mode == "run": data["runId"] = "b" * 32
                    elif mode == "running": data["allStopped"] = False
                    elif mode == "duplicate": data["processIds"] = [1, 1, 2, 3]
                    elif mode == "count": data["processIds"] = [1, 2, 3]
                    elif mode == "pid": data["processIds"] = [1, 2, 3, "4"]
                    cleanup.write_text(json.dumps(data))
                    if mode == "stale":
                        import os
                        os.utime(cleanup, (1, 1))
                with self.assertRaises(ValueError): self.verify(root, 2)

    def test_task_and_run_are_exact(self):
        with tempfile.TemporaryDirectory() as root:
            self.fixture(root)
            with self.assertRaises(ValueError): self.verify(root, run="foreign")
            with self.assertRaises(ValueError): verifier.verify(root, "other:task", 0, "a" * 32)


if __name__ == "__main__":
    unittest.main()

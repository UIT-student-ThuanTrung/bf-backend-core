import importlib.util
import json
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

spec=importlib.util.spec_from_file_location("revocation_results",Path(__file__).resolve().parents[1]/"verify_auth_revocation_results.py")
verifier=importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)

class RevocationEvidenceGuards(unittest.TestCase):
    def report(self,root,task):
        cls,methods=verifier.TASKS[task]
        directory=Path(root)/"auth-service/build/test-results"/task.split(":")[-1]
        directory.mkdir(parents=True)
        xml=ET.Element("testsuite",name="com.bf.auth.identity."+cls,tests=str(len(methods)),failures="0",errors="0",skipped="0")
        for method in methods:ET.SubElement(xml,"testcase",name=method+"()",classname="com.bf.auth.identity."+cls)
        path=directory/"TEST-owned.xml";ET.ElementTree(xml).write(path)
        return path,xml
    def test_exact_fresh_database_manifest(self):
        with tempfile.TemporaryDirectory() as root:
            task="auth-service:revocationStorePostgresTest";self.report(root,task)
            self.assertEqual(verifier.verify(root,task,0),len(verifier.STORE))
    def test_stale_xml_is_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            task="auth-service:revocationStorePostgresTest";self.report(root,task)
            with self.assertRaises(ValueError):verifier.verify(root,task,time.time()+10)
    def test_skip_error_or_missing_method_is_rejected(self):
        for field in ["skipped","errors","failures"]:
            with tempfile.TemporaryDirectory() as root:
                task="auth-service:revocationStorePostgresTest";path,xml=self.report(root,task);xml.set(field,"1");ET.ElementTree(xml).write(path)
                with self.assertRaises(ValueError):verifier.verify(root,task,0)
    def test_duplicate_or_unknown_method_is_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            task="auth-service:revocationStorePostgresTest";path,xml=self.report(root,task);xml[0].set("name","unreviewed()");ET.ElementTree(xml).write(path)
            with self.assertRaises(ValueError):verifier.verify(root,task,0)
    def test_provider_cleanup_is_mandatory_and_bound_to_run(self):
        with tempfile.TemporaryDirectory() as root:
            task="auth-service:revocationProvidersPostgresTest";self.report(root,task);run="a"*32
            with self.assertRaises(ValueError):verifier.verify(root,task,0,run)
            path=Path(root)/"build/qip-d03/providers"/run/"process-cleanup.json";path.parent.mkdir(parents=True)
            path.write_text(json.dumps(dict(runId=run,allStopped=True,processIds=list(range(1,7)))))
            self.assertEqual(verifier.verify(root,task,0,run),len(verifier.PROVIDERS))
            path.write_text(json.dumps(dict(runId="b"*32,allStopped=True,processIds=list(range(1,7)))))
            with self.assertRaises(ValueError):verifier.verify(root,task,0,run)

if __name__=="__main__":unittest.main()

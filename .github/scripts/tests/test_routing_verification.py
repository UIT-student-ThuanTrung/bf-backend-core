"""Negative checks of evidence admission, never provider runtime evidence."""
import importlib.util
from pathlib import Path
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET

spec = importlib.util.spec_from_file_location("routing_verifier", Path(__file__).resolve().parents[1] / "verify_routing_results.py")
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class RoutingVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.directory = self.root / "order-service/build/test-results/routingProvidersTest"
        self.directory.mkdir(parents=True)
        self.started = time.time() - 2
        self.node = ET.Element("testsuite", name="com.bf.order.integration.RoutingProvidersPostgresTest", tests=str(len(verifier.REQUIRED_METHODS)), failures="0", errors="0", skipped="0")
        for method in sorted(verifier.REQUIRED_METHODS):
            ET.SubElement(self.node, "testcase", name=method + "()", classname=self.node.attrib["name"])

    def write(self):
        ET.ElementTree(self.node).write(self.directory / "TEST-routing.xml")

    def check(self):
        return verifier.verify(self.root, "routing", "order-service:routingProvidersTest", self.started)

    def test_complete_manifest_admitted(self):
        self.write()
        self.assertEqual(self.check()["tests"], len(verifier.REQUIRED_METHODS))

    def test_missing_xml_rejected(self):
        with self.assertRaises(ValueError): self.check()

    def test_stale_xml_rejected(self):
        self.write()
        self.started = time.time() + 60
        with self.assertRaises(ValueError): self.check()

    def test_omitted_acceptance_method_rejected(self):
        self.node.remove(self.node.find("testcase"))
        self.node.set("tests", str(len(verifier.REQUIRED_METHODS) - 1))
        self.write()
        with self.assertRaises(ValueError): self.check()

    def test_skipped_method_rejected(self):
        ET.SubElement(self.node.find("testcase"), "skipped")
        self.write()
        with self.assertRaises(ValueError): self.check()

    def test_failure_rejected(self):
        ET.SubElement(self.node.find("testcase"), "failure")
        self.write()
        with self.assertRaises(ValueError): self.check()

    def test_wrong_class_rejected(self):
        self.node.find("testcase").set("classname", "FakeProviderTest")
        self.write()
        with self.assertRaises(ValueError): self.check()


class ReferenceVerificationTest(RoutingVerificationTest):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.directory = self.root / "order-service/build/test-results/referenceProvidersTest"
        self.directory.mkdir(parents=True)
        self.started = time.time() - 2
        self.node = ET.Element("testsuite", name="com.bf.order.integration.ReferenceProvidersPostgresTest",
                              tests=str(len(verifier.REFERENCE_METHODS)), failures="0", errors="0", skipped="0")
        for method in sorted(verifier.REFERENCE_METHODS):
            ET.SubElement(self.node, "testcase", name=method + "()", classname=self.node.attrib["name"])

    def check(self):
        return verifier.verify(self.root, "references", "order-service:referenceProvidersTest", self.started)

    def test_complete_manifest_admitted(self):
        self.write()
        self.assertEqual(self.check()["tests"], 36)

    def test_each_new_effectivity_scenario_is_required(self):
        for method in ("newerEffectiveFromPrecedesLargerOlderVersion", "sameEffectiveFromSelectsHighestVersion"):
            with self.subTest(method=method):
                case = next(case for case in self.node.findall("testcase") if case.attrib["name"] == method + "()")
                self.node.remove(case)
                self.node.set("tests", "35")
                self.write()
                with self.assertRaises(ValueError): self.check()
                self.node.append(case)
                self.node.set("tests", "36")

    def test_original_28_without_new_scenarios_are_rejected(self):
        for case in list(self.node):
            if case.attrib["name"] in ("newerEffectiveFromPrecedesLargerOlderVersion()", "sameEffectiveFromSelectsHighestVersion()"):
                self.node.remove(case)
        for method in (
            "recipeLegacyAuthenticationAndCatalogWireBaselineAreDistinct",
            "recipeTenantOnlyCredentialReadsMinimalActualCatalogProjection",
            "recipeProductReferenceRejectsWrongCallerActionAndOtherProviderCredentials",
            "recipeProductReferenceEnforcesTenantScopeAndRejectsIdentityHeaderSpoofing",
            "missingExpiredRevokedAndStaleRecipeProductGrantsFailClosed",
            "actualRecipeApplicationMapsRealCatalogEnvelopeThroughServiceTrust",
        ):
            case = next(case for case in self.node.findall("testcase") if case.attrib["name"] == method + "()")
            self.node.remove(case)
        self.node.set("tests", "28")
        self.write()
        with self.assertRaises(ValueError): self.check()

    def test_duplicated_case_rejected(self):
        first = self.node.find("testcase")
        ET.SubElement(self.node, "testcase", name=first.attrib["name"], classname=first.attrib["classname"])
        self.node.set("tests", str(len(self.node.findall("testcase"))))
        self.write()
        with self.assertRaises(ValueError): self.check()

if __name__ == "__main__": unittest.main()

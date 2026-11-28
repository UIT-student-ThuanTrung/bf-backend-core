import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import unittest


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github/scripts/affected_modules.py"
spec = importlib.util.spec_from_file_location("affected_modules", SCRIPT)
selector = importlib.util.module_from_spec(spec)
spec.loader.exec_module(selector)

EXPECTED = [
    "common-library", "ai-service", "api-gateway", "auth-service",
    "cashflow-service", "catalog-service", "inventory-service",
    "kitchen-service", "order-service", "recipe-service", "table-service",
]
IMPLEMENTED = [name for name in EXPECTED if name != "ai-service"]


def project_task_edges(build):
    declarations = re.findall(r"\bdependsOn\s+((?:'[^']+'\s*,\s*)*'[^']+')", build)
    return {edge for declaration in declarations
            for edge in re.findall(r"':([^':]+):([^']+)'", declaration)}


class SelectionTests(unittest.TestCase):
    def test_postgres_affected_policy(self):
        all_suites = ["cashflow-income", "order-cashflow", "inventory-receipts-recipe", "catalog"]
        cases = [
            (["root"], all_suites), (["common-library"], all_suites), (["infra"], all_suites),
            (["order-service"], ["order-cashflow"]), (["cashflow-service"], all_suites[:3]),
            (["auth-service"], ["inventory-receipts-recipe"]),
            (["inventory-service"], ["inventory-receipts-recipe"]),
            (["recipe-service"], ["inventory-receipts-recipe"]),
            (["catalog-service"], ["catalog"]),
            (["catalog-service", "auth-service", "catalog-service"], ["inventory-receipts-recipe", "catalog"]),
            (["api-gateway"], []), (["table-service"], []), (["kitchen-service"], []),
            (["ai-service"], []), ([], []),
        ]
        for changes, expected in cases:
            with self.subTest(changes=changes):
                self.assertEqual(selector.select_postgres_suites(changes), expected)
                self.assertEqual(selector.select_postgres_suites(list(reversed(changes))), expected)
        with self.assertRaises(ValueError):
            selector.select_postgres_suites(["root", "unknown"])

    def test_root_covers_all_modules_including_scaffold(self):
        self.assertEqual(selector.select_modules(["root"]), EXPECTED)

    def test_common_covers_every_implemented_module(self):
        self.assertEqual(selector.select_modules(["common-library"]), IMPLEMENTED)

    def test_each_module_only(self):
        for module in EXPECTED:
            with self.subTest(module=module):
                expected = {
                    "common-library": IMPLEMENTED,
                    "catalog-service": ["api-gateway", "catalog-service"],
                }.get(module, [module])
                self.assertEqual(selector.select_modules([module]), expected)

    def test_empty_and_infra_have_no_java_jobs(self):
        for changes in ([], ["infra"]):
            with self.subTest(changes=changes):
                self.assertEqual(selector.select_modules(changes), [])

    def test_unions_duplicates_and_input_order(self):
        cases = [
            (["infra", "root", "auth-service"], EXPECTED),
            (["root", "root"], EXPECTED),
            (["common-library", "ai-service"], EXPECTED),
            (["infra", "table-service"], ["table-service"]),
            (["catalog-service", "cashflow-service", "catalog-service"],
             ["api-gateway", "cashflow-service", "catalog-service"]),
            (["infra", "common-library"], IMPLEMENTED),
        ]
        for changes, expected in cases:
            with self.subTest(changes=changes):
                self.assertEqual(selector.select_modules(changes), expected)
                self.assertEqual(selector.select_modules(list(reversed(changes))), expected)

    def test_invalid_types_and_unknown_keys_fail(self):
        for changes in (None, {}, "root", 1, [None], [1], [[]], [{}],
                        ["unknown"], ["root", "unknown"], ["root\nmatrix=[]"]):
            with self.subTest(changes=changes):
                with self.assertRaises(ValueError):
                    selector.select_modules(changes)


class CliTests(unittest.TestCase):
    def test_postgres_cli_preserves_strict_validation(self):
        for payload, expected in (('["root"]', list(selector.POSTGRES_SUITES)), ('[]', []),
                                  ('["catalog-service"]', ["catalog"]), ('{"bad":1}', None)):
            env = os.environ.copy()
            env["CHANGED_FILTERS"] = payload
            result = subprocess.run([sys.executable, "-B", str(SCRIPT), "--postgres"],
                                    env=env, capture_output=True, text=True)
            if expected is None:
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, "")
            else:
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(json.loads(result.stdout), expected)

    def run_cli(self, payload):
        env = os.environ.copy()
        env.pop("CHANGED_FILTERS", None)
        if payload is not None:
            env["CHANGED_FILTERS"] = payload
        return subprocess.run([sys.executable, "-B", str(SCRIPT)], env=env,
                              capture_output=True, text=True, check=False)

    def test_success_is_one_clean_json_line(self):
        for keys, expected in (([], []), (["infra"], []), (["root"], EXPECTED),
                               (["catalog-service"], ["api-gateway", "catalog-service"]),
                               (["ai-service"], ["ai-service"])):
            with self.subTest(keys=keys):
                result = self.run_cli(json.dumps(keys))
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stderr, "")
                self.assertEqual(len(result.stdout.splitlines()), 1)
                self.assertEqual(json.loads(result.stdout), expected)

    def test_invalid_input_never_outputs_a_matrix_or_echoes_input(self):
        for payload in (None, "", "{", "null", "{}", '"root"', '[1]',
                        '["root", "unknown"]', '["root\\nmatrix=[]"]'):
            with self.subTest(payload=payload):
                result = self.run_cli(payload)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, "")
                self.assertEqual(result.stderr,
                                 "Invalid CHANGED_FILTERS: expected known filter names in a JSON array\n")


class RepositoryConsistencyTests(unittest.TestCase):
    def test_task_dependency_inventory_covers_every_argument(self):
        cases = [
            ("dependsOn ':catalog-service:publishToMavenLocal'",
             {("catalog-service", "publishToMavenLocal")}),
            ("dependsOn ':auth-service:bootJar', ':api-gateway:bootJar'",
             {("auth-service", "bootJar"), ("api-gateway", "bootJar")}),
            ("dependsOn 'classes',\n ':auth-service:bootJar',\n ':unexpected:verify'",
             {("auth-service", "bootJar"), ("unexpected", "verify")}),
            ("dependsOn 'classes'", set()),
        ]
        for declaration, expected in cases:
            with self.subTest(declaration=declaration):
                self.assertEqual(project_task_edges(declaration), expected)

    def test_module_inventory_and_scaffold_policy(self):
        settings = (ROOT / "settings.gradle").read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^include '([^']+)'", settings, re.M), EXPECTED)
        self.assertEqual(list(selector.MODULES), EXPECTED)
        empty = {name for name in EXPECTED
                 if not any((ROOT / name / "src/main").rglob("*.java"))}
        self.assertEqual(empty, selector.SCAFFOLDS)

    def test_project_edges_have_reviewed_ordinary_or_specialized_policy(self):
        edges = set()
        task_edges = set()
        for module in EXPECTED:
            build = (ROOT / module / "build.gradle").read_text(encoding="utf-8")
            edges.update((module, config, target) for config, target in re.findall(
                r"^\s*(\w+) project\(':([^']+)'\)", build, re.M))
            task_edges.update((module, target, task)
                              for target, task in project_task_edges(build))
        common_consumers = {
            "auth-service", "cashflow-service", "catalog-service", "inventory-service",
            "kitchen-service", "order-service", "recipe-service", "table-service",
        }
        expected = {(module, "implementation", "common-library") for module in common_consumers}
        expected.add(("cashflow-service", "financialIntegrationImplementation", "order-service"))
        self.assertEqual(edges, expected)
        self.assertEqual(task_edges, {
            ("api-gateway", "catalog-service", "publishToMavenLocal"),
            ("auth-service", "auth-service", "bootJar"),
            ("auth-service", "api-gateway", "bootJar"),
            # The dedicated revocation workflow owns the four-provider fixture.
            ("auth-service", "recipe-service", "bootJar"),
            ("auth-service", "table-service", "bootJar"),
        })
        revocation = (ROOT / ".github/workflows/auth-revocation.yml").read_text(encoding="utf-8")
        for module in ("auth-service", "api-gateway", "recipe-service", "table-service", "common-library"):
            self.assertIn(f"      - '{module}/**'", revocation)
        self.assertIn("./infra/test-required-auth-revocation.ps1 -Slice All", revocation)
        gateway = (ROOT / "api-gateway/build.gradle").read_text(encoding="utf-8")
        self.assertIn("dependsOn ':catalog-service:publishToMavenLocal'", gateway)
        catalog = (ROOT / "catalog-service/build.gradle").read_text(encoding="utf-8")
        self.assertIn("dependsOn 'contractTest'", catalog)
        self.assertEqual(selector.CONSUMERS, {"catalog-service": {"api-gateway"}})

    def test_reset_workflow_and_fresh_task_wiring(self):
        workflow = (ROOT / ".github/workflows/auth-reset.yml").read_text(encoding="utf-8")
        for path in ["auth-service/**", "api-gateway/**", "common-library/**", "build.gradle",
                     "settings.gradle", "gradle.properties", "gradlew", "gradlew.bat", "gradle/**",
                     "infra/test-required-auth-reset.ps1", "infra/tests/test-required-auth-reset.ps1",
                     "infra/test-required-auth-revocation.ps1", "infra/tests/test-required-auth-revocation.ps1",
                     "infra/test-required-postgres.ps1", "infra/tests/test-required-postgres.ps1",
                     ".github/scripts/verify_auth_reset_results.py", ".github/scripts/tests/test_auth_reset_verification.py",
                     ".github/scripts/tests/test_affected_modules.py", ".github/workflows/auth-reset.yml"]:
            self.assertIn(f"      - '{path}'", workflow)
        self.assertIn("run: ./infra/test-required-auth-reset.ps1 -DockerPath docker", workflow)
        self.assertNotIn("-Baseline", workflow)
        self.assertNotIn("continue-on-error", workflow)
        self.assertIn("if-no-files-found: error", workflow)
        build = (ROOT / "auth-service/build.gradle").read_text(encoding="utf-8")
        reset = build.split("tasks.register('passwordResetProvidersPostgresTest', Test)", 1)[1]
        for guard in ["failOnNoMatchingTests = true", "failOnNoDiscoveredTests = true",
                      "outputs.upToDateWhen { false }", "outputs.doNotCacheIf", "result.skippedTestCount != 0",
                      "dependsOn ':auth-service:bootJar', ':api-gateway:bootJar'"]:
            self.assertIn(guard, reset)

    def test_workflow_filters_and_selector_wiring(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        filters = workflow.split("          filters: |\n", 1)[1].split("\n      - name:", 1)[0]
        keys = re.findall(r"^            ([\w-]+):$", filters, re.M)
        self.assertEqual(set(keys), set(EXPECTED) | {"root", "infra"})
        root_patterns = filters.split("            root:\n", 1)[1].split("            common-library:", 1)[0]
        self.assertEqual(re.findall(r"- '([^']+)'", root_patterns), [
            "build.gradle", "settings.gradle", "gradle.properties", "gradlew", "gradlew.bat",
            "gradle/**", ".github/workflows/**", ".github/scripts/**",
        ])
        for module in EXPECTED:
            self.assertIn(f"            {module}:\n              - '{module}/**'", filters)
        self.assertIn("            infra:\n              - 'infra/**'", filters)
        self.assertLess(workflow.index("- name: Test affected module selection"),
                        workflow.index("- name: Generate matrix"))
        self.assertIn('python3 -B -m unittest discover -s .github/scripts/tests -p "test_*.py" -v', workflow)
        self.assertIn("CHANGED_FILTERS: ${{ steps.filter.outputs.changes }}", workflow)
        self.assertIn('MATRIX=$(python3 -B .github/scripts/affected_modules.py)', workflow)
        self.assertIn('echo "matrix=$MATRIX" >> "$GITHUB_OUTPUT"', workflow)
        self.assertIn('POSTGRES=$(python3 -B .github/scripts/affected_modules.py --postgres)', workflow)
        self.assertIn('echo "postgres=$POSTGRES" >> "$GITHUB_OUTPUT"', workflow)
        self.assertIn("postgres: ${{ steps.set-matrix.outputs.postgres }}", workflow)
        self.assertIn("suite: ${{ fromJSON(needs.detect-changes.outputs.postgres) }}", workflow)
        self.assertIn("QA_SUITE: ${{ matrix.suite }}", workflow)
        self.assertIn("-Suite $env:QA_SUITE", workflow)
        self.assertIn("-Suite order", workflow)
        self.assertNotIn("run: bash infra/test-order-postgres-docker.sh", workflow)
        self.assertNotIn("CHANGES='${{", workflow)
        self.assertNotIn("ACTIVE_SERVICES=", workflow)
        self.assertIn("infra: ${{ steps.filter.outputs.infra }}", workflow)
        self.assertIn("needs.detect-changes.outputs.matrix != '[]'", workflow)
        self.assertIn("${{ fromJSON(needs.detect-changes.outputs.matrix) }}", workflow)
        self.assertIn("if: contains(needs.detect-changes.outputs.matrix, '\"order-service\"') || "
                      "contains(needs.detect-changes.outputs.matrix, '\"api-gateway\"') || "
                      "needs.detect-changes.outputs.infra == 'true'", workflow)


    def test_required_references_job_covers_recipe_and_existing_provider_changes(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        job = workflow.split("  required-references:", 1)[1].split("\n  required-postgres:", 1)[0]
        trigger = next(line for line in job.splitlines() if line.startswith("    if:"))
        for module in ("recipe-service", "catalog-service", "order-service", "kitchen-service"):
            self.assertIn(module, trigger)
        self.assertIn("needs.detect-changes.outputs.infra", trigger)
        self.assertIn("-Suite references", job)
        self.assertIn("if-no-files-found: error", job)
        self.assertIn("  required-routing:", workflow)
        self.assertIn("reference-provider-results", job)


if __name__ == "__main__":
    unittest.main()

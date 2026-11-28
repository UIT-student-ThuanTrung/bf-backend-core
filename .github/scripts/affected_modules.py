"""Select ordinary CI test/packaging jobs from paths-filter change keys."""

import json
import os
import sys


MODULES = (
    "common-library", "ai-service", "api-gateway", "auth-service",
    "cashflow-service", "catalog-service", "inventory-service",
    "kitchen-service", "order-service", "recipe-service", "table-service",
)
SCAFFOLDS = frozenset({"ai-service"})
# Provider changes must also verify the consumer's ordinary contract tests.
CONSUMERS = {"catalog-service": frozenset({"api-gateway"})}
POSTGRES_SUITES = ("cashflow-income", "order-cashflow", "inventory-receipts-recipe", "catalog")


def select_modules(changes):
    if not isinstance(changes, list) or any(not isinstance(key, str) for key in changes):
        raise ValueError("Expected a JSON array of changed-filter names")
    if set(changes) - (set(MODULES) | {"root", "infra"}):
        raise ValueError("Unknown changed-filter name")
    if "root" in changes:
        return list(MODULES)
    selected = set(changes) & set(MODULES)
    if "common-library" in selected:
        selected.update(set(MODULES) - SCAFFOLDS)
    pending = list(selected)
    while pending:
        for consumer in CONSUMERS.get(pending.pop(), ()):
            if consumer not in selected:
                selected.add(consumer)
                pending.append(consumer)
    return [module for module in MODULES if module in selected]


def select_postgres_suites(changes):
    select_modules(changes)  # Share strict input validation with ordinary selection.
    if set(changes) & {"root", "common-library", "infra"}:
        return list(POSTGRES_SUITES)
    selected = set()
    if "order-service" in changes:
        selected.add("order-cashflow")
    if "cashflow-service" in changes:
        selected.update(POSTGRES_SUITES[:3])
    if set(changes) & {"auth-service", "inventory-service", "recipe-service"}:
        selected.add("inventory-receipts-recipe")
    if "catalog-service" in changes:
        selected.add("catalog")
    return [suite for suite in POSTGRES_SUITES if suite in selected]


def main():
    if sys.argv[1:] not in ([], ["--postgres"]):
        print("Usage: affected_modules.py [--postgres]", file=sys.stderr)
        return 1
    try:
        changes = json.loads(os.environ["CHANGED_FILTERS"])
        result = select_postgres_suites(changes) if sys.argv[1:] else select_modules(changes)
    except (KeyError, ValueError):
        # Never echo untrusted input or silently turn invalid data into no jobs.
        print("Invalid CHANGED_FILTERS: expected known filter names in a JSON array", file=sys.stderr)
        return 1
    print(json.dumps(result, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())

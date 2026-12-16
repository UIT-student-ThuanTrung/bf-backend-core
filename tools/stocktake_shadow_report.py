"""Summarize US-15 shadow data from 4–8 approved stocktake detail responses.

Save the JSON bodies from authenticated GET /api/v1/inventory/stocktakes/{id}
in one tenant, branch and ALL/GROUP scope. Pass the files as positional paths.
The report contains observed values, with nearest-rank percentiles, and no
credentials or names. Use the original files to investigate exceptional lines.
"""

import argparse
import json
from decimal import Decimal
from pathlib import Path
from uuid import UUID


def number(value):
    if isinstance(value, bool) or not isinstance(value, (Decimal, int)):
        raise ValueError("Expected a JSON number from the stocktake response")
    result = Decimal(value)
    if not result.is_finite():
        raise ValueError("Expected a finite stocktake value")
    return result


def percentiles(values):
    ordered = sorted(values)
    ranks = (90, 97, 98, 99)
    return {
        "samples": len(ordered),
        **{
            f"p{rank}": str(ordered[(rank * len(ordered) + 99) // 100 - 1]) if ordered else None
            for rank in ranks
        },
    }


def period_metrics(period):
    details = period["details"]
    if not isinstance(details, list) or not details:
        raise ValueError("An approved stocktake must contain counted details")
    ingredients = set()
    lines = []
    missing_price = nonpositive_stock = 0
    snapshot_value = Decimal(0)
    denominator_known = True
    for line in details:
        ingredient = UUID(line["ingredientId"])
        if ingredient in ingredients:
            raise ValueError("Duplicate ingredient in one stocktake")
        ingredients.add(ingredient)
        system = number(line["systemQty"])
        diff = number(line["diffQty"])
        cost = None if line["snapshotCost"] is None else number(line["snapshotCost"])
        if diff != number(line["countedQty"]) - system or (cost is not None and cost < 0):
            raise ValueError("Stocktake quantities or snapshot cost are inconsistent")
        if system < 0 or (system > 0 and cost is None):
            denominator_known = False
        elif cost is not None:
            snapshot_value += system * cost
        if diff == 0:
            continue
        if system <= 0:
            nonpositive_stock += 1
        if cost is None:
            missing_price += 1
        value = None if cost is None else abs(number(line["diffValue"]))
        rate = abs(diff) * 100 / system if system > 0 else None
        lines.append((value, rate, system > 0))

    total = None if missing_price else sum((value for value, _, _ in lines), Decimal(0))
    rate = total * 100 / snapshot_value if total is not None and denominator_known and snapshot_value > 0 else None
    return lines, total, rate, missing_price, nonpositive_stock


def summarize(responses):
    if not 4 <= len(responses) <= 8:
        raise ValueError("Use four to eight distinct approved stocktakes")
    scope = None
    periods = set()
    distributions = {key: [] for key in ("lineVnd", "linePercent", "periodVnd", "periodPercent")}
    reports = []
    for response in responses:
        if response.get("success") is not True or not isinstance(response.get("data"), dict):
            raise ValueError("Expected a successful stocktake detail response")
        period = response["data"]
        if period["status"] != "APPROVED" or period["thresholdMode"] != "SHADOW_UNCONFIGURED":
            raise ValueError("Use only approved periods from the shadow workflow")
        identity = UUID(period["stocktakeId"])
        if identity in periods:
            raise ValueError("Duplicate stocktake in sample")
        periods.add(identity)
        scope_kind, group = period["scope"], period.get("groupName")
        if (scope_kind == "ALL" and group is not None) or (scope_kind == "GROUP" and not group):
            raise ValueError("Invalid stocktake scope")
        if scope_kind not in ("ALL", "GROUP"):
            raise ValueError("Invalid stocktake scope")
        current_scope = (UUID(period["tenantId"]), UUID(period["branchId"]), scope_kind, group)
        if scope is not None and scope != current_scope:
            raise ValueError("Each report must use a single tenant, branch and stocktake scope")
        scope = current_scope

        lines, total, rate, missing_price, nonpositive_stock = period_metrics(period)
        distributions["lineVnd"].extend(value for value, _, regular in lines if regular and value is not None)
        distributions["linePercent"].extend(rate for value, rate, regular in lines if regular and value is not None)
        if total is not None and not nonpositive_stock:
            distributions["periodVnd"].append(total)
        if rate is not None and not nonpositive_stock:
            distributions["periodPercent"].append(rate)
        reports.append({"stocktakeId": str(identity), "changedLines": len(lines),
                        "missingPriceLines": missing_price, "nonpositiveStockLines": nonpositive_stock,
                        "absoluteVnd": str(total) if total is not None else None,
                        "absolutePercent": str(rate) if rate is not None else None})

    return {"mode": "SHADOW_OBSERVATIONS", "periodCount": len(periods), "periods": reports,
            "observedPercentiles": {key: percentiles(values) for key, values in distributions.items()}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("responses", nargs="+", type=Path)
    args = parser.parse_args()
    try:
        records = [json.loads(path.read_text(encoding="utf-8-sig"), parse_float=Decimal) for path in args.responses]
        result = summarize(records)
    except (ValueError, OSError, KeyError, AttributeError, TypeError):
        parser.exit(1, "Invalid shadow sample. Use four to eight scoped, distinct, approved stocktake detail responses.\n")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()

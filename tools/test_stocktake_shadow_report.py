import json
import subprocess
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from uuid import UUID

from stocktake_shadow_report import summarize


def uid(value):
    return str(UUID(int=value))


def detail(ingredient, system, actual, cost):
    return {"ingredientId": uid(ingredient), "systemQty": system, "countedQty": actual,
            "diffQty": actual - system, "snapshotCost": cost,
            "diffValue": None if cost is None else (actual - system) * cost}


def response(period, *details):
    return {"success": True, "data": {
        "stocktakeId": uid(period), "tenantId": uid(1), "branchId": uid(2), "scope": "GROUP",
        "groupName": "RAW-GROUP", "status": "APPROVED", "thresholdMode": "SHADOW_UNCONFIGURED",
        "details": list(details),
    }}


class StocktakeShadowReportTest(unittest.TestCase):
    def test_cli_keeps_positive_and_negative_variances_and_reports_nearest_rank(self):
        with TemporaryDirectory() as directory:
            samples = []
            for period, diff in enumerate((1, 2, 3, 4), start=10):
                path = Path(directory) / f"{period}.json"
                path.write_text(json.dumps(response(period, detail(3, 100, 100 - diff, 10),
                                                    detail(4, 100, 100 + diff, 10))), encoding="utf-8")
                samples.append(str(path))
            run = subprocess.run([sys.executable, str(Path(__file__).with_name("stocktake_shadow_report.py")), *samples],
                                 check=True, capture_output=True, text=True)
        report = json.loads(run.stdout)
        self.assertEqual("SHADOW_OBSERVATIONS", report["mode"])
        self.assertEqual("20", report["periods"][0]["absoluteVnd"])
        self.assertEqual("1", report["periods"][0]["absolutePercent"])
        self.assertEqual("80", report["observedPercentiles"]["periodVnd"]["p90"])
        self.assertEqual("4", report["observedPercentiles"]["linePercent"]["p99"])

    def test_keeps_unpriced_and_nonpositive_exceptions_out_of_percentiles(self):
        records = [response(10, detail(3, 100, 98, None)), response(11, detail(3, 0, 2, 10)),
                   response(12, detail(3, 100, 100, 10)), response(13, detail(3, 100, 99, 0))]
        report = summarize(records)
        first, second, _, fourth = report["periods"]
        self.assertEqual(1, first["missingPriceLines"])
        self.assertIsNone(first["absoluteVnd"])
        self.assertEqual(1, second["nonpositiveStockLines"])
        self.assertEqual("20", second["absoluteVnd"])
        self.assertIsNone(second["absolutePercent"])
        self.assertEqual("0", fourth["absoluteVnd"])
        self.assertEqual(1, report["observedPercentiles"]["linePercent"]["samples"])
        self.assertEqual("0", report["observedPercentiles"]["periodVnd"]["p90"])

    def test_rejects_duplicate_periods_mixed_scope_and_pending_counts(self):
        records = [response(period, detail(3, 5, 4, 10)) for period in range(10, 14)]
        with self.assertRaisesRegex(ValueError, "four to eight"):
            summarize(records[:3])
        with self.assertRaisesRegex(ValueError, "Duplicate stocktake"):
            summarize(records[:3] + [records[0]])
        records[3]["data"]["branchId"] = uid(9)
        with self.assertRaisesRegex(ValueError, "single tenant, branch"):
            summarize(records)
        records[3]["data"]["branchId"] = uid(2)
        records[3]["data"]["status"] = "SUBMITTED"
        with self.assertRaisesRegex(ValueError, "approved periods"):
            summarize(records)

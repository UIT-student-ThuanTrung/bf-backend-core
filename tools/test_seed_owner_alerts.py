import datetime as dt
import statistics
import unittest
import uuid

import seed_owner_alerts as seed


class LocalFixture:
    def __init__(self):
        self.t = dict(slug="moc-coffee", id=self.uid("tenant"), branches=[
            dict(code="MC01", id=self.uid("branch"), secondDevice=self.uid("device"),
                 staff=[dict(id=self.uid("staff"), role="CASHIER")])],
            products=[dict(variant=self.uid("variant"), price=35000, vat=8, id=self.uid("product"),
                           categoryId=self.uid("group"), name="Bánh", size="M")])
        self.calls = []

    @staticmethod
    def uid(key):
        return str(uuid.uuid5(uuid.NAMESPACE_URL, key))

    @staticmethod
    def q(value):
        return "'" + str(value).replace("'", "''") + "'"

    def tx(self, service, query, branch, write):
        self.calls.append((service, "ROLLBACK TO preview" in query))


class AlertSeedTest(unittest.TestCase):
    day = dt.date(2026, 12, 20)

    def test_repeatable_and_insert_only(self):
        db = LocalFixture()
        scripts = seed.fixture(db, self.day)
        self.assertEqual(scripts, seed.fixture(db, self.day))
        for script in scripts.values():
            self.assertNotRegex(script.upper(), r"\b(UPDATE|DELETE|TRUNCATE|DROP)\b")
            self.assertEqual(script.count("INSERT INTO"), script.count("ON CONFLICT DO NOTHING"))
        self.assertEqual(scripts["order"].count("INSERT INTO order_outbox "), 9)
        self.assertEqual(scripts["order"].count("acknowledged_at"), 18)
        self.assertEqual(scripts["order"].count("INSERT INTO order_shift_seals "), 6)
        self.assertEqual(scripts["cashflow"].count("INSERT INTO cash_shifts "), 6)
        self.assertNotIn("order_payments", scripts["order"])

    def test_default_preflight_and_commit_sequence(self):
        db = LocalFixture()
        seed.run(db, self.day, False)
        self.assertEqual(db.calls, [("cashflow", True), ("order", True)])
        db.calls.clear()
        seed.run(db, self.day, True)
        self.assertEqual(db.calls, [("cashflow", True), ("order", True),
                                    ("cashflow", False), ("order", False)])

    def test_other_branch_is_rejected(self):
        db = LocalFixture()
        db.t["branches"][0]["code"] = "MC02"
        with self.assertRaises(ValueError):
            seed.run(db, self.day, True)
        self.assertEqual(db.calls, [])

    def test_both_metrics_exceed_weekday_threshold_on_reference_sales(self):
        sold = [7, 7, 5, 6, 7, 9, 10, 11, 13]
        rates = [100 * n / units for n, units in zip([len(seed.REASONS), 1, 1, 1, 1, 1, 0, 0, 0], sold)]
        cash = list(map(abs, seed.DIFFERENCES)) + [0, 0, 0]
        self.assertLess(max(cash), 50000)
        for current, *history in (rates, cash):
            center = statistics.median(history)
            mad = statistics.median(abs(n - center) for n in history)
            self.assertGreater(mad, 0)
            self.assertGreater(current, center + 3 * mad)


if __name__ == "__main__":
    unittest.main()

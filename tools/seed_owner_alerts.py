"""US-55 local Manual E2E fixture. Requires the existing QA-1 seed workspace.

python tools/seed_owner_alerts.py --day YYYY-MM-DD   # Vietnam yesterday, rollback
Append --apply to persist. Same date is replayable, including after partial failure.
Run in a checkout under the workspace with .local/seed/scripts/common.py.
"""
import argparse
import datetime as dt
import json
import sys
import uuid
from pathlib import Path

VN = dt.timezone(dt.timedelta(hours=7))
# Yesterday, then prior matching weekdays. Three unchanged baseline days.
DIFFERENCES = (-35000, 2000, -5000, 1000, -3000, 4000)
REASONS = ("INPUT_ERROR", "CUSTOMER_CHANGED_MIND", "OUT_OF_STOCK", "INPUT_ERROR")


def check(condition, message):
    if not condition:
        raise ValueError(message)


def fixture(db, day):
    t = db.t
    b = t["branches"][0]
    check(t["slug"] == "moc-coffee" and b["code"] == "MC01", "QA MC01 only")
    tenant, branch, device = [str(uuid.UUID(v)) for v in (t["id"], b["id"], b["secondDevice"])]
    actor = next(s["id"] for s in b["staff"] if s["role"] == "CASHIER")
    policy = db.uid("sales/" + branch + "/policy")
    scope = dict(tenant_id=tenant, branch_id=branch)
    scripts = {"cashflow": [], "order": []}

    def literal(value):
        if isinstance(value, dict):
            value = json.dumps(value, ensure_ascii=False, sort_keys=True)
        if isinstance(value, (dt.date, dt.datetime)):
            value = value.isoformat()
        check("$qa$" not in str(value) and "\\" not in str(value) and "\n" not in str(value),
              "Unexpected fixture text")
        return db.q(value)

    def insert(service, table, **fields):
        values = {**scope, **fields}
        columns = ", ".join(values)
        data = ", ".join(literal(v) for v in values.values())
        match = " AND ".join(f"{k}={literal(v)}" for k, v in values.items())
        scripts[service].append(f"""
            INSERT INTO {table} ({columns}) VALUES ({data}) ON CONFLICT DO NOTHING;
            IF NOT EXISTS (SELECT 1 FROM {table} WHERE {match}) THEN
                RAISE EXCEPTION 'Conflicting QA row in {table}';
            END IF;""")

    where = f"tenant_id='{tenant}' AND branch_id='{branch}'"
    scripts["cashflow"].append(f"""
        IF NOT EXISTS (SELECT 1 FROM shift_policy_revisions WHERE {where}
                       AND revision='{policy}' AND threshold=50000)
           OR NOT EXISTS (SELECT 1 FROM cash_shifts WHERE {where} AND device_id='{device}'
                          AND counter_label='Quầy 02 R4' AND status='LOCKED') THEN
            RAISE EXCEPTION 'Existing QA counter and policy required';
        END IF;""")

    for week, difference in enumerate(DIFFERENCES):
        date = day - dt.timedelta(weeks=week)
        opened = dt.datetime.combine(date, dt.time(16, 30), VN)
        closed = opened + dt.timedelta(minutes=80)
        prefix = f"qa/us55/{branch}/{date}/"
        shift = db.uid(prefix + "shift")
        count = 1 if week else len(REASONS)
        counted = 500000 + difference
        note = "QA R10 · Kiểm đếm quỹ tiền lẻ cuối ca"
        scripts["cashflow"].append(f"""
            IF EXISTS (SELECT 1 FROM cash_shifts WHERE {where} AND device_id='{device}'
                       AND shift_id<>'{shift}' AND opened_at<'{closed.isoformat()}'
                       AND (closed_at IS NULL OR closed_at>'{opened.isoformat()}')) THEN
                RAISE EXCEPTION 'Counter already in use';
            END IF;""")
        statement = dict(shiftId=shift, deviceId=device, label="Quầy 02 R4", openedBy=actor,
                         closedBy=actor, openedAt=opened.isoformat(), countedAt=closed.isoformat(),
                         opening="500000", income="0", expense="0", expected="500000",
                         counted=str(counted), variance=str(difference), note=note, orders=count,
                         cancelled=count, dineInOrders=0, takeawayOrders=count, cash="0",
                         card="0", other="0", vietqr="0", discounts="0", refunds="0")
        insert("cashflow", "cash_shifts", shift_id=shift, opened_by=actor, opened_at=opened,
               closed_by=actor, closed_at=closed, initial_balance=500000, actual_cash_balance=counted,
               status="LOCKED", close_record=statement, device_id=device, counter_label="Quầy 02 R4",
               policy_revision=policy, opening_note="QA R10 · Quỹ tiền lẻ quầy phụ")
        for index in range(count):
            key = prefix + str(index)
            order, item, event = (db.uid(key + suffix) for suffix in ("order", "item", "event"))
            when = opened + dt.timedelta(minutes=10 + 15 * index)
            cancelled = when + dt.timedelta(seconds=40)
            product = t["products"][(week + index) % len(t["products"])]
            context = dict(businessDate=str(date), timezone="Asia/Ho_Chi_Minh", businessDayStart="00:00:00",
                           policyRevision="qa-v1", assignedAt=when.isoformat())
            insert("order", "orders", order_id=order, shift_id=shift, source="POS", status="CANCELLED",
                   holds_table=False, claim_epoch=0, version=3, created_by=actor, created_at=when,
                   order_type="TAKEAWAY", queue_no=str(901 + index), business_date=date, queue_context=context)
            quote = dict(variantId=product["variant"], unitPriceSnapshot=product["price"],
                         vatRate=product["vat"], prepAreaId=db.uid("prep"), revision="qa-r10",
                         verifiedAt=when.isoformat(), options=[], productId=product["id"],
                         categoryId=product["categoryId"], productName=product["name"], variantName=product["size"])
            insert("order", "order_items", order_item_id=item, order_id=order, variant_id=product["variant"],
                   quantity=1, unit_price_snapshot=product["price"], vat_rate=product["vat"], quote=quote,
                   note="QA R10 · Hủy trước chế biến", status="CANCELLED", created_by=actor, created_at=when)
            payload = dict(action="ITEM_CANCELLED", eventId=event, orderId=order, orderItemId=item,
                           reason=REASONS[(week + index) % len(REASONS)], expectedPartIds=[])
            insert("order", "order_outbox", event_id=event, order_id=order, target="KITCHEN",
                   payload=payload, actor_id=actor, actor_role="CASHIER", created_at=cancelled,
                   acknowledged_at=cancelled + dt.timedelta(seconds=1), attempts=1, next_attempt_at=cancelled)
        insert("order", "order_shift_seals", shift_id=shift, sealed_at=closed)
    return {service: "DO $qa$ BEGIN\n" + "\n".join(sql) + "\nEND $qa$;"
            for service, sql in scripts.items()}


def run(db, day, apply):
    scripts = fixture(db, day)
    for service, sql in scripts.items():
        db.tx(service, "SAVEPOINT preview;\n" + sql + "\nROLLBACK TO preview;", None, True)
    if apply:
        for service, sql in scripts.items():
            db.tx(service, sql, None, True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--day", type=dt.date.fromisoformat, required=True)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    check(args.day < dt.datetime.now(VN).date(), "Completed days only")
    root = next(p for p in Path(__file__).resolve().parents if (p / ".local/seed/scripts/common.py").is_file())
    sys.path.insert(0, str(root / ".local/seed/scripts"))
    import common
    common.guard()
    check(common.VERSION == "QA-1", "Unsupported seed")
    tenant = common.load(common.MF / "moc-coffee.snapshot.json")
    db = common.DB(tenant, None, None)
    run(db, args.day, args.apply)
    print("MC01", args.day, "verified" if args.apply else "rolled back")


if __name__ == "__main__":
    main()

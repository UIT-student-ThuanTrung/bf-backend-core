"""Read-only comparison of scoped Order payments and Cashflow receipt exports.

Inputs are JSON arrays with paymentId, tenantId, branchId, orderId, shiftId,
paymentMethod and amount. Export only COMPLETED Order payments and ORDER_PAYMENT
cashbook entries joined to their originating inbox. Never writes to a database.
Exit 0: balanced; 2: discrepancies; 1: malformed export.
"""
import argparse
import json
from decimal import Decimal, InvalidOperation
from pathlib import Path

FIELDS = ('tenantId', 'branchId', 'orderId', 'shiftId', 'paymentMethod')


def index(rows):
    if not isinstance(rows, list):
        raise ValueError('Expected a JSON array of scoped payment records')
    result, duplicates = {}, []
    for row in rows:
        if not isinstance(row, dict) or any(not isinstance(row.get(f), str) or not row[f]
                                             for f in (*FIELDS, 'paymentId')):
            raise ValueError('Missing payment identity or business content')
        if row['paymentMethod'] not in ('CASH', 'VIETQR', 'CARD', 'OTHER'):
            raise ValueError('Invalid payment method')
        try:
            amount = Decimal(str(row.get('amount')))
        except InvalidOperation as error:
            raise ValueError('Invalid payment amount') from error
        if not amount.is_finite() or amount <= 0 or amount != amount.to_integral_value() or amount > 99999999999999:
            raise ValueError('Expected a positive integral VND amount')
        normalized = {f: row[f] for f in FIELDS}
        normalized['amount'] = amount
        key = row['tenantId'] + ':' + row['paymentId']
        if key in result:
            duplicates.append(key)
        result[key] = normalized
    return result, sorted(set(duplicates))


def reconcile(payments, cashbook):
    order, order_duplicates = index(payments)
    cash, cash_duplicates = index(cashbook)
    missing = sorted(order.keys() - cash.keys())
    unexpected = sorted(cash.keys() - order.keys())
    conflicts = sorted(key for key in order.keys() & cash.keys() if order[key] != cash[key])
    balanced = not (missing or unexpected or conflicts or order_duplicates or cash_duplicates)
    return {'status': 'BALANCED' if balanced else 'REVIEW_REQUIRED', 'missingPayments': missing,
            'unexpectedReceipts': unexpected, 'contentConflicts': conflicts,
            'duplicateOrderPayments': order_duplicates, 'duplicateCashbookPayments': cash_duplicates}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--order-payments', required=True, type=Path)
    parser.add_argument('--cashbook', required=True, type=Path)
    args = parser.parse_args()
    try:
        result = reconcile(json.loads(args.order_payments.read_text(encoding='utf-8'), parse_float=Decimal),
                           json.loads(args.cashbook.read_text(encoding='utf-8'), parse_float=Decimal))
    except (ValueError, OSError) as error:
        parser.exit(1, f'Invalid reconciliation export: {error}\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if result['status'] == 'BALANCED' else 2


if __name__ == '__main__':
    raise SystemExit(main())

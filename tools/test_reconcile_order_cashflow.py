import copy
import unittest
from reconcile_order_cashflow import reconcile


def row(payment, amount, method='CASH'):
    return dict(paymentId=payment, tenantId='tenant', branchId='branch', orderId='order',
                shiftId='shift', paymentMethod=method, amount=amount)


class ReconciliationTest(unittest.TestCase):
    def test_two_payments_balance_independently_of_record_order(self):
        payments = [row('a', 40000), row('b', 60000, 'CARD')]
        self.assertEqual(reconcile(payments, list(reversed(payments)))['status'], 'BALANCED')

    def test_a_total_match_does_not_hide_missing_or_reassigned_payment_identity(self):
        result = reconcile([row('a', 40000), row('b', 60000)], [row('b', 100000)])
        self.assertEqual(result['missingPayments'], ['tenant:a'])
        self.assertEqual(result['contentConflicts'], ['tenant:b'])

    def test_aliases_must_not_be_exported_as_extra_cashbook_money(self):
        payment = row('a', 40000)
        result = reconcile([payment], [payment, copy.deepcopy(payment)])
        self.assertEqual(result['status'], 'REVIEW_REQUIRED')
        self.assertEqual(result['duplicateCashbookPayments'], ['tenant:a'])

    def test_wrong_branch_and_same_bank_fund_but_different_method_are_conflicts(self):
        payment = row('a', 40000, 'CARD')
        for field, value in [('branchId', 'other'), ('paymentMethod', 'OTHER'), ('orderId', 'other'), ('shiftId', 'other')]:
            changed = dict(payment, **{field: value})
            self.assertEqual(reconcile([payment], [changed])['contentConflicts'], ['tenant:a'])

    def test_incomplete_or_non_integral_exports_are_not_declared_balanced(self):
        for rows in [[{'paymentId': 'a'}], [row('a', 'NaN')], [row('a', '1.5')]]:
            with self.assertRaises(ValueError):
                reconcile(rows, [])


if __name__ == '__main__':
    unittest.main()

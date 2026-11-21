import unittest
from export_order_payment_contract import project


class OrderPaymentContractTest(unittest.TestCase):
    def test_only_approved_operations_are_copied_verbatim_from_runtime(self):
        baseline = {'paths': {'/api/v1/orders': {'post': {'old': True}}}}
        runtime = {'info': {'version': 'new'}, 'paths': {
            '/api/v1/orders': {'post': {'operationId': 'actualCreate'}},
            '/api/v1/orders/{orderId}/pay': {'post': {'operationId': 'actualPay'}},
            '/api/v1/orders/{orderId}/service-fee': {'post': {'operationId': 'notApproved'}}},
            'components': {'schemas': {'Payment': {'type': 'object'}}}}
        result = project(runtime, baseline)
        self.assertNotIn('/api/v1/orders/{orderId}/service-fee', result['paths'])
        self.assertEqual(result['paths']['/api/v1/orders']['post'], runtime['paths']['/api/v1/orders']['post'])
        self.assertEqual(result['components'], runtime['components'])
        result['paths']['/api/v1/orders']['post']['operationId'] = 'changed'
        self.assertEqual(runtime['paths']['/api/v1/orders']['post']['operationId'], 'actualCreate')

    def test_missing_approved_runtime_operation_fails_instead_of_silently_removing_it(self):
        with self.assertRaises(ValueError):
            project({'paths': {}}, {'paths': {'/api/v1/orders': {'post': {}}}})


if __name__ == '__main__':
    unittest.main()

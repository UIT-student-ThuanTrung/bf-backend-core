import copy
import unittest

from merge_openapi import merge, validate


def document(path, schema_type='string'):
    return {'openapi': '3.1.0', 'paths': {path: {'get': {
        'operationId': 'lookup', 'responses': {'200': {'description': 'OK',
        'content': {'application/json': {'schema': {'$ref': '#/components/schemas/Item'}}}}}}}},
        'components': {'schemas': {'Item': {'type': schema_type}},
                       'securitySchemes': {'bearer': {'type': 'http', 'scheme': 'bearer'}}},
        'security': [{'bearer': []}]}


class MergeOpenApiTest(unittest.TestCase):
    def test_waiter_notification_settings_are_limited_to_read_and_replace(self):
        path = '/api/v1/kitchen/waiter-push'
        kitchen = document(path)
        kitchen['paths'][path]['put'] = copy.deepcopy(kitchen['paths'][path]['get'])
        kitchen['paths'][path]['put']['operationId'] = 'optIn'
        kitchen['paths'][path]['post'] = {}
        result, _ = merge({'kitchen': kitchen})
        self.assertEqual(set(result['paths'][path]), {'get', 'put'})

    def test_kitchen_only_exposes_approved_reads(self):
        tickets = '/api/v1/kitchen/tickets'
        order = '/api/v1/kitchen/orders/{orderId}/tickets'
        kitchen = document(tickets)
        paths = kitchen['paths']
        paths[order] = copy.deepcopy(paths[tickets])
        paths[order]['get']['operationId'] = 'forOrder'
        detail = tickets + '/{ticketId}'
        paths[detail] = copy.deepcopy(paths[tickets])
        paths[detail]['get']['operationId'] = 'detail'
        paths[tickets]['post'] = {}
        paths[tickets + '/{id}/serve'] = {'post': {}}
        result, excluded = merge({'kitchen': kitchen})
        self.assertEqual(set(result['paths']), {tickets, order, detail})
        self.assertEqual(list(result['paths'][tickets]), ['get'])
        self.assertEqual(result['paths'][order]['get']['operationId'], 'Kitchen_forOrder')
        self.assertEqual(excluded['kitchen'], [tickets + '/{id}/serve'])

    def test_order_routes_are_published_without_internal_or_payment_proposals(self):
        order = document('/api/v1/orders')
        order['paths']['/internal/orders/paid'] = copy.deepcopy(order['paths']['/api/v1/orders'])
        result, excluded = merge({'order': order})
        self.assertEqual(set(result['paths']), {'/api/v1/orders'})
        self.assertEqual(result['paths']['/api/v1/orders']['get']['operationId'], 'Order_lookup')
        self.assertEqual(excluded['order'], ['/internal/orders/paid'])
    def test_colliding_schemas_ids_and_security_preserve_service_meaning(self):
        inventory = document('/api/v1/ingredients')
        catalog = document('/api/v1/products', 'integer')
        before = copy.deepcopy(catalog)
        result, _ = merge({'inventory': inventory, 'catalog': catalog})
        self.assertEqual(catalog, before)
        self.assertEqual(result['components']['schemas']['Item']['type'], 'string')
        self.assertEqual(result['components']['schemas']['Catalog_Item']['type'], 'integer')
        operation = result['paths']['/api/v1/products']['get']
        self.assertEqual(operation['operationId'], 'Catalog_lookup')
        self.assertEqual(operation['security'], [{'Catalog_bearer': []}])
        self.assertEqual(operation['responses']['200']['content']['application/json']['schema']['$ref'],
                         '#/components/schemas/Catalog_Item')

    def test_excludes_unrouted_auth_alias(self):
        result, excluded = merge({'auth': document('/.well-known/jwks.json')})
        self.assertEqual(result['paths'], {})
        self.assertEqual(excluded['auth'], ['/.well-known/jwks.json'])

    def test_cashbook_routes_do_not_publish_legacy_shifts_or_internal_payment_authority(self):
        cashflow = document('/api/v1/cashbook/entries')
        for path in ['/api/v1/shifts/open', '/internal/cashflow/receive', '/internal/receipt-expenses']:
            cashflow['paths'][path] = copy.deepcopy(cashflow['paths']['/api/v1/cashbook/entries'])
        result, excluded = merge({'cashflow': cashflow})
        self.assertEqual(set(result['paths']), {'/api/v1/cashbook/entries'})
        self.assertEqual(len(excluded['cashflow']), 3)
        self.assertEqual(result['paths']['/api/v1/cashbook/entries']['get']['operationId'], 'Cashflow_lookup')
        self.assertIn('Cashflow_Item', result['components']['schemas'])

    def test_rejects_duplicate_paths(self):
        with self.assertRaisesRegex(ValueError, 'Duplicate path'):
            self.duplicate_path()

    def duplicate_path(self):
        # Deliberately repeat a service route through a custom mapping.
        from merge_openapi import ROUTES
        original = ROUTES['catalog']
        try:
            ROUTES['catalog'] = ROUTES['inventory']
            merge({'inventory': document('/api/v1/ingredients'),
                   'catalog': document('/api/v1/ingredients')})
        finally:
            ROUTES['catalog'] = original

    def test_rejects_dangling_reference(self):
        doc = document('/api/v1/ingredients')
        del doc['components']['schemas']['Item']
        with self.assertRaises(KeyError):
            validate(doc)

    def test_table_public_routes_are_included_and_internal_sync_is_excluded(self):
        table = document('/api/v1/tables/overview')
        table['paths']['/api/v1/areas'] = copy.deepcopy(table['paths']['/api/v1/tables/overview'])
        table['paths']['/api/v1/areas']['get']['operationId'] = 'areas'
        table['paths']['/internal/v1/tables/{id}/sync-status'] = copy.deepcopy(table['paths']['/api/v1/areas'])
        result, excluded = merge({'table': table})
        self.assertEqual(set(result['paths']), {'/api/v1/tables/overview', '/api/v1/areas'})
        self.assertEqual(excluded['table'], ['/internal/v1/tables/{id}/sync-status'])


if __name__ == '__main__':
    unittest.main()

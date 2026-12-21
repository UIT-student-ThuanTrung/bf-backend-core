"""Merge exported service documents; never infer endpoints from controller source."""
import argparse
import copy
import json
from pathlib import Path

METHODS = {'get', 'post', 'put', 'patch', 'delete', 'head', 'options', 'trace'}
# Published Gateway business routes; internal callbacks and legacy unexposed shifts excluded.
ROUTES = {
    'inventory': ('/api/v1/ingredients', '/api/v1/stock-balances', '/api/v1/stock-movements',
                  '/api/v1/stock-receipts', '/api/v1/suppliers', '/api/v1/inventory'),
    'ai': ('/api/v1/ai/bill-ocr', '/api/v1/ai/sales/questions'),
    'auth': ('/api/v1/auth', '/api/v1/platform'),
    'catalog': ('/api/v1/products', '/api/v1/categories'),
    'recipe': ('/api/v1/recipes',),
    'table': ('/api/v1/tables', '/api/v1/areas'),
    'order': ('/api/v1/orders',),
    'cashflow': ('/api/v1/cashbook',),
    'kitchen': ('/api/v1/kitchen/kds-screens', '/api/v1/kitchen/waiter-push', '/api/v1/kitchen/tickets', '/api/v1/kitchen/tickets/{ticketId}', '/api/v1/kitchen/orders/{orderId}/tickets'),
}


def walk(value):
    if isinstance(value, dict):
        yield value
        for child in value.values():
            yield from walk(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk(child)


def pointer(document, ref):
    if not ref.startswith('#/'):
        raise ValueError(f'Only local references supported: {ref}')
    value = document
    for part in ref[2:].split('/'):
        value = value[part.replace('~1', '/').replace('~0', '~')]
    return value


def validate(document):
    ids = set()
    for node in walk(document):
        if '$ref' in node:
            pointer(document, node['$ref'])
    for item in document['paths'].values():
        for method, operation in item.items():
            if method not in METHODS:
                continue
            operation_id = operation.get('operationId')
            if operation_id:
                if operation_id in ids:
                    raise ValueError(f'Duplicate operationId: {operation_id}')
                ids.add(operation_id)
            for requirement in operation.get('security', []):
                for name in requirement:
                    if name not in document.get('components', {}).get('securitySchemes', {}):
                        raise ValueError(f'Unknown security scheme: {name}')


def merge(documents):
    result = {'openapi': '3.1.0', 'info': {'title': 'BF Gateway API', 'version': '1.9.0',
              'description': 'Generated from Auth, Catalog, Recipe, Inventory, Table, Order and Cashflow runtime OpenAPI snapshots.'},
              'servers': [{'url': '/'}], 'paths': {}, 'components': {}, 'tags': []}
    excluded = {}
    for service, original in documents.items():
        if original['openapi'] != result['openapi']:
            raise ValueError(f'Incompatible OpenAPI version: {service}')
        doc = copy.deepcopy(original)
        prefix = '' if service == 'inventory' else service.title() + '_'
        renames = {}
        for kind, entries in doc.get('components', {}).items():
            for name in entries:
                renames[f'#/components/{kind}/{name}'] = f'#/components/{kind}/{prefix}{name}'
        for node in walk(doc):
            if '$ref' in node:
                node['$ref'] = renames.get(node['$ref'], node['$ref'])
            if 'discriminator' in node:
                mapping = node['discriminator'].get('mapping', {})
                for key, value in mapping.items():
                    mapping[key] = renames.get(value, prefix + value if value in doc.get('components', {}).get('schemas', {}) else value)
        for kind, entries in doc.get('components', {}).items():
            target = result['components'].setdefault(kind, {})
            for name, definition in entries.items():
                if prefix + name in target:
                    raise ValueError(f'Component collision: {kind}/{prefix}{name}')
                target[prefix + name] = definition
        excluded[service] = []
        for path, item in doc['paths'].items():
            if service == 'kitchen':
                if path not in ROUTES[service] or 'get' not in item:
                    excluded[service].append(path)
                    continue
                methods = ('get', 'put') if path == '/api/v1/kitchen/waiter-push' else ('get',)
                if path == '/api/v1/kitchen/kds-screens':
                    methods = ('get', 'post')
                item = {method: item[method] for method in methods}
            if not any(path == p or path.startswith(p + '/') for p in ROUTES[service]):
                excluded[service].append(path)
                continue
            if path in result['paths']:
                raise ValueError(f'Duplicate path: {path}')
            for method, operation in item.items():
                if method not in METHODS:
                    continue
                if 'operationId' in operation:
                    operation['operationId'] = prefix + operation['operationId']
                # Preserve each service's effective security without imposing it on other services.
                security = operation.get('security', doc.get('security'))
                if security is not None:
                    operation['security'] = [{prefix + k: v for k, v in r.items()} for r in security]
            result['paths'][path] = item
        for tag in doc.get('tags', []):
            if tag not in result['tags']:
                result['tags'].append(tag)
    validate(result)
    return result, excluded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--contracts', type=Path,
                        default=Path(__file__).resolve().parents[2] / 'bf-product-docs/contracts/openapi')
    args = parser.parse_args()
    documents = {name: json.loads((args.contracts / f'{name}.json').read_text(encoding='utf-8')) for name in ROUTES
                 if name not in ('kitchen', 'ai') or (args.contracts / 'kitchen.json').exists()}
    result, excluded = merge(documents)
    output = args.contracts / 'gateway.json'
    output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    operations = sum(method in METHODS for item in result['paths'].values() for method in item)
    print(f'{output}: {len(result["paths"])} paths, {operations} operations; excluded={excluded}')


if __name__ == '__main__':
    main()

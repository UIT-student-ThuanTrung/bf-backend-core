"""Publish the approved Order surface from a fresh runtime export, not controller inference.

The baseline surface remains supported; this phase adds only POST /{orderId}/pay.
Other unapproved operations in the runtime export remain visible as drift in the report.
"""
import argparse
import copy
import json
from pathlib import Path

METHODS = {'get', 'post', 'put', 'patch', 'delete', 'head', 'options', 'trace'}


def project(runtime, baseline):
    selected = {(path, method) for path, item in baseline['paths'].items()
                for method in item if method in METHODS}
    selected.add(('/api/v1/orders/{orderId}/pay', 'post'))
    result = copy.deepcopy(runtime)
    result['paths'] = {}
    for path, method in sorted(selected):
        current = runtime.get('paths', {}).get(path, {})
        if method not in current:
            raise ValueError(f'Approved operation missing from runtime: {method.upper()} {path}')
        target = result['paths'].setdefault(path, {})
        for key in ('parameters', 'summary', 'description', '$ref', 'servers'):
            if key in current:
                target[key] = copy.deepcopy(current[key])
        target[method] = copy.deepcopy(current[method])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', required=True, type=Path)
    parser.add_argument('--baseline', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    result = project(json.loads(args.runtime.read_text(encoding='utf-8')),
                     json.loads(args.baseline.read_text(encoding='utf-8')))
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'{args.output}: {sum(m in METHODS for p in result["paths"].values() for m in p)} approved operations from runtime')


if __name__ == '__main__':
    main()

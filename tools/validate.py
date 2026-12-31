"""Validate a local catalog or individual dashboards. Never contact configured endpoints."""
import json
import math
import re
import sys
from pathlib import Path

from jsonschema import Draft202012Validator


ROOT = Path(__file__).resolve().parents[1]
TEMPLATES = ROOT / 'templates'


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, 'duplicate JSON property')
        result[key] = value
    return result


def number(raw):
    value = float(raw)
    require(math.isfinite(value), 'invalid numeric literal')
    return value


def load(path):
    with path.open('rb') as stream:
        raw = stream.read(65537)
    require(len(raw) <= 65536, 'file exceeds 64 KiB')
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object,
                      parse_float=number, parse_constant=number)


SCHEMA = load(ROOT / 'schema/dashboard-v1.schema.json')
Draft202012Validator.check_schema(SCHEMA)
VALIDATOR = Draft202012Validator(SCHEMA)


def validate(board):
    error = next(VALIDATOR.iter_errors(board), None)
    if error:
        # Do not print potentially sensitive values from private dashboards.
        raise ValueError(f'{error.json_path}: failed {error.validator} validation')
    sources = board.get('sources', [])
    metrics = board.get('metrics', [])
    identifiers = [item['id'] for item in sources + metrics + board['pages']]
    require(len(set(identifiers)) == len(identifiers), 'IDs must be globally unique')
    endpoints = {s['id'] for s in sources}
    bindings = set(SCHEMA['$defs']['local']['enum'])
    for metric in metrics:
        require(metric['source'] in endpoints, 'unknown source ID')
        bindings.add(metric['id'])
    for page in board['pages']:
        occupied = set()
        for index, widget in enumerate(page['widgets']):
            label = f"{page['id']}.widgets[{index}]"
            if 'metric' in widget:
                require(widget['metric'] in bindings, f'{label}: unknown metric ID')
            x, y, w, h = (int(widget['position'][k]) for k in ('x', 'y', 'w', 'h'))
            require(x + w <= 12 and y + h <= 12, f'{label}: outside 12x12 grid')
            cells = {(i, j) for i in range(x, x + w) for j in range(y, y + h)}
            require(occupied.isdisjoint(cells), f'{label}: overlaps another widget')
            occupied.update(cells)


def check_file(path, name=None):
    try:
        board = load(path)
        validate(board)
        require(name is None or name == board['name'], 'catalog name mismatch')
        if name is not None and path.name == 'service-monitor.json':
            # This stock template is portable. Never ship a provider binding or other source.
            require('sources' not in board and 'metrics' not in board, 'service template must be offline')
            widgets = board['pages'][0]['widgets']
            require(len(board['pages']) == 1 and len(widgets) == 1 and
                    widgets[0]['type'] == 'serviceList' and
                    widgets[0]['position'] == {'x': 0, 'y': 0, 'w': 12, 'h': 12},
                    'expected a single full-page service list')
    except (ValueError, OSError, RecursionError) as exc:
        raise ValueError(f'{path.name}: {exc}') from exc
    print(f'OK: {path.name}')


def catalog():
    data = load(TEMPLATES / 'catalog.json')
    require(isinstance(data, dict) and set(data) == {'templates'} and
            isinstance(data['templates'], list) and data['templates'], 'invalid catalog')
    names, paths = set(), set()
    for item in data['templates']:
        require(isinstance(item, dict) and set(item) == {'name', 'config'}, 'invalid catalog entry')
        name, path = item['name'], item['config']
        require(isinstance(name, str) and isinstance(path, str) and
                re.fullmatch(r'official/[a-z][a-z0-9_-]*\.json', path), 'bad catalog path or name')
        require(name not in names and path not in paths, 'duplicate catalog entry')
        file = TEMPLATES / path
        require(not file.is_symlink() and file.resolve().parent == TEMPLATES / 'official', 'unsafe template path')
        check_file(file, name)
        names.add(name)
        paths.add(path)
    require(paths == {p.relative_to(TEMPLATES).as_posix() for p in TEMPLATES.glob('official/*.json')},
            'catalog must include all official templates')


if __name__ == '__main__':
    try:
        if len(sys.argv) == 1:
            catalog()
        else:
            for arg in sys.argv[1:]:
                check_file(Path(arg))
    except (OSError, ValueError, RecursionError) as exc:
        sys.exit(f'Validation failed: {exc}')

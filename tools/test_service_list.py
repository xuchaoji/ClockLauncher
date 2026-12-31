"""Run: python3 -B tools/test_service_list.py (requires jsonschema)."""
import unittest

from validate import TEMPLATES, load, validate


class ServiceListTests(unittest.TestCase):
    def setUp(self):
        self.board = load(TEMPLATES / 'official/service-monitor.json')
        self.widgets = self.board['pages'][0]['widgets']
        self.widget = self.widgets[0]

    def test_offline_full_page(self):
        validate(self.board)
        self.assertEqual(set(self.board), {'schemaVersion', 'name', 'pages'})
        self.assertEqual(self.widget['type'], 'serviceList')
        self.assertEqual(self.widget['position'], dict(x=0, y=0, w=12, h=12))

    def test_mixed_page(self):
        self.widget['position'] = dict(x=6, y=6, w=6, h=6)
        self.widgets.append({'type': 'metric', 'title': 'RAM', 'metric': 'ram',
                             'position': dict(x=0, y=0, w=6, h=6)})
        for action in ['refresh', 'next', 'clock']:
            self.widget['action'] = action
            validate(self.board)
        self.widgets[1]['position'].update(x=1, y=1)
        with self.assertRaisesRegex(ValueError, 'overlaps'):
            validate(self.board)

    def test_fields(self):
        for key, value in {'source': 'server', 'metric': 'battery', 'value': 'demo',
                           'unit': '%', 'max': 100, 'url': 'external', 'token': 'demo',
                           'action': 'other', 'color': '#xx0000'}.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.widget[key] = value
                validate(self.board)
            del self.widget[key]

    def test_geometry(self):
        for key, value in [('w', 5), ('h', 5), ('x', 7), ('y', 7)]:
            self.widget['position'] = dict(x=0, y=0, w=6, h=6)
            self.widget['position'][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate(self.board)


if __name__ == '__main__':
    unittest.main()

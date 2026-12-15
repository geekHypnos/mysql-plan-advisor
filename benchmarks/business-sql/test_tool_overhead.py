import runpy
import unittest
from pathlib import Path

bench = runpy.run_path(str(Path(__file__).parent / 'auto-optimize/tool-overhead.py'))


class ToolOverheadTest(unittest.TestCase):
    def test_old_controls_only(self):
        cases = bench['corpus']()
        self.assertEqual(63, len(cases))
        self.assertEqual(40, sum(c['id'].startswith('business-v04/') for c in cases))
        self.assertFalse(any(c['shape'] in ('group2', 'page2') for c in cases))

    def test_five_alternating_rounds_strict_threshold_and_full_retry(self):
        commands = dict(baseline=['a'], candidate=['b'])
        cases = {i: dict(diagnosed=True, measured=i < 22, jdbcRequests=1) for i in range(63)}
        coverage = dict(baseline=cases, candidate=cases)
        for first, second, expected, passed in [(115, 0, 1, True), (116, 115, 2, True), (116, 116, 2, False)]:
            order = []
            def measure(cmd):
                order.append(cmd[0])
                times = dict.fromkeys(bench['GATES'], 100)
                if cmd[0] == 'b':
                    times['batchNs'] = first if len(order) <= 10 else second
                return times
            result = bench['compare'](commands, coverage, measure)
            self.assertEqual('abbaabbaab' * expected, ''.join(order))
            self.assertEqual(passed, result['passed'])

    def test_same_total_does_not_hide_template_regression(self):
        a = dict(jdbcRequests=2, diagnosed=True, codes=['A'], rules=['B'], measured=True)
        b = dict(jdbcRequests=3, diagnosed=True, codes=['C'], rules=['D'], measured=False)
        changes = bench['regressions']({'x': a, 'y': b}, {'x': b, 'y': a})
        self.assertEqual({'codes', 'rules', 'measured', 'jdbcRequests'}, set(changes['x']))

    def test_reject_unpinned_v05(self):
        self.assertEqual('legacy',bench['baseline_version'](Path(__file__)))
        from unittest.mock import patch
        with patch('hashlib.sha256') as sha:
            sha.return_value.hexdigest.return_value='399fbc09d1db640027de19f1c9e2a566cecf0fa3038b2f349cccefa7d1855609'
            self.assertEqual('v0.5.0',bench['baseline_version'](Path(__file__)))

"""Sanitized regression controls. Do not treat a suggested key as a measured win."""
import json
from pathlib import Path
from statistics import median
import unittest

ROOT = Path(__file__).parent / 'acceptance/2026-12-25-business-coverage-v071'


def read(name):
    return json.loads((ROOT / name).read_text())


class ReportCoverage(unittest.TestCase):
    def test_missing_keys_cannot_be_offset_by_extra_ones(self):
        doc = read('comparison.json')
        self.assertEqual(doc['candidate'], read('checks.json')['jarSha256']['candidate'])
        rows = doc['rows']
        self.assertEqual(set(read('manifest.json')['cases']), set(rows))
        included = [r for r in rows.values() if r['included'] and 'soarIndex' in r]
        self.assertEqual(33, len(included))
        self.assertEqual(52, sum(len(r['soarIndex']) for r in included))
        self.assertEqual(30, sum(len(set(r['soarIndex']) - set(r['old'])) for r in included))
        for r in included:
            self.assertTrue(set(r['soarIndex']) <= set(r['new']))
            self.assertTrue(set(r['old']) <= set(r['new']))
        for key in ('K09', 'P08'):
            self.assertEqual(['NO_APPLICABLE_REWRITE', 'CANDIDATE_GENERATED'], rows[key]['countstar'])
            for version in ('8.0.20', '8.0.44', '8.4.4'):
                self.assertTrue(read('regression-cases.json')[version][key]['matchingValueMultiset'])

    def test_recompute_read_gates_and_keep_negative_control(self):
        rows = read('comparison.json')['rows']
        added = {k for k,r in rows.items() if k.startswith('P') and r['new'] and not r['old']}
        trials = read('index-trials.json')
        self.assertEqual(added | {'P04'}, set(trials))
        for key, repeats in trials.items():
            self.assertEqual(len(repeats), 2)
            for trial in repeats:
                self.assertTrue(trial['sameValues'])
                self.assertEqual(set(rows[key]['new']), {t+'.'+c for t,cs in trial['keys'].items() for c in cs})
                original, indexed = trial['rounds']
                self.assertEqual([len(original),len(indexed)], [8,8])
                self.assertTrue(all(t > 0 and n >= 0 for t,n in original+indexed))
                a,b = [median(t for t,_ in side) for side in (original,indexed)]
                x,y = [median(n for _,n in side) for side in (original,indexed)]
                wins = sum(i[0] < o[0] for i,o in zip(indexed,original))
                self.assertEqual(([a,b],[x,y],wins), (trial['ms'],trial['examined'],trial['wins']))
                self.assertEqual(trial['readGate'], wins >= 6 and a-b >= 1 and b <= .9*a and y <= x)
                self.assertEqual(trial['readGate'], key != 'P10')

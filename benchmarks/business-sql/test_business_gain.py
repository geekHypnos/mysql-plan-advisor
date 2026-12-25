import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent / 'auto-optimize'))
from business_gain import summarize
from test_automatic_v062 import sample


def result(ms=8, rule='OR_EQ_TO_IN'):
    o = sample()
    o['candidates'][0]['edits'][0].update(blockId=0, targetOrdinal=1)
    trial = o['candidates'][0]
    trial['edits'][0]['rule'] = rule
    trial['serverMsMedian'] = ms
    for r in trial['rounds']:
        r['serverMs'] = ms
    if ms > 9:
        o['decision'].update(status='NO_GAIN', winner=None)
    return {'optimization': o}


class BusinessGain(unittest.TestCase):
    def test_frozen_cohort(self):
        bad = result(10)
        bad['optimization']['candidates'][0]['equalResults'] = False
        rows = [('a', 60000, {}), ('b', 25000, {'s': {}}),
                ('c', 10000, {'s': result()}), ('d', 5000, {'s': bad})]
        old = summarize(rows)
        self.assertEqual((25, 10), (old['ratesPct']['R/N'], old['reachedPct']))
        self.assertEqual([['b','s']], old['excluded'])
        rows[1] = ('b', 25000, {'s': result()})
        new = summarize(rows)
        self.assertEqual([4,3,3,2,2], [new[x] for x in 'NEGVR'])
        self.assertEqual({'R/N':50,'R/E':66.666667,'G/E':100,'V/G':66.666667,'R/V':100}, new['ratesPct'])
        self.assertEqual(35, new['reachedPct'])
        self.assertTrue(new['blocked'])
        self.assertEqual(1, new['failures']['RESULT_MISMATCH'])
        self.assertEqual(13.333333, new['replayGainPct'])
        self.assertEqual(['b'], sorted(set(new['recommended']) - set(old['recommended'])))

    def test_missing_and_duplicate(self):
        self.assertIsNone(summarize([])['ratesPct']['R/N'])
        a = ('a', None, {})
        stats = summarize([a])
        for key in ('H_ms', 'reachedPct', 'replayGainPct'):
            self.assertIsNone(stats[key])
        for rows in ([a,a], [('a',-1,{})], [('a','NaN',{})]):
            with self.assertRaises(ValueError):
                summarize(rows)

    def test_all_samples_same_strategy(self):
        for other in (result(10), result(12), result(rule='DATE_EQ_TO_RANGE')):
            stats = summarize([('a',100,{'s1':result(), 's2':other})])
            self.assertEqual((1,0,0), (stats['V'],stats['R'],stats['replayGainPct']))
        both = summarize([('a',100,{'s1':result(), 's2':result(7)})])
        self.assertEqual((1,25), (both['R'],both['replayGainPct']))

    def test_multiple_choices_and_failure_reasons(self):
        first = result(12)
        other = result(10)['optimization']['candidates'][0]
        other['id'] = 'C2'
        first['optimization']['candidates'].append(other)
        incomplete = result(10)
        incomplete['optimization']['candidates'][0]['rounds'].pop()
        empty = result(10)
        empty['optimization']['resultRows'] = 0
        rows = [(k,1,{'s':v}) for k,v in enumerate((first,incomplete,empty,
                {'verification':{'reasonCode':'TIMEOUT'}},
                {'verification':{'reasonCode':'BATCH_BUDGET_EXHAUSTED'}}))]
        stats = summarize(rows)
        self.assertEqual((5,3,1,0), tuple(stats[k] for k in 'EGVR'))
        self.assertEqual(dict(REGRESSION=1, NO_GAIN=1, INCOMPLETE_COUNTERS=1,
                              EMPTY=1, TIMEOUT=1, BATCH_BUDGET_EXHAUSTED=1), stats['failures'])

    def test_unverified_winner_fails_closed(self):
        item = result()
        item['optimization']['baseline']['rounds'].pop()
        with self.assertRaises(ValueError):
            summarize([('a', 5, {'x':item})])

    def test_same_subset_only_and_losses(self):
        from business_gain import paired
        data = paired([('a', 50, {'s':(result(), result(12))}),
                       ('b', 30, {'s':({}, result())}),
                       ('c', 20, {'s':(result(12), result(7))})])
        self.assertEqual((['b','c'], ['a'], 1), (data['added'], data['lost'], data['net']))
        self.assertEqual([['b','s']], data['excluded'])
        self.assertEqual(['18','17'], data['pairedMs'])
        self.assertEqual(5.555556, data['pairedGainPct'])

    def test_strategy_requires_stable_target_across_parameters(self):
        a,b = result(), result()
        def compare():
            return summarize([('t',1,{'short':a,'long':b})])['R']
        edit = b['optimization']['candidates'][0]['edits'][0]
        edit['blockId'] = 2
        self.assertEqual(0, compare())
        edit.update(blockId=0, targetOrdinal=4)
        self.assertEqual(0, compare())
        edit.pop('targetOrdinal')
        self.assertEqual(0, compare())
        edit.update(targetOrdinal=1, span={'start':88,'end':99})
        self.assertEqual(1, compare())

    def test_no_cross_batch_timing_and_first_win_from_valid(self):
        from business_gain import paired
        # Both previous timings are 10ms baselines; only the new pair may price the gain.
        old = result(12)
        opt = old['optimization']
        for s in [opt['baseline'],*opt['candidates']]:
            s['serverMsMedian'] *= 5
            for r in s['rounds']:
                r['serverMs'] *= 5
        data = paired([('valid',1,{'s':(old,result(7))}),
                       ('new',1,{'s':({},result())})])
        self.assertEqual(['valid'],data['firstWinFromV'])
        self.assertEqual(['new'],data['firstWinNewV'])
        self.assertEqual(['10','7'],data['pairedMs'])
        self.assertEqual('2',data['newOnlySavedMs'])

    def test_changes_require_direct_comparison(self):
        from business_gain import paired
        a,b = result(), result(7)
        def stats():
            return paired([('a',1,{'s':(a,b)})])
        self.assertIsNone(stats()['pairedMs'])
        for item in (a,b):
            item['optimization']['candidates'][0]['sqlSha256']='a'*64
        self.assertEqual(0,stats()['pairedGainPct'])
        b['optimization']['candidates'][0]['sqlSha256']='b'*64
        self.assertEqual([['a','s']],stats()['needsThreeWay'])

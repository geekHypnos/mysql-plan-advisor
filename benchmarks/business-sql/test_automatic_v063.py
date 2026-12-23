import csv
import sys
import unittest
from collections import Counter
from pathlib import Path

BASE = Path(__file__).resolve().parent
sys.path.insert(0,str(BASE/'parity'))
import effective_v063 as gate


class EffectiveTest(unittest.TestCase):
    def setUp(self):
        s = gate.pinned
        self.rows = s.summary(s.history(),'base')['historicalLedger']
        self.audit = dict(commit=s.COMMIT,soarSha256=s.REBUILT,jarSha256='candidate',
                          cases=[dict(rule=k,positive=p,problems=[]) for k in gate.pairs.PAIRS for p in (True,False)])

    def test_identity_and_no_historical_promotion(self):
        rows = gate.classify(self.rows,self.audit,'candidate')
        self.assertEqual(len(rows),183)
        self.assertTrue(all(r['status']=='INSUFFICIENT' for r in rows if r['source']=='HISTORICAL'))
        with self.assertRaises(ValueError):
            gate.classify(self.rows,self.audit,'base')
        self.audit['cases'].append(self.audit['cases'][0])
        with self.assertRaises(ValueError):
            gate.classify(self.rows,self.audit,'candidate')

    def test_frozen_input_groups(self):
        def read(v):
            return list(csv.DictReader((BASE/'auto-optimize'/('automatic-v'+v+'.tsv')).read_text().splitlines(),delimiter='\t'))
        cases = [r for r in read('062') if r['source']!='synthetic']
        self.assertEqual(len({r['id'] for r in cases}),58)
        self.assertEqual(sorted(Counter(r['source'] for r in cases).values()),[13,20,25])
        self.assertEqual(Counter(r['expected'] for r in cases).most_common(),[('UNTESTED',39),('SOURCE_OUTSIDE_COMPARE_SHAPE',11),('MEASURED',8)])
        delta=read('063')
        self.assertEqual({r['id'] for r in delta},set('go720 go734 go738 go742 go746 semi1 semi2 semi4 semi9 semi12 semi17 semi25'.split()))
        self.assertEqual(len(delta),12)
        self.assertEqual(len({r['structure'] for r in delta}),6)

    def test_mismatched_provenance(self):
        for field in ('commit','soarSha256','jarSha256'):
            with self.assertRaises(ValueError):
                gate.classify(self.rows,dict(self.audit,**{field:'old'}),'candidate')
        self.audit['cases'][0]['problems']=['code or level difference']
        rows=gate.classify(self.rows,self.audit,'candidate')
        self.assertEqual(next(r['status'] for r in rows if r['key']==self.audit['cases'][0]['rule']),'PARTIAL')
        self.audit['cases'].pop()
        with self.assertRaises(ValueError):
            gate.classify(self.rows,self.audit,'candidate')

    def test_transcripts_cannot_promote_or_replace_current_cli(self):
        rows=gate.classify(self.rows,self.audit,'candidate')
        for row in rows:
            if row['source']=='HISTORICAL' and row['category']!='rewrites':
                row.update(source='CURRENT_UNIT',status='PARTIAL',reference='test')
        report=dict(rows=rows,counts=Counter(r['status'] for r in rows),
                    soarSha256=gate.pinned.REBUILT,excluded=sorted(gate.EXCLUDED))
        gate.validate_controls(report,self.rows)
        for row in (next(r for r in rows if r['status']==status) for status in ('VERIFIED','PARTIAL','INSUFFICIENT')):
            for source in ('HISTORICAL','NONE','CURRENT_UNIT','CURRENT_MYSQL'):
                if row['source']==source:
                    continue
                previous=row['source']
                row['source']=source
                with self.assertRaises(ValueError):
                    gate.validate_controls(report,self.rows)
                row['source']=previous

    def test_already_measured_alias_is_not_a_new_structure(self):
        sys.path.insert(0,str(BASE/'auto-optimize'))
        from collect_automatic_v062 import new_templates
        cases=[dict(id='semi17',template='plain'),dict(id='semi1',template='plain'),
               dict(id='semi9',template='or'),dict(id='semi25',template='or')]
        results={r['id']:dict(old=r['id']=='semi17',measured=True) for r in cases}
        self.assertEqual(new_templates(cases,results),{'or'})

    def test_oracle_identity_and_incremental_rows(self):
        import copy
        sys.path.insert(0,str(BASE/'auto-optimize'))
        import collect_automatic_v062 as collector
        oracle=gate.pinned.summary(gate.pinned.history(),'build')
        for mode in ('duplicate','wrong-source','missing','wrong-fingerprint'):
            changed=copy.deepcopy(oracle)
            focus=changed['focus']
            if mode=='duplicate':
                focus.append(focus[0])
            elif mode=='wrong-source':
                focus[0]['source']='synthetic'
            elif mode=='missing':
                focus.pop()
            else:
                focus[0]['inputSha256']='0'*64
            with self.assertRaises((ValueError,KeyError)):
                collector.manifest(changed)
        rows=collector.manifest(oracle)
        collector.expand(rows)
        fixed=[r for r in rows if r['group']!='synthetic']
        self.assertEqual(len(fixed),58)
        self.assertEqual(Counter(r['source'] for r in fixed if r['expected']=='MEASURED'),
                         {'rewrite_test.go':8,'or-join-cases.txt':3,'subquery-contexts.txt':9})
        self.assertEqual(sum(r['expected']!='UNTESTED' for r in rows),41)

    def test_legacy_order_alone_is_not_measurement(self):
        sys.path.insert(0,str(BASE/'auto-optimize'))
        import collect_automatic_v062 as collector
        from test_automatic_v062 import sample
        row=dict(rule='or2in',rows='2')
        self.assertTrue(collector.previous(dict(optimization=sample()),row))
        for key,value in [('edits',[dict(rule='OTHER')]),('rounds',[]),('equalResults',False)]:
            opt=sample()
            opt['candidates'][0][key]=value
            with self.assertRaises(ValueError):
                collector.previous(dict(optimization=opt),row)
        with self.assertRaises(ValueError):
            collector.previous(dict(verification=dict(reasonCode='TIMEOUT')),row)

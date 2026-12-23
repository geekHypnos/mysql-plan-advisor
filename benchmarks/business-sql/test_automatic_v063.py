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

class Effective64Test(unittest.TestCase):
    def test_contract(self):
        baseline = gate.baseline64()
        self.assertEqual(183,len(baseline))
        self.assertEqual(Counter(diagnostics=7,rewrites=20,indexes=21,dispatch=19),
            Counter(cat for (cat,key),row in baseline.items() if row['status']=='PARTIAL'))

    def test_reject_mixed_or_incomplete(self):
        old=gate.baseline64()
        rows=[dict(r) for r in old.values()]
        for bad in (rows[:-1],rows+[rows[0]],rows[1:]+[rows[1]]):
            with self.assertRaises(ValueError):
                gate.delta64(old,bad)
        partial=next(r for r in rows if r['status']=='PARTIAL')
        partial['status']='VERIFIED'
        with self.assertRaises(ValueError):
            gate.delta64(old,rows)
        partial['status']='INSUFFICIENT'
        counts=gate.delta64(old,rows)
        self.assertEqual(1,counts['total']['INSUFFICIENT'])
        self.assertEqual(0,counts['remaining']['VERIFIED'])
        next(r for r in rows if r['status']=='VERIFIED')['status']='PARTIAL'
        with self.assertRaises(ValueError):
            gate.delta64(old,rows)

    def test_frozen_measurements_require_both_routes_and_all_servers(self):
        import json
        doc=json.loads(gate.BASE64.read_text())
        old=gate.baseline64()
        gate.retain64(old,doc)
        server=doc['versions']['8.4.4']
        case=server['observed']['go218']
        case['workload']['rowsExamined']=[0,0]
        gate.retain64(old,doc)
        case['workload']['rowsExamined']=[0,None]
        with self.assertRaises(ValueError):
            gate.retain64(old,doc)
        del doc['versions']['8.4.4']
        with self.assertRaises(ValueError):
            gate.retain64(old,doc)

    def test_fixed_ddl_tokens_are_not_generic_sql_normalization(self):
        self.assertEqual(gate.ddl_tokens64('create table t1 (id bigint(20))'),
                         gate.ddl_tokens64('CREATE TABLE t1(id BIGINT(20));'))
        self.assertNotEqual(gate.ddl_tokens64('INT(10)'),gate.ddl_tokens64('INT(11)'))
        self.assertNotEqual(gate.ddl_tokens64('T1'),gate.ddl_tokens64('t1'))
        for invalid in ("COMMENT 'x'",'x;DROP','/* hint */'):
            with self.assertRaises(ValueError):
                gate.ddl_tokens64(invalid)

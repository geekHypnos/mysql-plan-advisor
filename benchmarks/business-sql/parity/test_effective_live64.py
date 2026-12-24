"""Checks of the rebuilt SOAR provenance and the dual-version CLI evidence gate."""
import unittest
import check_unique_sampling as sampling
import check_live_indexes as indexes
import oracle_rewrites as oracle
import json
from pathlib import Path


class LiveControls(unittest.TestCase):
    def test_never_infer_soar_build_from_report(self):
        version='8.0.20'
        sample=json.loads((Path(__file__).parent/'dual-mysql'/(version+'-unique-sampling.json')).read_text())
        sampling.audit(sample,version)
        with self.assertRaises(ValueError):
            sampling.audit(sample,version,soar_build=oracle.REBUILD_NAME)
        sample['soarSha256']=oracle.REBUILT
        with self.assertRaises(ValueError):
            sampling.audit(sample,version)
        sampling.audit(sample,version,soar_build=oracle.REBUILD_NAME)
        sample['cases'][0]['defaultPolicy']['serverObservedAggregateQueries']=99
        with self.assertRaises(ValueError):
            sampling.audit(sample,version,soar_build=oracle.REBUILD_NAME)

    def test_pairs_require_polarities_and_no_execution(self):
        import verify_v064 as live
        rows=[dict(rule=k,positive=p,verification='METADATA_ONLY',**({'spans':[[2,3]],'level':'L2'} if p else {}))
              for k in ('ARG.003','CLA.016','COL.007','GRP.001') for p in (True,False)]
        data=dict(showCreateReads=12,sampleExecutions=0,cases=rows)
        live.metadata_pairs(data)
        for invalid in (dict(data,cases=rows[:-1]),dict(data,cases=rows+[rows[0]]),
                        dict(data,sampleExecutions=1),dict(data,showCreateReads=0)):
            with self.assertRaises(ValueError):
                live.metadata_pairs(invalid)
        rows[1]['spans']=[[1,2]]
        with self.assertRaises(ValueError):
            live.metadata_pairs(data)

    def test_missing_duplicate_and_wrong_jar(self):
        import tempfile
        import verify_v064 as live
        with tempfile.TemporaryDirectory() as root:
            folder=Path(root)/'plan-dispatch'/'8.0.44'
            def check():
                live.read_run(Path(root),'plan-dispatch','8.0.44','new')
            with self.assertRaises(ValueError):check()
            (folder/'run-1').mkdir(parents=True)
            path=folder/'run-1'/'evidence.json'
            path.write_text(json.dumps(dict(mysql='8.0.44',jarSha256='old')))
            with self.assertRaises(ValueError):check()
            path.write_text(json.dumps(dict(mysql='8.0.44',jarSha256='new')))
            check()
            (folder/'run-2').mkdir()
            with self.assertRaises(ValueError):check()

    def test_missing_modes_do_not_promote_rules(self):
        from verify_v064 import rewrite_check
        for key in ('or2in','sub2join','having'):
            for bad in ({},dict(modes=['workload'],versions=['8.0.20','8.0.44','8.4.4'],measured=['one'])):
                with self.assertRaises(ValueError):
                    rewrite_check(dict(key=key,automatic=bad,lifecycle='LEXICAL'),{key:dict(ids=[1],source='select-effects')})
        with self.assertRaises(ValueError):
            rewrite_check(dict(key='countstar',lifecycle='NO_LOCAL_CANDIDATE'),{'countstar':dict(ids=[329],source='metadata-rewrites')})
        with self.assertRaises(ValueError):
            rewrite_check(dict(key='delimiter',lifecycle='EXACT'),{'delimiter':dict(ids=[],source='select-effects')})

    def test_new_lifecycle_divergence_is_not_a_pass(self):
        from verify_v064 import rewrite_check
        observed={'unionall': dict(ids=[1],source='select-effects')}
        for status in ('DIFFERENT','NO_OUTPUT','NO_LOCAL_CANDIDATE'):
            with self.assertRaises(ValueError):
                rewrite_check(dict(key='unionall',lifecycle=status),observed)
        self.assertEqual('select-effects',rewrite_check(dict(key='unionall',lifecycle='LEXICAL'),observed))

    def test_65_frozen_identities_and_current_controls(self):
        import verify_v064 as live
        old=live.baseline65()
        self.assertEqual(183,len(old))
        rows=list(old.values())
        for bad in (rows[:-1],rows[:-1]+rows[:1],
                    [dict(r,status='VERIFIED') for r in rows]):
            with self.assertRaises(ValueError):
                live.match65(old,bad)
        for key in ('I05','I09','countstar'):
            changed=[dict(r,control=dict(mode='display',versions=[])) if r['key']==key else r for r in rows]
            with self.assertRaises(ValueError):
                live.match65(old,changed)

    def test_65_missing_or_mixed_count_probes_never_pass(self):
        import verify_v064 as live
        for invalid in ({}, {'8.0.20':{}}, {k:{'old':'CANDIDATE_GENERATED'} for k in ('8.0.20','8.0.44','8.4.4')}):
            with self.assertRaises(ValueError):
                live.count_probes(invalid)

    def test_66_population_and_incomplete_controls(self):
        import verify_v064 as live
        from collections import Counter
        rows=live.baseline66()['effective']['rows']
        self.assertEqual(Counter(r['status'] for r in rows),dict(VERIFIED=175,PARTIAL=8))
        self.assertEqual(Counter(r['effectiveStatus'] for r in rows),dict(VERIFIED=179,PARTIAL=4))
        one=dict(membership=['DIRECT','GROUPED','GROUPED'],nullAndEmpty=8,
                 catalog=['NO_NEW_CANDIDATE']*4+['CANDIDATE_GENERATED','TABLE_NOT_DECLARED','CANDIDATE_GENERATED'],
                 correlated=['qa_inner:a,b'],edges=['qa_inner:a','qa_inner:b','qa_outer:a','qa_outer:b'])
        valid={v:one for v in (*live.VERSIONS,'8.4.4')}
        live.check66(valid)
        for v in valid:
            with self.assertRaises(ValueError):
                live.check66({k:c for k,c in valid.items() if k!=v})
            for bad in [dict(membership=['DIRECT']*3),dict(nullAndEmpty=7),dict(catalog=one['catalog'][:-1]),
                        dict(edges=['qa_outer:a,b']),dict(correlated=['qa_outer:id']),dict(correlated=['qa_inner:b'])]:
                with self.assertRaises(ValueError):
                    live.check66({**valid,v:{**one,**bad}})

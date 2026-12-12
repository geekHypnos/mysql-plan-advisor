import unittest
from replay_rewrites import literal_rows, columns, same, classify, probe_missing, Case

class RewriteReplayTest(unittest.TestCase):
    def test_frozen_comparison_tracks_lost_matches_changed_sql_and_preview_contracts(self):
        from reconcile_frozen_rewrites import diff_replay
        def row(result='LEXICAL',status='ACCESS_PREVIEW_ONLY',h='a'):
            return dict(test='example',entry='rule',upstream_setup='callback',upstream_action='change_tokens',
                        local_fixture='none',input_count='1',expected_count='1',input_sha256='c'*64,expected_sha256='d'*64,
                        candidate_sha256=h*64,local_status=status,result=result,reason='')
        before={1:row(),2:row('DIFFERENT'),3:row(),4:row(),5:row('NO_CANDIDATE','','')}
        after={1:row('DIFFERENT'),2:row('DIFFERENT',h='b'),3:row(status='PENDING_VALIDATION'),4:row(),5:row()}
        delta=diff_replay(before,after)
        self.assertEqual([1,3],delta['protected_regressions'])
        self.assertEqual({'lost_text_match':1,'changed':2,'unchanged':1,'new_text_match':1},delta['counts'])
        for replacement in (dict(local_fixture='empty catalog probe'),dict(result='ERROR'),
                            dict(candidate_sha256=''),dict(expected_sha256='0'*64)):
            with self.assertRaises(ValueError): diff_replay({1:row()},{1:dict(row(),**replacement)})
    def test_probe_is_opt_in_and_never_overrides_upstream_columns_or_pipelines(self):
        def case(rules,schema=None):return Case('ref',1,[],[],rules,schema or {})
        self.assertTrue(probe_missing(case(['HAVING']),True))
        self.assertTrue(probe_missing(case(['COUNT_STAR']),True))
        self.assertFalse(probe_missing(case(['COUNT_STAR']),False))
        self.assertFalse(probe_missing(case(['COUNT_STAR'],{'sakila.t':['id']}),True))
        self.assertFalse(probe_missing(case(['COUNT_STAR','HAVING']),True))
        self.assertFalse(probe_missing(case(['MERGE_BATCH']),True))
    def test_paired_literals_and_lines(self):
        body='\n {\n {"input": `SELECT "//"`, "output": "abc\\n",},\n {"input": "x","output": "",},\n }'
        rows,end=literal_rows(body,0)
        self.assertEqual([('SELECT "//"','abc\n'),('x','')],[(a,b) for _,a,b in rows])
        self.assertEqual(body.index('`'),rows[0][0]);self.assertEqual(len(body),end)
    def test_no_partial_table(self):
        for s in ('{{"input":"i","output":want,},}','{{"input":"i","output":"o",}, dynamic,}'):
            with self.assertRaises(ValueError):literal_rows(s,0)
    def test_schema_does_not_invent_columns(self):
        s='rw.Columns = map[string]map[string][]*common.Column{ "sakila": { "film": { {Name:"id", Table:"film"}, }, }, }'
        self.assertEqual({'sakila.film':['id']},columns(s))
        with self.assertRaises(ValueError):columns(s.replace('Table:"film"','Table:"elsewhere"'))
    def test_conservative_text_comparison(self):
        self.assertTrue(same(["select c from T;"],["SELECT c\n FROM T"]))
        for a,b in [("T","t"),("'A'","'a'"),("a /*+ x */","a"),("count(1)","count (1)"),("`A`","A"),("x<>y","x< >y")]:
            self.assertFalse(same([a],[b]))
        self.assertFalse(same(["a","b"],["a"]))
    def test_missing_proof_or_no_candidate_is_never_a_match(self):
        self.assertEqual('NEEDS_SCHEMA',classify([''],{'result':'NEEDS_SCHEMA','sql':[]}))
        self.assertEqual('NO_CANDIDATE',classify(['select 1'],{'result':'NO_CANDIDATE','sql':[]}))
        self.assertEqual('EXACT',classify(['select 1'],{'result':'CANDIDATE','sql':['select 1']}))
        self.assertEqual('LEXICAL',classify(['select 1'],{'result':'CANDIDATE','sql':['SELECT 1;']}))
        self.assertEqual('DIFFERENT',classify([''],{'result':'CANDIDATE','sql':['SELECT 1;']}))

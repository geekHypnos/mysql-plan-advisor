import unittest
from replay_soar import Case, extract, compare

def example(extra=""):
    return '''func TestRuleX(t *testing.T) {
    common.Log.Debug("Entering function: %s", common.GetFunctionName())
    sqls := [][]string{
        { /* "not SQL" */ "select " + "1", `select '//not comment'`, },
        { "select 0", },
    }
''' + extra + '''
    for _, sql := range sqls[0] {
        q, err := NewQuery4Audit(sql)
        if err == nil {
            rule := q.RuleX()
            if rule.Item != "ABC.001" && rule.Item != "ABC.002" { t.Error("mismatch") }
        } else { t.Error("parse failure", err) }
    }
    for _, sql := range sqls[1] {
        q, err := NewQuery4Audit(sql)
        if err == nil {
            rule := q.RuleX()
            if rule.Item != "OK" { t.Error("mismatch") }
        } else { t.Error("parse failure", err) }
    }
    common.Log.Debug("Exiting function: %s", common.GetFunctionName())
}
'''

class ReplayContract(unittest.TestCase):
    def test_cases_derive_from_active_literal_and_assertion(self):
        source=example()
        rows, skipped=extract(source)
        self.assertEqual({},skipped)
        self.assertEqual(["select 1","select '//not comment'","select 0"],[r.sql for r in rows])
        self.assertEqual([4,4,5],[r.line for r in rows])
        self.assertEqual("ABC.001|ABC.002",rows[0].want)
        self.assertEqual("OK",rows[-1].want)
        self.assertEqual("MATCH",compare(rows[0],{"codes":["OTHER.003","ABC.002"]}))
        self.assertEqual("MISS",compare(rows[0],{"codes":[]}))
        self.assertEqual("MATCH",compare(rows[-1],{"codes":["OTHER.003"]}))
        self.assertEqual("FALSE_POSITIVE",compare(rows[-1],{"codes":["ABC.001"]}))
        self.assertEqual("UNSUPPORTED",compare(rows[-1],{"status":"UNSUPPORTED"}))
    def test_unguarded_and_raw_query_callbacks_have_the_same_oracle(self):
        for init in ["q, _ := NewQuery4Audit(sql)","q := &Query4Audit{Query: sql}"]:
            s=example().replace("q, err := NewQuery4Audit(sql)\n        if err == nil {",init)
            s=s.replace('} else { t.Error("parse failure", err) }',"")
            rows,skipped=extract(s)
            self.assertEqual({},skipped)
            self.assertEqual(["ABC.001|ABC.002","ABC.001|ABC.002","OK"],[r.want for r in rows])
    def test_documented_behavior_alias_not_exact_id(self):
        target=frozenset(["KEY.008"])
        self.assertEqual("MAPPED_MATCH",compare(Case("TestRuleOrderByMultiDirection",1,"","KEY.008",target),{"codes":["CLA.007"]}))
        self.assertEqual("FALSE_POSITIVE",compare(Case("TestRuleOrderByMultiDirection",1,"","OK",target),{"codes":["CLA.007"]}))
    def test_subquery_alias_only_applies_to_its_callback(self):
        for fn,expected in [("TestRuleNestedSubQueries","MAPPED_MATCH"),("Other","MISS")]:
            case=Case(fn,1,"","JOI.006",frozenset(["JOI.006"]))
            self.assertEqual(expected,compare(case,{"codes":["SUB.001"]}))
    def test_nonliteral_or_nondefault_is_not_a_gap(self):
        for source in [example("    common.Config.Limit=0"),example().replace('"select 0"', 'fmt.Sprintf("select %d", n)'),
                       example().replace('q.RuleX()','q.OtherRule()'),example().replace('if err == nil','if false')]:
            rows, skipped=extract(source)
            self.assertFalse(rows)
            self.assertIn("TestRuleX",skipped)
    def test_known_literal_config_scoped_to_case_not_silently_defaulted(self):
        source=example("    common.Config.MaxInCount = 0").replace("TestRuleX","TestRuleIn").replace("q.RuleX()","q.RuleIn()")
        rows,skipped=extract(source)
        self.assertFalse(skipped);self.assertEqual(3,len(rows))
        self.assertTrue(all(r.config==("MaxInCount",0) for r in rows))
        for bad in ["common.Config.Foo = 0","common.Config.MaxInCount = foo","if false { common.Config.MaxInCount = 0 }","common.Config.MaxInCount = 0; common.Config.MaxInCount = 1"]:
            rows,skipped=extract(source.replace("common.Config.MaxInCount = 0",bad))
            self.assertFalse(rows);self.assertIn("TestRuleIn",skipped)

    def test_save_restore_must_match_for_preloop_override(self):
        source=example("    saved := common.Config.MaxValueCount\n    common.Config.MaxValueCount = 1").replace("TestRuleX","TestRuleInsertValues").replace("q.RuleX()","q.RuleInsertValues()")
        rows,skipped=extract(source)
        self.assertFalse(rows);self.assertIn("TestRuleInsertValues",skipped)
        source=source.replace('    common.Log.Debug("Exiting','    common.Config.MaxValueCount = saved\n    common.Log.Debug("Exiting')
        rows,skipped=extract(source)
        self.assertFalse(skipped);self.assertEqual([("MaxValueCount",1)]*3,[r.config for r in rows])

    def test_loop_local_override_must_dominate_every_case(self):
        source='''func TestRuleTooManyKeys(t *testing.T) {
            sqls := []string{ "create table t(a int)", }
            for _, sql := range sqls {
                q, err := NewQuery4Audit(sql)
                if err == nil {
                    common.Config.MaxIdxCount = 0
                    rule := q.RuleTooManyKeys()
                    if rule.Item != "KEY.005" { t.Error("mismatch") }
                } else { t.Error("parse error") }
            }
            common.Log.Debug("Exiting function: %s", common.GetFunctionName())
}
'''
        rows,skipped=extract(source)
        self.assertFalse(skipped);self.assertEqual(("MaxIdxCount",0),rows[0].config)
        rows,skipped=extract(source.replace("common.Config.MaxIdxCount = 0","if false { common.Config.MaxIdxCount = 0 }"))
        self.assertFalse(rows);self.assertIn("TestRuleTooManyKeys",skipped)

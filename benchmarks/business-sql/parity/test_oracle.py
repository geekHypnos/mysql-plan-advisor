import unittest
from oracle import observe, difference

class OracleTest(unittest.TestCase):
    def test_distinguish_no_output_from_clean_result(self):
        self.assertEqual(observe('{}'), [])
        self.assertEqual(observe('{"a":{"OK":{"Item":"OK","Severity":"L0","Position":0}}}'),
                         [{'statement':'a','rules':[{'id':'OK','level':'L0','position':0}]}])
    def test_distinct_statements_and_levels_survive(self):
        result=observe('{"b":{"CLA.001":{"Item":"CLA.001","Severity":"L4","Position":7}},"a":{}}')
        self.assertEqual([r['statement'] for r in result],['a','b'])
        self.assertEqual(result[1]['rules'][0]['position'],7)
    def test_malformed_must_not_be_a_pass(self):
        for raw in ('[]','{"a":null}','{"a":{"X":{"Item":"Y","Severity":"L0","Position":0}}}'):
            with self.assertRaises(ValueError):observe(raw)
    def test_subset_is_not_a_pass(self):
        self.assertEqual(difference(['A','B'],['A','C']),{'missing':['B'],'extra':['C']})

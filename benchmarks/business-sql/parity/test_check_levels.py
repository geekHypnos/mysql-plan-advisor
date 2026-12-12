import unittest
from check_levels import audit

class CheckLevelsTest(unittest.TestCase):
    def row(self):
        return dict(fixtureId="a",comparable=True,upstream=[{"rules":[dict(id="X",level="L3",position=4)]}],
                    workload=[dict(code="X",severity="L3")]*2)
    def test_counts_duplicates_separately(self):
        self.assertEqual(audit([self.row()]),dict(fixtures=1,upstreamRules=1,workloadFindings=2,upstreamNonzeroPositions=1))
    def test_no_implicit_pass_on_missing_code_level_or_duplicate_fixture(self):
        row=self.row()
        with self.assertRaises(ValueError):audit([row,row])
        for bad in [[],[dict(code="X")],[dict(code="X",severity="L4")],[dict(code="Y",severity="L3")]]:
            with self.assertRaises(ValueError):audit([dict(row,workload=bad)])

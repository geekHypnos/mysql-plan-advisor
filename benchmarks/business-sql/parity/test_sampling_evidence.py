import copy,json,unittest
from direct.replay_sampling import REFERENCE,verify


class SamplingEvidenceTest(unittest.TestCase):
    def rows(self):
        doc=json.loads((REFERENCE.parents[1]/'dual-mysql/8.0.44-unique-sampling.json').read_text())
        rows=[]
        for c in doc['cases']:
            for fixed,key in ((False,'defaultPolicy'),(True,'explicitFixedPolicy')):
                r=c[key]
                rows.append(dict(table=c['table'],fixed=fixed,counts=r['counts'],uniqueColumns=r['uniqueColumns'],
                    aggregateRequests=r['reportedAggregateRequests'],observedRequests=r['serverObservedAggregateQueries'],
                    fixedPolicyAssumptions=r['assumptions']))
        counts=[dict(column='k',rows=4,distinctNonNull=3,percent=75),dict(column='z',rows=4,distinctNonNull=1,percent=25)]
        for n,t,cols in ((4,25,[['k','z']]),(4,25.01,[['k']]),(4,75,[['k']]),(4,75.01,[]),(0,100,[['z','k']]),(5,100,[['z','k']])):
            rows.append(dict(fixtureRows=n,maxRowsPerTable=4,minDistinctPercent=t,columns=cols,aggregateRequests=1,
                observedRequests=1,counts=copy.deepcopy(counts) if n==4 else [],warnings=['unmeasured'],reasonCode='PARTIAL'))
        return rows

    def test_accepts_two_independent_observations(self):
        self.assertEqual(8,verify(self.rows())['uniquePolicyCases'])

    def test_rejects_invented_request_count_measured_assumption_or_empty_table_zero(self):
        for row,field,value in [(0,'observedRequests',1),(5,'fixedPolicyAssumptions',[]),
                                (8,'columns',[['z','k']]),(12,'counts',[dict(column='k',rows=0,distinctNonNull=0,percent=0)])]:
            with self.subTest(field=field):
                rows=self.rows();rows[row][field]=value
                with self.assertRaises(ValueError):verify(rows)

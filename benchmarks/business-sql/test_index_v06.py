import importlib.util
from pathlib import Path
import json
import unittest

base=Path(__file__).parent/'auto-optimize'
spec=importlib.util.spec_from_file_location('index_v06',base/'collect_index_v06.py')
lab=importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)

class Matrix(unittest.TestCase):
    def test_thresholds(self):
        self.assertEqual(3,lab.flags(100,90,5,6))
        self.assertEqual(0,lab.flags(100,90.001,5,5.9999))
        self.assertEqual('MIXED',lab.write_status([1,2]))
        self.assertEqual('WRITE_REGRESSION',lab.write_status([3,2]))
    def test_no_stitching(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises((ValueError,FileNotFoundError)):
                lab.collect(Path(tmp))
    def test_read(self):
        def sample(t):
            return dict(serverMsMedian=t,rowsExaminedMedian=1,selectedNewKey=True,rounds=[dict(serverMs=t)]*8)
        for times,want in [([100,10,95,11],'REWRITE_ONLY'),([100,98,8,9],'INDEX_ONLY'),
                           ([100,95,90,5],'COMBINED_GAIN'),([100,20,25,21],'INCONCLUSIVE')]:
            cells=dict(zip('ABCD',map(sample,times)))
            self.assertEqual(want,lab.decision('ABCD',[cells,cells])['readVerdict'])

    def test_scope_and_counters(self):
        from copy import deepcopy
        cell=dict(resultRows=50, selectedNewKey=False, serverMsMedian=1, rowsExaminedMedian=50,
                  plan=[dict(path='root/table',access='ALL',alias='orders',schema='fixture',
                             queryBlock=0,estimatedRowsPerScan=50000)],
                  rounds=[dict(rowsExamined=50, serverMs=1, reasonCode=None) for _ in range(8)])
        def run(x):
            return lab.read_cell(x,'A',{'orders.created_at':'orders'},0)
        cell['plan'][0]['unknown']={'credential':'sentinel'}
        self.assertNotIn('sentinel',json.dumps(run(cell)))
        for field,value in [('alias','x'),('schema','wrong'),('queryBlock',1),('path','/private'),
                            ('access','SELECT secret'),('index','idx_created_at')]:
            bad=deepcopy(cell)
            bad['plan'][0][field]=value
            with self.assertRaises(ValueError):
                run(bad)
        for field,value in [('rowsExamined',-1),('serverMs',5000),('reasonCode','INCOMPLETE_COUNTERS')]:
            bad=deepcopy(cell)
            bad['rounds'][0][field]=value
            with self.assertRaises(ValueError):
                run(bad)

    def test_write_budget_and_primary_keys(self):
        sample=dict(state='K0',before='digest',secondaryIndexes={},firstId=50001,lastId=51100,
                    success=1000,failed=0,warmup=100,errorRate=0,elapsedNs=10**9,singleWriterTps=1000,
                    latencyNs=list(range(1,1001)),p50Ms=.0005,p95Ms=.00095,p99Ms=.00099)
        def run(x):
            return lab.write_sample(x,'DATE_INSERT','K0',dict(hash='digest',keys=[]))
        self.assertEqual(1000,run(sample)['singleWriterTps'])
        for field in ('firstId','lastId','success','p50Ms','p95Ms','p99Ms','warmup','elapsedNs','singleWriterTps'):
            with self.assertRaises(ValueError):
                run(dict(sample,**{field:sample[field]+1}))
        with self.assertRaises(ValueError):
            run(dict(sample,latencyNs=[10**10]*1000))

    def test_duplicate_ids_and_fields(self):
        with self.assertRaises(ValueError):
            lab.ids([dict(id=201),dict(id=201)],{201})
        with self.assertRaises(ValueError):
            lab.unique([('version','8.0.20'),('version','8.0.44')])


def verify_mutations(root):
    """Run on the completed private evidence without modifying it (no need for a DB)."""
    from copy import deepcopy
    lab.collect(root)
    manifest=lab.load(root/'manifest.json')
    raw=lab.load(root/'8.0.20'/manifest['runId']/'report.json')
    paths=[
        ('groups/0/seed','wrong'),('groups/0/orders/0/1/builds',[]),('groups/0/space/0/deltaBytes',-1),
        ('cases/0/id',202),('cases/0/orders/1/D/resultSha256','0'*64),
        ('cases/0/orders/0/K0Order',[]),('cases/0/orders/0/D/plan/0/alias','wrong'),
        ('cases/1/missingBD','wrong'),('cases/0/orders/0/A/rounds/0/reasonCode','TIMEOUT'),
        ('cases/0/decision/readVerdict','DEPLOY'),('cases/0/equalResults',False),
        ('writes/0/runs/0/states/0/lastId',0),('writes/0/runs/0/states/1/p99Ms',-1),
        ('writes/0/runs/0/states/0/after','0'*64),('writes/0/durationNs',130000000000),
        ('writes/0/status','PASS'),('durationNs',1200000000001)]
    for path,value in paths:
        bad=deepcopy(raw)
        obj=bad
        *parts,last=path.split('/')
        for part in parts:
            obj=obj[int(part) if part.isdigit() else part]
        obj[last]=value
        try:
            lab.server(bad)
        except ValueError:
            continue
        raise AssertionError(path)
    private='credential-SQL-key-private-sentinel'
    raw['cases'][0]['sql']=private
    raw['writes'][0]['runs'][0]['states'][0]['unknown']={'exception':private}
    if private in json.dumps(lab.server(raw)):
        raise AssertionError('private text reached output')
    from unittest.mock import patch
    for field,value in [('runId','old'),('version','8.4.4'),('jar','0'*64),('inputs',{})]:
        with patch.object(lab,'load',side_effect=[manifest,dict(raw,**{field:value})]):
            try:
                lab.collect(root)
            except ValueError:
                continue
            raise AssertionError(field)
    print('Rejected',len(paths)+4,'mutations; no sentinel disclosure')


if __name__=='__main__':
    verify_mutations(Path('target/index-v06'))

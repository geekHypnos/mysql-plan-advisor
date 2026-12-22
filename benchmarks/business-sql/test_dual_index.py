import tempfile
import json
import sys
import unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent/'auto-optimize'))
import collect_dual_index as dual
sys.path.pop(0)


def example():
    orders=[]
    for order,times in zip(('K0_K1','K1_K0'),((100,30,88,2),(100,31,99,2))):
        cells={'order':order}
        for label,ms in zip('ABCD',times):
            selected=label in 'CD'
            cells[label]=dict(resultRows=50,selectedNewKey=selected,rowsExaminedMedian=50,serverMsMedian=ms,
                rounds=[dict(rowsExamined=50,serverMs=ms) for i in range(8)],
                plan=[dict(indexRole='NEW' if selected else 'NONE',access='range',path='$.table')])
        orders.append(cells)
    return dict(rounds=orders, dataCheck='RESULT_ONLY',datasetEquality='UNVERIFIED',resultEquality='MATCH',
                comparability='OBSERVATION_ONLY',writeCost='UNKNOWN',reasonCodes=[],
                checks=dict(identity='MATCH',session='MATCH',indexDelta='EXPECTED',plans='STABLE'),
                selectionExecutions=0,actualExecutions=72,plannedExecutions=72,executionLimit=72,
                timeoutSeconds=120,timing=dict({s+'Ms':1 for s in dual.STEPS},totalMs=7,dataCheckMs=1),
                **dual.derive('ABCD',orders))


class DualEvidence(unittest.TestCase):
    def test_partial(self):
        case=example()
        self.assertEqual(['AC'],case['uncertainEdges'])
        self.assertEqual('COMBINED_GAIN',dual.validate('date',case,[{}]*4)['verdict'])
        case['rounds'][0]['B']['rounds'][1]['reasonCode']='INCOMPLETE_COUNTERS'
        result=dual.derive('ABCD',case['rounds'])
        self.assertEqual('INCONCLUSIVE',result['readVerdict'])
        self.assertEqual(['AB','AC','BD'],result['uncertainEdges'])

    def test_build_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            target=Path(tmp)
            jar=target/'mysql-plan-advisor-0.1-SNAPSHOT.jar'
            jar.write_bytes(b'baseline')
            folder=target/'dual-index-v061'/dual.VERSIONS[0]
            folder.mkdir(parents=True)
            for field,value in [('version','8.0.0'),('jar','different')]:
                doc=dict(version=dual.VERSIONS[0],jar=dual.digest(jar),runId='0'*32)
                doc[field]=value
                (folder/'report.json').write_text(json.dumps(doc))
                with self.assertRaisesRegex(ValueError,'run identity'):
                    dual.collect(target)

    def test_tamper(self):
        for path,value in [('rounds/0/order','K1_K0'),('rounds/1/A/resultRows',0),
              ('rounds/1/B/serverMsMedian',2),('rounds/0/D/plan/0/indexRole','NONE'),
              ('rounds/0/C/rounds/1/serverMs',0),('resultEquality','UNVERIFIED'),
              ('evidenceCompleteness','COMPLETE'),('uncertainEdges',[]),('selectionExecutions',1),
              ('timing/totalMs',120001),('readVerdict','INDEX_ONLY'),('edges/AC/runs/0/wins',8)]:
            with self.subTest(path=path):
                case=example()
                node=case
                *keys,last=path.split('/')
                for k in keys:
                    node=node[int(k) if k.isdigit() else k]
                node[last]=value
                with self.assertRaises(ValueError):
                    dual.validate('date',case,[{}]*4)

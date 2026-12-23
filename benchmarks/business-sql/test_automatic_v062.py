import sys
import unittest
from pathlib import Path

sys.path.insert(0,str(Path(__file__).parent/'auto-optimize'))
import collect_automatic_v062 as gate


def sample():
    def side(ms):
        return dict(serverMsMedian=ms,rowsExaminedMedian=5,
                    rounds=[dict(rowsExamined=5,serverMs=ms,reasonCode=None) for _ in range(8)],
                    accessPlan=[dict(path='root/table',indexRole='NONE')])
    trial=dict(side(8),soarRule="or2in",planNotes=[],pairing="FIELD_COMPARISON",admitted=True,equalResults=True,edits=[dict(rule='OR_EQ_TO_IN')],id='C1')
    return dict(resultRows=2,comparison='TYPED_UNORDERED_MULTISET',counterScope='STATEMENT',warmupRounds=1,
                baseline=side(10),candidates=[trial],decision=dict(status='RECOMMENDED',winner='C1',scores=[dict(wins=8,reasonCode='QUALIFIED')]),
                order=[[0,1],[0,1],[1,0],[0,1],[0,1],[1,0],[0,1],[1,0],[1,0]])


class AutomaticGate(unittest.TestCase):
    def evaluate(self,opt):
        return gate.metrics(dict(optimization=opt),dict(id='join1',rule='or2in',rows=opt['resultRows']))

    def test_recompute(self):
        self.assertTrue(self.evaluate(sample())['recommended'])
        for corrupt in (lambda o:o['decision'].update(winner='C2'),lambda o:o.update(resultRows=0),
                        lambda o:o['candidates'][0].update(planNotes=['MATERIALIZATION']),
                        lambda o:o['decision']['scores'][0].update(wins=7),
                        lambda o:o['baseline']['rounds'].pop(),lambda o:o['order'][2].reverse(),
                        lambda o:o['candidates'][0].update(equalResults=False),
                        lambda o:o['baseline'].update(serverMsMedian=99),
                        lambda o:o['baseline']['rounds'][0].update(reasonCode='TIMEOUT')):
            opt=sample()
            corrupt(opt)
            with self.assertRaises(ValueError):
                self.evaluate(opt)

    def test_no_zero_fill(self):
        with self.assertRaises(ValueError):
            gate.previous({'optimization':{}})
        self.assertFalse(gate.previous(dict(optimization=dict(decision=dict(status='NO_ELIGIBLE_CANDIDATE')),
                                            verification=dict(reasonCode='UNSUPPORTED_ONLINE_SHAPE'))))
        with self.assertRaises(ValueError):
            gate.previous({'optimization':dict(sample(),warmupRounds=0)})

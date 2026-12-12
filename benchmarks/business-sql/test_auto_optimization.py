import importlib.util
import unittest
from pathlib import Path
import tempfile


def load(name):
    spec=importlib.util.spec_from_file_location(name,Path(__file__).parent/'auto-optimize'/(name+'.py'))
    module=importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class EvidenceTest(unittest.TestCase):
    def test_winner_must_be_reproducible_from_individual_pairs(self):
        audit=load('collect')
        def side(ms,rows):
            return dict(rounds=[dict(rowsExamined=rows,serverMs=ms,reasonCode=None) for _ in range(8)],
                        rowsExaminedMedian=rows,serverMsMedian=ms)
        trial=dict(counterScope='STATEMENT',warmupRounds=1,baseline=side(10,100),
                   candidates=[dict(side(9,10),admitted=True,equalResults=True,edits=[1],id='C1')],
                   order=[[0,1],[0,1],[1,0],[0,1],[0,1],[1,0],[0,1],[1,0],[1,0]],
                   decision=dict(status='RECOMMENDED',winner='C1'))
        self.assertEqual('RECOMMENDED',audit.verify(trial))
        trial['decision']['winner']='C2'
        with self.assertRaises(ValueError):
            audit.verify(trial)
        trial['decision']['winner']='C1'
        trial['baseline']['rounds'].pop()
        with self.assertRaises(ValueError):
            audit.verify(trial)

    def test_export_refuses_private_fields(self):
        audit=load('collect')
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/'report.json'
            for key in ('_private','sourceSql','candidateSql','password'):
                with self.assertRaises(ValueError):
                    audit.save(path,{key:'must not be written'})
            self.assertFalse(path.exists())

    def test_index_lab_refuses_any_external_arguments(self):
        lab=load('index_lab')
        for args in (['--url','jdbc:mysql://example/test'],['--sql','anything'],['--volume','anything']):
            with self.assertRaises(ValueError):
                lab.main(args)

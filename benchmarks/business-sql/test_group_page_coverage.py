from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).parent / 'auto-optimize'))
import collect_group_page as gp


class GroupPageCoverage(unittest.TestCase):
    def test_manifest(self):
        with self.assertRaises(ValueError):
            gp.versions({'8.0.44'})
        with self.assertRaises(ValueError):
            gp.unique(['a','a'])
        with self.assertRaises(ValueError):
            gp.manifest({'jar':'wrong'}, '8.0.20','new')
        with self.assertRaises(ValueError):
            gp.sequence([{'checksum':'A0'}], 2)
        with self.assertRaises(ValueError):
            gp.sequence([{'checksum':'A1'},{'checksum':'A0'}], 2)

    def test_leaks_and_samples(self):
        with self.assertRaises(ValueError):
            gp.clean({'items':[{'samples':[{'_private':{}}]}]})
        with self.assertRaises(ValueError):
            gp.pair([{'id':'S1'}])

    def test_wrong_winner_missing_counters_and_rotation(self):
        def side(ms):
            return dict(rounds=[dict(serverMs=ms,rowsExamined=1,reasonCode=None)]*8,
                        serverMsMedian=ms,rowsExaminedMedian=1,accessPlan=[{'path':'root/table','access':'ALL'}])
        c=dict(side(2),admitted=True,equalResults=True,id='C1',edits=[1])
        opt=dict(baseline=side(10),candidates=[c],resultRows=1,counterScope='STATEMENT',warmupRounds=1,
                 order=[[0,1],[0,1],[1,0],[0,1],[0,1],[1,0],[0,1],[1,0],[1,0]],
                 decision=dict(status='RECOMMENDED',winner='C1',scores=[{'wins':8}]))
        self.assertEqual('RECOMMENDED', gp.metrics(opt)['status'])
        opt['decision']['winner']=None
        with self.assertRaises(ValueError):
            gp.metrics(opt)
        opt['decision']['winner']='C1'
        opt['order'].reverse()
        with self.assertRaises(ValueError):
            gp.metrics(opt)
        opt['order'].reverse()
        c['rounds'].pop()
        with self.assertRaises(ValueError):
            gp.metrics(opt)

import sys, unittest
from decimal import Decimal
from pathlib import Path
sys.path.insert(0,str(Path(__file__).parent/'auto-optimize'))
from collect_business import summarize
class Coverage(unittest.TestCase):
    def test_denominator(self):
        rows=[dict(id=str(i),seconds=str(n),outcomes=[]) for i,n in enumerate((70,20,10))]
        rows[0]['outcomes']=['measured','measured']
        rows[2]['reason']='NOT_SELECTED'
        result=summarize(rows)
        for k,n in dict(measuredTemplates=1, importedTemplates=3, measuredSeconds=70, importedSeconds=100).items():
            self.assertEqual(n,result[k])
        self.assertEqual(Decimal('0.7'),result['measuredSecondsShare'])
        self.assertIsNone(summarize([])['measuredSecondsShare'])
        with self.assertRaises(ValueError):summarize(rows+rows)

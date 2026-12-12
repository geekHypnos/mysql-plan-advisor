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

    def test_release_gate_does_not_accept_missing_versions_or_private_data(self):
        from tempfile import TemporaryDirectory
        from collect_business import collect, public
        with TemporaryDirectory() as empty:
            with self.assertRaises(ValueError):
                collect(Path(empty))
        for obj in ({'sql_text':'SELECT 1 FROM tags b'}, {'message':'SELECT z.id FROM orders a'},
                    {'_private': {}}, {'sql': 'SELECT 1'}, {'x': ['2024-02-29']},
                    {'x': 'jdbc:mysql://localhost/private'}, {'x': {'password': 'secret'}}):
            with self.assertRaises(ValueError):
                public(obj)

    def test_invalid_weights(self):
        for value in ('NaN', 'Infinity', '-1'):
            with self.assertRaises(ValueError):
                summarize([dict(id='t', seconds=value, outcomes=[])])

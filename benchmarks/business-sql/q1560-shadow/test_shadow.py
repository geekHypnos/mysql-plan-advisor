import json, os, subprocess, tempfile, unittest
from pathlib import Path
D = Path(__file__).resolve().parent
CASES = {'repeat': (4,4,2,0), 'write': (5,4,0,0), 'wrong': (4,3,1,1),
         'errors': (3,2,1,0), 'late': (2,2,1,0), 'empty': (0,0,0,0)}

def request(path, case, one_in=1):
    subprocess.run([os.getenv('PHP','php'), str(D/'test_request.php'), str(path),
                    str(one_in), case], check=True)

class ShadowTest(unittest.TestCase):
    def test_requests(self):
        with tempfile.TemporaryDirectory() as td:
            log = Path(td)/'requests'; log.touch()
            for case in [*CASES, 'repeat']:
                request(log, case)
            request(log, 'repeat', 0)
            rows = [json.loads(line) for line in log.read_text().splitlines()]
            self.assertEqual(len(rows), len(CASES)+1)
            for row, case in zip(rows, [*CASES, 'repeat']):
                with self.subTest(case=case):
                    self.assertEqual(row, dict(zip(('N','Z','S','C'), CASES[case]), one_in=1))

    def test_report(self):
        from report import summarize
        r = summarize([dict(one_in=100,N=4,Z=3,S=1,C=1),dict(one_in=2,N=3,Z=2,S=0,C=0)],complete=True)
        self.assertTrue(r['conflict_observed'])
        self.assertEqual(r['estimated_saved_queries'],100)
        self.assertAlmostEqual(r['estimated_saved_fraction_of_queries'],100/406)
        self.assertEqual(r['sample_saved_fraction_of_zeros'],1/5)
        self.assertIsNone(summarize([])['estimated_saved_queries'])
        self.assertIsNone(summarize([dict(one_in=1,N=0,Z=0,S=0,C=0)])['sample_saved_fraction_of_queries'])
        with self.assertRaises(ValueError):
            summarize([dict(one_in=1,N=2,Z=1,S=2,C=0)])
if __name__ == '__main__': unittest.main()

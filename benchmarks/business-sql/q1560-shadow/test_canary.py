import json,os,subprocess,tempfile,unittest
from pathlib import Path
from canary import closed,gate,tail
D=Path(__file__).resolve().parent
def sample(k,ok=True):
    return dict(request_selected=k,window_complete=ok,issues={},estimated_saved_queries=30,S=3)
class Canary(unittest.TestCase):
    def test_source(self):
        code="""define('Q1560_ONE_IN',0);define('Q1560_LOG','none');require $argv[1];
        echo json_encode(q1560_selected(20,$argv[2]));"""
        with tempfile.TemporaryDirectory() as t:
            f=Path(t)/'raw'
            for raw,out,err in [(None,'false','open'),(b'x','false','read'),
                     (bytes.fromhex('ffff0000'),'true',''),(b'\x00\x01','false','')]:
                if raw is not None: f.write_bytes(raw)
                p=subprocess.run([os.getenv('PHP','php'),'-r',code,str(D/'db.php'),str(f)],
                                 text=True,capture_output=True,check=True)
                self.assertEqual(p.stdout,out)
                self.assertEqual(p.stderr.strip(),'Q1560_RNG_FAILED '+err if err else '')
    def test_limits(self):
        # Equal-tailed 99% acceptance range at n=1000.
        self.assertLess(tail(1000,32),.005); self.assertGreater(tail(1000,33),.005)
        self.assertGreater(tail(1000,69),.005); self.assertLess(tail(1000,70),.005)
        for k in (30,80):
            first=gate(sample(k),1000); self.assertEqual(first['action'],'HOLD')
            self.assertIsNone(first['report']['estimated_saved_queries'])
            self.assertEqual(gate(sample(k),1000,first['flags'])['action'],'STOP')
            self.assertEqual(gate(sample(50),1000,first['flags'])['action'],'OBSERVE')
    def test_other_stops(self):
        for n in (None,-1,1,'1000'):
            self.assertIsNone(gate(sample(50),n)['report']['estimated_saved_queries'])
        self.assertEqual(gate(sample(0),1000)['action'],'STOP')
        self.assertEqual(gate(sample(1),10)['action'],'HOLD')
        self.assertEqual(gate(sample(50,False),1000,['incomplete'])['action'],'STOP')
        self.assertEqual(gate(sample(50),1000,critical=True)['action'],'STOP')

    def test_service_guard(self):
        with tempfile.TemporaryDirectory() as t:
            d=Path(t)
            for f in ('data','admissions','health'): (d/f).touch()
            (d/'eligible.json').write_text('100')
            sig=dict(critical=False,on_p99_ms=1060,off_p99_ms=1000,on_n=1000,off_n=1000)
            def evaluate(prev=()):
                (d/'signals.json').write_text(json.dumps(sig))
                return closed(d,prev)
            first=evaluate()
            self.assertIn('latency',first['flags'])
            self.assertEqual(evaluate(first['flags'])['action'],'STOP')
            sig['on_n']=999
            self.assertNotIn('latency',evaluate()['flags'])
            sig['critical']=True
            self.assertEqual(evaluate()['action'],'STOP')

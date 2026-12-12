import fcntl,hashlib,json,os,subprocess,tempfile,unittest
from pathlib import Path
from report import window
D=Path(__file__).resolve().parent
class WindowTest(unittest.TestCase):
    def test_request_survives_io(self):
        for uri, fault, status in [('/no-such-dir/q1560','absent','failed'),
                                   ('broken://file','short','short'),('broken://file','throw','failed')]:
            with self.subTest(fault=fault):
                x=subprocess.run([os.getenv('PHP','php'),str(D/'test_io.php'),uri,'1','repeat'],
                    env=dict(os.environ,QA_FAULT=fault),capture_output=True,check=True,text=True)
                self.assertEqual(x.stdout,'request OK\n')
                self.assertEqual(json.loads(x.stderr.split('Q1560_WRITE ')[1])['status'],status)

    def test_busy_log_does_not_block_request(self):
        with tempfile.NamedTemporaryFile() as log:
            fcntl.flock(log,fcntl.LOCK_EX)
            x=subprocess.run([os.getenv('PHP','php'),str(D/'test_request.php'),log.name,'1','repeat'],
                             timeout=3,capture_output=True,text=True,check=True)
            self.assertEqual(x.stdout,'')
            self.assertEqual(log.read(),b'')
            self.assertEqual(json.loads(x.stderr.split('Q1560_WRITE ')[1])['status'],'failed')

    def test_reconciliation(self):
        row=b'{"one_in":20,"N":2,"Z":2,"S":1,"C":0}\n'
        ok=b'Q1560_WRITE '+json.dumps(dict(status='ok',us=12,sha256=hashlib.sha256(row).hexdigest())).encode()+b'\n'
        with tempfile.TemporaryDirectory() as t:
            d,h,a=Path(t)/'d',Path(t)/'h',Path(t)/'admission'
            for data,health,count,complete in [(row,ok,1,True),(row,ok,None,False),
                    (row,ok,0,False),(row,ok,2,False),(row,ok.replace(b'"ok"',b'"short"'),1,False),
                    (row,ok+b'bad',1,False),(row+b'{',ok,1,False),
                    (row,b'',1,False),(row,ok.replace(b'"ok"',b'"failed"'),1,False),
                    (row,ok.replace(b'"sha256": "',b'"sha256": "0'),1,False)]:
                d.write_bytes(data);h.write_bytes(health)
                if count is not None: a.write_bytes(b'S\n'*count)
                r=window(d,h,a if count is not None else None)
                self.assertEqual((r['S'],r['window_complete']),(1,complete))
                self.assertEqual(r['estimated_saved_queries'],20 if complete else None)
                if not complete: self.assertIsNone(r['sample_saved_fraction_of_queries'])
            self.assertIsNone(window(d,None,a)['estimated_saved_queries'])

    def test_admission_precedes_data_write(self):
        with tempfile.TemporaryDirectory() as t:
            a=Path(t)/'a'; a.touch()
            for rate in (0,1,1):
                p=subprocess.run([os.getenv('PHP','php'),str(D/'test_request.php'),
                    str(Path(t)/'missing-data'),str(rate),'repeat'],check=True,capture_output=True,
                    env=dict(os.environ,QA_SELECTED_LOG=str(a)))
            self.assertEqual(a.read_bytes(),b'S\nS\n')
            self.assertIn(b'"status":"failed"',p.stderr)
            h=Path(t)/'h'; h.write_bytes(p.stderr)
            d=Path(t)/'data'; d.touch()
            for content in [None,b'S',b'junk\n']:
                bad=Path(t)/'bad'
                if content is not None: bad.write_bytes(content)
                r=window(d,h,bad)
                self.assertIsNone(r['request_selected'])
                self.assertFalse(r['window_complete'])
                self.assertIsNone(r['estimated_saved_queries'])

    def test_missing_low_high_counter_with_intact_data_and_receipts(self):
        with tempfile.TemporaryDirectory() as t:
            d,h,a=(Path(t)/x for x in ('data','health','admissions'))
            d.touch(); a.touch()
            with h.open('wb') as stream:
                for _ in range(2):
                    subprocess.run([os.getenv('PHP','php'),str(D/'test_request.php'),str(d),'1','repeat'],
                                   env=dict(os.environ,QA_SELECTED_LOG=str(a)),check=True,stderr=stream)
            intact=window(d,h,a)
            self.assertEqual((intact['request_selected'],intact['estimated_saved_queries']),(2,4))
            for name,contents in [('missing',None),('under',b'S\n'),('over',b'S\n'*3)]:
                with self.subTest(case=name):
                    f=Path(t)/name
                    if contents is not None: f.write_bytes(contents)
                    r=window(d,h,f)
                    self.assertFalse(r['window_complete'])
                    self.assertEqual([r[k] for k in ('N','Z','S','C')],[8,8,4,0])
                    self.assertTrue(all(v is None for k,v in r.items()
                                        if k.startswith(('estimated_','sample_saved_fraction'))))

    def test_counter_write_failure_does_not_affect_query(self):
        with tempfile.TemporaryDirectory() as t:
            d,h,a=(Path(t)/x for x in ('data','health','admissions'))
            d.touch(); a.touch()
            with a.open('rb') as held, h.open('wb') as out:
                fcntl.flock(held,fcntl.LOCK_EX)
                x=subprocess.run([os.getenv('PHP','php'),str(D/'test_request.php'),str(d),'1','repeat'],
                    env=dict(os.environ,QA_SELECTED_LOG=str(a)),stderr=out,stdout=subprocess.PIPE,check=True,timeout=3)
            self.assertEqual(x.stdout,b'')
            self.assertEqual(a.read_bytes(),b'')
            self.assertIn(b'Q1560_COUNT_FAILED',h.read_bytes())
            r=window(d,h,a)
            self.assertEqual(r['S'],2)
            self.assertIsNone(r['estimated_saved_queries'])
            self.assertEqual(r['issues']['admission_write_failed'],1)

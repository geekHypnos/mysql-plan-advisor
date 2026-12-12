"""Compare direct FROM operand groups, including nested SELECTs in writes."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT * FROM a,b JOIN c ON b.k=c.k","SELECT * FROM a JOIN b ON a.k=b.k,c",
       "SELECT * FROM a JOIN b ON a.k=b.k,c JOIN d ON c.k=d.k","SELECT * FROM a,b,c",
       "SELECT * FROM a JOIN b ON a.k=b.k JOIN c ON b.k=c.k","SELECT * FROM (a,b),c JOIN d ON c.k=d.k",
       "SELECT * FROM (a JOIN b ON a.k=b.k),c","SELECT * FROM (SELECT 1) z,b JOIN c ON b.k=c.k",
       "SELECT 1 WHERE EXISTS (SELECT 1 FROM a,b JOIN c ON b.k=c.k)",
       "SELECT 1 UNION ALL SELECT 1 FROM a,b JOIN c ON b.k=c.k",
       "INSERT INTO dst(k) SELECT a.k FROM a,b JOIN c ON b.k=c.k",
       "UPDATE dst SET k=(SELECT MAX(a.k) FROM a,b JOIN c ON b.k=c.k)"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'JOI.001'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text.upper().startswith('SELECT') and 'JOIN' in text.upper(),(sql,text)
    print(f'{len(CASES)} JOI.001 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))

"""Check joins and schema keys across whole statements, including conflict precedence."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT * FROM d1.a,d2.b","SELECT * FROM d.a JOIN d.b USING(k)",
       "SELECT * FROM d.a JOIN b USING(k)","SELECT * FROM d.a JOIN D.b USING(k)",
       "SELECT * FROM d.a JOIN (SELECT * FROM d.b) v USING(k)",
       "SELECT * FROM d.a JOIN d.b USING(k) WHERE EXISTS(SELECT 1)",
       "SELECT * FROM d1.a WHERE EXISTS(SELECT * FROM d2.b)",
       "SELECT * FROM d.a JOIN d.b USING(k) UNION ALL SELECT * FROM e.c",
       "SELECT * FROM (d.a JOIN d.b USING(k)), e.c",
       "UPDATE t,u SET t.k=u.k","UPDATE t JOIN u USING(k) SET t.k=1",
       "UPDATE d.t JOIN u USING(k) SET t.k=1",
       "UPDATE t SET k=(SELECT MAX(a.k) FROM a JOIN b USING(k))",
       "DELETE FROM t WHERE EXISTS(SELECT 1 FROM a JOIN b USING(k))",
       "INSERT INTO e.t SELECT a.k FROM d.a JOIN d.b USING(k)",
       "INSERT INTO t SELECT a.k FROM a JOIN d.b USING(k)"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'JOI.007','JOI.008'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            if sql=="UPDATE d.t JOIN u USING(k) SET t.k=1":
                assert any(entry['reason']=='JOI.008' and entry['finding']['code']=='JOI.007'
                           for entry in item['suppressedFindings']),item
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert 'JOIN' in text.upper() and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} JOI.007/008 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))

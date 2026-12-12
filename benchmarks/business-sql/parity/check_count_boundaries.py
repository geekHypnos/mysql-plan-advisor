"""Check two threshold callbacks at equality, overflow and excluded statement roots."""
import argparse,json,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

WORDS=' '.join(['distinct']*6)
CASES=["SELECT 1 FROM a,b,c,d,e WHERE EXISTS(SELECT 1)",
       "SELECT 1 FROM a,b,c,d WHERE EXISTS(SELECT 1)",
       "SELECT 1 FROM a,b,c,d,dual WHERE EXISTS(SELECT 1)",
       "SELECT 1 FROM a,b,c,d,e,db.a","SELECT 1 FROM a,b,c,d,e,A",
       "SELECT 1 FROM a,b,c,d,e,f UNION SELECT 1",
       "INSERT INTO dst SELECT 1 FROM a,b,c,d,e WHERE EXISTS(SELECT 1)",
       "SELECT '"+WORDS+"'","SELECT 'distinct distinct distinct distinct distinct'",
       "SELECT 1 /* "+WORDS+" */", "SELECT '"+WORDS+"' UNION ALL SELECT 1",
       "SELECT 'distinctX _distinct indistinct distinct_ distinct distinct'",
       "UPDATE t SET k='"+WORDS+"'","SELECT '界"+WORDS+"界'", "(SELECT '"+WORDS+"')"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        for limit,cases in [(None,CASES),(0,["SELECT 1","SELECT 'distinct'","SELECT 1 FROM dual","UPDATE t SET k=1"]),
                            (1,["SELECT 'distinct'", "SELECT 'distinct DISTINCT'", "SELECT 1 FROM t","SELECT 1 FROM t,u"])]:
            options=[];flags=[]
            if limit is not None:
                settings=dict.fromkeys(['max-join-table-count','max-distinct-count'],limit)
                path=Path(tmp)/'limits.json';path.write_text(json.dumps(settings))
                options=['--soar-config',str(path)];flags=[f'-{k}={v}' for k,v in settings.items()]
            items=run_workload(list(enumerate(cases)),cases,tmp,java,jar.resolve(),'--soar-rule-policy',*options)
            for sql,item in zip(cases,items,strict=True):
                raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json',*flags,'-query',sql],cwd=tmp,text=True)
                ids={'JOI.005','DIS.001'}
                expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
                hits=[f for f in item['findings'] if f['code'] in ids]
                assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
                for f in hits:
                    sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                    if f['code']=='DIS.001':assert text.lower()=='distinct',(sql,text)
                    assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)+8} JOI.005/DIS.001 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))

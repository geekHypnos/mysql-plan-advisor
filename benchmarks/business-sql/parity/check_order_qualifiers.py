"""Check statement-wide column qualifier and sort-direction callbacks."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT k FROM t ORDER BY k DESC,id","SELECT k FROM t ORDER BY k,id ASC",
       "SELECT k FROM t WHERE EXISTS (SELECT 1 FROM u ORDER BY id DESC) ORDER BY k ASC",
       "SELECT k FROM t WHERE EXISTS (SELECT 1 FROM u ORDER BY id DESC) ORDER BY k DESC",
       "SELECT a.k FROM a GROUP BY a.k ORDER BY k","SELECT a.k FROM a GROUP BY a.k ORDER BY a.id",
       "SELECT k FROM t GROUP BY k ORDER BY id","SELECT k FROM t GROUP BY a.k,b.k",
       "SELECT k FROM t ORDER BY d1.t.k,d2.t.id","SELECT k FROM t ORDER BY T.k,t.id",
       "SELECT k FROM t ORDER BY COALESCE(a.k,b.k),t.id","SELECT k FROM t ORDER BY (a.k),b.k",
       "SELECT k FROM t ORDER BY 'word',t.k","SELECT k FROM t ORDER BY \"word\",t.k",
       "SELECT k FROM t GROUP BY (a.k) ORDER BY b.k",
       "SELECT k FROM t WHERE EXISTS (SELECT k FROM u GROUP BY u.k) ORDER BY t.k",
       "UPDATE t SET k=1 ORDER BY t.k DESC,id","DELETE FROM t ORDER BY k DESC,id LIMIT 1",
       "INSERT INTO dst(k) SELECT k FROM u ORDER BY u.k DESC,id",
       "SELECT GROUP_CONCAT(k ORDER BY t.k DESC,id) FROM t",
       "SELECT k FROM t UNION ALL SELECT k FROM u ORDER BY t.k DESC,id",
       "(SELECT k FROM t ORDER BY t.k DESC,id LIMIT 2) UNION SELECT k FROM u",
       "CREATE VIEW v AS SELECT k FROM t ORDER BY t.k DESC,id",
       "SELECT k FROM t GROUP BY t.k,t.id","SELECT k FROM t GROUP BY t.k,id",
       "SELECT k FROM t GROUP BY `t`.k ORDER BY t.id",
       "SELECT k FROM t ORDER BY k DESC,k ASC,k DESC"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'CLA.006','CLA.007'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                spans=[(loc['span']['start'],loc['span']['end']) for loc in f['locations']]
                assert len(set(spans))==len(spans)==2,(sql,spans)
                for a,b in spans:
                    assert 0<=a<b<=len(sql) and sql[a:b].strip(),(sql,spans)
                if 'SELECT 1 FROM u ORDER BY id DESC) ORDER BY k ASC' in sql:
                    assert {sql[a:b] for a,b in spans}=={'id','k'},(sql,spans)
    print(f'{len(CASES)} CLA.006/007 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))

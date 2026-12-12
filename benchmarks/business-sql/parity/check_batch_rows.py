"""Compare fixed INSERT/REPLACE input-row thresholds, not affected-row counts."""
import argparse,json,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    cases=[(verb+" INTO t"+source,count) for verb in ('INSERT','REPLACE') for source,count in [
        (' SET a=1,b=2',1),('(a,b) VALUES(1,2)',1),('(a,b) VALUES(1,2),(3,4)',2),('(a) SELECT a FROM u',None)]]
    sqls=[q for q,_ in cases]
    for limit in (0,1,2):
        with tempfile.TemporaryDirectory() as tmp:
            config=Path(tmp)/'policy.json';config.write_text(json.dumps({'max-value-count':limit}))
            items=run_workload(list(enumerate(sqls)),sqls,tmp,java,jar.resolve(),'--soar-rule-policy','--soar-config',str(config))
            for (sql,count),item in zip(cases,items,strict=True):
                raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json',
                                             f'-max-value-count={limit}','-query',sql],cwd=tmp,text=True)
                levels=[r['level'] for r in observe(raw)[0]['rules'] if r['id']=='ARG.012']
                hits=[f for f in item['findings'] if f['code']=='ARG.012']
                assert [f['severity'] for f in hits]==levels,(sql,limit,hits,levels)
                assert bool(levels)==(count is not None and count>limit)
                for f in hits:
                    e,=[v for v in f['locations'] if v['metric']=='input_row_count']
                    assert e['value']==count and e['unit']=='rows'
                    assert sql[e['span']['start']:e['span']['end']]=='t'
    print('24 fixed/workload ARG.012 threshold checks passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))

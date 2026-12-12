"""Replay pinned literal fixtures and explicit default-threshold controls via the packaged CLI."""
import argparse, csv, hashlib, sys, tarfile, tempfile
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from replay_workload_types import COMMIT, SHA256, extract, run_workload

def main():
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('jar',type=Path);p.add_argument('--java',default='java');a=p.parse_args()
    with tarfile.open(a.archive) as t:
        source=t.extractfile(f'soar-{COMMIT}/advisor/heuristic_test.go').read()
    if hashlib.sha256(source).hexdigest()!=SHA256: raise ValueError('fixture hash')
    cases=extract(source.decode())[0]
    rows=[(c.function,c.line,c.want,'default' if not c.config else f'{c.config[0]}={c.config[1]}',c.sql) for c in cases]
    def names(n):return ','.join(f'c{i}' for i in range(n))
    for code,threshold,query in [
        ('ARG.005',10,lambda n:'SELECT c FROM t WHERE c IN ('+','.join(map(str,range(n)))+')'),
        ('ARG.012',100,lambda n:'INSERT INTO t(c) VALUES '+','.join(['(1)']*n)),
        ('COL.006',40,lambda n:'CREATE TABLE t('+','.join(f'c{i} INT' for i in range(n))+')'),
        ('KEY.005',10,lambda n:'CREATE TABLE t(c INT,'+','.join(f'KEY idx_{i}(c)' for i in range(n))+')'),
        ('KEY.006',5,lambda n:'CREATE TABLE t('+','.join(f'c{i} INT' for i in range(n))+',KEY idx_c('+names(n)+'))'),
        ('SUB.004',5,lambda n:'SELECT c FROM t'+(' WHERE c IN (SELECT c FROM t'*(n-1))+')'*(n-1)),
        ('FUN.001',0,lambda n:'SELECT c FROM t WHERE '+('ABS(c)' if n else 'c')+' = 1')]:
        for n in (threshold,threshold+1):rows.append(('control:'+code,n,code if n>threshold else 'OK','default',query(n)))
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload([(r[0],r[-1]) for r in rows],['fixture']*len(rows),tmp,a.java,a.jar.resolve())
    out=Path(__file__).resolve().parent
    for target,slice_ in [('workload-default.csv',slice(len(cases))),('workload-controls.csv',slice(len(cases),None))]:
        with (out/target).open('w') as f:
            w=csv.writer(f,lineterminator='\n');w.writerow('callback line expected upstream_config located_workload_codes'.split())
            for (cb,line,want,cfg,sql),it in zip(rows[slice_],items[slice_],strict=True):
                found={x['code'] for x in it['findings'] for l in x['locations'] if l.get('source')=='example.query' and l.get('span') and 0<=l['span']['start']<l['span']['end']<=len(sql.encode('utf-16le'))//2}
                w.writerow((cb,line,want,cfg,'|'.join(sorted(found))))
if __name__=='__main__':main()

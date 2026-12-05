"""Verify pinned grammar coverage independently of the existing SDK fixtures."""
import argparse
import csv
import hashlib
import json
import re
import subprocess
import tarfile
import tempfile
from pathlib import Path
from replay_soar import COMMIT, HERE

TIDB = 'vendor/github.com/pingcap/parser/parser.y'
VITESS = 'vendor/vitess.io/vitess/go/vt/sqlparser/sql.y'

def report(archive, soar, java, jar):
    if hashlib.sha256(archive.read_bytes()).hexdigest() != '6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6':
        raise ValueError("wrong upstream source")
    with tarfile.open(archive) as t:
        src={p:t.extractfile(f'soar-{COMMIT}/{p}').read().decode() for p in (TIDB,VITESS)}
    st=src[TIDB].split('\nStatement:\n',1)[1].split('\nTraceableStmt:',1)[0]
    expected=set(re.findall(r'^\|?\s*(\w+Stmt|SubSelect)\s*$',st,re.M))-{'EmptyStmt'}
    rows=[r.split('\t') for r in (HERE/'statement-grammar-probes.tsv').read_text().splitlines() if not r.startswith('#')]
    if expected!={r for r,_ in rows if not r.startswith('vitess:')} or len(rows)!=len(dict(rows)):
        raise ValueError('unreconciled top-level grammar alternatives')
    sdk=subprocess.run([java,'-cp',str(jar),str(HERE/'StaticReplay.java')],input=''.join(
        json.dumps({'sql':q,'limits':{}})+'\n' for _,q in rows),capture_output=True,text=True,check=True,timeout=120)
    with tempfile.TemporaryDirectory() as cwd:
        for (kind,q),s in zip(rows,sdk.stdout.splitlines(),strict=True):
            path,key=(VITESS,kind.split(':')[1]) if kind.startswith('vitess:') else (TIDB,kind)
            ln=src[path][:src[path].index('\n'+key+':')].count('\n')+2
            def run(*options):
                cmd=[soar,'-online-dsn=','-test-dsn=','-report-type=json',*options,'-query',q]
                resp=subprocess.run(cmd,cwd=cwd,capture_output=True,text=True,timeout=15,check=True)
                return sorted(next(iter(json.loads(resp.stdout).values())))
            codes=run()
            actual={code for code in codes if code!='OK' and not code.startswith('ERR.')}
            # Isolate the cross-statement fingerprint policy. Record this separately:
            # a configurable byte-limit hit is not statement-specific semantic review.
            length='CLA.012' in run('-spaghetti-query-length=1')
            local=json.loads(s); hits=sorted(actual.intersection(local.get('codes',[])))
            yield (kind,f'{path}:{ln}',q,'|'.join(codes),length,local['entry'],'|'.join(hits),
                   'SDK_ONLY' if hits else 'MISSING' if actual else 'GENERIC_ONLY' if length else 'UNRESOLVED')

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('--soar',required=True,type=lambda s:str(Path(s).resolve()))
    p.add_argument('--java',default='java');p.add_argument('--jar',required=True,type=Path);p.add_argument('--output',required=True,type=Path)
    a=p.parse_args();rows=list(report(a.archive,a.soar,a.java,a.jar))
    with a.output.open('w',newline='') as out:
        w=csv.writer(out,lineterminator='\n')
        w.writerow('production grammar_evidence sample upstream_default_codes upstream_length_policy sdk_route sdk_matching_codes baseline_on_sample'.split())
        w.writerows(rows)

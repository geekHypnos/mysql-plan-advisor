"""Check every syntax alternative of the five fixed-token/control families, not just one per type."""
import argparse
import csv
import json
import subprocess
import tempfile
from pathlib import Path
from replay_workload_types import HERE,run_workload

def capture(soar,java,jar):
    samples=[s.split('\t') for s in (HERE/'terminal-statement-controls.tsv').read_text().splitlines() if not s.startswith('#')]
    with tempfile.TemporaryDirectory() as d:
        base=[soar,'-online-dsn=','-test-dsn=']
        def output(query,*flags):
            return subprocess.run([*base,*flags,'-query',query],cwd=d,capture_output=True,text=True,check=True,timeout=15).stdout.strip()
        def upstream(sql,*flags):
            obj=json.loads(output(sql,'-report-type=json',*flags))
            if len(obj)!=1:raise ValueError(sql)
            return sorted(next(iter(obj.values())))
        fps=[output(q,'-report-type=fingerprint') for _,q in samples]
        default=run_workload(samples,fps,d,java,jar)
        low=run_workload(samples,fps,d,java,jar,'--max-fingerprint-bytes','1')
        for (family,q),a,b in zip(samples,default,low,strict=True):
            u,v=upstream(q),upstream(q,'-spaghetti-query-length=1')
            def policy(item):
                return any(f['code']=='CLA.012' and any(p['source']=='fingerprint' and p['metric']=='fingerprintBytes'
                           for p in f['locations']) for f in item['findings'])
            if {a['diagnosis']['reasonCode'],b['diagnosis']['reasonCode']}!={'CONTROL_POLICY_CHECKED'}:
                raise ValueError(('incomplete explicit audit',q))
            if set(u)-{'ERR.000','OK'} or set(v)-{'ERR.000','CLA.012'} or 'CLA.012' not in v or policy(a) or not policy(b):
                raise ValueError(('new upstream finding or missing local policy',q,u,v))
            yield family,q,'|'.join(u),'|'.join(v),a['diagnosis']['reasonCode'],b['diagnosis']['reasonCode']

if __name__=='__main__':
    p=argparse.ArgumentParser()
    for k in ('soar','java','jar','output'):p.add_argument('--'+k,type=lambda s:Path(s).resolve(),required=True)
    a=p.parse_args()
    data=list(capture(a.soar,a.java,a.jar))
    with a.output.open('w',newline='') as f:
        w=csv.writer(f,lineterminator='\n');w.writerow(['family','sample','upstream_default','upstream_strict','workload_default','workload_strict']);w.writerows(data)

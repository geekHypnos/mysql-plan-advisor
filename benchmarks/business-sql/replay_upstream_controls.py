"""Record actual upstream CLI positive AND control; CLI and SDK rules need not share dispatch."""
import argparse
import csv
import json
import subprocess
import tempfile
from pathlib import Path
from replay_soar import HERE

def replay(binary, contract):
    with tempfile.TemporaryDirectory() as tmp:
        for case in contract:
            code=case['code']
            expected='KEY.002' if code.startswith('CHECK_') else code
            def observe(query, low=False):
                cmd=[binary,'-online-dsn=','-test-dsn=','-report-type=json']
                if low: cmd+=['-spaghetti-query-length=1']
                proc=subprocess.run(cmd+['-query',query],cwd=tmp,capture_output=True,text=True,check=True,timeout=15)
                obj=json.loads(proc.stdout)
                if len(obj)!=1: raise ValueError(case['id']+': ambiguous response')
                return sorted(next(iter(obj.values())))
            pos=observe(case['sql'],code=='CLA.012')
            neg=observe(case['control'])
            yield (case['id'],expected,'|'.join(pos),'|'.join(neg),
                   'PAIR_CONFIRMED' if expected in pos and expected not in neg else 'CHECK_DISPATCH_OR_CONTROL')

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--soar',required=True,type=lambda s:str(Path(s).resolve()))
    p.add_argument('--output',required=True,type=Path)
    args=p.parse_args()
    contract=json.loads((HERE.parent.parent/'src/test/resources/workload/statement-contract.json').read_text())
    rows=list(replay(args.soar,contract))
    with args.output.open('w',newline='') as f:
        w=csv.writer(f,lineterminator='\n')
        w.writerow(['probe_id','upstream_expected','positive_codes','control_codes','upstream_cli_evidence'])
        w.writerows(rows)

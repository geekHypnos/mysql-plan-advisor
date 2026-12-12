"""P17: exercise actual workload DDL settings separately from fixed CLI threshold comparisons."""
import json,tempfile
from pathlib import Path
from oracle import run_workload
REFERENCE=Path(__file__).with_name('ddl-policy-controls.json')

def replay(jar,java):
    spec=json.loads(REFERENCE.read_text());cases=spec['cases']
    with tempfile.TemporaryDirectory() as d:
        path=Path(d)/'options.json'
        for i,mode in [(2,None),(3,'custom'),(4,'empty'),(2,None)]:
            flags=[]
            if mode:
                path.write_text(json.dumps(spec[mode]));flags=['--soar-config',str(path)]
            rows=run_workload([('ddl',c[0]) for c in cases],['fixture']*len(cases),d,java,Path(jar).resolve(),*flags)
            for c,row in zip(cases,rows,strict=True):
                hit=c[1] in [f['code'] for f in row['findings']]
                if hit!=c[i]:raise ValueError((mode,c[0],c[1],hit))
    return dict(ddlPolicyChecks=4*len(cases),liveMysql=False)

"""P09: compare fixed parser-only findings with the public packaged offline report."""
import json,tempfile
from pathlib import Path
from oracle import COMMIT,run_workload
REFERENCE=Path(__file__).resolve().parents[1]/'dialect-controls.json'

def replay(jar,java):
    archive=json.loads(REFERENCE.read_text())
    if archive['commit']!=COMMIT:raise ValueError('wrong fixed parser')
    cases=[c for c in archive['controls'] if 'ERR.000' in c['checked']]
    if not cases or not any('ERR.000' in c['fixed'] for c in cases):raise ValueError('missing dialect controls')
    with tempfile.TemporaryDirectory() as d:
        def run(inputs,*extra):
            return run_workload([('parser',q) for q in inputs],['fixture']*len(inputs),d,java,Path(jar).resolve(),'--soar-rule-policy',*extra)
        for c,item in zip(cases,run([c['input'] for c in cases]),strict=True):
            hits=[h for h in item['findings'] if h['code']=='ERR.000']
            if bool(hits)!=('ERR.000' in c['fixed']):raise ValueError(c)
            for h in hits:
                span=h['locations'][0]['span']
                if not (0<=span['start']<span['end']<=len(c['input'])) or h['observedServerError'] is not False or h['severity']!='L8':
                    raise ValueError(h)
        q="SELECT SQL_CALC_FOUND_ROWS a INTO @v FROM t"
        active,=run([q]);ignored,=run([q],'--soar-ignore-rules','KWR.001')
        if not any(s.get('reason')=='KWR.001' and s['finding']['code']=='ERR.000' for s in active['suppressedFindings']):raise ValueError(active)
        if 'ERR.000' not in [h['code'] for h in ignored['findings']]:raise ValueError(ignored)
    return dict(archivedInputs=len(cases),localConflictControls=2,liveMysql=False)

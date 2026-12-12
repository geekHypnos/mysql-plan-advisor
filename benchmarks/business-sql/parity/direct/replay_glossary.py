"""Check the fixed EXP.000 term set, highlight marks and source rows on the packaged SDK."""
import json
from pathlib import Path
import subprocess

REFERENCE=Path(__file__).with_name('glossary-terms.json')


def replay(jar,java):
    fixed=json.loads(REFERENCE.read_text())
    plan=json.loads(subprocess.check_output([java,'-cp',str(jar),str(REFERENCE.with_name('GlossaryReplay.java')),str(REFERENCE)],timeout=30))
    paths={}
    def key(term):return term['Field'],term['Name'],term['Highlight']
    for i,(r,terms) in enumerate(zip(fixed['rows'],fixed['perRow'],strict=True)):
        if plan['rows'][i]['extra']!=r['Extra']:raise ValueError('lost raw Extra cell')
        for t in terms:paths.setdefault(key(t),[]).append(f'rows[{i}]')
    expected=[key(t) for t in fixed['combined']]
    local=[(t['field'],t['term'],t['highlighted']) for t in plan['explanations']]
    if local!=expected:raise ValueError(('term/highlight/order mismatch',[(a,b) for a,b in zip(local,expected) if a!=b][:6]))
    if any(t['paths']!=paths[k] or not t['meaning'].strip() for k,t in zip(local,plan['explanations'],strict=True)):
        raise ValueError('missing source or explanation')
    if any(f['code'] not in {'SELECT_TYPE','ACCESS_TYPE'} for f in plan['findings']):
        raise ValueError('formatting produced an unsupported warning')
    return dict(rows=len(fixed['rows']),terms=len(local),executed=False)

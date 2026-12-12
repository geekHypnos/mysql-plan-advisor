"""Replay P01–05 on one packaged SDK. Paths must identify the original plan row, not just the table name."""
import json
import subprocess
from collections import Counter
from pathlib import Path
from .screen_cases import inputs

REFERENCE=Path(__file__).with_name('explain-screen.json')
CODES={'SelectType':'SELECT_TYPE','Scalability':'ACCESS_TYPE','Ref':'NO_REF','Rows':'ESTIMATED_ROWS','Filtered':'HIGH_FILTERED'}


def replay(jar,java):
    fixtures=json.loads(REFERENCE.read_text())
    if [r['input'] for r in fixtures]!=inputs():raise ValueError('changed plan corpus')
    output=subprocess.check_output([java,'-cp',str(jar),str(REFERENCE.with_name('ScreenReplay.java')),str(REFERENCE)],text=True,timeout=60)
    for fixture,line in zip(fixtures,output.splitlines(),strict=True):
        case=fixture['input']; paths={}; observed=Counter()
        if 'Rows' in case:
            paths={f'rows[{i}]':r['TableName'] for i,r in enumerate(case['Rows'])}
        else:
            qb=case['Plan']['query_block']
            if 'table' in qb:paths={'root/table':qb['table']['table_name']}
            else:paths={f'root/nested_loop[{i}]/table':r['table']['table_name'] for i,r in enumerate(qb['nested_loop'])}
        traditional='Rows' in case
        sources={r['TableName']:r for r in case['Rows']} if traditional else {
            r['table']['table_name']:r['table'] for r in case['Plan']['query_block'].get('nested_loop',[case['Plan']['query_block']])}
        for f in json.loads(line):
            e,=f['evidence'];name=paths[e['path']];code=f['code'];observed[name,code]+=1
            fields={'SELECT_TYPE':('select_type','SelectType'),'ACCESS_TYPE':('type','AccessType'),
                    'ESTIMATED_ROWS':('rows','Rows'),'HIGH_FILTERED':('filtered','Filtered'),'NO_REF':('ref','Ref')}
            metric,key=fields[code]
            if not traditional:
                metric={'type':'access_type','rows':'rows_examined_per_scan','ref':'table_name'}.get(metric,metric)
                key=metric
            value=sources[name][key]
            if traditional and code=='NO_REF':value='NULL' if not value else value[0]
            if code=='HIGH_FILTERED':value=float(value)
            if e['metric']!=metric or e['value']!=value:raise ValueError((case,e,metric,value))
        expected=Counter((table,CODES[term.split(':',1)[0]]) for table,terms in fixture['upstream'].items() for term in terms)
        if expected!=observed:raise ValueError((case,expected,observed))
    return dict(traditional=sum('Rows' in r['input'] for r in fixtures),json=sum('Plan' in r['input'] for r in fixtures),executed=False)

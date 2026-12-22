"""Validate local two-schema reports. Emit only fixed labels and numeric evidence."""
import json
from statistics import median
from uuid import UUID
from collect_index_v06 import (ROOT, VERSIONS, check, load, digest, number, edge_run,
                               decision, UNKNOWN, GAIN, LOSS, NONE)

ROWS = dict(date=50, group2=1, multiple=50, noRewrite=50, unselected=1, wide=1,
            distribution=50, counters=50)
NEG = dict(mismatch='SOURCE_RESULT_MISMATCH', unsafe='TARGET_NOT_READ_ONLY',
           covered='EXISTING_PREFIX_COVERS')
STEPS = ('connection','metadata','planning','selection','measurement','cleanup')


def derive(layout, orders):
    edges = {}
    unknown = []
    for edge in (['AC'] if layout == 'AC' else ['AB','AC','BD','CD','AD']):
        runs, states = [], set()
        for order in orders:
            reason = next((sample['reasonCode'] for slot in edge for sample in order[slot]['rounds']
                           if sample.get('reasonCode')), None)
            row = dict(reasonCode=reason) if reason else edge_run(edge, order)
            row['selectedNewKey'] = order[edge[1]]['selectedNewKey']
            runs.append(row)
            code = row['reasonCode']
            states.add(UNKNOWN if reason else code if code in (GAIN, LOSS, 'KEY_NOT_SELECTED') else NONE)
        status = next(iter(states)) if len(states)==1 else UNKNOWN
        if status == UNKNOWN:
            unknown.append(edge)
        edges[edge] = dict(status=status, runs=runs)
        if len(states)>1:
            edges[edge]['reasonCode'] = 'MISSING_EVIDENCE' if UNKNOWN in states else 'ORDER_CONFLICT'
    if layout == 'AC':
        verdict = edges['AC']['status']
    elif all(edges[e]['status']==GAIN for e in ('AD','BD','CD')):
        verdict = 'COMBINED_GAIN'
    elif unknown:
        verdict = UNKNOWN
    else:
        verdict = decision(layout, orders)['readVerdict']
    return dict(edges=edges, uncertainEdges=unknown, readVerdict=verdict,
                evidenceCompleteness='PARTIAL' if unknown else 'COMPLETE')


def validate(name, case, commands):
    if name in NEG:
        check(case['reasonCodes']==[NEG[name]] and case['readVerdict']==UNKNOWN and
              case.get('resultEquality')!='MATCH' and not case.get('edges'), 'negative control')
        return dict(reason=NEG[name])
    orders = case['rounds']
    check(len(orders)==2 and len(commands)==4, 'orders or sessions')
    layout = 'ABCD' if 'B' in orders[0] else 'AC'
    check(name=='multiple' or (name in ('date','group2'))==(layout=='ABCD'), 'rewrite admission')
    check(case['dataCheck']=='RESULT_ONLY' and case['datasetEquality']=='UNVERIFIED' and
          case['resultEquality']=='MATCH' and case['comparability']=='OBSERVATION_ONLY' and
          case['writeCost']=='UNKNOWN' and case['checks']==dict(identity='MATCH',session='MATCH',
          indexDelta='EXPECTED',plans='STABLE'), 'checks')
    check(case['selectionExecutions']==0 and case['actualExecutions']==case['plannedExecutions']==18*len(layout)
          and case['executionLimit']==72 and case['timeoutSeconds']==120, 'budget')
    if name=='wide':
        check(all(c['WIDE_SAMPLE']==9 for c in commands), 'wide sample count')
    timing = {k+'Ms':number(case['timing'][k+'Ms']) for k in (*STEPS,'total','dataCheck')}
    check(sum(timing[k+'Ms'] for k in STEPS)<=timing['totalMs']<=120000 and
          timing['dataCheckMs']<=timing['measurementMs'],'time accounting')
    for i, order in enumerate(orders):
        check(set(order)==set(layout)|{'order'} and order['order']==('K0_K1','K1_K0')[i], 'order')
        for slot in layout:
            cell = order[slot]
            plan, = cell['plan']
            role = plan['indexRole']
            check(role in ('NEW','EXISTING','NONE') and cell['selectedNewKey'] is (role=='NEW')
                  and (slot in 'CD' and name!='unselected' or role!='NEW'), 'key role')
            check(all(plan[k]==orders[0][slot]['plan'][0][k] for k in ('access','path','indexRole')), 'plan drift')
            check(cell['resultRows']==ROWS[name] and len(cell['rounds'])==8, 'rows')
            if name=='counters':
                check(all(s.get('reasonCode')=='COUNTERS_PERMISSION_DENIED' and s.get('rowsExamined') is None
                          and s.get('serverMs') is None for s in cell['rounds']), 'counter control')
                continue
            for metric in ('rowsExamined','serverMs'):
                raw = [number(s[metric]) for s in cell['rounds']]
                check(all(not s.get('reasonCode') for s in cell['rounds']) and
                      (all(type(x) is int for x in raw) if metric=='rowsExamined' else min(raw)>0)
                      and median(raw)==cell[metric+'Median'], 'incomplete measurement or median')
    expected = derive(layout,orders)
    check(all(case[k]==v for k,v in expected.items()),'edge evidence or verdict')
    check(('INCOMPLETE_COUNTERS' in case['reasonCodes'])==(name=='counters'), 'missing counter status')
    return dict(layout=layout, verdict=expected['readVerdict'], timing=timing,
                observations=[{s:[o[s].get('rowsExaminedMedian'),o[s].get('serverMsMedian')] for s in layout}
                              for o in orders])


def collect(target):
    jar = digest(target/'mysql-plan-advisor-0.1-SNAPSHOT.jar')
    ids, servers = set(), {}
    for v in VERSIONS:
        folder=target/'dual-index-v061'/v
        doc=load(folder/'report.json')
        ids.add(UUID(doc['runId']))
        check(doc['jar']==jar and doc['version']==v and len(ids)==1,'run identity')
        check(set(doc['cases'])==set(doc['requests'])==set(ROWS)|set(NEG),'case identities')
        run, = folder.glob('run-*')
        servers[v]={}
        for key, case in doc['cases'].items():
            check(load(run/(key+'.json'))=={'dualCompare':case}, 'raw CLI evidence differs')
            servers[v][key]=validate(key,case,doc['requests'][key])
    return dict(jarSha256=jar,servers=servers)


if __name__=='__main__':
    print(json.dumps(collect(ROOT/'target'),indent=2,allow_nan=False))

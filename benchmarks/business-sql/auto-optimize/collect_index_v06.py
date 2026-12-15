"""Independently check a single local index-lab run. Never serialize the input tree."""
import argparse
import csv
import hashlib
import json
import math
import re
from decimal import Decimal
from functools import lru_cache
from pathlib import Path
from statistics import median
from uuid import UUID

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
VERSIONS = ('8.0.20', '8.0.44', '8.4.4')
TRACKS = ('DATE_INSERT', 'DATE_UPDATE', 'GROUP_INSERT', 'GROUP_UPDATE', 'CONTROL')
GAIN, LOSS, UNKNOWN = 'OBSERVED_READ_GAIN', 'READ_REGRESSION', 'INCONCLUSIVE'
NONE = 'NO_CLEAR_GAIN'
COUNTS = dict(zip([0, *range(201, 215)], [50,4447,3886,4447,3886,3826,3826,90,0,1000,51,4447,8408,1,1]))


def check(cond, reason):
    if not cond:
        raise ValueError(reason)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def unique(pairs):
    obj = dict(pairs)
    check(len(obj) == len(pairs), 'duplicate field')
    return obj


def load(path):
    return json.loads(path.read_bytes(), object_pairs_hook=unique)


def number(x, minimum=0):
    check(type(x) in (int, float) and math.isfinite(x) and x >= minimum, 'invalid observation')
    return x


def ids(rows, expected):
    out = {r['id']: r for r in rows}
    check(len(out) == len(rows) and set(out) == set(expected), 'case identities')
    return out


def edge_run(name, cells):
    a, b = (cells[k] for k in name)
    if any(c.get('resultRows') == 0 for c in (a,b)):
        return dict(reasonCode='EMPTY_OR_UNKNOWN_RESULT')
    base, after = a['serverMsMedian'], b['serverMsMedian']
    diff = after - base
    rows = b['rowsExaminedMedian'] - a['rowsExaminedMedian']
    out = dict(deltaMs=diff, deltaRows=rows)
    paired = name in ('AB','CD')
    if paired:
        out['wins'] = sum(y['serverMs'] < x['serverMs'] for x,y in zip(a['rounds'], b['rounds']))
    threshold = max(Decimal(1), Decimal(str(base))/10)
    significant = abs(Decimal(str(after))-Decimal(str(base))) >= threshold
    if diff > 0 and significant:
        code = LOSS
    elif name in ('AC','BD') and not b['selectedNewKey']:
        code = 'KEY_NOT_SELECTED'
    elif rows > 0:
        code = 'MORE_ROWS_EXAMINED'
    elif paired and out['wins'] < 6:
        code = 'TOO_FEW_PAIRED_WINS'
    elif significant:
        code = GAIN
    else:
        code = 'BELOW_TIME_THRESHOLD' if paired else NONE
    return dict(out, reasonCode=code)


def decision(layout, orders):
    if layout == 'A':
        return dict(readVerdict=UNKNOWN, reasonCode='EXISTING_PREFIX_COVERS')
    edges, status = {}, {}
    for name in (['AC'] if layout == 'AC' else ['AB','AC','BD','CD','AD']):
        runs = [edge_run(name, order) for order in orders]
        codes = {r['reasonCode'] for r in runs}
        states = {UNKNOWN if c == 'EMPTY_OR_UNKNOWN_RESULT' else c if c in
                  (GAIN, LOSS, 'KEY_NOT_SELECTED') else NONE for c in codes}
        status[name] = next(iter(states)) if len(states)==1 else UNKNOWN
        edges[name] = dict(runs=runs, status=status[name])
        if len(states)>1:
            edges[name]['reasonCode'] = 'ORDER_CONFLICT'
    won = {k for k,v in status.items() if v == GAIN}
    result = dict(edges=edges, readVerdict=UNKNOWN)
    if UNKNOWN in status.values():
        result['reasonCode'] = 'INCOMPLETE_OR_CONFLICT'
    elif {'AD','BD','CD'} <= won:
        result['readVerdict'] = 'COMBINED_GAIN'
    elif {'AB','AC'} <= won:
        result['reasonCode'] = 'MULTIPLE_OPTIONS'
    elif won & {'AB','AC'}:
        result['readVerdict'] = 'INDEX_ONLY' if 'AC' in won else 'REWRITE_ONLY'
    else:
        result['readVerdict'] = 'REGRESSION' if any(k[0]=='A' and v==LOSS for k,v in status.items()) else NONE
    return result


def flags(a,b,p,q):
    return int(b*10 <= a*9) + 2*int(q*5 >= p*6 and q-p >= 1)


def write_status(signals):
    return 'WRITE_REGRESSION' if signals[0] & signals[1] else 'MIXED' if any(signals) else 'NO_CLEAR_REGRESSION'


def definitions(keys, covered=False):
    values = {k.replace('.', '.idx_'): k.split('.')[1] for k in keys}
    if covered:
        values['covered.idx_ab'] = 'a_b'
    return values


def write_sample(x, track, state, group):
    check(x['state']==state and x['before']==group['hash'], 'write initial state')
    check(x['secondaryIndexes']==definitions(group['keys'] if state=='K1' else []), 'write key set')
    offset = {'DATE_INSERT':50000,'GROUP_INSERT':100000}.get(track,0)
    check((x['firstId'],x['lastId'])==(offset+1,offset+1100), 'primary keys')
    check((x['success'],x['failed'],x['warmup'],x['errorRate'])==(1000,0,100,0), 'write counts')
    ns = sorted(number(v,1) for v in x['latencyNs'])
    wall = number(x['elapsedNs'],1)
    check(len(ns)==1000 and ns[-1]<5e9 and sum(ns)<=wall<=120e9, 'write timing')
    result = dict(success=1000, failed=0, errorRate=0, elapsedNs=wall, singleWriterTps=1e12/wall)
    for pct in (50,95,99):
        result[f'p{pct}Ms'] = ns[pct*10-1]/1e6
    check(all(x[k]==v for k,v in result.items()), 'percentile or TPS')
    return dict(state=state, **result)


@lru_cache(maxsize=5)
def expected_digest(name):
    # Independent post-state oracle; streams synthetic rows in PK order.
    dates=name.startswith('DATE')
    size=50000 if dates else 100000
    insert=name.endswith('INSERT')
    sha=hashlib.sha256()
    for i in range(1,size+(1100 if insert else 0)+1):
        n=i-1
        changed=i>size or (not insert and i<=1100)
        if dates:
            date='2025-01-01' if changed else '2024-02-29' if not n%1000 else '2023-01-01'
            value=date+'T00:00'
        elif i>size:
            value='200000,0,1,0'
        else:
            tenant=200000 if changed and name=='GROUP_UPDATE' else 1 if n<90000 else n
            amount=500 if changed and name=='CONTROL' else n%100
            value=f'{tenant},{n%10},1,{amount}'
        sha.update(f'{i}:{value}\n'.encode('ascii'))
    return sha.hexdigest()


def write_track(t, name, groups):
    key = 0 if name.startswith('DATE') else 214
    check(t['track']==name and t['id']==key and len(t['runs'])==2, 'track identity')
    duration = number(t['durationNs'],1)
    check(duration <= 120e9, 'track timeout')
    signals, out, hashes = [], [], set()
    for i, pair in enumerate(t['runs']):
        states = pair['states']
        check(len(states)==2, 'state count')
        hashes.update(x['after'] for x in states)
        samples = [write_sample(x,name,state,groups[key]) for x,state in zip(states,['K0','K1'][::1-2*i])]
        a,b = samples[::1-2*i]
        old,new = a['singleWriterTps'],b['singleWriterTps']
        p,q = a['p95Ms'],b['p95Ms']
        deltas = dict(tpsLoss=(old-new)/old, p95Rise=(q-p)/p, p95DeltaMs=q-p)
        check(all(pair[k]==v for k,v in deltas.items()), 'write deltas')
        signals.append(flags(old,new,p,q))
        out.append(dict(states=samples, **deltas))
    check(len(hashes)==1 and next(iter(hashes))==expected_digest(name), 'write result digest')
    check(duration >= sum(s['elapsedNs'] for r in out for s in r['states']), 'track wall')
    status = write_status(signals)
    check(status==t['status'], 'write status')
    return dict(track=name,id=key,status=status,runs=out)


def build_group(g, fixture, keys):
    check(g['seed']==fixture['seed'] and g['keys']==keys and len(g['orders'])==len(g['space'])==2, 'group')
    hashes, build, space = set(), [], []
    for i,order in enumerate(g['orders']):
        check([x['state'] for x in order]==(['K0','K1'][::1-2*i] if keys else ['K0']), 'build order')
        values, times = {}, []
        for state in order:
            hashes.add(state['dataSha256'])
            expected = keys if state['state']=='K1' else []
            check(state['secondaryIndexes']==definitions(expected,fixture['fixture']=='covered'), 'physical indexes')
            check([b['definition'] for b in state['builds']]==expected, 'build count/order')
            times.extend(number(b['wallMs'],0.000001) for b in state['builds'])
            values[state['state']]=number(state['secondaryAllocatedBytes'])
        delta = dict(status='MEASURED',deltaBytes=values['K1']-values['K0']) if keys else dict(status='NO_NEW_KEY')
        check(delta==g['space'][i], 'space delta')
        build.append(times)
        space.append(dict(**values,**delta))
    check(len(hashes)==1 and re.fullmatch('[a-f0-9]{64}',next(iter(hashes))), 'clone integrity')
    return dict(hash=hashes.pop(),keys=keys,buildWallMs=build,space=space)


def read_cell(cell, slot, roles, case_id):
    check(cell['resultRows']==COUNTS[case_id], 'unexpected results')
    runs=cell['rounds']
    check(len(runs)==8 and all(r['reasonCode'] is None for r in runs), 'counter unavailable')
    check(cell.get('reasonCode')==('EMPTY_OR_UNKNOWN_RESULT' if not COUNTS[case_id] else None), 'failure reason')
    ms=median(number(r['serverMs'],1e-12) for r in runs)
    rows=median(number(r['rowsExamined']) for r in runs)
    check(max(r['serverMs'] for r in runs)<5000 and all(type(r['rowsExamined']) is int for r in runs), 'read timing')
    check(ms==cell['serverMsMedian'] and rows==cell['rowsExaminedMedian'], 'read median')
    plan, selected=[],False
    aliases={0:['orders'],213:['covered'],214:['o'],212:['x','y','p']}.get(case_id,['x','y'])
    check(sorted(n['alias'] for n in cell['plan'])==sorted(aliases), 'plan roles')
    for node in cell['plan']:
        path, access=node['path'], node['access']
        check(re.fullmatch(r'root/(?:grouping_operation/|nested_loop\[[012]\]/)?table',path)
              and access in ('ALL','index','ref','range','const','eq_ref'), 'plan node')
        check(node['schema']=='fixture' and node['queryBlock']==0, 'query block')
        index=node.get('index')
        physical={0:'orders',211:'covered',213:'covered',214:'g_scale'}.get(case_id,'tickets')
        if node['alias']=='p':
            physical='peers'
        key=next((k for k in roles if k.split('.')[0]==physical and 'idx_'+k.split('.')[1]==index),None)
        check(node.get('selectedDefinition')==key and (not key or
              (slot in 'CD' and node['physicalTable']==key.split('.')[0])), 'chosen key attribution')
        if case_id==213:
            check(index=='idx_ab','covered key')
        selected |= bool(key)
        plan.append(dict(path=path,access=access,role=aliases.index(node['alias']),
                         newKey=list(roles).index(key) if key else None,
                         estimatedRowsPerScan=number(node['estimatedRowsPerScan'])))
    check(selected is cell['selectedNewKey'], 'selected new key')
    return dict(resultRows=COUNTS[case_id],ms=ms,rows=rows,selectedNewKey=selected,plan=plan)


def read_case(case,fixture,roles,gid,writes):
    cid, layout=case['id'],fixture['expectedCells']
    check(case['group']==gid and case['roles']==roles and case['equalResults'] is True, 'wrong read group or unequal')
    check((case.get('indexScope')=='BUNDLE_ONLY')==(len(roles)>1), 'bundle scope')
    if layout!='ABCD':
        check('rewrite' not in case and case['missingBD' if layout=='AC' else 'missingBCD']==fixture['expectedReason'], 'missing cell')
    else:
        rule='DATE_EQ_TO_RANGE' if cid==0 else 'GROUP_KEYS_HAVING_PUSH'
        check(case['rewrite']!=case['sql'] and [e['rule'] for e in case['edits']]==[rule], 'rewrite')
    orders, hashes=[],set()
    check(len(case['orders'])==2,'read orders')
    for cells in case['orders']:
        expected=set(layout)
        for label in (['K0Order'] if layout=='A' else ['K0Order','K1Order']):
            expected.add(label)
            check(cells[label]==([list(range(2))[::1-2*(i%2)] for i in range(9)] if layout=='ABCD' else [[0]]*9),'round order')
        check(set(cells)==expected,'cell layout')
        hashes.update(cells[k]['resultSha256'] for k in layout)
        orders.append({k:read_cell(cells[k],k,roles,cid) for k in layout})
    check(len(hashes)==1 and re.fullmatch('[0-9a-f]{64}',next(iter(hashes))), 'result digest')
    result=decision(layout,case['orders'])
    check(result==case['decision'], 'read attribution')
    statuses={t['status'] for t in writes if t['id']==cid and t['track']!='CONTROL'}
    trade='WRITE_COST_UNKNOWN' if not statuses else 'MIXED' if 'MIXED' in statuses else 'NO_CLEAR_REGRESSION'
    if 'WRITE_REGRESSION' in statuses:
        trade='READ_GAIN_WITH_WRITE_COST' if result['readVerdict'] in ('INDEX_ONLY','COMBINED_GAIN') else 'WRITE_REGRESSION'
    check(case['tradeoff']==trade, 'tradeoff')
    return dict(id=cid,group=gid,layout=layout,missing=fixture['expectedReason'],orders=orders,
                readComparisons=result,tradeoff=trade)


def server(doc):
    check(doc['scope']=='SYNTHETIC_ONLY' and doc['productionTps']=='UNKNOWN'
          and doc['writeOverhead']=='SINGLE_WRITER_TMPFS' and doc['source']=='performance_schema.events_statements_history'
          and doc['rounds']==8 and doc['warmup']==1, 'scope')
    storage=doc['storage']
    check(storage['source']=='information_schema.tables.INDEX_LENGTH' and storage['medium']=='DISPOSABLE_TMPFS'
          and storage['statsExpiry']==0, 'space source')
    with (HERE/'index-v06.tsv').open() as stream:
        fixtures={int(r['id']):r for r in csv.DictReader(stream,delimiter='\t')}
    check(set(fixtures)==set(COUNTS), 'fixture ids')
    roles,groups={},{}
    for cid,f in fixtures.items():
        roles[cid]=dict(pair.split(':') for pair in f['expectedKeyParts'].split() if pair!='-')
        groups.setdefault(tuple(roles[cid]),cid)
    raw=ids(doc['groups'],groups.values())
    builds={i:build_group(raw[i],fixtures[i],list(keys)) for keys,i in groups.items()}
    check(len(doc['writes'])==5, 'incomplete tracks')
    writes=[write_track(t,name,builds) for t,name in zip(doc['writes'],TRACKS)]
    check(sum(t['durationNs'] for t in doc['writes'])<=doc['durationNs']<=1200e9, 'version timeout')
    control=writes[-1]['status']=='WRITE_REGRESSION'
    check(doc['controlRegression'] is control,'control')
    cases=ids(doc['cases'],fixtures)
    results=[read_case(cases[i],fixtures[i],roles[i],groups[tuple(roles[i])],writes) for i in fixtures]
    marginal=[e['status'] for c in results for k,e in c['readComparisons'].get('edges',{}).items() if k in ('AC','BD')]
    check(GAIN in marginal and set(marginal)&{NONE,'KEY_NOT_SELECTED'},'missing positive or negative control')
    return dict(cases=results, build=[dict(id=k,wallMs=g['buildWallMs'],space=g['space']) for k,g in builds.items()],
                writes=writes,control='ATTRIBUTION_UNCERTAIN' if control else 'NO_CONFIRMED_CONTROL_REGRESSION',
                storage={k:number(storage[k]) for k in ('pageBytes','syncBinlog','flushAtCommit')},
                formalReads=528,formalWrites=20000,warmupWrites=2000)


def collect(root):
    manifest=load(root/'manifest.json')
    uid=manifest['runId']
    check(str(UUID(uid))==uid and set(manifest['sha256'])==set(VERSIONS),'run manifest')
    jar=digest(root.parent/'mysql-plan-advisor-0.1-SNAPSHOT.jar')
    files=[HERE/'index-v06.tsv']+[ROOT/'src/test/java/advisor/mysql'/(n+'.java') for n in
          ('IndexExperimentIT','RecursiveCommonIndexIT','IndexLabFixture','IndexWriteCost','WorkloadIndexIT')]
    inputs={f.name:digest(f) for f in files}
    versions, revisions={},set()
    for v in VERSIONS:
        path=root/v/uid/'report.json'
        check(digest(path)==manifest['sha256'][v], 'report hash')
        doc=load(path)
        check(doc['runId']==uid and doc['version']==v and doc['jar']==jar and doc['inputs']==inputs, 'run identity')
        check(re.fullmatch('[0-9a-f]{40}',doc['revision']), 'revision')
        revisions.add(doc['revision'])
        versions[v]=server(doc)
    check(len(revisions)==1,'mixed sources')
    return dict(revision=revisions.pop(),jarSha256=jar,inputs=inputs,servers=versions,
                limitations=['SYNTHETIC_ONLY','TMPFS','SINGLE_WRITER','P99_OBSERVATION_ONLY'],
                businessSavings='UNKNOWN',productionThroughput='UNKNOWN')


def render(report):
    lines=['# v0.6.0 合成索引实验','', 'A 原文，B 仅改写，C 仅建键，D 联合。各格为服务器耗时中位数 ms / 实际检查行。两行对应正序、反序。仅限 tmpfs 单连接，不外推生产收益。']
    for v,d in report['servers'].items():
        lines+=['','## MySQL '+v,'','|ID|A|B|C|D|读结论|写成本|','|---|---|---|---|---|---|---|']
        for c in d['cases']:
            for o in c['orders']:
                cells=['%.3f / %g'%(o[k]['ms'],o[k]['rows']) if k in o else '—' for k in 'ABCD']
                lines.append('|'+'|'.join([str(c['id']),*cells,c['readComparisons']['readVerdict'],c['tradeoff']])+'|')
        lines+=['','208 为空集；213 已有覆盖不建键；201–212 没有准入改写。下表只列可测边，XY 代表 Y 减 X。','',
                '|ID|对照|结论|两轮原因及耗时变化（ms）|','|---|---|---|---|']
        for c in d['cases']:
            for key,edge in c['readComparisons'].get('edges',{}).items():
                reasons=' / '.join(r['reasonCode']+(' %+.3f'%r['deltaMs'] if 'deltaMs' in r else '') for r in edge['runs'])
                lines.append(f"|{c['id']}|{key}|{edge['status']}|{reasons}|")
        lines+=['',d['control'],'','|写轨迹|单连接 TPS K0→K1|P95 ms|P99 ms|判定|','|---|---|---|---|---|']
        for w in d['writes']:
            for i,r in enumerate(w['runs']):
                a,b=r['states'][::1-2*i]
                cells=['%.3f→%.3f'%(a[k],b[k]) for k in ('singleWriterTps','p95Ms','p99Ms')]
                lines.append('|'+'|'.join([w['track'],*cells,w['status']])+'|')
        lines+=['','|组|建键 ms（两轮）|二级索引分配变化 B|','|---|---|---|']
        for g in d['build']:
            times=' / '.join(', '.join('%.3f'%x for x in r) for r in g['wallMs'])
            sizes=' / '.join(str(r.get('deltaBytes','—')) for r in g['space'])
            lines.append(f"|{g['id']}|{times}|{sizes}|")
    return '\n'.join(lines)+'\n'


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--runs',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    summary=collect(args.runs)
    args.output.write_text(json.dumps(summary,indent=2,allow_nan=False)+'\n')
    args.output.with_suffix('.md').write_text(render(summary))

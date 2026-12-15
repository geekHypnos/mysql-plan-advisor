"""Verify all v05 packaged controls before exporting allowlisted synthetic measurements."""
import argparse
import csv
import hashlib
import json
import re
from decimal import Decimal
from pathlib import Path
from statistics import median
from collect import HERE, require, read, save, sha, verify
from collect_business import JAR, VERSIONS

OLD = '375d20f87da51321386e8025955750949607034885fa69f759c5777167782190'
CASES = HERE/'group-page-v05.tsv'
SCHEMA = HERE/'group-page-v05.sql'


def versions(found):
    require(set(found)==set(VERSIONS), 'versions')


def unique(ids):
    require(len(ids)==len(set(ids)), 'duplicate id')


def manifest(meta, version, jar):
    for key, value in dict(version=version, jar=jar, baseline=OLD, schema=sha(SCHEMA),
                           cases=sha(CASES), shadowRejected=True).items():
        require(meta.get(key)==value, key)


def sequence(items, count):
    require([i['checksum'] for i in items]==[f'{160+j:02X}' for j in range(count)], 'templates')


def pair(samples):
    require([s['id'] for s in samples]==['S1','S2'], 'sample pair')


def clean(doc):
    require(not re.search(r'jdbc:|/Users/|/Volumes/|/private/|_private|fixture-pass|password|candidateSql|sourceSql|SELECT o\.',json.dumps(doc),re.I),'private data')
    return doc


def metrics(opt):
    require(len(opt['candidates'])==1,'candidate count')
    b=opt['baseline']
    c=opt['candidates'][0]
    d=opt['decision']
    if not opt['resultRows']:
        require(d['reasonCode']=='EMPTY_RESULT' and d['status']=='NO_GAIN' and d['winner'] is None,'empty')
        # Verify raw counters and rotation even if an empty sample would win on timing.
        verify(dict(opt,decision=dict(status='NO_GAIN',winner=None)), suppress_empty=True)
    else:
        verify(opt)
    for side in (b,c):
        require(side['accessPlan'] and all(n['path'].startswith('root') and n['access'] for n in side['accessPlan']),'plan')
    pairs=list(zip(c['rounds'],b['rounds'],strict=True))
    wins=sum(a['serverMs']<z['serverMs'] for a,z in pairs)
    require(d['scores'][0]['wins']==wins,'wins')
    x,y=[median(Decimal(str(r['serverMs'])) for r in s['rounds']) for s in (b,c)]
    slower=sum(a['serverMs']>z['serverMs'] for a,z in pairs)
    return dict(status=d['status'], wins=wins, rows=opt['resultRows'],
                regression=slower>=6 and y-x>=1 and (y-x)*10>=x,
                examined=[s['rowsExaminedMedian'] for s in (b,c)],
                ms=[s['serverMsMedian'] for s in (b,c)],
                plans=[[(a['path'],a['access']) for a in s['accessPlan']] for s in (b,c)])


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def check(run, kind, cases, meta):
    def public(name):
        return clean(read(run/(name+'.json')))
    def items(name,count):
        rows=public(name)['items']
        sequence(rows,count)
        return rows
    for old in items(kind+'-old',len(cases))+items(kind+'-second-old',1):
        require(old['verification']['reasonCode']=='UNSUPPORTED_ONLINE_SHAPE','legacy admission')
    group_inputs=read(run/(kind+'-digest.json'))['classes']
    sequence(group_inputs,len(cases))
    require([c['example']['query'] for c in group_inputs]==[c['sourceSql'] for c in cases],'fixture inputs')
    batch=items(kind,len(cases))
    details=read(run/(kind+'-private.json'))['items']
    sequence(details,len(cases))
    output={}
    for test,item,raw in zip(cases,batch,details,strict=True):
        name=test['id']
        code=test['expectedCode']
        v=item['verification']
        opt=item['optimization']
        if code!='MEASURED':
            require(code in (v.get('detailCode'),v['reasonCode']) and not opt['candidates'] and 'order' not in opt,'skip')
            output[name]=dict(reason=code)
            continue
        expected=test['expectedBagOrOrder'].split(';') if test['expectedBagOrOrder'] else []
        if kind=='group2':
            expected.sort()
        require(meta['results'][name]==digest(';'.join(expected)),'ordered result')
        single=public(name)['optimization']
        private=read(run/(name+'-private.json'))['_private']
        require(raw['_private']['sourceSql']==test['sourceSql']==(run/(name+'.sql')).read_text(),'source')
        require(raw['_private']['candidateSql']==private['candidateSql'] and len(private['candidateSql'])==1,'generated SQL')
        require(single['candidates'][0]['edits']==opt['candidates'][0]['edits'],'edits')
        require(single['resultRows']==opt['resultRows']==len(expected),'rows')
        output[name]=dict(single=metrics(single), workload=metrics(opt))
    report=public(kind+'-replay')
    sequence(report['items'],1)
    group=report['items'][0]['replay']
    pair(group['samples'])
    private_samples=read(run/(kind+'-replay-private.json'))['items'][0]['replay']['samples']
    pair(private_samples)
    first=cases[0]['sourceSql']
    second=first.replace('=7','=8') if kind=='group2' else first.replace('1000,20','1020,20')
    require(read(run/(kind+'-second.json'))['classes'][0]['example']['query']==second,'legacy sample')
    profile=read(run/(kind+'-profile.json'))['samples']['A0']
    require(profile['sha256']==digest(first) and profile['secondSha256']==digest(second),'attestation')
    for sample,detail,sql in zip(group['samples'],private_samples,(first,second),strict=True):
        require(detail['_private']['sourceSql']==sql,'replay input')
        opt=sample['optimization']
        rule='GROUP_KEYS_HAVING_PUSH' if kind=='group2' else 'COMPOSITE_DEFERRED_PAGE'
        snippets=[sql.split('HAVING ')[1].split(' AND ')[0]] if kind=='group2' else [
            sql[sql.index('ORDER BY'):sql.index(' LIMIT')],sql[sql.index('LIMIT'):]]
        edits=opt['candidates'][0]['edits']
        require(all(e['rule']==rule for e in edits) and
                [sql[e['span']['start']:e['span']['end']] for e in edits]==snippets,'source spans')
        require(opt['comparison']==('TYPED_ORDERED_ROWS' if kind=='page2' else 'TYPED_UNORDERED_MULTISET'),'comparison')
    samples=[metrics(s['optimization']) for s in group['samples']]
    budget=report['replayBudget']
    require(budget['businessExecutions']==group['businessExecutions']==36 and budget['remainingExecutions']==144
            and budget['completedSamples']==budget['selectedSamples']==2,'budget')
    coverage=report['optimizationCoverage']
    require(coverage['importedTemplates']==len(cases) and coverage['stages']['measured']['templates']==1 and
            coverage['stages']['recommended']['templates']==0,'denominator')
    status='REGRESSION'  if any(s['regression'] for s in samples) else (
        'ALL_SAMPLED_GAIN' if all(s['status']=='RECOMMENDED' for s in samples) else 'NO_UNIFORM_GAIN')
    require(status==group['status'] and 'winner' not in group,'pair verdict')
    for user,count in [('denied',0),('nocounters',36)]:
        neg=public(kind+'-'+user)
        require(neg['items'][0]['replay']['status']=='INCONCLUSIVE' and
                neg['replayBudget']['businessExecutions']==count and not neg['replayBudget']['completedSamples'],'negative')
    return dict(cases=output, replay=dict(status=status,samples=samples,requests=budget['jdbcRequests']))


def collect(runs):
    versions(p.name for p in runs.iterdir() if p.is_dir())
    with CASES.open() as f:
        cases=list(csv.DictReader(f,delimiter='\t'))
    unique([c['id'] for c in cases])
    require(len(cases)==16 and all(c['origin']=='synthetic' and c['mechanism'] for c in cases),'manifest size')
    jar=sha(JAR)
    out={}
    gains={'group2':[], 'page2':[]}
    for version in VERSIONS:
        run,=(runs/version).glob('run-*')
        meta=read(run/'meta.json')
        manifest(meta,version,jar)
        out[version]={}
        for kind in gains:
            result=check(run,kind,[c for c in cases if c['shape']==kind],meta)
            out[version][kind]=result
            for name,p in result['cases'].items():
                if all(p.get(k,{}).get('status')=='RECOMMENDED' for k in ('single','workload')):
                    gains[kind].append([version,name])
    require(all(gains.values()),'no replicated gain')
    return dict(jar=jar, baseline=OLD, schema=sha(SCHEMA), cases=sha(CASES), synthetic=True,
                businessImpact='UNKNOWN', replicated=gains, versions=out)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--runs',required=True,type=Path)
    parser.add_argument('--output',required=True,type=Path)
    args=parser.parse_args()
    save(args.output,collect(args.runs))

"""Verify one packaged run. Export only synthetic metrics, never profiles, result rows, private plans or SQL."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
from statistics import median
from xml.etree import ElementTree

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
VERSIONS = ('8.0.20','8.0.44')
BASE = ('date','or','both','indexed','empty','bag','placeholder','overflow')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text())


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def save(path, data):
    text = json.dumps(data, ensure_ascii=False, indent=2)+'\n'
    require(not re.search(r'jdbc:|/Users/|/Volumes/|/private/|_private|fixture-pass|password|localhost|127\.0\.0\.1|candidateSql|sourceSql|SQL_TEXT',text,re.I),path)
    path.write_text(text)


def check_metrics(side):
    runs=side['rounds']
    require(len(runs)==8,'missing rounds')
    for name in ('serverMs','rowsExamined'):
        samples=[r[name] for r in runs]
        require(all(r['reasonCode'] is None and r['serverMs']>0 and r['rowsExamined']>=0 for r in runs),'counters')
        require(median(samples)==side[name+'Median'],name)


def verify(opt, *, suppress_empty=False):
    before=opt['baseline']
    check_metrics(before)
    require(opt['counterScope']=='STATEMENT' and opt['warmupRounds']==1,'scope')
    choices=opt['candidates']
    n=len(choices)
    require(1<=n<=3,'choice count')
    expected=[list(range(n+1))]
    for i in range(8):
        seq=[(i+j)%4 for j in range(4) if (i+j)%4<=n]
        expected.append(seq if i<4 else seq[::-1])
    require(expected==opt['order'],'rotation')
    eligible=[]
    base=before['serverMsMedian']
    for candidate in choices:
        require(candidate['admitted'] and candidate['equalResults'] and candidate['edits'],'admission')
        check_metrics(candidate)
        after=candidate['serverMsMedian']
        wins=sum(a['serverMs']<b['serverMs'] for a,b in zip(candidate['rounds'],before['rounds'],strict=True))
        if (not (suppress_empty and opt["resultRows"]==0) and wins>=6 and base-after>=1 and after<=base*.9 and
                candidate['rowsExaminedMedian']<=before['rowsExaminedMedian']):
            eligible.append((after,candidate['id']))
    eligible.sort()
    close=len(eligible)>1 and eligible[0][0]>.95*eligible[1][0]
    status='NO_GAIN' if not eligible else 'TIE' if close else 'RECOMMENDED'
    require(opt['decision']['status']==status,'wrong verdict')
    require(opt['decision']['winner']==(eligible[0][1] if status=='RECOMMENDED' else None),'wrong winner')
    return status


def index_cases(doc,version,build):
    require(doc['jar']==build and doc['version']==version and doc['writeOverhead']=='UNKNOWN','index lab identity')
    require([c['ordinal'] for c in doc['cases']]==[0,*range(201,214)],'incomplete index lab')
    for c in doc['cases']:
        for key in ('sql','rewrite'):
            if key in c:
                c[key+'Sha256']=hashlib.sha256(c.pop(key).encode()).hexdigest()
        b,a=c['originalKeys'],c['installed']
        require(c['equalResults'] and b['dataSha256']==a['dataSha256'],'snapshot identity')
        if c['ordinal']==213:
            require(b['secondaryIndexes']==a['secondaryIndexes'] and 'buildWallMs' not in a,'covered key')
        else:
            require(len(a['secondaryIndexes'])>len(b['secondaryIndexes']) and a['buildWallMs']>0,'index not installed')
        for side in (b,a):
            require(side['secondaryAllocatedBytes']>=0,'index size')
            for name in (['original','rewrite'] if c['ordinal']==0 else ['original']):
                check_metrics(side[name])
                require(side[name]['plan'],'plan')
    return doc['cases']


def check_alias_proposals(index,version,build):
    folder=ROOT/'target/catalog-boundaries'/version
    run=max(folder.glob('run-*'),key=lambda d:d.stat().st_mtime_ns)
    advice=read(run/'comparison.json')
    require(advice['jarSha256']==build and advice['mysql']==version,'catalog proposal identity')
    trials={c['ordinal']:c for c in index}
    require({r['ordinal'] for r in advice['aliasJoins']}==set(range(201,213)),'alias controls')
    for row in advice['aliasJoins']:
        entry=trials[row['ordinal']]
        require(hashlib.sha256(row['sql'].encode()).hexdigest()==entry['sqlSha256'],'alias sample drift')
        keys={(t['table'].split('.')[-1],tuple(a['columns'])) for t in row['catalogTables'] for a in t['actions']}
        existing=entry['originalKeys']['secondaryIndexes']
        observed={(name.split('.')[0],tuple(parts.split('_'))) for name,parts in
                  entry['installed']['secondaryIndexes'].items() if name not in existing}
        require(keys==observed,'physical key drift: '+str(row['ordinal']))


def collect_trials(version,build):
    root=ROOT/'target/auto-optimize'/version
    run=max(root.glob('run-*'),key=lambda f:f.stat().st_mtime_ns)
    meta=read(run/'meta.json')
    require(meta['version']==version and meta['jar']==build and meta['rows']==12000,'fixture identity')
    report=read(run/'report.json')
    require([i['checksum'] for i in report['items']]==[f'A{i}' for i in range(8)],'ranking')
    cases={key:item['optimization'] for key,item in zip(BASE,report['items'],strict=True)}
    require(len(cases['both']['candidates'])==3 and cases['both']['resultRows']==2,'three alternatives')
    require(cases['bag']['resultRows']==4 and cases['empty']['resultRows']==0,'multiplicity')
    cases['unknown']=read(run/'offline.json')['items'][0]['optimization']
    cases['unindexed']=read(run/'reader.json')['optimization']
    cases['counters']=read(run/'limited.json')['optimization']
    require(cases['counters']['candidates'][0]['equalResults'],'missing counter comparison')
    rejects={'indexed':'NO_MATCH','placeholder':'UNBOUND_PARAMETER','overflow':'RESULT_BUDGET_EXCEEDED',
             'unknown':'METADATA_REQUIRED','counters':'COUNTERS_PERMISSION_DENIED'}
    coverage={'rows':report['optimizationCoverage']}
    with (HERE/'extended.tsv').open() as f:
        for row in csv.DictReader(f,delimiter='\t'):
            shape,name=row['shape'],row['id']
            current=read(run/(shape+'.json'))
            coverage[shape]=current['optimizationCoverage']
            i=sum(k.startswith(shape+':') for k in cases)
            key=shape+':'+name
            cases[key]=current['items'][i]['optimization']
            if int(row['count'])<0:
                rejects[key]='SHAPE_PROOF_MISSING'
            else:
                require(cases[key]['resultRows']==int(row['count']),key)
    negative=read(run/'negative.json')
    require(negative['shadowRejected'] and negative['orderOnlyDifferenceDetected'] and negative['timeout']=='TIMEOUT','controls')
    require(negative['wrong']['optimization']['decision']['status']=='RESULT_MISMATCH','wrong SQL recommended')
    for name,code in rejects.items():
        decision=cases[name]['decision']
        require(decision['reasonCode']==code and not decision.get('winner'),name)
    verdicts={name:verify(opt) for name,opt in cases.items() if name not in rejects}
    require('NO_GAIN' in verdicts.values(),'missing no-gain control')
    return meta,coverage,cases,negative,verdicts


def collect(version,build,output):
    root=ROOT/'target/auto-optimize'/version
    meta,coverage,cases,negative,verdicts=collect_trials(version,build)
    index=index_cases(read(root/'index-experiment.json'),version,build)
    check_alias_proposals(index,version,build)
    path=output/(version+'-auto.json')
    save(path,dict(meta=meta,syntheticCoverage=coverage,cases=cases,negative=negative,indexExperiments=index))
    return dict(sha256=sha(path),dataSha256=meta['dataSha256'],decisions=verdicts,
                syntheticControls=len(cases),indexCases=len(index))


def source_hash(jar):
    # A working tree may include uncommitted files. Record source identity without any local path.
    files=[ROOT/'pom.xml',*sorted((ROOT/'src').rglob('*.java'))]
    digest=hashlib.sha256()
    for file in files:
        require(file.stat().st_mtime_ns<=jar.stat().st_mtime_ns,'source edited after packaging')
        digest.update((file.relative_to(ROOT).as_posix()+' '+sha(file)+'\n').encode())
    return digest.hexdigest()


def main(output):
    jar=ROOT/'target/mysql-plan-advisor-0.1-SNAPSHOT.jar'
    build=sha(jar)
    before,after=(read(HERE/name) for name in ('baseline.json','after.json'))
    require(after['jarSha256']==build and all(before[k]==after[k] for k in ('rows','digestSha256','source','seconds','sha256')),'public sample drift')
    require(after['optimizationCoverage']['reasons']=={'NO_SAMPLE':20,'NOT_SELECTED':9},'fingerprint eligibility')
    output.mkdir(parents=True,exist_ok=True)
    for suite in ('IndexExperimentIT','AutoOptimizeIT'):
        xml=ROOT/'target/failsafe-reports'/('TEST-advisor.mysql.'+suite+'.xml')
        stats=ElementTree.parse(xml).getroot()
        require(xml.stat().st_mtime>=jar.stat().st_mtime and stats.get('tests')=='2' and
                all(stats.get(k)=='0' for k in ('failures','errors','skipped')),suite)
    servers={v:collect(v,build,output) for v in VERSIONS}
    require(len({s['dataSha256'] for s in servers.values()})==1,'input mismatch')
    require(any('RECOMMENDED' in s['decisions'].values() for s in servers.values()),'no measured recommendation')
    inputs={n:sha(HERE/n) for n in ('schema.sql','controls.tsv','extended.tsv','baseline.json','after.json')}
    save(output/'auto-optimization.json',dict(jarSha256=build,sourceTreeSha256=source_hash(jar),servers=servers,fixtureHashes=inputs,
                                             syntheticOnly=True,weeklySavings=None))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output',type=Path)
    main(parser.parse_args().output)

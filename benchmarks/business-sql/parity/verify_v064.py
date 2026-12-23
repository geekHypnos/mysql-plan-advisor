"""Reconcile current fixture outputs with existing SOAR checks. Never publish the raw inputs."""
import json
import os
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory

from check_counter_evidence import check_race
from check_live_dispatch import check_plans, check_observations
from check_live_indexes import VERSIONS, audit as check_indexes, require
from check_live_rewrites import audit as check_rewrites
from check_subquery_previews import verify_recorded
from oracle_rewrites import REBUILD_NAME

PAIRS = ('ARG.003','CLA.016','COL.007','GRP.001')


def metadata_pairs(data):
    cases=data['cases']
    require(data['sampleExecutions']==0 and data['showCreateReads']>=len(cases),'dictionary access')
    expected={(key,positive) for key in PAIRS for positive in (True,False)}
    for row in cases:
        key=row['rule'],row['positive']
        require(type(key[1]) is bool and key in expected,'duplicate or unknown polarity')
        expected.remove(key)
        require(row['verification'] in ('METADATA_ONLY','INDEX_METADATA_ONLY'),'not metadata-only')
        spans=row.get('spans',[])
        require(bool(spans)==key[1] and bool(row.get('level'))==key[1] and
                all(0<=begin<end for begin,end in spans),key)
    require(not expected,'missing polarity')


def read_run(root,suite,version,build,name='evidence.json'):
    runs=list((root/suite/version).glob('run-*'))
    require(len(runs)==1,(suite,version,'missing or mixed runs'))
    folder=runs[0]
    doc=json.loads((folder/name).read_text())
    require((doc['mysql'],doc['jarSha256'])==(version,build),(suite,version,'identity'))
    return folder,doc


def server(root,folder,version,build):
    def write(name,doc):
        (folder/f'{version}-{name}.json').write_text(json.dumps(doc))
    def load(path):
        return json.loads(path.read_text())
    for suite in ('catalog-boundaries','fixed-soar-virtual','recursive-index','index-budget',
                  'unique-sampling','preview-dml','fixed-true','select-effects','metadata-rewrite'):
        name='comparison.json' if suite in ('catalog-boundaries','fixed-soar-virtual','recursive-index') else 'evidence.json'
        run,doc=read_run(root,suite,version,build,name)
        if suite=='index-budget':
            require(doc.get('configuredSampling'),'missing sampling controls')
        if suite=='unique-sampling':
            require(doc.get('fixedRowBudget'),'missing budget controls')
        if suite=='catalog-boundaries':
            require(len(doc['indexEffects'])==25 and len(doc['aliasJoins'])==12,'missing physical checks')
        write('metadata-rewrites' if suite=='metadata-rewrite' else suite,doc)
        if suite=='fixed-soar-virtual':
            errors=load(run/'build-errors.json')
    for key in ('catalog','merge'):
        _,doc=read_run(root,'soar-parity',version,build,key+'-evidence.json')
        write('mergealter' if key=='merge' else key,doc)
    indexes=check_indexes(folder,version,build,union=True,soar_build=REBUILD_NAME)
    run,plans=read_run(root,'plan-dispatch',version,build)
    metadata_pairs(plans['metadataPairs'])
    check_race(plans['catalogChange'])
    for case in plans['cases']:
        item,=load(run/(case['id']+'.json'))['items']
        for field in ('originalPlan','traditionalPlan','jsonPlanScreen'):
            if field in item:
                case[field]=item[field]
    write('plan-dispatch',plans)
    runs=list((root/'workload-evidence'/version).glob('run-*'))
    require(len(runs)==1,'workload evidence')
    work=runs[0]
    require((work/'server.txt').read_text().strip()==version,'wrong workload server')
    # This legacy fixture records the server, not a JAR digest. Require the current
    # successful suite and guard against old files; do not label it as hash-bound.
    from xml.etree import ElementTree
    xml=root/'failsafe-reports/TEST-advisor.mysql.WorkloadReleaseIT.xml'
    suite=ElementTree.parse(xml).getroot()
    require(suite.get('tests')=='2' and all(suite.get(k)=='0' for k in ('failures','errors','skipped')),
            'workload suite incomplete')
    jar=root/'mysql-plan-advisor-0.1-SNAPSHOT.jar'
    require(jar.stat().st_mtime_ns<=(work/'server.txt').stat().st_mtime_ns<=xml.stat().st_mtime_ns,
            'workload evidence out of run')
    measured,=[i for i in load(work/'report.json')['items'] if 'measurement' in i]
    explicit,=load(work/'explicit-public.json')['items']
    group,=load(work/'direct-public.json')['items']
    collation,=load(work/'collation-report.json')['items']
    check_observations(dict(collation=collation['diagnosis'],
          measurement=measured['measurement'],profiling=measured['profiling'],
          independent=load(work/'independent-counters.json'),explicit=explicit['measurement'],
          groupPreview=group['directGroupByConst'],buildErrors=errors),version,REBUILD_NAME)
    check_plans(folder,version,build)
    return indexes


def audit(root,build):
    from oracle_rewrites import sha
    require(sha(root/'mysql-plan-advisor-0.1-SNAPSHOT.jar')==build,'JAR changed')
    with TemporaryDirectory() as d:
        folder=Path(d)
        for name in ('ddl-effects.json','surface.json','subquery-references.json'):
            (folder/name).symlink_to((root/name).resolve(strict=True))
        preview=json.loads((folder/'subquery-references.json').read_text())
        for version in (*VERSIONS,'8.4.4'):
            live,=(root/'release-evidence'/version).glob('subquery-*/evidence.json')
            verify_recorded(preview,json.loads(live.read_text()),build,version,soar_build=REBUILD_NAME)
            (folder/f'{version}-subqueries.json').symlink_to(live.resolve())
        ddl=json.loads((folder/'ddl-effects.json').read_text())
        require(len(ddl['cases'])==8 and all(c['callbackEqualsGolden'] for c in ddl['cases']),
                'incomplete DDL callbacks')
        for key,sample in ddl['samples'].items():
            require(sample['negative'] and all(c['reason'] for c in sample['negative']),key)
        indexes={v:server(root,folder,v,build) for v in VERSIONS}
        from check_metadata_rewrites import audit as check_metadata
        with redirect_stdout(StringIO()):
            check_metadata(Path(os.environ['MPA_SOAR_ARCHIVE']),folder,
                           root/'mysql-plan-advisor-0.1-SNAPSHOT.jar',
                           require_write_effects=True,require_write_projections=True,
                           require_select_projections=True)
        rewrites=check_rewrites(folder,build,soar_build=REBUILD_NAME)
        return indexes,rewrites


def rewrite_check(row,observed):
    key=row['key']
    evidence=observed[key]
    metadata=key in ('star2columns','insertcolumns','sub2join','countstar')
    ddl=key in ('innodb','autoincrement','intwidth')
    # Reject new divergences even when a different fixture still passes.
    expected=('NO_LOCAL_CANDIDATE' if metadata else 'NO_OUTPUT' if ddl else
              'DIFFERENT' if key=='mergealter' else None)
    allowed=(expected,) if expected else ('EXACT','LEXICAL')
    require(evidence['ids'] and row.get('lifecycle') in allowed,key)
    if metadata:
        require(set(row.get('metadata',{}).get('lines',{}))==set(VERSIONS)
                and evidence['lifecycle']['first']=='CANDIDATE_GENERATED',key)
    if key in ('or2in','having','sub2join'):
        measured=row.get('automatic',{})
        require(measured.get('modes')==['compare','workload'] and
                set(measured.get('versions',[]))=={*VERSIONS,'8.4.4'} and measured.get('measured'),key)
    if ddl:
        require(row.get('fixedTestLines') and evidence['source']=='ddl-effects',key)
    if key in ('standard','delimiter'):
        require(evidence.get('surfaceLines'),key)
    if key=='or2in':
        require(evidence.get('previewDmlIds') and evidence.get('previewJoinIds'),key)
    if key=='sub2join':
        require(sum(map(len,evidence['fixedReferenceResults'].values()))==28,key)
    return evidence['source']


def reconcile(root,report):
    """Run after fresh direct controls, not on a stored row/status file."""
    from collections import Counter
    from check_live_dispatch import SOURCES
    from effective_v063 import baseline64
    old=baseline64()
    rows=report['rows']
    require(len(rows)==183 and {(r['category'],r['key']) for r in rows}==set(old),'identity drift')
    require(report['liveMysql'] is False,'reused live report')
    indexes,rewrites=audit(root,report['jarSha256'])
    # Each entry names an assertion already executed by server() or the packaged replay.
    # A display-only SOAR suggestion is never counted as a physical match.
    index_checks={
        'I01':'DIRECT_NOENV_INDEX_REPLAY','I02':'DIRECT_NOENV_INDEX_REPLAY',
        'I03':'catalog-boundaries:101-103,127','I04':'catalog-boundaries:104-109','I05':'aliasJoins','I06':'recursive-index',
        'I07':'catalog-boundaries:117-119,123','I08':'catalog-boundaries:120-123,128-129','I09':'separateIndexOnlyControls',
        'I10':'metadataPairs','I11':'configuredSampling','I12':'unique-sampling',
        'I13':'index-budget','I14':'catalog-boundaries:102,124-127','I15':'nameConflict','I16':'installedByFixtureAdmin',
        'I17':'proposedReplacements','I18':'catalogChange','I19':'catalogTables','I20':'nameHistory',
        'I21':'fixed-soar-virtual'}
    differences={
        'I05':'Outer/self join display and physical lookup sides differ; never install a display reference.',
        'I06':'Do not merge UNION branches or aliases into a physical key to imitate grouped display.',
        'I09':'Two write-source cases compare indexes only; EXPLAIN denied to the reader.',
        'I21':'Ordered projection on supported DDL only; no general virtual environment.',
        'sub2join':'Unsafe fixed references can change multiplicity or fail to bind; only proven shapes execute.',
        'alwaystrue':'Four fixed outputs change result counts. Only explicit detached previews reproduce them.',
        'countstar':'Invalid original fixtures cannot prove equivalence; independent controls are separate.',
        'distinctstar':'No unconditional deduplication removal without uniqueness proof.'}
    for row in rows:
        key=row['key']
        identity=row['category'],key
        require(row['previous']==old[identity]['status'],key)
        if row['previous']=='VERIFIED' or key in ('P15','P16','P19'):
            require(row['status']=='VERIFIED' and row['source']=='CURRENT_CLI',key)
            continue
        require(row['status']=='PARTIAL' and row['source'] in ('CURRENT_UNIT','CURRENT_CLI')
                and row['reference']==old[identity]['reference'],key)
        versions=list(VERSIONS)
        if row['category']=='rewrites':
            mode=rewrite_check(row,rewrites)
        elif row['category']=='indexes':
            mode=index_checks[key]
            if key in ('I01','I02'):
                require(row['reference'].endswith(':'+mode),key)
                versions=[]
        elif row['category']=='dispatch':
            _,mode=SOURCES[int(key[1:])]
            if key=='P12':mode='plan-dispatch:catalogChange'
            if key=='P09':mode='build-errors:syntax'
            if key=='P18':mode='metadata-rewrite:projection-chains'
            require(mode,key)
        elif key in PAIRS:
            mode='plan-dispatch:metadataPairs'
        else:
            mode={'ALT.002':'ORDERED_TARGET_REPLAY','LIT.004':'REGISTERED_AND_DIRECT_TEXT_REPLAY',
                  'TBL.008':'REGISTERED_AND_DIRECT_TEXT_REPLAY'}[key]
            require(row['reference'].endswith(':'+mode),key)
            versions=[]
        row['control']=dict(mode=mode,versions=versions,
                            source='CURRENT_MYSQL' if versions else 'CURRENT_CLI')
        if key in differences:
            row.update(action='RETAIN_DIFFERENCE',limitation=differences[key])
        else:
            row.update(status='VERIFIED',action='FIX' if key in ('ARG.003','P05') else 'EVIDENCE_ONLY')
    report['indexChecks']=indexes
    report['rewriteChecks']=rewrites
    for name,subset in [('total',rows),('remaining',[r for r in rows if r['previous']=='PARTIAL'])]:
        counts=Counter(r['status'] for r in subset)
        require(sum(counts.values())==(183 if name=='total' else 67),name)
        report['counts'][name]={k:counts[k] for k in ('VERIFIED','PARTIAL','MISSING','INSUFFICIENT')}

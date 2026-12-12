"""P13/P14: owned-session transcripts; archived MySQL successes are not current live observations."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('ObservationReplay.java')

def replay(jar,java):
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        obs=json.loads(subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.ObservationReplay'],timeout=30))
    if obs['profile_timeout']['observation']!='TIMEOUT':raise ValueError('session timeout was downgraded')
    for mode,why in [('ok','CAPTURED'),('stale','PROFILE_QUERY_UNATTRIBUTED'),('disabled','PROFILING_UNAVAILABLE')]:
        p=obs['profile_'+mode]['observation']
        if (p['upstreamCode'],p['source'],p['reasonCode'])!=('PRO.001','originalWarmup',why):raise ValueError(p)
        if p.get('stages')!=([{'stage':'fixture stage','seconds':0.125}] if mode=='ok' else None):raise ValueError(p)
    for mode,why in [('short','TRACE_TRUNCATED'),('stale','TRACE_QUERY_MISMATCH'),('denied','TRACE_PRIVILEGES_MISSING')]:
        t=obs['trace_'+mode]
        if mode=='short' and t.get('missingBytes')!=17:raise ValueError(t)
        if (t['upstreamCode'],t['reasonCode'])!=('TRA.001',why) or t.get('complete')!=(False if mode=='short' else None):raise ValueError(t)
    hashes={}
    for v in ('8.0.20','8.0.44'):
        root=REFERENCE.parents[1]/'dual-mysql'
        for suffix in ('observations','sampling-profile'):
            path=root/f'{v}-{suffix}.json';raw=path.read_bytes();ref=json.loads(raw)
            if suffix=='observations':
                if ref['mysqlVersion']!=v or ref['optimizerTrace']!=obs['trace_ok'] or not ref['traceStepDocumentPresentInPrivateReport']:raise ValueError(v)
            else:
                profile=ref['profiling']
                if ref['fixtureMysql']!=v or profile['source']!='originalWarmup' or profile['stagesCaptured']<1 or not profile['equalResults']:raise ValueError(v)
            hashes[path.name]=hashlib.sha256(raw).hexdigest()
    return dict(cases=len(obs),archivedObservations=hashes,liveMysql=False)

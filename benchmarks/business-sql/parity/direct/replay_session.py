"""P07/P08: exercise the packaged SDK and public report using a bounded JDBC transcript, not a live server."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('SessionReplay.java')


def replay(jar,java):
    archives={}
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE],check=True,timeout=30)
        for version in ('8.0.20','8.0.44'):
            src=REFERENCE.parents[1]/'dual-mysql'/f'{version}-observations.json'
            doc=json.loads(src.read_bytes());s=doc['traditionalPlan']['session'];cost=s['lastQueryCost']
            if not doc['mysqlVersion'].startswith(version) or s['unavailable'] or not cost>0:raise ValueError('invalid archived session')
            warning,=s['warnings'];archives[version]=hashlib.sha256(src.read_bytes()).hexdigest()
            raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.SessionReplay',
                                         str(cost),str(warning['code'])],text=True,timeout=30)
            if 'PRIVATE_WARNING' in raw or 'private failure' in raw:raise ValueError('public message leak')
            for mode,line in zip(('off','both','equal','empty','denied','timeout','zero','missing'),raw.splitlines(),strict=True):
                out=json.loads(line)
                if mode=='timeout':
                    if out!={'timeout':True}:raise ValueError('timeout masked as optional data')
                    continue
                plan=out['traditionalPlan'];session=plan.get('session',{})
                want={'off':{},'both':s,'equal':s,'empty':{'warnings':[],'unavailable':[]},
                      'denied':{'unavailable':['warnings'],'lastQueryCost':cost},'zero':{'unavailable':[],'lastQueryCost':0},
                      'missing':{'unavailable':['lastQueryCost']}}[mode]
                if 'lastQueryCost' in want:want=dict(want,lastQueryCostUnit='cost units')
                if session!=want or (mode=='off' and 'session' in plan):raise ValueError((mode,session,want))
                hits=[h for h in plan['findings'] if h['code']=='HIGH_QUERY_COST']
                if len(hits)!=int(mode in ('both','denied')):raise ValueError((mode,hits))
                if hits:
                    loc,=hits[0]['locations']
                    if (loc['path'],loc['unit'],loc['value'])!=('session.lastQueryCost','cost units',cost):
                        raise ValueError('wrong cost evidence')
    return dict(archivedObservations=archives,transcriptsPerVersion=8,liveMysql=False)

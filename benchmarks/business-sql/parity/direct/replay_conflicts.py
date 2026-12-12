"""Compare the packaged conflict policy to the frozen direct-callback truth table and two CLI controls."""
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path

REFERENCE = Path(__file__).with_name('conflict-sets.json')


def replay(jar, java):
    ref=json.loads(REFERENCE.read_text())
    ids=ref['orderedIds']
    if len(set(ids))!=11 or ref['subsets']!=1<<len(ids):
        raise ValueError('unexpected conflict corpus')
    with tempfile.TemporaryDirectory() as d:
        java_path=Path(shutil.which(str(java)) or java)
        subprocess.run([str(java_path.with_name('javac')),'-classpath',str(jar),'-d',d,
                        str(REFERENCE.with_name('ConflictReplay.java'))],check=True,timeout=30)
        lines=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.ConflictReplay',*ids],timeout=30)
        if hashlib.sha256(lines).hexdigest()!=ref['keptJsonLinesSha256']:
            raise ValueError('packaged merger differs from fixed callback')
        cases=[('create table tb (a text)','KEY.007','KEY.002'),
               ('select * from (select id from tbl limit 3) as foo','SUB.001','JOI.006')]
        rows=[dict(attribute='fingerprint',checksum=str(i),fingerprint=q,query_count=1,
                   metrics={'Query_time':{'sum':'1'}},example={'query':q}) for i,(q,_,_) in enumerate(cases,1)]
        digest=Path(d)/'digest.json';digest.write_text(json.dumps({'classes':rows}))
        for ignore in (False,True):
            args=[java,'-jar',str(jar),'workload','--format','json','--digest',digest,'--soar-rule-policy']
            if ignore:args+=['--soar-ignore-rules','SUB.001,KEY.007']
            result=json.loads(subprocess.check_output(args,timeout=30))
            items={r['checksum']:r for r in result['items']}
            for i,(q,winner,loser) in enumerate(cases,1):
                row=items[str(i)];active={f['code'] for f in row['findings']}
                fixed=ref['sqlControls'][int(ignore)*len(cases)+i-1]
                if fixed['sql']!=q or fixed['ignoreWinners']!=ignore or sorted(active)!=fixed['fixedCodes']:
                    raise ValueError('packaged workload findings differ from fixed CLI')
                if active & {winner,loser}!={loser if ignore else winner}:raise ValueError('wrong active rule')
                why='IGNORE_RULE' if ignore else winner;hidden=winner if ignore else loser
                dropped=[x for x in row['suppressedFindings'] if x['finding']['code']==hidden and x['reason']==why]
                if not dropped or not all(x['finding']['locations'] for x in dropped):raise ValueError('missing suppressed evidence')
    return dict(subsets=len(lines.splitlines()),sqlControls=4)

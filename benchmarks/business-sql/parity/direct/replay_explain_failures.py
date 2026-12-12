"""Compare packaged admission, EXPLAIN rejection and timeout using only synthetic JDBC replies."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('ExplainFailureReplay.java')

def replay(jar,java):
    with tempfile.TemporaryDirectory() as tmp:
        d=Path(tmp);javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        for mode in ['unbound','1142','1064','3024']:
            q='SELECT id FROM t'+(' WHERE id=?' if mode=='unbound' else '')
            digest=d/'digest.json';target=d/'target.json'
            digest.write_text(json.dumps({'classes':[{'checksum':'AB','attribute':'fingerprint','fingerprint':'select id from t',
                'query_count':1,'metrics':{'Query_time':{'sum':1}},'example':{'query':q}}]}))
            target.write_text(json.dumps(dict(url='jdbc:mysql://localhost/fixture',user='reader',sourceSchema='source',
                samples={'AB':dict(schema='source',sha256=hashlib.sha256(q.encode()).hexdigest())})))
            obs=json.loads(subprocess.check_output([java,'-cp',os.pathsep.join((tmp,str(jar))),'advisor.cli.ExplainFailureReplay',mode,digest,target],timeout=30))
            rejected=mode in ('1142','1064')
            if (obs['exit'],obs['requests'],obs['upstream'],obs['errno'])!=(int(mode!='unbound'),0 if mode=='unbound' else 5,'ERR.002' if rejected else '',int(mode) if rejected else -1):
                raise ValueError(obs)
            code={'unbound':'UNBOUND_PARAMETER','3024':'TIMEOUT','1142':'EXPLAIN_PERMISSION_DENIED','1064':'EXPLAIN_SERVER_REJECTED'}[mode]
            if obs['verification']!=code or rejected and obs['diagnosis']!=code:raise ValueError(obs)
    return dict(cases=4,liveMysql=False)

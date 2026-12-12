"""Compare packaged DDL result classification to the two archived MySQL/fixed-SOAR runs."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('ScratchErrorReplay.java')

def replay(jar,java):
    controls=[('1205 (HY000)','SCRATCH_STATEMENT_TIMEOUT'),('3024 (HY000)','SCRATCH_STATEMENT_TIMEOUT'),
              ('1317 (70100)','SCRATCH_STATEMENT_INTERRUPTED'),('1213 (40001)','SCRATCH_TRANSACTION_ROLLED_BACK'),
              ('1045 (28000)','SCRATCH_SESSION_FAILED'),('2013 (HY000)','SCRATCH_SESSION_FAILED')]
    hashes={}
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE],check=True,timeout=30)
        def run(errors):
            argv=['ERROR '+err+' at line 1: private detail' for err in errors]
            raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.ScratchErrorReplay',*argv],timeout=30)
            return list(map(json.loads,raw.splitlines()))
        for v in ('8.0.20','8.0.44'):
            blob=(REFERENCE.parents[1]/'dual-mysql'/f'{v}-build-errors.json').read_bytes()
            doc=json.loads(blob);cases=doc['cases']
            if doc['mysql']!=v or [c['local']['mysqlErrno'] for c in cases]!=[1824,1061,1064]:raise ValueError(v)
            for c,r in zip(cases,run([f"{c['local']['mysqlErrno']} ({c['local']['sqlState']})" for c in cases]),strict=True):
                expected=dict(c['local'])
                if expected['mysqlErrno']==1824:expected['causeCode']='REFERENCED_TABLE_UNAVAILABLE'
                if r!=expected or r['code']!=c['fixedCode'] or r['severity']!=c['fixedSeverity']:raise ValueError((v,r))
            hashes[v]=hashlib.sha256(blob).hexdigest()
        for (_,reason),r in zip(controls,run([err for err,_ in controls]),strict=True):
            if r!={'reasonCode':reason,'statementIndex':1}:raise ValueError(r)
    return dict(archivedObservations=hashes,sessionControls=len(controls),liveMysql=False)

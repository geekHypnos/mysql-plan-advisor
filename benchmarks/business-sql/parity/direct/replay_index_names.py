"""I15: archived catalog-checked preview plus a 64-character name collision transcript."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('IndexNamesReplay.java')


def replay(jar,java):
    archives={}
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        def run(mode):
            return json.loads(subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.IndexNamesReplay',mode],timeout=20))
        actual=run('archive')
        for version in ('8.0.20','8.0.44'):
            src=REFERENCE.parents[1]/'dual-mysql'/f'{version}.json'
            doc=json.loads(src.read_bytes())
            # This formatter fixture constructs detached candidates, not query-bound ones.
            for t in doc['catalogIndexAdvice']['tables']:
                for a in t['actions']:a.setdefault('sources',[])
            if doc['mysqlVersion']!=version or actual!=doc['catalogIndexAdvice']:raise ValueError('archived workload preview differs')
            archives[version]=hashlib.sha256(src.read_bytes()).hexdigest()
        custom=run('custom')
        table,=custom['tables']; stem='x'*62
        for act,suffix,cols in zip(table['actions'],('_3','_4'),(['a_b'],['a','b']),strict=True):
            wanted=f'ALTER TABLE `example`.`ordinary` ADD INDEX `{stem}{suffix}` ('+', '.join(f'`{c}`' for c in cols)+')'
            if act['executed'] is not False or act['columns']!=cols or act['ddlPreview']!=wanted:
                raise ValueError('64-character installed/pending collision mismatch')
    return dict(archivedObservations=archives,syntheticControls=['custom-prefix','invisible-name','64-character-limit','pending-collision'],liveMysql=False)

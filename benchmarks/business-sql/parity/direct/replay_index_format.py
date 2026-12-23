"""I19: compare table identities and ordered actions, not dynamic display codes alone."""
import argparse,json,os,re,shutil,subprocess,tempfile
from pathlib import Path
HERE=Path(__file__).resolve().parent
REFERENCE=HERE/'index-format.json'
CASES={'empty':[], 'single':['b.t'], 'grouped':['b.t','a.t','b.t'],
       'concatCollision':['ab.c','a.bc','ab.c']}


def freeze(binary):
    out={}
    for case,targets in CASES.items():
        proposals=[]
        for i,target in enumerate(targets):
            db,t=target.split('.')
            proposals.append(dict(database=db,table=t,ddl=f'ALTER TABLE `{db}`.`{t}` ADD INDEX ix_k{i}_tail (k{i}, tail)'))
        raw=json.loads(subprocess.check_output([binary],input=json.dumps(proposals),text=True,timeout=10).splitlines()[-1])
        # The fixed callback loses a target; which DDL survives map iteration is unspecified.
        out[case]=sorted(raw) if case=='concatCollision' else raw
    return out


def shape(ddl):
    sql=ddl.strip().rstrip(';').strip().replace('`','')
    m=re.fullmatch(r'ALTER TABLE (\w+\.\w+) (.+)',sql)
    if not m:raise ValueError(ddl)
    actions=[]
    for clause in m[2].split(', ADD INDEX '):
        k=re.fullmatch(r'(?:ADD INDEX )?(\w+)\s*\((\w+),\s*(\w+)\)',clause.strip())
        if not k:raise ValueError(clause)
        actions.append(list(k.groups()))
    return m[1],actions


def replay(jar,java,soar=None):
    fixed=json.loads(REFERENCE.read_text())
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,HERE/'SessionReplay.java',HERE/'IndexFormatReplay.java'],check=True,timeout=30)
        for case,targets in CASES.items():
            raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.IndexFormatReplay',*targets],text=True,timeout=20)
            report=json.loads(raw)['catalogIndexAdvice'];tables=report['tables']
            if report['reasonCode']!=('CATALOG_CHECKED' if targets else 'NO_CATALOG_CANDIDATE'):raise ValueError(case)
            expected={}
            for i,t in enumerate(targets):expected.setdefault(t,[]).append([f'ix_k{i}_tail',f'k{i}','tail'])
            if [t['table'] for t in tables]!=sorted(expected):raise ValueError('table identity lost')
            for n,row in enumerate(tables,1):
                target=row['table'];code=f'IDX.{n:03d}';want=expected[target]
                if row['upstreamDisplayCode']!=code or shape(row['combinedDdlPreview'])!=(target,want):raise ValueError(row)
                for a,w in zip(row['actions'],want,strict=True):
                    if (a['type'],a['executed'],a['columns'],shape(a['ddlPreview']))!=('ADD_INDEX',False,w[1:],(target,[w])):raise ValueError(a)
                if case!='concatCollision' and shape(fixed[case][code]['DDL'])!=(target,want):raise ValueError('fixed formatter mismatch')
            if len(fixed[case])!=(1 if case=='concatCollision' else len(expected)):raise ValueError(case)
        if soar is not None:
            from oracle_rewrites import sha,BINARY,REBUILT
            if sha(soar) not in (BINARY,REBUILT):raise ValueError('unexpected SOAR parser')
            raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.IndexFormatReplay','--escaped'],text=True,timeout=20)
            table,=json.loads(raw)['catalogIndexAdvice']['tables']
            action,=table['actions']; ddl=action['ddlPreview']
            if action['executed'] is not False or action['reasonCode']!='CATALOG_CHECKED' or ddl!=table['combinedDdlPreview']:
                raise ValueError('escaped preview is not a detached catalog action')
            tree=subprocess.check_output([str(soar.resolve()),'-online-dsn=','-test-dsn=','-report-type=tiast','-query',ddl],text=True,cwd=d,timeout=20)
            identities=re.findall(r'model\.CIStr\{O:"([^"]+)", L:',tree)
            if identities!=['租户','orders`old','select','短`名'] or re.findall(r'Length:\s*(-?\d+)',tree)!=['-1','12']:
                raise ValueError('ALTER target or ordered key parts changed')
            if tree.count('&ast.AlterTableStmt{')!=1 or tree.count('&ast.AlterTableSpec{')!=1 or not re.search(r'Constraint: &ast.Constraint\{\s*node:.*?Tp:\s*3,\s*Name:\s*"ix_select_短`名",',tree,re.S):
                raise ValueError('expected one ADD INDEX with its decoded index name')
    return dict(scenarios=list(CASES),intentionalDifference='concatCollision',escapedPreviewParsed=soar is not None,liveMysql=False)


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--freeze',required=True,type=Path)
    print(json.dumps(freeze(p.parse_args().freeze),indent=2,ensure_ascii=False))

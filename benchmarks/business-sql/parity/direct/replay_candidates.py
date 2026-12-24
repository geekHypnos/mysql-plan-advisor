"""I03/04/05/09: run production workload admission, binding and catalog review for each fixture."""
import json,os,re,shutil,subprocess,tempfile
from collections import Counter
from pathlib import Path
REFERENCE=Path(__file__).with_name('index-candidates.json')


def replay(jar,java):
    raw=REFERENCE.read_bytes();fixtures=json.loads(raw)
    output=run_cases(raw,jar,java)
    cases=Counter(); differences={}
    # Compare qualified identities after binding; ignore order only for the Go pre-catalog set.
    # Java candidate order is checked separately against the ordered contract below.
    allowed={'ambiguous':'unbound-column', 'multi':'at-most-one-range', 'leading-underscore':'no-literal-prefix',
             'merged-unknown':'merged-output', 'unknown-using':'missing-column'}
    for join in ('left','right'):
        for pred in ('on t.a=u.a','using(a)'):allowed[f'{join} join {pred}']='outer-lookup-side'

    for spec,line in zip(fixtures,output.splitlines(),strict=True):
        row=json.loads(line)
        if row!={'case':spec['case'],'candidates':spec['expected']}:raise ValueError((spec,row))
        actual={f'{table}.{col}' for candidate in row['candidates'] for table,parts in [candidate.split(':')] for col in parts.split(',')}
        ref={col if '.' in col or len(spec['sources'])!=1 else f"{spec['sources'][0]}.{col}"
             for group in spec['fixedPreCatalog'].values() for col in group}
        if not actual.issubset(ref):raise ValueError(('unexpected source or column',actual-ref))
        if ref!=actual:
            if spec['case'] not in allowed:raise ValueError(('undocumented difference',spec['case']))
            differences[spec['case']]=allowed[spec['case']]
        cases[spec['key']]+=1
    if differences!=allowed:raise ValueError('unverified comparison exception')
    if cases!={'I03':4,'I04':7,'I05':8,'I09':6}:raise ValueError(cases)
    return dict(scenarios=cases,preCatalogDifferences=differences,liveMysql=False)


def replay_sources(jar,java,*,correlated=False):
    raw=REFERENCE.with_name('index-sources.json').read_bytes()
    output=run_cases(raw,jar,java)
    cases=[]
    for spec,line in zip(json.loads(raw),output.splitlines(),strict=True):
        row=json.loads(line);stage=row['candidates'];expected=spec['sourceBindings']
        if row['case']!=spec['case'] or stage['reasonCode']!=('CATALOG_CHECKED' if expected else 'NO_CATALOG_CANDIDATE'):
            raise ValueError((spec,row))
        if [t['table'] for t in stage['tables']]!=(['fixture.t'] if expected else []):raise ValueError(row)
        actual={}
        for table in stage['tables']:
            for action in table['actions']:
                key=','.join(action['columns'])
                if key in actual or action['executed'] is not False or action['reasonCode']!='CATALOG_CHECKED':raise ValueError(action)
                actual[key]=sorted([src['queryBlock'],src['alias']] for src in action['sources'])
        if correlated and spec['case']=='correlated':
            if expected!={'a':[[0,'x']],'b':[[1,'y']]}:raise ValueError('changed original correlated fixture')
            expected={'a':[[0,'x']],'a,b':[[1,'y']]}
        if actual!=expected:raise ValueError((spec['case'],actual,expected))
        cases.append(spec['case'])
    return dict(scenarios=cases,liveMysql=False)


def run_cases(raw,jar,java):
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE.with_name('CandidateReplay.java'),REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        return subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.CandidateReplay'],input=raw,timeout=30)


def replay_suffixes(jar,java):
    raw=REFERENCE.with_name('index-suffixes.json').read_bytes()
    fixed={r['sql']:r['ddl'] for l in REFERENCE.with_name('index-noenv.jsonl').read_text().splitlines()
           if (r:=json.loads(l))['prefix']=='idx_'}
    refs=0
    for f,line in zip(json.loads(raw),run_cases(raw,jar,java).splitlines(),strict=True):
        row=json.loads(line);out=row['candidates'];stage=out['advice'];keys=f['suffixes']
        if row['case']!=f['case'] or stage['reasonCode']!=('CATALOG_CHECKED' if keys else 'NO_CATALOG_CANDIDATE'):raise ValueError(row)
        if keys:
            t,=stage['tables'];a,=t['actions']
            if t['table']!='fixture.t' or a['columns']!=keys or a['executed'] is not False or a['sources']!=[{'queryBlock':0,'alias':'t'}]:raise ValueError(row)
        elif stage['tables']:raise ValueError(row)
        expected=[dict(queryBlock=0,clause=w.split(':')[0],reasonCode=w.split(':')[1]) for w in f['omissions']]
        if out['omissions']!=expected:raise ValueError((row,expected))
        if f['fixedInput']:
            # The unconnected oracle emits individual parts, not a catalog-checked compound DDL.
            parts=[re.fullmatch(r'.* ADD INDEX `[^`]+` \(`([^`]+)`\)',ddl,re.I)[1] for ddl in fixed[f['fixedInput']]]
            if set(parts)!=set(keys):raise ValueError((f,parts))
            refs+=1
    return dict(scenarios=len(json.loads(raw)),fixedColumnSetComparisons=refs,liveMysql=False)

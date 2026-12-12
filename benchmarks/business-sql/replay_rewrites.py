"""Replay pinned SOAR rewrite_test.go expectations against the SDK. No Go execution or live JDBC."""
import argparse, csv, hashlib, io, json, re, subprocess, tarfile
from collections import Counter
from pathlib import Path
from dataclasses import dataclass
from replay_soar import HERE, COMMIT, STRING, COMMENTS, parse_table

PINS={
    "ast/rewrite_test.go":"3e1e91eca8ac1c7b5baf5e7d67348ac2d2f0fb21a20cc89957401e364ea44e81",
    "ast/testdata/TestMergeAlterTables.golden":"6c57fcead09caddfd61e6203c43cba63d66e85bf9e313c2bb3f85b45775926bc",
    "common/config.go":"a3c940c77ad885ed984e11c1bee712d2979beef6d10116b1909360fed08ef7b6",
}
RULES=dict(Star2Columns="STAR_TO_COLUMNS",InsertColumns="INSERT_COLUMNS",Having="HAVING",
    AddOrderByNull="ORDER_BY_NULL_ACCEPT_UNORDERED",RemoveDMLOrderBy="DML_ORDER_ACCEPT_ORDER_INDEPENDENT",
    CountStar="COUNT_STAR",InnoDB="ENGINE_ACCEPT_INNODB",AutoIncrement="AUTO_INCREMENT_ACCEPT_RESET",
    IntWidth="INTEGER_WIDTH_ACCEPT_LEGACY",AlwaysTrue="ALWAYS_TRUE",SubQuery2Join="SUB_TO_JOIN",
    DML2Select="DML_TO_SELECT",DistinctStar="DISTINCT_STAR",UnionAll="UNION_ALL_ACCEPT_DUPLICATES",
    Truncate="TRUNCATE_ACCEPT_DDL",Or2In="OR_TO_IN",RmParenthesis="RM_PARENTHESIS")
NEED_SCHEMA={'STAR_TO_COLUMNS','INSERT_COLUMNS','COUNT_STAR','SUB_TO_JOIN','DISTINCT_STAR','OR_TO_IN'}
DEFAULT={"star2columns":"STAR_TO_COLUMNS","insertcolumns":"INSERT_COLUMNS","having":"HAVING",
         "orderbynull":RULES['AddOrderByNull'],"dmlorderby":RULES['RemoveDMLOrderBy'],"distinctstar":"DISTINCT_STAR"}
EXCLUDED={'TestRewriteStandard':'format-only','TestRewriteGroupByConst':'not registered','TestListRewriteRules':'registry display only'}
FN=re.compile(r'^func (Test\w+)\(t \*testing.T\) \{(.*?)^}',re.M|re.S)
ROW=re.compile(r'\s*\{\s*"input"\s*:\s*('+STRING+r')\s*,\s*"output"\s*:\s*('+STRING+r')\s*,?\s*\}\s*,')
def value(token):
    return token[1:-1].replace('\r','') if token.startswith(chr(96)) else json.loads(token)
def literal_rows(s,pos):
    start=re.compile(r'\s*\{').match(s,pos)
    if not start:raise ValueError("missing case table")
    pos=start.end();out=[]
    while row:=ROW.match(s,pos):
        out.append((row.start(1),value(row[1]),value(row[2])));pos=row.end()
    end=re.compile(r'\s*\}').match(s,pos)
    if not end or not out:raise ValueError("nonliteral or incomplete rewrite cases")
    return out,end.end()

def columns(loop):
    if 'rw.Columns' not in loop:return {}
    # Only the fixture's explicit table/column names and their original order.
    m=re.search(r'rw\.Columns\s*=\s*map\[string\]map\[string\]\[\]\*common.Column\s*\{\s*"(\w+)":\s*\{',loop)
    if not m:raise ValueError("unrecognized column fixture")
    pos=m.end();out={}
    while t:=re.compile(r'\s*"(\w+)":\s*\{').match(loop,pos):
        names=[];pos=t.end()
        while col:=re.compile(r'\s*\{Name:\s*"(\w+)",\s*Table:\s*"(\w+)"\},').match(loop,pos):
            if col[2]!=t[1]:raise ValueError("column fixture owner mismatch")
            names.append(col[1]);pos=col.end()
        if not names or not (end:=re.compile(r'\s*\},').match(loop,pos)):raise ValueError("unknown column setup")
        pos=end.end();out[m[1]+'.'+t[1]]=names
    if not out or not re.match(r'\s*\},\s*\}',loop[pos:]):raise ValueError("incomplete column setup")
    return out

@dataclass
class Case:
    function:str
    line:int
    sql:list
    want:list
    rules:list
    schema:dict
    config:str='callback'

def extract(source,golden,config):
    clean=COMMENTS.sub(lambda m:m[1] if m[1] else re.sub(r'[^\n]',' ',m[0]),source)
    defs=re.search(r'RewriteRules:\s*\[\]string\s*\{([^{}]+)\}',config)[1]
    default_names=re.findall(r'"(\w+)"',defs)
    if set(default_names)!=set(DEFAULT)|{'delimiter','groupbyconst'}:raise ValueError('default pipeline changed')
    cases=[];excluded={};seen=set()
    for fn in FN.finditer(clean):
        name,b=fn.groups();seen.add(name)
        if name in EXCLUDED:
            excluded[name]=EXCLUDED[name];continue
        line=lambda i:clean.count('\n',0,fn.start(2)+i)+1
        if name=='TestMergeAlterTables':
            start=re.search(r'sqls := \[\]string',b).end()
            data,_=parse_table(b,start,1)
            if 'MergeAlterTables(sqls...)' not in b or 'common.GoldenDiff' not in b:raise ValueError('unverified batch')
            want=[x.split(' : ',1)[1] for x in golden.splitlines() if x.strip()]
            cases.append(Case(name,line(data[0][0]),[x for _,x in data],want,['MERGE_BATCH'],{},'golden: sorted groups'))
            continue
        pipeline=name=='TestRewrite'
        method='Rewrite' if pipeline else 'Rewrite'+name.removeprefix('Test').removeprefix('Rewrite')
        rules=list(DEFAULT.values()) if pipeline else [RULES[method.removeprefix('Rewrite')]]
        arrays=list(re.finditer(r'(\w+) := \[\]map\[string\]string',b))
        if not arrays:raise ValueError('no case table: '+name)
        for j,a in enumerate(arrays):
            rows,pos=literal_rows(b,a.end());loop=b[pos:arrays[j+1].start() if j+1<len(arrays) else len(b)]
            if not (re.search(r'for _, sql := range '+a[1]+r'\s*\{',loop)
                    and 'NewRewrite(sql["input"])' in loop and ('.'+method+'()') in loop
                    and 'rw.NewSQL != sql["output"]' in loop):raise ValueError('unverified assertion: '+name)
            schema=columns(loop)
            cfg='pipeline: '+','.join(default_names) if pipeline else 'testDSN.disabled' if 'common.Config.TestDSN.Disable = true' in b else 'testDSN.enabled' if 'common.Config.TestDSN.Disable = false' in b else 'callback'
            cases.extend(Case(name,line(i),[sql],[want],rules,schema,cfg) for i,sql,want in rows)
    expected={'TestRewrite'+k for k in RULES if k!='RmParenthesis'}|{'TestRmParenthesis','TestRewrite','TestMergeAlterTables'}|EXCLUDED.keys()
    if seen!=expected:raise ValueError(f'incomplete inventory: {seen ^ expected}')
    return cases,excluded

# Lexical alignment, not a semantic oracle. Keep identifier spelling, quoting,
# literal bytes, operator boundaries and function-call adjacency. Never strip comments.
SQL_TOKEN=re.compile(r"""'(?:''|\\.|[^'\\])*'|"(?:""|\\.|[^"\\])*"|`(?:``|[^`])*`|[A-Za-z_][A-Za-z0-9_$]*|\d+(?:\.\d+)?|<=>|<=|>=|<>|!=|[=<>+*/%-]|[(),.;]|\s+""",re.S)
WORDS=set("SELECT FROM WHERE GROUP BY ORDER ASC DESC HAVING LIMIT OFFSET INSERT INTO VALUES UPDATE SET DELETE REPLACE CREATE TABLE ALTER ADD DROP INDEX KEY ENGINE DEFAULT AS IN AND OR IS NOT NULL INNER LEFT RIGHT OUTER JOIN ON USING UNION ALL DISTINCT TRUNCATE INT BIGINT UNSIGNED AUTO_INCREMENT PRIMARY LIKE BETWEEN".split())
def signature(sql):
    out=[];pos=0;word=False;gap=False
    while pos<len(sql):
        if sql.startswith(('/*','--','#'),pos):return None
        m=SQL_TOKEN.match(sql,pos)
        if not m:return None
        t=m.group();pos=m.end()
        if t.isspace():gap=True;continue
        if t=='(' and word and gap:out.append('<gap-before-call>')
        upper=t.upper();out.append(upper if upper in WORDS else t)
        word=t[0].isalpha() and upper not in WORDS;gap=False
    if out and out[-1]==';':out.pop()
    return tuple(out)
def same(a,b):
    if len(a)!=len(b):return False
    l=[signature(s) for s in a];r=[signature(s) for s in b]
    return None not in l+r and sorted(l)==sorted(r)
def classify(want,actual):
    if actual['result']!='CANDIDATE':return actual['result']
    sql=actual['sql']
    return 'EXACT' if sorted(sql)==sorted(want) else 'LEXICAL' if same(sql,want) else 'DIFFERENT'
def digest(sql):return hashlib.sha256(json.dumps(sql,ensure_ascii=False,separators=(',',':')).encode()).hexdigest()
def read_cases(path):
    with tarfile.open(path,'r:gz') as t:
        docs=[]
        for p,h in PINS.items():
            b=t.extractfile(f'soar-{COMMIT}/{p}').read()
            if hashlib.sha256(b).hexdigest()!=h:raise ValueError('upstream content mismatch: '+p)
            docs.append(b.decode())
    return extract(*docs)

def probe_missing(c,enabled):
    return bool(enabled and not c.schema and len(c.rules)==1 and c.rules[0] in NEED_SCHEMA|{'HAVING'})

def main():
    ap=argparse.ArgumentParser(description=__doc__);ap.add_argument('archive',type=Path)
    ap.add_argument('--java',default='java');ap.add_argument('--jar',type=Path,default=HERE.parents[1]/'target/mysql-plan-advisor-0.1-SNAPSHOT.jar')
    ap.add_argument('--output',type=Path);ap.add_argument('--show-line',type=int,help='print input, expected and observed SQL for one reference')
    ap.add_argument('--probe-missing-schema',action='store_true',help='diagnostic run: supply a fact-free JDBC stub for unprovisioned single metadata rules')
    args=ap.parse_args()
    frozen=HERE/'soar-rewrite-replay.csv'
    if args.output and (args.output.resolve()==frozen.resolve() or
                        args.output.exists() and frozen.exists() and args.output.samefile(frozen)):
        ap.error('use a separate output path; the historical replay is immutable')
    cases,excluded=read_cases(args.archive)
    payload=''.join(json.dumps({'statements':c.sql,'rules':c.rules,'columns':c.schema,
                                'probeMissing':probe_missing(c,args.probe_missing_schema)})+'\n' for c in cases)
    p=subprocess.run([args.java,'-XX:ActiveProcessorCount=2','-Xmx160m','-cp',str(args.jar),str(HERE/'RewriteReplay.java')],
                     input=payload,capture_output=True,encoding='utf-8',timeout=120)
    if p.returncode:raise SystemExit(p.stderr or 'replay failed')
    rows=[json.loads(s) for s in p.stdout.splitlines()]
    out=io.StringIO(newline='');w=csv.writer(out,lineterminator='\n')
    w.writerow(['test','line','entry','upstream_action','upstream_setup','local_fixture','input_count','expected_count','input_sha256','expected_sha256','candidate_sha256','local_status','result','reason'])
    counts=Counter()
    for c,a in zip(cases,rows,strict=True):
        probed=probe_missing(c,args.probe_missing_schema)
        if not probed and a['result']=='NO_CANDIDATE' and not c.schema and len(c.rules)==1 and (
                c.rules[0] in NEED_SCHEMA or c.rules==['HAVING'] and '需要当前会话的基础表列元数据' in a['reason']):
            a['result']='NEEDS_SCHEMA'
        result=classify(c.want,a);counts[result]+=1
        action='empty' if c.want==[''] else 'preserve_tokens' if same(c.sql,c.want) or c.sql==c.want else 'change_tokens'
        fixture='empty catalog probe' if probed else 'ordered columns; assumed persistent' if c.schema else 'none'
        w.writerow([c.function,c.line,'+'.join(c.rules),action,c.config,fixture,
                    len(c.sql),len(c.want),digest(c.sql),digest(c.want),digest(a['sql']) if a['sql'] else '',a['status'],result,a['reason']])
        if c.line==args.show_line:print(json.dumps({'input':c.sql,'expected':c.want,'observed':a},ensure_ascii=False,indent=2))
    if counts['ERROR']:raise SystemExit('unexpected SDK exception; no report published')
    if args.output:args.output.write_text(out.getvalue(),encoding='utf-8')
    print(f'{len(cases)} fixtures from {len(set(c.function for c in cases))} tests; {dict(sorted(counts.items()))}')
    for k,v in excluded.items():print('EXCLUDED',k,v)
if __name__=='__main__':main()

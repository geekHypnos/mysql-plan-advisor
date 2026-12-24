"""Dual executable comparison; explicitly requested unsafe previews are NOT equivalent optimizations."""
import argparse,json,subprocess,tempfile
from pathlib import Path
from oracle_rewrites import ARCHIVE,BUILDS,require_binary,COMMIT,compare,sha
from replay_workload_rewrites import read_cases,run_cases
from replay_rewrites import Case

def main():
    p=argparse.ArgumentParser(description=__doc__)
    for arg in ('archive','soar','jar','output'):p.add_argument(arg,type=Path)
    p.add_argument('--soar-build',choices=BUILDS,default='historical')
    p.add_argument('--java',default='java');a=p.parse_args()
    binary=require_binary(a.soar,a.soar_build)
    if sha(a.archive)!=ARCHIVE:raise ValueError("wrong upstream")
    cases=[c for c in read_cases(a.archive)[0] if c.rules==['ALWAYS_TRUE']]
    if len(cases)!=17:raise ValueError("wrong case set")
    for n,expr in enumerate(["10<2 OR a=1","10>2 AND a=1","'B'<'a' OR a=2","'1'=1 OR a=2","a<>b AND 2=2"]):
        sql='SELECT a FROM tbl WHERE '+expr
        cases.append(Case('IndependentByteControl',n,[sql],[],['ALWAYS_TRUE'],{}))
    for n,sql in enumerate(["UPDATE t SET a=2 WHERE 1=1","DELETE FROM t WHERE 1=1 OR k=2",
                            "UPDATE t SET a=3 WHERE 1=1 OR k=4","DELETE FROM t WHERE k=1 AND 1=1"]):
        cases.append(Case('IndependentWritePreview',n,[sql],[],['ALWAYS_TRUE'],{}))
    jar=sha(a.jar)
    def collect(cases):
        rows={}
        def observe(i,c,names,status,steps,candidates):
            if len(candidates)>1:raise ValueError("unexpected arity")
            rows[i]=candidates[0] if candidates else None
        run_cases(cases,a.jar,a.java,observe,extra_consent={'alwaystrue'})
        return [rows[i] for i in range(len(cases))]
    first=collect(cases)
    repeat=collect([Case(c.function,c.line,[candidate or c.sql[0]],[],c.rules,{}) for c,candidate in zip(cases,first,strict=True)])
    obs=[]
    for c,candidate,again in zip(cases,first,repeat,strict=True):
        with tempfile.TemporaryDirectory() as d:
            fixed=subprocess.run([str(a.soar.resolve()),'-online-dsn=','-test-dsn=','-report-type=rewrite','-rewrite-rules=alwaystrue','-query',c.sql[0]],cwd=d,check=True,text=True,capture_output=True,timeout=30).stdout.strip()
        match=compare(fixed,candidate or c.sql[0])
        if match not in ('LEXICAL','EXACT') or again is not None:raise ValueError((c.line,c.sql,fixed,candidate,again))
        obs.append(dict(source=c.function,line=c.line,sql=c.sql[0],fixed=fixed,candidate=candidate,
                        comparison=match if candidate else 'UPSTREAM_LEXICAL_IDENTITY_NO_CANDIDATE'))
    if sha(a.jar)!=jar:raise ValueError("changed build")
    a.output.write_text(json.dumps(dict(commit=COMMIT,jarSha256=jar,soarBinarySha256=binary,cases=obs),indent=1)+'\n')
if __name__=='__main__':main()

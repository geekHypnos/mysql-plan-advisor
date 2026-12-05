"""Replay fixed SOAR heuristic_test.go assertions against local static SDKs, never a database."""
import argparse
import csv
import hashlib
import io
import json
import re
import subprocess
import sys
import tarfile
import tempfile
from collections import Counter
from dataclasses import dataclass
from pathlib import Path

HERE = Path(__file__).resolve().parent
COMMIT = "c12ae96ca63adac5eda38ca07b6d0fdf33a8552b"
SHA256 = "ac6143511f43ae47b0ba272692ee95319fdd27755e72e453c6a175a613a854f8"
STRING = r'"(?:[^"\\]|\\.)*"|\x60[^\x60]*\x60'
COMMENTS = re.compile(r"("+STRING+r")|//[^\n]*|/\*[\s\S]*?\*/")
FUNCTION = re.compile(r"^func (TestRule\w+)\(t \*testing.T\) \{(.*?)^}", re.M | re.S)
TABLE = re.compile(r"\s*sqls\s*:=\s*(\[\])?(\[\])string\s*")
TOKEN = re.compile(r"\s*("+STRING+r"|[{},+])")
LOG = r'\s*common\.Log\.Debug\("(?:Entering|Exiting) function: %s", common\.GetFunctionName\(\)\)'
CHECK = r'rule\.Item\s*!=\s*"(?:OK|[A-Z]+\.\d+)"'
LOOP_HEAD = r'\s*for _, sql := range sqls(?:\[(\d+)\])? \{\s*'
ASSERTION = (r'\s*rule := q\.(Rule\w+)\(\)\s*if ('+CHECK+r'(?:\s*&&\s*'+CHECK+r')*)'
             r'\s*\{\s*t\.Error\([^\n{}]*\)\s*}')
LOOP = re.compile(LOOP_HEAD+r'q, err := NewQuery4Audit\(sql\)\s*if err == nil \{'+ASSERTION+
                  r'\s*}\s*else\s*\{\s*t\.Error\([^\n{}]*\)\s*}\s*}')
PLAIN_LOOP = re.compile(LOOP_HEAD+r'(?:q, _ := NewQuery4Audit\(sql\)|q := &Query4Audit\{Query: sql\})'+ASSERTION+r'\s*}')
# Only literal settings observed in the pinned test source; no Go evaluation or global configuration.
CONFIG = {
    "TestRuleSpaghettiQueryAlert": ("SpaghettiQueryLength","FINGERPRINT_BYTES"),
    "TestRuleInsertValues": ("MaxValueCount","VALUES_ROWS"),
    "TestRuleIn": ("MaxInCount","IN_ITEMS"),
    "TestRuleTooManyKeyParts": ("MaxIdxColsCount","KEY_PARTS"),
    "TestRuleTooManyKeys": ("MaxIdxCount","TABLE_KEYS"),
    "TestRuleTooManyFields": ("MaxColCount","TABLE_COLUMNS"),
    # Upstream changes MaxColCount here, NOT MaxTextColsCount. Keep that distinction.
    "TestRuleMaxTextColsCount": ("MaxColCount","TABLE_COLUMNS"),
}
@dataclass(frozen=True)
class Case:
    function: str
    line: int
    sql: str
    want: str
    target: frozenset
    config: tuple[str,int] | None = None

def parse_table(source, pos, depth):
    def take():
        nonlocal pos
        m=TOKEN.match(source,pos)
        if not m: raise ValueError("nonliteral table")
        pos=m.end()
        return m[1],m.start(1)
    def group(level):
        if take()[0]!="{": raise ValueError("literal table shape")
        result=[]
        while not re.match(r"\s*}",source[pos:]):
            if level==2:
                result.append(group(1))
            else:
                pieces=[]
                while True:
                    token,where=take()
                    if not pieces: start=where
                    if token.startswith('"'): pieces.append(json.loads(token))
                    elif token.startswith(chr(96)): pieces.append(token[1:-1].replace("\r",""))
                    else: raise ValueError("nonliteral SQL")
                    if not re.match(r"\s*\+",source[pos:]): break
                    take()
                result.append((start,"".join(pieces)))
            if re.match(r"\s*}",source[pos:]): break
            if take()[0]!=",": raise ValueError("literal separator")
        take()
        return result
    result=group(depth)
    return result,pos

def extract(source):
    # Keep newlines AND character offsets; do not count disabled tests or comment-like SQL text.
    clean=COMMENTS.sub(lambda m:m[1] if m[1] else re.sub(r"[^\n]"," ",m[0]),source)
    cases=[]; skipped={}
    for f in FUNCTION.finditer(clean):
        name,body=f.groups()
        try:
            entry=re.match(LOG,body)
            table=TABLE.match(body,entry.end() if entry else 0)
            if not table: raise ValueError("nonstandard setup")
            depth=2 if table[1] else 1
            data,pos=parse_table(body,table.end(),depth)
            groups=data if depth==2 else [data]
            config=None; restore=None
            if name in CONFIG:
                setting=CONFIG[name][0]
                assignment=rf"common\.Config\.{setting}\s*=\s*(\d+)\b"
                before=re.match(rf"\s*(?:(\w+) := common\.Config\.{setting}\s+)?{assignment}",body[pos:])
                if before:
                    restore=before[1];config=(setting,int(before[2]));pos+=before.end()
                elif depth==1:
                    # Only one whole-group loop; assignment dominates the callback on each iteration.
                    inner=re.match(LOOP_HEAD+r'q, err := NewQuery4Audit\(sql\)\s*if err == nil \{\s*('+assignment+r')(?=\s*rule :=)',body[pos:])
                    if inner and inner[1] is None:
                        config=(setting,int(inner[3]))
                        a,b=inner.span(2);body=body[:pos+a]+(" "*(b-a))+body[pos+b:]
            expectations={}
            while loop:=LOOP.match(body,pos) or PLAIN_LOOP.match(body,pos):
                if (loop[1] is None)!=(depth==1) or loop[2]!={"TestRuleCantBeNull":"RuleBLOBNotNull"}.get(name,name[4:]): raise ValueError("different callback or input")
                idx=int(loop[1] or 0)
                if idx in expectations: raise ValueError("multiple loops over one group")
                expectations[idx]=re.findall(r'"([^"]+)"',loop[3])
                pos=loop.end()
            if restore:
                end=re.match(rf"\s*common\.Config\.{setting} = {re.escape(restore)}\b",body[pos:])
                if not end: raise ValueError("missing matching config restore")
                pos+=end.end()
            if not re.fullmatch(LOG+r"\s*",body[pos:]) or set(expectations)!=set(range(len(groups))):
                raise ValueError("custom setup, assertion or control flow")
            codes=frozenset(c for group in expectations.values() for c in group if c!="OK")
            if not codes: raise ValueError("negative without a target code")
            for idx,group in enumerate(groups):
                want="|".join(expectations[idx])
                for offset,sql in group:
                    cases.append(Case(name,source.count("\n",0,f.start(2)+offset)+1,sql,want,codes,config))
        except ValueError as e:
            skipped[name]=str(e)
    return cases,skipped

def compare(case,actual):
    if actual.get("status","OK")!="OK": return actual["status"]
    observed=set(actual["codes"])
    # Only source-verified duplicate callbacks in the inventory; never infer by code prefix.
    alias={"TestRuleOrderByMultiDirection":{"KEY.008":"CLA.007"},
           "TestRuleNestedSubQueries":{"JOI.006":"SUB.001"}}.get(case.function,{})
    if case.want=="OK":
        relevant=case.target.union(alias.get(k,k) for k in case.target)
        return "FALSE_POSITIVE" if relevant & observed else "MATCH"
    wanted=case.want.split("|")
    if observed.intersection(wanted): return "MATCH"
    return "MAPPED_MATCH" if any(alias.get(k) in observed for k in wanted) else "MISS"

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("archive",type=Path)
    ap.add_argument("--java",default="java",help="JDK 21+ source launcher")
    ap.add_argument("--jar",type=Path,default=HERE.parents[1]/"target/mysql-plan-advisor-0.1-SNAPSHOT.jar")
    ap.add_argument("--output",type=Path,help="CSV: source references and findings, no SQL copied")
    args=ap.parse_args()
    with tarfile.open(args.archive,"r:gz") as tar:
        buf=tar.extractfile(f"soar-{COMMIT}/advisor/heuristic_test.go").read()
    if hashlib.sha256(buf).hexdigest()!=SHA256: sys.exit("unexpected upstream fixture source")
    cases,skipped=extract(buf.decode())
    if len({c.function for c in cases})+len(skipped)!=115: sys.exit("incomplete test function inventory")
    with tempfile.TemporaryFile(mode="w+",encoding="utf-8") as fixture_input:
        for c in cases:
            limits={CONFIG[c.function][1]:c.config[1]} if c.config else {}
            fixture_input.write(json.dumps({"sql":c.sql,"limits":limits})+"\n")
        fixture_input.seek(0)
        try:
            proc=subprocess.run([args.java,"-XX:ActiveProcessorCount=2","-Xmx160m","-cp",str(args.jar),str(HERE/"StaticReplay.java")],
                stdin=fixture_input,text=True,stdout=subprocess.PIPE,check=True,timeout=120)
        except subprocess.TimeoutExpired as exc:
            completed=len((exc.stdout or b"").splitlines())
            sys.exit(f"replay process timed out after {completed}/{len(cases)} answers; no report published")
    actual=[json.loads(x) for x in proc.stdout.splitlines()]
    out=io.StringIO(newline="")
    writer=csv.writer(out,lineterminator="\n")
    writer.writerow(["function","line","local_entry","upstream_expect","target_codes","observed_codes","result","upstream_config"])
    counts=Counter()
    for c,a in zip(cases,actual,strict=True):
        result=compare(c,a); counts[result]+=1
        writer.writerow([c.function,c.line,a["entry"],c.want,"|".join(sorted(c.target)),"|".join(a.get("codes",[])),result,"=".join(map(str,c.config)) if c.config else "default"])
    if args.output: args.output.write_text(out.getvalue(),encoding="utf-8")
    print(f"{len(cases)} assertions from {len({c.function for c in cases})}/115 test functions: {dict(sorted(counts.items()))}")
    for name,why in skipped.items(): print(f"NOT_REPLAYED {name}: {why}")
    if counts["ERROR"]: sys.exit("unexpected exception(s) in SDK; inspect results")

if __name__=="__main__": main()

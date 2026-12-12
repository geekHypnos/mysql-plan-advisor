"""Generate the fixed SELECT oracle fixture without touching a database."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from oracle_rewrites import BINARY, COMMIT, sha

# (rule, input, original row count in SelectEffectsIT, expect local candidate)
cases=[
    ('orderbynull', 'SELECT a,COUNT(*) AS n FROM t GROUP BY a', 4, True),
    ('orderbynull', 'SELECT a,COUNT(*) AS n FROM t GROUP BY a ORDER BY a DESC', 4, False),
    ('unionall', 'SELECT a FROM t UNION SELECT a FROM u', 5, True),
    ('unionall', 'SELECT a FROM t UNION ALL SELECT a FROM u', 12, False),
    ('rmparenthesis', 'SELECT id FROM t WHERE ((a=1 OR a=2) AND (b=3)) ORDER BY id', 2, True),
    ('rmparenthesis', 'SELECT id FROM t WHERE NOT (a=1 OR b=3) ORDER BY id', 2, False),
    ('rmparenthesis', 'SELECT t.id FROM t LEFT JOIN u ON ((t.a=u.a) AND (u.b=3 OR u.b=4)) ORDER BY t.id,u.id', 9, True),
    ('rmparenthesis', 'SELECT id FROM t WHERE (a IN (SELECT a FROM u WHERE (b=3))) ORDER BY id', 2, True),
    ('standard', "SeLeCt  id, 'a;b' AS msg, `a` FROM t WHERE b=3 ORDER BY id", 3, True),
    ('standard', "SeLeCt /* note */ id, 'a;b' AS msg FROM t ORDER BY id", 7, False),
    ('delimiter', "SELECT id, 'a;b' AS msg FROM t ORDER BY id", 7, True),
    ('delimiter', "SELECT id, 'a;b' AS msg FROM t ORDER BY id;", 7, False),
    ('innull', 'SELECT id FROM t WHERE a IN (1,NULL)', 2, False),
    ('innull', 'SELECT id FROM t WHERE a NOT IN (1,NULL)', 0, False),
    ('or2union', 'SELECT id FROM t WHERE a=1 OR b=3', 4, False),
    ('or2union', 'SELECT id FROM t WHERE a=1 OR a=2', 4, False),
    ('join2sub', 'SELECT t.a FROM t JOIN u ON t.a=u.a', 6, False),
]

def freeze(binary):
    if sha(binary)!=BINARY:raise ValueError("wrong SOAR build")
    rows=[]
    with tempfile.TemporaryDirectory() as tmp:
        for rule,sql,size,changed in cases:
            fixed=subprocess.check_output([str(binary.resolve()),"-online-dsn=","-test-dsn=",
                "-report-type=rewrite","-rewrite-rules="+rule,"-query",sql],cwd=tmp,text=True,timeout=30).strip()
            if not fixed.lower().startswith("select "):raise ValueError(("missing SELECT",rule))
            n=len(rows)+1
            rows.append(dict(id=n,rule=rule,sql=sql,fixed=fixed,ordered="ORDER BY" in sql,
                             originalRows=size,expectCandidate=changed))
    if len(rows)!=17:raise ValueError("incomplete SELECT controls")
    return dict(commit=COMMIT,soarSha256=BINARY,cases=rows)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary",type=Path)
    print(json.dumps(freeze(parser.parse_args().binary),indent=2))

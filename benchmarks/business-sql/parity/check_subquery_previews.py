"""Compare offline Java references with pinned, catalog-enabled Go callbacks, not executable candidates."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from oracle_rewrites import COMMIT, BUILDS, require_binary, sha

DIRECT = Path(__file__).resolve().parent / "direct"
PINS = {
    "subquery-join.jsonl": "c86b337c4f7089bf4303793f16af480c6ed58d39efd24d168f8c61412427efea",
    "subquery-contexts.jsonl": "a29064201b3eda46553960406386ba2dae5ec14a56342f320f9bdf11df888ae3",
}


def references():
    rows = []
    for name, digest in PINS.items():
        path = DIRECT / name
        if sha(path) != digest:
            raise ValueError("different callback reference")
        rows.extend(json.loads(s) for s in path.read_text().splitlines())
    if len(rows) != 28 or [r["input"] for r in rows[3:]] != (DIRECT / "subquery-contexts.txt").read_text().splitlines():
        raise ValueError("unexpected subquery inputs")
    return rows


def verify_recorded(preview, live, build, version, *, soar_build="historical"):
    """Check reference semantics separately from the ordinary metadata-backed rewrite."""
    if (preview["jarSha256"] != build or live["jarSha256"] != build or live["mysql"] != version
            or soar_build not in BUILDS or preview["formatterSha256"] != BUILDS[soar_build] or preview["references"] != PINS
            or preview["commit"] != COMMIT or preview["executed"] is not False):
        raise ValueError("wrong subquery evidence")
    outcomes = {"equal": [], "different": [], "1052": [], "1054": []}
    for i, (ref, text, row) in enumerate(zip(references(), preview["cases"], live["cases"], strict=True), 1):
        changed = i not in (3, 19)
        step = text["step"]
        if (text["line"] != i or row["line"] != i or text["fixed"] != ref["fixed"]
                or text["changed"] is not changed or len(text["local"]) != int(changed)
                or step["rule"] != "sub2join" or step["reasonCode"] !=
                ("CANDIDATE_GENERATED" if changed else "RULE_PRECONDITION_NOT_MET")):
            raise ValueError(("wrong subquery preview", i))
        if changed:
            loc, = step["locations"]
            predicate = ref["input"][loc["start"]:loc["end"]]
            if " IN (SELECT" not in predicate or not predicate.endswith(")") or not text["local"][0].strip():
                raise ValueError(("missing member expression", i))
        if row["checkedSameLabelsTypesRows"] is not True or row["verification"] != (
                "ANALYZE_ONLY" if i == 19 else "REWRITE_METADATA_ONLY"):
            raise ValueError(("ordinary candidate not verified", i))
        errno = 1052 if i in (10, 11, 13, 14, 23, 27) else 1054 if i in (2, 18, 20, 21) else 0
        if row["fixedErrno"] != errno or ("fixed" in row) != (errno == 0):
            raise ValueError(("wrong fixed error", i))
        if errno:
            outcomes[str(errno)].append(i)
            continue
        original = row["original"]
        expected = original
        if i == 28:
            if original != [[1]]:
                raise ValueError("lost OR precedence control")
            expected = [[1], [1], [2], [2], [None], [None]]
        elif i in (1, 4, 5, 6, 7, 12, 15, 16, 17, 25, 26):
            if len(original) != 1:
                raise ValueError(("lost duplicate control", i))
            expected = original * 2
        if sorted(map(json.dumps, expected)) != sorted(map(json.dumps, row["fixed"])):
            raise ValueError(("wrong fixed result multiset", i))
        outcomes["equal" if expected == original else "different"].append(i)
    return outcomes


def audit(binary, jar, java, *, soar_build="historical"):
    binary_hash = require_binary(binary, soar_build)
    build = sha(jar)
    refs = references()
    classes = [dict(checksum=format(i,"016X"), attribute="fingerprint",fingerprint="synthetic",query_count=1,
                    metrics={"Query_time":{"sum":"1"}},example={"query":r["input"]}) for i,r in enumerate(refs,1)]
    output = []
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        (d/"digest").write_text(json.dumps(dict(classes=classes)))
        public = subprocess.check_output([java,"-jar",str(jar.resolve()),"workload","--digest","digest","--top","28",
            "--format","json","--soar-rewrite","sub2join","--accept-soar-semantics","sub2join",
            "--include-sql","--private-report","private"],cwd=d,text=True,timeout=60)
        if "_private" in public or "private_fixture" in public:
            raise ValueError("unmasked report")
        private = {r["checksum"]:r.get("_private",{}) for r in json.loads((d/"private").read_text())["items"]}
        for i,(ref,row) in enumerate(zip(refs,json.loads(public)["items"],strict=True),1):
            if row["checksum"] != format(i,"016X") or row["verification"]["reasonCode"] != "OFFLINE_MODE" or "measurement" in row:
                raise ValueError(("unexpected routing",i))
            source = ref["input"]
            step, = row["rewriteSteps"]
            if step["rule"] != "sub2join" or step["inputSource"] != "example.query" or not step["explanation"]:
                raise ValueError(("missing source or reason",i))
            texts = private[row["checksum"]].get("candidateSql",[])
            if "EXISTS" in source:
                if texts or row.get("candidates") or step["reasonCode"] != "RULE_PRECONDITION_NOT_MET":
                    raise ValueError(("unchanged EXISTS",i))
                text = source
            else:
                c, = row["candidates"]
                text, = texts
                if (c["kind"] != "SEMANTICS_CHANGE_PREVIEW" or not c["comparisonOnly"] or c["executableDisplay"]
                        or step["reasonCode"] != "CANDIDATE_GENERATED"):
                    raise ValueError(("not reference only",i))
            formatted = subprocess.check_output([str(binary.resolve()),"-online-dsn=","-test-dsn=",
                "-report-type=rewrite","-rewrite-rules=standard","-query",text],cwd=d,text=True,timeout=30).strip()
            if formatted != ref["fixed"]:
                raise ValueError(("wrong callback",i,formatted,ref["fixed"]))
            output.append(dict(line=i,changed=bool(texts),fixed=ref["fixed"],local=texts,step=step))
    if sha(jar) != build:
        raise ValueError("mixed build")
    return dict(commit=COMMIT,jarSha256=build,formatterSha256=binary_hash,references=PINS,executed=False,cases=output)


if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary",type=Path)
    p.add_argument("jar",type=Path)
    p.add_argument("--java",default="java")
    print(json.dumps(audit(**vars(p.parse_args())),indent=2,ensure_ascii=False))

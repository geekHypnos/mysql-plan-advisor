"""Reconcile dual-server evidence with the 12 exact fixed CLI fixtures; no database access."""
import argparse
import json
from pathlib import Path
from oracle_rewrites import ARCHIVE,sha
from replay_workload_rewrites import read_cases

HERE=Path(__file__).resolve().parent

LOCAL_ROUTES = {
    904: ("sub2join", ["o.id IN (SELECT i.id FROM nullable_rows i)"], 2),
    905: ("star2columns", ["x.*"], 2),
    906: ("countstar", ["k", "k IS NOT NULL"], 1),
    907: ("insertcolumns", ["nullable_rows"], None),
    908: ("insertcolumns", ["nullable_rows"], None),
}

PROJECTIONS = {
    914: "REPLACE INTO write_target SELECT w.* FROM write_source w WHERE w.id=1 UNION ALL SELECT 2,NULL",
    915: "INSERT INTO write_target SELECT w.* FROM write_source w WHERE w.id=2",
    916: "INSERT INTO derived_target SELECT * FROM write_source",
    917: "REPLACE INTO write_target(id,v) SELECT * FROM write_source",
}


def check_projections(doc):
    rows = doc.get("writeProjectionRoutes", [])
    if len(rows) != len(PROJECTIONS) or {r["line"] for r in rows} != PROJECTIONS.keys():
        raise ValueError("missing or repeated projection")
    if doc.get("writeProjectionReads") != dict(definitions=8, zeroRowProbes=7, sampleExecutions=0, explains=0):
        raise ValueError("unexpected write projection reads")
    for row in rows:
        line = row["line"]
        sql = PROJECTIONS[line]
        if (row.get("original"), row.get("rule"), row.get("verification")) != (
                sql, "star2columns,insertcolumns", "REWRITE_METADATA_ONLY"):
            raise ValueError("wrong projection route")
        star, owner = ("*", "write_source") if line == 917 else ("w.*", "w")
        expanded = sql.replace(star, f"`{owner}`.`id`, `{owner}`.`v`")
        steps = row.get("steps", [])
        if len(steps) != 2:
            raise ValueError("incomplete chain")
        for i, rule in enumerate(("star2columns", "insertcolumns")):
            step = steps[i]
            version = 0 if line == 916 else i
            source = "/rewriteVersions/0" if version else "example.query"
            if (step.get("rule"), step.get("inputSource"), step.get("inputVersion"),
                    step.get("spanConvention")) != (rule, source, version, "UTF16_HALF_OPEN"):
                raise ValueError("wrong rewrite input")
            if line == 916 or (line == 917 and i):
                if (step.get("reasonCode") != "RULE_PRECONDITION_NOT_MET" or not step.get("explanation")
                        or "outputVersion" in step or "locations" in step):
                    raise ValueError("wrong precondition")
            else:
                text, token = (expanded, "write_target") if i else (sql, star)
                start = text.index(token)
                if (step.get("reasonCode") != "CANDIDATE_GENERATED" or step.get("outputVersion") != i+1
                        or step.get("locations") != [dict(start=start, end=start+len(token))]):
                    raise ValueError("wrong rewrite output or span")
        if line == 916:
            if ("candidate" in row or "expanded" in row or row.get("originalErrno") != 1136
                    or row.get("outcome") != "WIDTH_MISMATCH_REFUSED"):
                raise ValueError("partial rewrite on width mismatch")
            continue
        candidate = expanded if line == 917 else expanded.replace("write_target", "write_target (`id`, `v`)")
        if (row.get("expanded") != expanded or row.get("candidate") != candidate
                or row.get("outcome") != "SAME_AFFECTED_AND_STORED_ROWS"
                or (row.get("affected"), row.get("rows")) != (1 if line == 915 else 3, 2)
                or row.get("rollbackChecked") is not True
                or row.get("invisibleDefaultChecked") is not (doc["mysql"] == "8.0.44")):
            raise ValueError("projection effects mismatch")


LEFT = " FROM nullable_rows l LEFT JOIN write_target r ON l.id=r.id"
COUNT_BLOCKS = {
    918: ("SELECT COUNT(l.id) AS n, COUNT(r.id) AS matched" + LEFT, ["n", "matched"], [[3, 2]], ["l.id"]),
    919: ("SELECT COUNT(r.id) AS n" + LEFT + " WHERE r.id IS NOT NULL", ["n"], [[2]], ["r.id", "r.id IS NOT NULL"]),
    920: ("SELECT COUNT(x.k) AS n FROM nullable_rows x WHERE x.k IS NOT NULL UNION ALL "
          "SELECT COUNT(x.k) AS n FROM nullable_rows x WHERE x.k IS NULL", ["n"], [[1], [0]], ["x.k", "x.k IS NOT NULL"]),
    921: ("SELECT COUNT(r.id) FROM write_target l RIGHT JOIN nullable_rows r ON l.id=r.id",
          ["COUNT(r.id)"], [[3]], ["r.id"]),
    922: ("SELECT COUNT(r.id) AS n" + LEFT + " AND r.id IS NOT NULL", ["n"], [[2]], []),
}


def check_count_blocks(doc):
    rows = doc.get("countBlockRoutes", [])
    if len(rows) != len(COUNT_BLOCKS) or {r["line"] for r in rows} != COUNT_BLOCKS.keys():
        raise ValueError("incomplete COUNT controls")
    if doc.get("countBlockReads") != dict(definitions=7, zeroRowProbes=5, sampleExecutions=0, explains=0):
        raise ValueError("unexpected COUNT requests")
    for row in rows:
        line = row["line"]
        sql, labels, expected, parts = COUNT_BLOCKS[line]
        step = row["step"]
        if (row["original"] != sql or row["labels"] != labels or sorted(row["rows"]) != sorted(expected)
                or row["rule"] != "countstar" or step["rule"] != "countstar" or step["inputVersion"] != 0
                or step["inputSource"] != "example.query" or step["spanConvention"] != "UTF16_HALF_OPEN"):
            raise ValueError(("wrong COUNT input", line))
        if line == 922:
            if (row["outcome"] != "OUTER_NULL_EXTENSION_REFUSED" or row.get("unsafeCount") != 3
                    or "candidate" in row or "outputVersion" in step or step.get("locations")
                    or step["reasonCode"] != "RULE_PRECONDITION_NOT_MET" or "外连接" not in step["explanation"]):
                raise ValueError("ON does not exclude null-extended rows")
            continue
        replacement = "COUNT(*) AS 'COUNT(r.id)'" if line == 921 else "COUNT(*)"
        candidate = sql.replace("COUNT(" + parts[0] + ")", replacement, 1)
        locations = [dict(start=sql.index(p), end=sql.index(p)+len(p)) for p in parts]
        if (row["outcome"] != "SAME_LABELS_TYPES_AND_ROWS" or row.get("candidate") != candidate
                or row["verification"] != "REWRITE_METADATA_ONLY" or step.get("locations") != locations
                or step["reasonCode"] != "CANDIDATE_GENERATED" or step.get("outputVersion") != 1):
            raise ValueError(("incorrect COUNT rewrite", line))


COUNT_JOIN = "SELECT x.*, COUNT(y.id) AS n FROM write_source x "
OUTER = COUNT_JOIN + "LEFT JOIN write_target y ON x.id=y.id "
SELECT_CHAINS = {
    923: ("SELECT DISTINCT x.* FROM write_source x", ["id","v"], [[1,20],[2,None]]),
    924: ("SELECT DISTINCT x.* FROM nullable_rows x", ["id","k"], [[1,None],[2,2]]),
    925: (COUNT_JOIN + "JOIN nullable_rows y ON x.id=y.id GROUP BY x.id", ["id","v","n"], [[1,20,2],[2,None,1]]),
    926: (OUTER + "GROUP BY x.id", ["id","v","n"], [[1,20,1],[2,None,0]]),
    927: ("SELECT COUNT(x.id) AS n FROM write_source x", ["n"], [[2]]),
    928: ("SELECT DISTINCT `x`.`id`, `x`.`v` FROM write_source x", ["id","v"], [[1,20],[2,None]]),
    929: (OUTER + "WHERE y.id IS NOT NULL GROUP BY x.id", ["id","v","n"], [[1,20,1]]),
}


def check_select_chains(doc):
    rows = doc.get("selectProjectionRoutes", [])
    if len(rows) != len(SELECT_CHAINS) or {r["line"] for r in rows} != SELECT_CHAINS.keys():
        raise ValueError("missing or repeated SELECT projection chain")
    groups = {"distinctstar,star2columns":(3,3), "countstar,star2columns":(5,4),
              "countstar,distinctstar,star2columns":(2,2)}
    if doc.get("selectProjectionReads") != {
            name:dict(definitions=n, zeroRowProbes=m, sampleExecutions=0, explains=0)
            for name,(n,m) in groups.items()}:
        raise ValueError("unexpected SELECT metadata probes")
    for row in rows:
        line = row["line"]
        sql, labels, data = SELECT_CHAINS[line]
        if (row["original"] != sql or row["labels"] != labels or sorted(row["rows"]) != data
                or row["verification"] != "REWRITE_METADATA_ONLY" or row["outcome"] != "SAME_LABELS_TYPES_AND_ROWS"):
            raise ValueError(("incorrect original SELECT", line))
        unsafe = {924:[[1,None],[1,None],[2,2]], 926:[[1,20,1],[2,None,1]]}
        if sorted(row.get("unsafeRows", [])) != unsafe.get(line, []):
            raise ValueError(("missing unsafe comparison", line))
        rules = ["star2columns"]
        if line in (923,924,928,929):rules.append("distinctstar")
        if line in (925,926,927,929):rules.append("countstar")
        versions = []
        for name, step in zip(rules, row["steps"], strict=True):
            version = len(versions)
            source = "example.query" if not version else f"/rewriteVersions/{version-1}"
            if (step["rule"],step["inputVersion"],step["inputSource"],step["spanConvention"]) != (
                    name,version,source,"UTF16_HALF_OPEN"):
                raise ValueError(("incorrect step order or evidence source",line))
            if ((name == "star2columns" and line in (927,928)) or
                    (name == "distinctstar" and line in (924,929)) or (name == "countstar" and line == 926)):
                if (step["reasonCode"] != "RULE_PRECONDITION_NOT_MET" or not step.get("explanation")
                        or "outputVersion" in step or "locations" in step):
                    raise ValueError(("unproven rewrite",line))
                continue
            if name == "star2columns":
                pieces = ["x.*"]
                candidate = sql.replace("x.*", "`x`.`id`, `x`.`k`" if line == 924 else "`x`.`id`, `x`.`v`")
            elif name == "distinctstar":
                pieces = ["DISTINCT"]
                candidate = sql.replace("DISTINCT", "")
            else:
                pieces = ["x.id" if line == 927 else "y.id"]
                candidate = sql.replace("COUNT("+pieces[0]+")", "COUNT(*)")
                if line == 929:pieces.append("y.id IS NOT NULL")
            locations = [dict(start=sql.index(p),end=sql.index(p)+len(p)) for p in pieces]
            if (step["reasonCode"] != "CANDIDATE_GENERATED" or step.get("outputVersion") != version+1
                    or step.get("locations") != locations):
                raise ValueError(("wrong SELECT projection span",line))
            versions.append(candidate)
            sql = candidate
        if row.get("versions") != versions:
            raise ValueError(("incorrect SELECT rewrite versions",line))


def check_lifecycle(rows):
    if len(rows) != 4 or {r["line"] for r in rows} != set(range(904, 908)):
        raise ValueError("incomplete metadata lifecycle")
    for row in rows:
        line = row["line"]
        expected = dict(line=line, rule=LOCAL_ROUTES[line][0], first="CANDIDATE_GENERATED",
                        disabledSteps=0, second="RULE_PRECONDITION_NOT_MET", control="RULE_PRECONDITION_NOT_MET")
        for key, refused in (("second", line != 906), ("control", line == 907)):
            if refused:
                expected[key] = "ADMISSION:UNSUPPORTED_ONLINE_SHAPE"
                expected[key + "Preparation"] = "REJECTED_BEFORE_JDBC"
        if row != expected:
            raise ValueError(("incorrect rule or admission outcome", line))


def check_routes(doc, jar_hash, *, require_write_effects=False, require_write_projections=False, require_select_projections=False):
    if "metadataLifecycle" in doc:
        check_lifecycle(doc["metadataLifecycle"])
    if doc.get("jarSha256") != jar_hash:
        raise ValueError("local routes not generated from supplied JAR")
    if require_select_projections or "selectProjectionRoutes" in doc or "selectProjectionReads" in doc:
        check_select_chains(doc)
    if "countBlockRoutes" in doc or "countBlockReads" in doc:
        check_count_blocks(doc)
    rows = doc.get("localMetadataRoutes", [])
    chain = require_write_projections or "writeProjectionRoutes" in doc or "writeProjectionReads" in doc
    if chain:
        check_projections(doc)
    if chain or require_write_effects or any(r["line"]>=909 for r in rows):
        writes={r["line"]:r for r in rows if r["line"]>=909}
        if len(rows)!=len(LOCAL_ROUTES)+5 or set(writes)!=set(range(909,914)):
            raise ValueError("missing or repeated write effect")
        for line,r in writes.items():
            if r["rule"]!="insertcolumns" or ((chain or line!=913) and r["verification"]!="REWRITE_METADATA_ONLY"):
                raise ValueError("wrong write route")
            if line==912 or (line==913 and not chain):
                if "candidate" in r or (line==912 and (r["outcome"],r["originalErrno"])!=("WIDTH_MISMATCH_REFUSED",1136)) or (
                        line==913 and r["outcome"]!="UNSUPPORTED_ONLINE_SHAPE"):
                    raise ValueError("incorrect write refusal")
                continue
            if (r["outcome"]!="SAME_AFFECTED_AND_STORED_ROWS" or r["rollbackChecked"] is not True or
                    (r["affected"],r["rows"])!={909:(2,3),910:(3,2),911:(2,2),913:(3,2)}[line] or not r["candidate"] or
                    (line==913 and r["candidate"]!="REPLACE INTO write_target (`id`, `v`) SELECT 1,20 UNION ALL SELECT 2,NULL") or
                    r["invisibleDefaultChecked"] is not (doc["mysql"]=="8.0.44" and line!=911)):
                raise ValueError("write effect mismatch")
        rows=[r for r in rows if r["line"]<909]
    if len(rows) != len(LOCAL_ROUTES) or {r["line"] for r in rows} != LOCAL_ROUTES.keys():
        raise ValueError("missing or repeated local route")
    for row in rows:
        rule, pieces, n = LOCAL_ROUTES[row["line"]]
        if (row.get("rule"), row.get("verification"), row.get("fragments")) != (rule, "REWRITE_METADATA_ONLY", pieces):
            raise ValueError(("wrong route or evidence fragment", row["line"]))
        if n is None:
            if row.get("outcome") != "EXACT_WRITE_PREVIEW_ONLY" or "resultRows" in row:
                raise ValueError("write only permits preview")
        elif row.get("outcome") != "SAME_LABELS_TYPES_AND_ROWS" or row.get("resultRows") != n:
            raise ValueError("missing SELECT result comparison")

def audit(archive,evidence,jar=None,require_write_effects=False, require_write_projections=False, require_select_projections=False):
    if (require_write_effects or require_write_projections) and jar is None:raise ValueError("provide a JAR for write effect checks")
    if sha(archive)!=ARCHIVE:raise ValueError("wrong source archive")
    cases,_=read_cases(archive)
    oracle=json.loads((HERE/'rewrite-cli-offline.json').read_text())
    selected=[]
    for c,r in zip(cases,oracle['fixtures'],strict=True):
        if c.line!=r['line']:raise ValueError("fixture line mismatch")
        if r['comparison']=='NO_LOCAL_CANDIDATE' and r['upstreamVsInput']=='DIFFERENT':
            if len(c.sql)!=1 or len(r['rules'])!=1:raise ValueError("expected single-rule, single-query input")
            selected.append(dict(line=c.line,sql=c.sql[0],fixed=r['fixedStdout'],rule=r['rules'][0]))
    fixture=HERE.parents[2]/'src/test/resources/fixtures/soar-metadata-12.json'
    if len(selected)!=12 or selected!=json.loads(fixture.read_text()):raise ValueError("not the frozen twelve")
    builds=set()
    chains=set()
    count_blocks=set()
    select_chains=set()
    jar_hash=sha(jar) if jar is not None else None
    for version in ('8.0.20','8.0.44'):
        d=json.loads((evidence/(version+'-metadata-rewrites.json')).read_text())
        if d['mysql']!=version:raise ValueError("wrong server")
        builds.add(d['jarSha256'])
        chains.add('writeProjectionRoutes' in d)
        count_blocks.add('countBlockRoutes' in d)
        select_chains.add('selectProjectionRoutes' in d)
        if require_select_projections or jar_hash is not None or any(key in d for key in ("writeProjectionRoutes","writeProjectionReads","countBlockRoutes","countBlockReads","selectProjectionRoutes","selectProjectionReads")):
            check_routes(d, jar_hash or d["jarSha256"], require_write_effects=require_write_effects,
                         require_write_projections=require_write_projections, require_select_projections=require_select_projections)
        rows={r['line']:r for r in d['cases']}
        if len(d['cases'])!=len(rows) or set(rows)!={c['line'] for c in selected}:raise ValueError("missing fixtures")
        for ref in selected:
            i=ref['line'];r=rows[i]
            if r['rule']!=ref['rule']:raise ValueError(i)
            if i in (329,333):
                expected=(1056,1056,'AGGREGATE_GROUP_ORDINAL') if i==329 else (1054,1064,'UNRESOLVED_COUNT_QUALIFIER')
                if (r['originalErrno'],r['fixedErrno'],r['verification'])!=expected or 'candidate' in r:raise ValueError(i)
            else:
                if (r['originalErrno'],r['fixedErrno'])!=(0,0) or r['fixedVsOriginal']!=r['outcome'] or r['outcome']!='SAME_LABELS_TYPES_AND_ROWS' or not r['candidate']:raise ValueError(i)
                if ref['rule']=='or2in':
                    if r['measuredPairs']!=8 or r['counterSource']!='performance_schema.events_statements_history':raise ValueError(i)
                    for side in ('before','after'):
                        metrics=r[side]
                        if not metrics['accessPlan'] or not all('path' in n for n in metrics['accessPlan']):raise ValueError(i)
                        if metrics['rowsExaminedMedian'] is None:
                            if not metrics.get('unavailableReason'):raise ValueError(i)
                        elif metrics['rowsExaminedMedian']<0:raise ValueError(i)
        if len(d['independentControls'])!=3 or {r['line'] for r in d['independentControls']}!={901,902,903}:raise ValueError("control coverage")
        controls={r['line']:r for r in d['independentControls']}
        if controls[901].get('count')!=3 or controls[901]['outcome']!='PROVEN_NON_NULL_CANDIDATE':
            raise ValueError("lost valid count control")
        for line,expected in ((902,1),(903,2)):
            r=controls[line]
            if (r.get('originalCount'),r.get('contrastCount'))!=(expected,3) or not r.get('publicReason'):
                raise ValueError("lost non-equivalence witness")
    if len(builds)!=1:raise ValueError("different builds")
    if len(select_chains) != 1:raise ValueError("inconsistent SELECT projection chains")
    if select_chains == {True}:print("7 SELECT projection sequences x 2 versions")
    if len(count_blocks) != 1:raise ValueError("inconsistent COUNT controls across versions")
    if count_blocks == {True}:print("4 COUNT rewrites and 1 outer join control x 2 versions")
    if len(chains) != 1:raise ValueError("inconsistent projection routes across versions")
    if chains == {True}: print("7 paired write effects and 2 width controls x 2 versions")
    elif require_write_effects:print("3 paired write effects and 2 refusal controls x 2 versions")
    if jar_hash is not None:print("5 packaged local metadata routes x 2 versions match supplied build")
    print("12 exact inputs x 2 MySQL versions; 10 three-way comparisons, 2 invalid originals per version; 3 independent controls per version; JAR "+builds.pop())

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('archive',type=Path);p.add_argument('--evidence',type=Path,default=HERE/'dual-mysql')
    p.add_argument("--require-local-routes-for-jar",type=Path,help="also require the five newer workload routes from this exact build")
    p.add_argument("--require-write-effects",action="store_true")
    p.add_argument("--require-write-projections",action="store_true")
    p.add_argument("--require-select-projections",action="store_true")
    a=p.parse_args();audit(a.archive,a.evidence,a.require_local_routes_for_jar,a.require_write_effects,a.require_write_projections,a.require_select_projections)

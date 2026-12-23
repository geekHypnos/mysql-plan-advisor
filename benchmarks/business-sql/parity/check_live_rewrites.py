"""Cross-check recorded workload observations, not a universal equivalence verdict."""
import argparse
import contextlib
import sys
import json
from pathlib import Path
from check_or_writes import check_effects, check_join_effects
from check_metadata_rewrites import audit as metadata_audit, check_routes
from check_rewrite_lifecycle import SAMPLES
from freeze_select_effects import cases as select_cases
from oracle_rewrites import BINARY,BUILDS,COMMIT,sha

HERE=Path(__file__).resolve().parent
FIXTURE=HERE.parents[2]/"src/test/resources/fixtures/soar-select-effects.json"


def require(condition,why):
    if not condition:raise ValueError(why)


def audit(evidence,build,*,soar_build="historical"):
    fixture=json.loads(FIXTURE.read_text())
    require((fixture["commit"],fixture["soarSha256"])==(COMMIT,BINARY),"wrong SELECT oracle")
    require([(x["rule"],x["sql"],x["originalRows"],x["expectCandidate"]) for x in fixture["cases"]]==select_cases,
            "SELECT input set changed")
    ddl=json.loads((evidence/"ddl-effects.json").read_text())
    require((ddl["commit"],ddl["soarSha256"],ddl["jarSha256"])==(COMMIT,BUILDS[soar_build],build),"wrong DDL oracle")
    versions=("8.0.20","8.0.44")
    require([d["mysql"] for d in ddl["versions"]]==list(versions),"wrong DDL versions")
    by_version={}
    for v,db in zip(versions,ddl["versions"],strict=True):
        observed={}
        def read(name):
            doc=json.loads((evidence/f"{v}-{name}.json").read_text())
            require((doc["mysql"],doc["jarSha256"])==(v,build),("wrong run",v,name))
            return doc
        def add(rule,source,key):
            entry=observed.setdefault(rule,dict(source=source,ids=[]))
            require(entry["source"]==source and key not in entry["ids"],("duplicate case",rule,key))
            entry["ids"].append(key)

        selects=read("select-effects")
        require(selects["fixtureSha256"]==sha(FIXTURE) and selects["soarSha256"]==BINARY,"SELECT source changed")
        for case,row in zip(fixture["cases"],selects["cases"],strict=True):
            rule=case["rule"]
            for field in ("rule","id","ordered","originalRows"):require(row[field]==case[field],field)
            require(row["matchesFixed"] is True and bool(row.get("candidate"))==case["expectCandidate"]
                    and len(row["labels"])==len(row["jdbcTypes"])>0,("incomplete projection",row["id"]))
            if rule=="unionall" and case["expectCandidate"]:
                require((row["originalRows"],row["outputRows"],row["nullRows"],row["outcome"])==
                        (5,12,2,"DUPLICATES_PRESERVED_NOT_EQUIVALENT"),"lost UNION counterexample")
            else:
                require(row["originalRows"]==row["outputRows"] and row["outcome"]=="SAME_LABELS_TYPES_AND_ROWS",
                        ("changed result",row["id"]))
            add(rule,"select-effects",row["id"])

        if "formatLabels" in selects:
            from check_surface import check_labels, check_report
            surface=json.loads((evidence/'surface.json').read_text())
            for name, lines in check_report(surface,build,soar_build=soar_build).items():
                observed[name]['surfaceLines']=lines
            observed["standard"]["labelControlIds"]=check_labels(selects["formatLabels"])
        meta=read("metadata-rewrites")
        check_routes(meta, build, require_write_effects=True)
        for field in ("cases","independentControls","localMetadataRoutes"):
            for row in meta[field]:add(row["rule"],"metadata-rewrites",row["line"])
        for row in meta.get("metadataLifecycle", []):
            observed[row["rule"]]["lifecycle"]=row
        for row in meta.get("countBlockRoutes", []):add(row["rule"],"metadata-rewrites",row["line"])
        for row in meta.get("writeProjectionRoutes", []) + meta.get("selectProjectionRoutes", []):
            for step in row["steps"]:add(step["rule"],"metadata-rewrites",row["line"])
        if "metadataLifecycle" in meta:
            from check_subquery_previews import verify_recorded
            preview=json.loads((evidence/"subquery-references.json").read_text())
            observed["sub2join"]["fixedReferenceResults"]=verify_recorded(preview,read("subqueries"),build,v,soar_build=soar_build)
        previews=read("preview-dml")
        if "orWriteEffects" in previews:
            observed["or2in"]["previewDmlIds"]=check_effects(previews["orWriteEffects"])
        if "orJoinEffects" in previews:
            observed["or2in"]["previewJoinIds"]=check_join_effects(previews["orJoinEffects"])
        for row in previews["cases"]:
            require(row["equalReadProjection"] is True and row["fixtureDataRestored"] is True,"missing DML check")
            add("dml2select","preview-dml",row["line"])
        require(set(observed["dml2select"]["ids"])=={537,543,546,552,555,573,576},"lost DML case")
        for row in read("fixed-true")["cases"]:
            require(row["original"]==row["defaultCandidate"]==3 and
                    row["fixedCli"]==row["explicitPreview"]==(1 if row["line"]==485 else 0),"lost true-filter witness")
            add("alwaystrue","fixed-true",row["line"])
        require(set(observed["alwaystrue"]["ids"])=={453,457,465,485},"lost true-filter case")
        for stage in read("mergealter")["stages"]:
            require(len(stage["tables"])==2 and all(t["equalRows"] and t["equalShowCreate"] and t["rowCount"]==2
                    for t in stage["tables"]),"ALTER state differs")
            add("mergealter","mergealter",stage["stage"])
        require(observed["mergealter"]["ids"]==[0,1,2],"missing ALTER stage")
        for rule,effect in db["effects"].items():
            require(effect["equalsFixed"] is True,"DDL callback differs")
            require((effect["original"]==effect["preview"])==(rule=="intwidth"),("lost DDL side effect",rule))
            add(rule,"ddl-effects",rule)
        require(set(observed)==set(SAMPLES),("missing rule",set(SAMPLES)-set(observed)))
        by_version[v]=observed
    require(by_version[versions[0]]==by_version[versions[1]],"different fixture inventory")
    return by_version[versions[0]]


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("archive","evidence","jar"):p.add_argument(name,type=Path)
    args=p.parse_args()
    with contextlib.redirect_stdout(sys.stderr):
        metadata_audit(args.archive,args.evidence,args.jar,True)
    print(json.dumps(audit(args.evidence,sha(args.jar)),indent=2,sort_keys=True))

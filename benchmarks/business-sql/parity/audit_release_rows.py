"""Bind all 188 frozen gates to current evidence, distinguishing observations from release verdicts."""
from collections import Counter
import csv
import json
from pathlib import Path
from check_diagnostic_pairs import PAIRS, UNMASKED, groups
from check_levels import audit
from oracle_rewrites import BINARY, COMMIT, sha

HERE=Path(__file__).resolve().parent


def final_pairs(pairs, isolated=False):
    if pairs["pairs"]!=len(PAIRS) or pairs["liveMysql"] is not False:
        raise ValueError("invalid pair header")
    by_rule={}
    masks = {codes[0]: mask for codes, mask in groups(True)} if isolated else {}
    for r in pairs["cases"]:
        code=r["rule"]
        context,on,off=PAIRS[code]
        index="positive" if r["positive"] else "negative"
        pair=by_rule.setdefault(code,{})
        flags=["-ignore-rules=SUB.001"] if code in UNMASKED else []
        if isolated:
            flags=["-ignore-rules="+masks[code]]
            if set(r["upstream"])-{code}:raise ValueError("foreign rule in isolated result: "+code)
        if (type(r["positive"]) is not bool or index in pair or r["flags"]!=flags
            or r["sql"]!=context.format(on if r["positive"] else off)
            or r["problems"] or r["positive"]!=(code in r["upstream"])
            or sorted(map(tuple,r["workload"]))!=sorted(r["upstream"].items())
            or r["positive"]!=bool(r["locations"])):
            raise ValueError("broken diagnostic pair: "+code)
        for loc in r["locations"]:
            if loc["source"]=="example.query" and not 0<=loc["span"]["start"]<loc["span"]["end"]<=len(r["sql"]):
                raise ValueError("invalid source span: "+code)
        pair[index]=r["sql"]
    if set(by_rule)!=set(PAIRS) or any(len(p)!=2 for p in by_rule.values()):raise ValueError("incomplete pair inventory")
    return by_rule


def special_pairs(balance):
    """Keep callback and dictionary transcripts separate from final-CLI pairs."""
    from direct import replay_domains as domains, replay_metadata_rules as metadata
    from direct import replay_text_routes as routes, replay_fixed_group_keys as groups, replay_ordered_targets as ordered

    def checked(name,path):
        report=balance[name]
        if report["jarSha256"]!=balance["jarSha256"] or report["referenceSha256"]!=sha(path):
            raise ValueError("mixed special evidence: "+name)
        return report

    def records(path):
        return [json.loads(line) for line in path.read_text().splitlines()]

    def pair(rows,code,on,off):
        if rows[on]["code"]!=code or rows[off]["code"]!="OK":raise ValueError("wrong polarity: "+code)
        return {"positive":rows[on],"negative":rows[off]}

    op=checked("orderedTargetReplay",ordered.REFERENCE)
    refs=records(ordered.REFERENCE)
    if op["executed"] is not False or op["pair"]!={name:[refs[i]["sql"],refs[6]["sql"]]
            for name,i in (("positive",1),("negative",10))}:
        raise ValueError("ordered pair mismatch")
    group=checked("groupKeyCallbackReplay",groups.REFERENCE)
    domain=checked("comparisonDomainReplay",domains.REFERENCE)
    meta=checked("metadataCallbackReplay",metadata.REFERENCE)
    text=checked("textRouteReplay",routes.REFERENCE)
    for path in (metadata.KEYS,metadata.LOBS,routes.DELIM,routes.COLLATE):
        hashes=meta["upstreamReferences"] if path in (metadata.KEYS,metadata.LOBS) else text["callbackReferenceHashes"]
        if hashes[path.name]!=sha(path):raise ValueError("callback input changed")
    dc=domains.cases()
    gc=records(groups.REFERENCE)
    if (domain["transcripts"]!=len(dc) or group["callbackCases"]!=len(gc)
        or group["missingCatalogCases"]!=1 or meta["unconfirmedCases"]!=4
        or meta["primaryKeyCases"]!=2*len(records(metadata.KEYS)) or meta["lobDefinitionPairs"]!=len(records(metadata.LOBS))
        or text["directDelimiterCases"]!=len(records(routes.DELIM)) or text["directCollationCases"]!=len(records(routes.COLLATE))):
        raise ValueError("incomplete callback inputs")
    return {
        "ALT.002":op["pair"],
        "ARG.003":pair([dict(s,code="ARG.003" if hit else "OK") for s,hit,*_ in dc],"ARG.003",5,6),
        "GRP.001":pair(gc,"GRP.001",4,3),
        "CLA.016":pair(records(metadata.KEYS),"CLA.016",0,4),
        "COL.007":pair(records(metadata.LOBS),"COL.007",1,3),
        "LIT.004":pair(records(routes.DELIM),"LIT.004",0,1),
        "TBL.008":pair(records(routes.COLLATE),"TBL.008",9,8),
    }


def rewrite_checks(report,build):
    from check_rewrite_lifecycle import SAMPLES,validate
    if (report["commit"],report["jarSha256"],report["soarSha256"],report["liveMysql"])!=(COMMIT,build,BINARY,False):
        raise ValueError("mixed rewrite lifecycle evidence")
    records={}
    for r in report["cases"]:
        rule=r["rule"]
        if (rule in records or r["sql"]!=SAMPLES[rule] or r["disabled"]["steps"]
                or any(r[k]["outputs"] for k in ("disabled","negative","repeat"))
                or (not r["first"]["outputs"] and r["repeat"]!=r["first"])):
            raise ValueError("invalid rewrite lifecycle: "+rule)
        validate(r)
        records[rule]=r["comparison"]
    if set(records)!=set(SAMPLES):raise ValueError("missing rewrite controls")
    return records


def audit_rows(root):
    def load(name):return json.loads((root/name).read_text())
    balance=load("acceptance-balance.json")
    corpus=load("diagnostics.json")
    pairs=load("balance-controls/diagnostic-pairs.json")
    if (any(d["commit"]!=COMMIT or d["jarSha256"]!=balance["jarSha256"] for d in (balance,corpus,pairs))
        or pairs["soarSha256"]!=BINARY or corpus["soarBinarySha256"]!=BINARY):
        raise ValueError("mixed evidence")
    audit(corpus["fixtures"])
    with (HERE/"current-entrypoints.csv").open() as f:
        frozen=list(csv.reader(f))[1:]
    gates={(r[0],r[1]):(r[3],r[-1]) for r in frozen}
    if len(gates)!=188 or len(frozen)!=188:raise ValueError("invalid gate inventory")
    lifecycle=rewrite_checks(load("balance-controls/rewrite-lifecycle.json"),balance["jarSha256"])
    by_rule=final_pairs(pairs)
    special=special_pairs(balance)
    if set(by_rule)&set(special):raise ValueError("duplicate route")
    rows=[]
    for item in balance["items"]:
        group,key=item["category"],item["key"]
        if gates.pop((group,key))!=(item["entry"],item["releaseCriterion"]):raise ValueError(key)
        evidence=item["supplementedStatus"]
        if group=="diagnostics":
            if key in by_rule:
                evidence="CONFIGURED_FINAL_CLI_PAIR" if key in UNMASKED else "SINGLE_EDIT_FINAL_CLI_PAIR"
            elif key in special:
                evidence="SPECIAL_ROUTE_PAIR"
            elif item["entry"]=="workload":
                evidence="NEEDS_PAIR_REVIEW"
        rows.append(dict(category=group,key=key,entry=item["entry"],observation=item["supplementedStatus"],
                         review=evidence,pair=by_rule.get(key,special.get(key)),criterion=item["releaseCriterion"]))
        if group=="rewrites":
            rows[-1]["offlineLifecycle"]=lifecycle.pop(key)
    if gates or lifecycle:raise ValueError("missing gates")
    return dict(commit=COMMIT,jarSha256=balance["jarSha256"],entries=Counter(r["entry"] for r in rows),
                diagnosticReview=Counter(r["review"] for r in rows if r["category"]=="diagnostics"),rows=rows)


if __name__=="__main__":
    import sys
    print(json.dumps(audit_rows(Path(sys.argv[1])),ensure_ascii=False,indent=1))

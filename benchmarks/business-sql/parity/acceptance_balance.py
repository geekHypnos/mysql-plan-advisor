"""Join current-build offline observations to the inventory, never as release signoff."""
import argparse
import csv
import json
from collections import Counter
from pathlib import Path

from verify_name_history import archived, check_history
from verify_fixed_projection import checkpoint
from positive_coverage import coverage
from check_levels import audit
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, compare, sha

HERE = Path(__file__).resolve().parent


def load(p):
    return json.loads(p.read_text())


def identity(rows, fields):
    keys = [tuple(tuple(row[k]) if isinstance(row[k], list) else row[k] for k in fields) for row in rows]
    if len(keys) != len(set(keys)):
        raise ValueError("duplicate fixture identity")
    return set(keys)


def build(d, r, jar_hash):
    for report in (d, r):
        if (report["commit"], report["soarBinarySha256"], report["jarSha256"]) != (COMMIT, BINARY, jar_hash):
            raise ValueError("mixed build or upstream revision")
    if d["workloadPolicy"] != "SOAR-c12ae96" or r["archiveSha256"] != ARCHIVE:
        raise ValueError("wrong oracle configuration")
    for rows, filename, keys, count in [
        (d["fixtures"], "oracle-policy-levels.json", ["fixtureId", "inputSha256", "fingerprintSha256"], 349),
        (r["fixtures"], "rewrite-cli-offline.json", ["line", "inputSha256", "rules"], 90),
    ]:
        if len(rows) != count or identity(rows, keys) != identity(load(HERE/filename)["fixtures"], keys):
            raise ValueError("changed fixture denominator")
    diag_stats = audit(d["fixtures"])
    hist = Counter()
    for row in r["fixtures"]:
        result = row["comparison"]
        local = row["candidateSql"]
        if row["exitCode"] != 0: expected = "CLI_ERROR"
        elif not row["fixedStdout"]: expected = "NO_OUTPUT"
        elif row["upstreamVsInput"] == "BATCH_OUTPUT": expected = "BATCH_OUTPUT"
        elif not local: expected = "NO_LOCAL_CANDIDATE"
        elif len(local) != 1: expected = "OUTPUT_ARITY_DIFFERS"
        else: expected = compare(row["fixedStdout"], local[0])
        if result != expected: raise ValueError("inconsistent rewrite result")
        hist[result] += 1
    if hist != Counter(r["counts"]): raise ValueError("inconsistent counts")
    rows = []
    with (HERE/"current-entrypoints.csv").open() as f:
        for category, key, _, entry, _, criterion in list(csv.reader(f))[1:]:
            ids = [x["fixtureId"] for x in d["fixtures"] if category == "diagnostics" and
                   any(y["id"] == key for y in x["upstream"][0]["rules"])]
            singles = {str(x["line"]): x["comparison"] for x in r["fixtures"]
                       if category == "rewrites" and x["rules"] == [key]}
            if entry.startswith("上游"): status = "UPSTREAM_INACTIVE_OR_NOOP"
            elif ids: status = "CODE_AND_LEVEL_OBSERVED"
            elif singles: status = "SINGLE_RULE_REPLAY_OBSERVED"
            else: status = "OUTSIDE_THESE_TWO_REPLAYS"
            rows.append(dict(category=category, key=key, entry=entry, offlineStatus=status,
                             diagnosticFixtures=ids, singleRuleComparisons=singles, releaseCriterion=criterion))
    if len(rows)!=188 or len({(x["category"], x["key"]) for x in rows})!=188:
        raise ValueError("incomplete inventory")
    return dict(commit=COMMIT, jarSha256=jar_hash, scope="固定版默认诊断与离线改写回放；非全量验收或缺陷数",
                diagnostics=diag_stats, rewriteFixtures=dict(hist),
                noCandidateByUpstreamVsInput=dict(Counter(x["upstreamVsInput"] for x in r["fixtures"]
                    if x["comparison"]=="NO_LOCAL_CANDIDATE")),
                inventoryCounts=dict(Counter(x["offlineStatus"] for x in rows)), items=rows)


def supplement(balance, corpus, thresholds, unmasked, rewrites):
    """Credit only direct positive observations; preserve the two-replay baseline."""
    if corpus["jarSha256"]!=balance["jarSha256"] or rewrites["jarSha256"]!=balance["jarSha256"]:
        raise ValueError("mixed control build")
    if rewrites["soarBinarySha256"]!=BINARY or rewrites["commit"]!=COMMIT:
        raise ValueError("wrong rewrite reference")
    registry={row["key"] for row in balance["items"] if row["category"]=="diagnostics"}
    observed=coverage(registry,corpus,thresholds,unmasked)
    evidence={}
    for label,report,golden in [("thresholds",thresholds,"threshold-controls.json"),
                                ("unmasked",unmasked,"unmasked-controls.json"),
                                ("single-rewrites",rewrites,"rewrite-single-controls.json")]:
        # The checked-in controls fix SQL, configuration-specific expected hits,
        # levels and first/repeat outputs. Never use their historical JAR as
        # evidence for the current one: the supplied report must pass both checks.
        if report["controls"]!=load(HERE/golden)["controls"]:
            raise ValueError("control content differs from reviewed expectation: "+label)
        for n,row in enumerate(report["controls"],1):
            if label=="single-rewrites":
                key=row["control"].split(":")[0]
                evidence.setdefault(("rewrites",key),[]).append(dict(suite=label,case=row["control"],result=row["comparison"]))
            else:
                for key in row["fixed"]:
                    evidence.setdefault(("diagnostics",key),[]).append(dict(suite=label,case=n,level=row["verifiedLevels"][key]))
    rows=[]
    for row in balance["items"]:
        controls=evidence.get((row["category"],row["key"]),[])
        status=row["offlineStatus"]
        if status=="OUTSIDE_THESE_TWO_REPLAYS":
            status="DIRECT_CONTROL_OBSERVED" if controls else "OUTSIDE_REPLAY_AND_CONTROLS"
        rows.append(dict(row,directControls=controls,supplementedStatus=status))
    return dict(balance,items=rows,diagnosticCoverage=observed,
                supplementedCounts=dict(Counter(row["supplementedStatus"] for row in rows)),
                supplementScope="同一构建的阈值、忽略策略和单规则改写专项；非发布验收。")


def projection_evidence(balance, reports):
    versions=("8.0.20","8.0.44")
    links=[]
    for version,report in zip(versions,reports,strict=True):
        raw=HERE/"dual-mysql"/f"{version}-upstream-projected.json"
        source=load(raw)
        if (report["mode"]!="OFFLINE_REPLAY_OF_ARCHIVED_MYSQL_OBSERVATION" or
            report["mysql"]!=version or source["mysql"]!=version or
            source["soarSha256"]!=BINARY or report["upstreamBinarySha256"]!=BINARY or
            report["testedJarSha256"]!=balance["jarSha256"] or report["upstreamObservationSha256"]!=sha(raw) or
            len(report["steps"])!=3):
            raise ValueError("mismatched projection provenance")
        for i,(step,observation) in enumerate(zip(report["steps"],source["steps"],strict=True)):
            present=checkpoint(observation,i)
            if (step["afterStatement"]!=i or step["upstreamAddIndex"] is not present or step["executed"] is not False
                or step["columns"]!=(["state"] if present else []) or
                step["cliReason"]!=("CANDIDATE_GENERATED" if present else "NO_NEW_CANDIDATE")):
                raise ValueError("mismatched projection evidence")
        links.append(f"projection-{version}.json")
    rows=[dict(row,supplementedStatus="ARCHIVED_DB_CHECKPOINT_REPLAY",projectionReports=links)
          if (row["category"],row["key"])==("indexes","I21") else row for row in balance["items"]]
    return dict(balance,items=rows,supplementedCounts=dict(Counter(x["supplementedStatus"] for x in rows)),
                projectionScope="I21：当前 CLI 离线重放历史双版本索引增删检查点；不是重新运行真库，也不是 I21 全场景验收。")


def name_evidence(balance,report):
    if (report["testedJarSha256"]!=balance["jarSha256"] or report["mode"]!="OFFLINE_CONDITIONAL_INDEX_NAME_REPLAY"
        or report["archives"]!={v:archived(v) for v in ("8.0.20","8.0.44")} or len(report["histories"])!=2):
        raise ValueError("mismatched I20 evidence")
    for i,history in enumerate(report["histories"]):check_history(history,i)
    rows=[dict(row,supplementedStatus="ARCHIVED_DB_NAME_HISTORY_REPLAY",nameHistoryReport="name-history.json")
          if (row["category"],row["key"])==("indexes","I20") else row for row in balance["items"]]
    return dict(balance,items=rows,supplementedCounts=dict(Counter(x["supplementedStatus"] for x in rows)),
                nameHistoryScope="I20：当前构建预测重名；真实 1061 来自历史双版本执行，不是本次执行。")


def noenv_evidence(balance, jar, java):
    from direct.replay_index_noenv import replay
    if sha(jar)!=balance["jarSha256"]:raise ValueError("mixed noenv build")
    counts=replay(jar,java)
    if sha(jar)!=balance["jarSha256"]:raise ValueError("noenv build changed during replay")
    rows=[dict(row,supplementedStatus="DIRECT_NOENV_INDEX_REPLAY") if
          row["category"]=="indexes" and row["key"] in ("I01","I02") else row for row in balance["items"]]
    return dict(balance,items=rows,supplementedCounts=dict(Counter(x["supplementedStatus"] for x in rows)),
                noenvIndexReplay=dict(jarSha256=balance["jarSha256"],reference="direct/index-noenv.jsonl",
                    referenceSha256=sha(HERE/"direct/index-noenv.jsonl"),counts=counts,
                    scope="I01/I02：SELECT 和写语句读侧的无字典回放；固定显示 DDL 与来源表建议分开，不证明目录检查或优化收益。"))


def direct_evidence(balance, jar, java, *, runner, reference, item=None, items=None, status, report, scope):
    if sha(jar)!=balance["jarSha256"]:raise ValueError("mixed direct-control build")
    result=runner(jar,java)
    if sha(jar)!=balance["jarSha256"]:raise ValueError("direct-control build changed during replay")
    keys={item} if items is None else set(items)
    matches=Counter((r["category"],r["key"]) for r in balance["items"] if (r["category"],r["key"]) in keys)
    if matches!=Counter(keys):raise ValueError("missing or duplicate direct-control item")
    rows=[dict(r,supplementedStatus=status) if (r["category"],r["key"]) in keys else r for r in balance["items"]]
    return dict(balance,items=rows,supplementedCounts=dict(Counter(x["supplementedStatus"] for x in rows)),
                **{report:dict(**result,jarSha256=balance["jarSha256"],referenceSha256=sha(reference),scope=scope)})


def ordered_target_evidence(balance, jar, java):
    from direct.replay_ordered_targets import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("diagnostics","ALT.002"),
        status="ORDERED_TARGET_REPLAY",report="orderedTargetReplay",
        scope="独立有序输入：对照固定版改写分支按 AST 计数的目标，不是默认单条诊断回放，也不授权 DDL 合并。")


def direct_group_evidence(balance, jar, java):
    from direct.replay_group import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("dispatch","P19"),
        status="DIRECT_GROUP_CALLBACK_REPLAY",report="directGroupReplay",
        scope="未注册函数：默认未启用；显式离线请求核对候选、原文位置、无候选原因；不执行或证明等价。")


def conflict_evidence(balance, jar, java):
    from direct.replay_conflicts import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("dispatch","P16"),
        status="CONFLICT_SET_REPLAY",report="conflictReplay",
        scope="固定冲突函数涉及的 11 个编号的所有子集，另查两个 SQL 在默认及忽略优先规则时的结果和抑制证据。")


def ignore_evidence(balance, jar, java):
    from direct.replay_ignore import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("dispatch","P15"),
        status="IGNORE_BLACKLIST_REPLAY",report="ignoreBlacklistReplay",
        scope="固定版 CLI 的忽略前缀、OK 显示和指纹黑名单；原文黑名单另计为本地扩展。")


def screen_evidence(balance, jar, java):
    from direct.replay_screen import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("dispatch",f"P{i:02}") for i in range(1,6)],
        status="PLAN_SCREEN_CALLBACK_REPLAY",report="planScreenReplay",
        scope="固定版内部计划告警回调与打包 SDK：传统行及 JSON 表节点、位置和值；合成输入，不是实际执行计划或 JDBC 验收。")


def glossary_evidence(balance, jar, java):
    from direct.replay_glossary import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("dispatch","P06"),
        status="FIXED_GLOSSARY_REPLAY",report="glossaryReplay",
        scope="固定版解释词条、顺序和高亮，原始行位置；不是线上 EXPLAIN 采集或性能证据。")


def domain_evidence(balance, jar, java):
    from direct.replay_domains import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("diagnostics","ARG.003"),("indexes","I10")],
        status="COMPARISON_DOMAIN_TRANSCRIPT_REPLAY",report="comparisonDomainReplay",
        scope="对照固定版源码测试的 7 条类型断言及合成字典边界；SDK 分库绑定、workload 不重定向，未在本轮执行 Go 真库用例。")


def fixed_group_key_evidence(balance, jar, java):
    from direct.replay_fixed_group_keys import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("diagnostics","GRP.001"),
        status="GROUP_KEY_CALLBACK_TRANSCRIPT_REPLAY",report="groupKeyCallbackReplay",
        scope="固定 IndexAdvisor 分组键回调与打包 workload 的绑定证明，区分表别名、OR、多值与字典不可见；不是删掉 GROUP BY 的授权。")


def metadata_rule_evidence(balance, jar, java):
    from direct.replay_metadata_rules import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("diagnostics","CLA.016"),("diagnostics","COL.007")],
        status="METADATA_CALLBACK_TRANSCRIPT_REPLAY",report="metadataCallbackReplay",
        scope="主键 SET 读写与固定回调；CREATE 与投影 ALTER 的 LOB 数量；缺字典和临时表不是无告警证明。不执行输入语句。")


def text_route_evidence(balance, jar, java):
    from direct.replay_text_routes import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("diagnostics","LIT.004"),("diagnostics","TBL.008")],
        status="REGISTERED_AND_DIRECT_TEXT_REPLAY",report="textRouteReplay",
        scope="打包 workload 的原始文本/DDL 直接诊断与固定 CLI 注册规则分开核对；验证命中、缺席、定位、原生与兼容模式。")


def inventory_evidence(balance, jar, java):
    from direct.replay_inventory import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("indexes","I17"),("indexes","I18"),("dispatch","P12")],
        status="INDEX_INVENTORY_TRANSCRIPT_REPLAY",report="indexInventoryReplay",
        scope="两版历史替代方案与打包 SDK/workload 对照；分页、约束、方向、断连/失权和预览复核用受限字典回放。没有执行 DDL。")


def candidate_evidence(balance, jar, java):
    from direct.replay_candidates import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,
        items=[("indexes",i) for i in ("I03","I04","I05","I09")],
        status="INDEX_CANDIDATE_BINDING_REPLAY",report="indexCandidateReplay",
        scope="固定版 AST 提取的列与 Java workload 字典绑定后的候选分别核对。写样本只读字典，不 EXPLAIN；不是两端真库推荐等价证明。")


def coverage_evidence(balance, jar, java):
    from direct.replay_coverage import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("indexes","I14"),
        status="INDEX_COVERAGE_TRANSCRIPT_REPLAY",report="indexCoverageReplay",
        scope="已装键顺序、长度、可见性；同列多谓词、自连接拟议键去重；合成字典回放，不是生产可用性抽样。")


def width_evidence(balance, jar, java):
    from direct.replay_width import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("indexes","I13"),
        status="INDEX_WIDTH_TRANSCRIPT_REPLAY",report="indexWidthReplay",
        scope="打包 SDK 回放行格式、页大小、列数、字符/字节前缀与类型边界；是预览，不是 DDL 执行或物理键宽测量。")


def sampling_evidence(balance, jar, java):
    from direct.replay_sampling import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("indexes","I11"),("indexes","I12")],
        status="SAMPLING_TRANSCRIPT_REPLAY",report="samplingReplay",
        scope="I11 合成聚合统计、排序及预算边界；I12 两版历史真库的服务器请求数、计数及显式兼容策略；当前构建无库回放。")


def index_names_evidence(balance, jar, java):
    from direct.replay_index_names import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,item=("indexes","I15"),
        status="INDEX_NAMES_TRANSCRIPT_REPLAY",report="indexNamesReplay",
        scope="两版历史命名预览与当前 workload 输出核对，另查 64 字符、自定义前缀、不可见键和待建名冲突；不预留名字。")


def index_format_evidence(balance, jar, java, soar=None):
    from direct.replay_index_format import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=lambda j,v:replay(j,v,soar),reference=REFERENCE,items=[("indexes","I19")]+([("indexes","I16")] if soar else []),
        status="INDEX_FORMAT_CALLBACK_REPLAY",report="indexFormatReplay",
        scope="固定回调和打包 workload 的归组、动作与列序；修正上游目标拼接碰撞，不验证候选发现或真库收益。")


def session_evidence(balance, jar, java):
    from direct.replay_session import REFERENCE, replay
    return direct_evidence(balance,jar,java,runner=replay,reference=REFERENCE,items=[("dispatch","P07"),("dispatch","P08")],
        status="ARCHIVED_SESSION_TRANSCRIPT_REPLAY",report="sessionReplay",
        scope="两版历史观测的成本和警告编号；用受限 JDBC 替身回放顺序、阈值、拒绝和取消。不是当前真库或驱动验收。")


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("diagnostics","rewrites","jar","output"): p.add_argument(name,type=Path)
    p.add_argument("--controls",type=Path,help="directory with three same-build control reports")
    p.add_argument("--projections",type=Path,help="two archived-MySQL replay reports; requires --controls")
    p.add_argument("--name-history",type=Path,help="I20 offline name collision replay")
    p.add_argument("--comparison-domains",action="store_true")
    p.add_argument("--group-key-callback",action="store_true")
    p.add_argument("--metadata-callbacks",action="store_true")
    p.add_argument("--text-routes",action="store_true")
    p.add_argument("--index-inventory",action="store_true")
    p.add_argument("--index-candidates",action="store_true")
    p.add_argument("--index-coverage",action="store_true")
    p.add_argument("--index-width",action="store_true")
    p.add_argument("--index-sampling",action="store_true")
    p.add_argument("--index-names",action="store_true")
    p.add_argument("--explain-failures",action="store_true")
    p.add_argument("--session-observations",action="store_true")
    p.add_argument("--ddl-policy",action="store_true")
    p.add_argument("--step-order",action="store_true")
    p.add_argument("--parser-dispatch",action="store_true")
    p.add_argument("--scratch-errors",action="store_true")
    p.add_argument("--index-format-oracle",type=Path)
    p.add_argument("--index-format",action="store_true")
    p.add_argument("--session-transcripts",action="store_true",help="run packaged P07/P08 JDBC transcript controls")
    p.add_argument("--glossary",action="store_true",help="run packaged P06 saved-plan vocabulary replay")
    p.add_argument("--plan-screen",action="store_true",help="run packaged P01-P05 saved-plan controls")
    p.add_argument("--ignore-blacklist",action="store_true",help="run packaged P15 filtering controls")
    p.add_argument("--conflicts",action="store_true",help="run packaged P16 conflict replay; requires JDK")
    p.add_argument("--direct-group",action="store_true",help="run the packaged P19 default and explicit controls")
    p.add_argument("--ordered-targets",action="store_true",help="run the packaged ALT.002 ordered-sidecar replay")
    p.add_argument("--noenv-index",action="store_true",help="run the packaged no-DB index replay for I01/I02")
    p.add_argument("--java",default="java")
    args=p.parse_args()
    if args.comparison_domains and not args.controls:p.error("--comparison-domains requires --controls")
    if args.group_key_callback and not args.controls:p.error("--group-key-callback requires --controls")
    if args.metadata_callbacks and not args.controls:p.error("--metadata-callbacks requires --controls")
    if args.text_routes and not args.controls:p.error("--text-routes requires --controls")
    if args.index_inventory and not args.controls:p.error("--index-inventory requires --controls")
    if args.index_candidates and not args.controls:p.error("--index-candidates requires --controls")
    if args.index_coverage and not args.controls:p.error("--index-coverage requires --controls")
    if args.index_width and not args.controls:p.error("--index-width requires --controls")
    if args.index_sampling and not args.controls:p.error("--index-sampling requires --controls")
    if args.index_names and not args.controls:p.error("--index-names requires --controls")
    if args.index_format and not args.controls:p.error("--index-format requires --controls")
    if args.session_transcripts and not args.controls:p.error("--session-transcripts requires --controls")
    if args.glossary and not args.controls:p.error("--glossary requires --controls")
    if args.plan_screen and not args.controls:p.error("--plan-screen requires --controls")
    if args.ignore_blacklist and not args.controls:p.error("--ignore-blacklist requires --controls")
    if args.conflicts and not args.controls:p.error("--conflicts requires --controls")
    if args.direct_group and not args.controls:p.error("--direct-group requires --controls")
    if args.ordered_targets and not args.controls:p.error("--ordered-targets requires --controls")
    if args.noenv_index and not args.controls:p.error("--noenv-index requires --controls")
    if args.name_history and not args.controls:p.error("--name-history requires --controls")
    if args.projections and not args.controls:p.error("--projections requires --controls")
    corpus=load(args.diagnostics)
    report=build(corpus,load(args.rewrites),sha(args.jar))
    if args.controls:
        report=supplement(report,corpus,*(load(args.controls/(k+".json")) for k in ("thresholds","unmasked","single-rewrites")))
    if args.projections:
        report=projection_evidence(report,[load(args.projections/f"projection-{v}.json") for v in ("8.0.20","8.0.44")])
    if args.name_history:report=name_evidence(report,load(args.name_history))
    if args.noenv_index:report=noenv_evidence(report,args.jar,args.java)
    if args.ordered_targets:report=ordered_target_evidence(report,args.jar,args.java)
    if args.direct_group:report=direct_group_evidence(report,args.jar,args.java)
    if args.conflicts:report=conflict_evidence(report,args.jar,args.java)
    if args.ignore_blacklist:report=ignore_evidence(report,args.jar,args.java)
    if args.plan_screen:report=screen_evidence(report,args.jar,args.java)
    if args.glossary:report=glossary_evidence(report,args.jar,args.java)
    if args.comparison_domains:report=domain_evidence(report,args.jar,args.java)
    if args.group_key_callback:report=fixed_group_key_evidence(report,args.jar,args.java)
    if args.metadata_callbacks:report=metadata_rule_evidence(report,args.jar,args.java)
    if args.text_routes:report=text_route_evidence(report,args.jar,args.java)
    if args.index_inventory:report=inventory_evidence(report,args.jar,args.java)
    if args.explain_failures:
        from direct.replay_explain_failures import REFERENCE,replay
        report=direct_evidence(report,args.jar,args.java,runner=replay,reference=REFERENCE,item=("dispatch","P11"),
            status="EXPLAIN_FAILURE_STAGE_REPLAY",report="explainFailureReplay",
            scope="打包 workload 的 JDBC 准入、权限与服务端拒绝、超时优先级；无执行计划时不输出测量。")
    if args.session_observations:
        from direct.replay_observations import REFERENCE,replay
        report=direct_evidence(report,args.jar,args.java,runner=replay,reference=REFERENCE,
            items=[("dispatch","P13"),("dispatch","P14")],status="OWNED_SESSION_OBSERVATION_REPLAY",report="ownedObservationReplay",
            scope="当前打包程序的独立会话回放与两版历史成功观察；不执行实际样本、不证明任意语句支持 profiling/trace。")
    if args.ddl_policy:
        if not args.controls:p.error("--ddl-policy requires same-build threshold controls")
        from direct.replay_ddl_policy import REFERENCE,replay
        report=direct_evidence(report,args.jar,args.java,runner=replay,reference=REFERENCE,item=("dispatch","P17"),
            status="THRESHOLD_AND_DDL_POLICY_REPLAY",report="ddlPolicyReplay",
            scope="同构建固定 CLI 阈值控制与原生 workload 的默认、自定义、空清单及两种索引名前缀分开核对。")
    if args.step_order:
        from direct.replay_step_order import REFERENCE,replay
        report=direct_evidence(report,args.jar,args.java,runner=replay,reference=REFERENCE,item=("dispatch","P18"),
            status="REGISTERED_STEP_ORDER_REPLAY",report="stepOrderReplay",
            scope="倒序请求 22 个单语句注册项；检查版本链、文本定位及固定点。批量 mergealter 单验，不证明任意输入幂等。")
    if args.parser_dispatch:
        from direct.replay_parser_dispatch import REFERENCE,replay
        report=direct_evidence(report,args.jar,args.java,runner=replay,reference=REFERENCE,item=("dispatch","P09"),
            status="PARSER_DISPATCH_REPLAY",report="parserDispatchReplay",
            scope="固定版离线解析器的 17 个对照和 KWR.001 抑制；不是 MySQL 语法认证。")
    if args.scratch_errors:
        from direct.replay_scratch_errors import REFERENCE,replay
        report=direct_evidence(report,args.jar,args.java,runner=replay,reference=REFERENCE,item=("dispatch","P10"),
            status="SCRATCH_ERROR_TRANSCRIPT_REPLAY",report="scratchErrorReplay",
            scope="两版历史建表失败和固定版代码与当前错误分类对照；超时、连接与中断不冒充 DDL 诊断。")
    if args.index_candidates:
        report=candidate_evidence(report,args.jar,args.java)
        from direct.replay_candidates import REFERENCE,replay_sources,replay_suffixes
        report=direct_evidence(report,args.jar,args.java,runner=replay_suffixes,reference=REFERENCE.with_name("index-suffixes.json"),
            items=[("indexes","I07"),("indexes","I08")],status="INDEX_SUFFIX_BINDING_REPLAY",report="indexSuffixReplay",
            scope="离线固定列集合与 Java 已绑定的有序 GROUP/ORDER 后缀分开检查；拒绝原因按查询块记录，不证明免排序。")
        report=direct_evidence(report,args.jar,args.java,runner=replay_sources,reference=REFERENCE.with_name("index-sources.json"),
            item=("indexes","I06"),status="INDEX_SOURCE_BINDING_REPLAY",report="indexSourceReplay",
            scope="打包 workload 查询块和别名绑定；核对自连接、相关子查询、UNION 和列歧义的目录预览，未执行 DDL。")
    if args.index_coverage:report=coverage_evidence(report,args.jar,args.java)
    if args.index_width:report=width_evidence(report,args.jar,args.java)
    if args.index_sampling:report=sampling_evidence(report,args.jar,args.java)
    if args.index_names:report=index_names_evidence(report,args.jar,args.java)
    if args.index_format:report=index_format_evidence(report,args.jar,args.java,args.index_format_oracle)
    if args.session_transcripts:report=session_evidence(report,args.jar,args.java)
    args.output.write_text(json.dumps(report,ensure_ascii=False,indent=1)+"\n")
    print(report.get("supplementedCounts",report["inventoryCounts"]))

"""Rank pre-aggregated, anonymized templates and summarize four independent T1 assessments.
No database, SQL parser, evidence-file reads, or third-party dependencies.
"""
import argparse
import csv
from datetime import datetime, timedelta
from decimal import Decimal, localcontext
import json
from pathlib import Path, PureWindowsPath
import re
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

HERE = Path(__file__).resolve().parent
METRICS = ("online_guard", "sql_hit", "plan_hit", "full_rewrite")
STATES = ("是", "否", "未评估")
KINDS = {"原始字面量", "真实参数模板", "归一化指纹", "合成复现SQL", "未知"}
IDENTITY = {"template_id", "schema_id", "fingerprint_id", "calls", "total_ms", "input_kind", "source_basis"}


GAP_STATES = ("已评估但未覆盖","资料不足待评估")
GAP_COLS = {"gap_assessment","template_id","total_ms","pattern","gap","soar_rule","official_source","decision","reason","counterexample"}
TIME = re.compile(r"[0-9]{1,18}(\.[0-9]{1,9})?")


def read_rows(path, required):
    with path.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f, strict=True)
        cols = reader.fieldnames or []
        if not required.issubset(cols) or len(set(cols)) != len(cols):
            raise ValueError("缺少批次输入列或列名重复")
        rows = list(reader)
        if any(None in r or None in r.values() for r in rows):
            raise ValueError("CSV 行宽与表头不一致")
        return rows


def workload(batch, rows, gaps=None):
    required = ("batch_id", "scope", "source", "mysql_version", "fingerprint_version", "timezone",
                "window_start", "window_end")
    if not isinstance(batch, dict) or not all(isinstance(batch.get(k), str) and batch[k].strip() for k in required):
        raise ValueError("业务批次缺少来源、窗口、版本或批次标识")
    try:
        zone = ZoneInfo(batch["timezone"])
    except ZoneInfoNotFoundError as exc:
        raise ValueError("未知批次时区") from exc
    dates = []
    for k in ("window_start", "window_end"):
        value = datetime.fromisoformat(batch[k])
        if value.tzinfo is None or value.utcoffset() != value.astimezone(zone).utcoffset():
            raise ValueError("时间边界须带与批次时区一致的 UTC 偏移")
        dates.append(value.replace(tzinfo=None))
    if dates[1] - dates[0] != timedelta(days=7):
        raise ValueError("窗口必须覆盖连续七个当地日（左闭右开）")
    rank, n = batch.get("rank_by"), batch.get("top_n")
    if rank not in ("total_ms", "calls") or type(n) is not int or not 20 <= n <= 50:
        raise ValueError("须预先指定累计耗时或频次排序，N 在 20–50 之间")
    return {**{k:batch[k] for k in ("batch_id","mysql_version","fingerprint_version","window_start","window_end","timezone")},
            **summarize(rows, rank, n, synthetic=False,gaps=gaps)}


def verdict(row, metric):
    state = row.get(metric, "").strip() or "未评估"
    # An evidenced rejection is also a conclusive refusal by the online
    # candidate path. Do not propagate it to either diagnostic metric.
    if metric == "full_rewrite" and state == "未评估" and row.get("online_guard","").strip() == "否":
        return "否"
    return state


def check_refs(row, msg):
    for key in ("sanitized_sql_ref","plan_ref","repro_sql_ref","schema_ref"):
        ref=row.get(key,"").strip()
        if not ref:
            continue
        path=Path(ref)
        if (path.is_absolute() or PureWindowsPath(ref).anchor or "\\" in ref or
                re.match(r"^[A-Za-z][A-Za-z0-9+.-]*:",ref) or ".." in path.parts or
                not path.parts or any(ord(ch)<32 for ch in ref)):
            raise ValueError(msg+"材料引用须为批次内的相对路径")
    if bool(row.get("repro_sql_ref","").strip()) != bool(row.get("repro_basis","").strip()):
        raise ValueError(msg+"合成复现的引用与来源说明须同时填写")


def summarize(rows, rank, n, *, synthetic, gaps=None):
    normalized, ids, keys = [], set(), set()
    for line, row in enumerate(rows, 2):
        msg = f"第 {line} 行："  # Never print free-form SQL, values or evidence in errors.
        tid, schema, fp = (row.get(k, "").strip() for k in ("template_id","schema_id","fingerprint_id"))
        if not all((tid,schema,fp)) or tid in ids or (schema,fp) in keys:
            raise ValueError(msg+"模板 ID 或 schema+指纹重复/缺失；先在同一窗口聚合")
        ids.add(tid)
        keys.add((schema,fp))
        calls, ms = (row.get(k,"").strip() for k in ("calls","total_ms"))
        if (calls and not re.fullmatch(r"[0-9]{1,18}", calls)) or (ms and not TIME.fullmatch(ms)):
            raise ValueError(msg+"次数或累计毫秒不是受支持的非负数值")
        if not calls and rank == "calls":
            raise ValueError(msg+"缺调用数，不能按频次选样")
        if not ms and rank == "total_ms":
            raise ValueError(msg+"缺耗时，不能按耗时选样；频次批次须明确标注")
        kind = row.get("input_kind")
        if kind not in KINDS or not row.get("source_basis","").strip():
            raise ValueError(msg+"输入来源及判断依据必须明确，不能推测参数状态")
        if not synthetic:
            check_refs(row,msg)
        states = {}
        for metric in METRICS:
            state = row.get(metric, "").strip() or "未评估"
            if state not in STATES:
                raise ValueError(msg+metric+" 判定无效")
            if state != "未评估":
                basis = row.get("basis" if synthetic else metric+"_basis","")
                if not basis.strip():
                    raise ValueError(msg+metric+" 缺判定依据")
                if not synthetic:
                    if metric == "plan_hit":
                        if not row.get("plan_ref","").strip():
                            raise ValueError(msg+"判定计划命中须有代表计划引用")
                    elif kind not in ("原始字面量","真实参数模板") or not row.get("sanitized_sql_ref","").strip():
                        raise ValueError(msg+"原模板判定须有已确认来源的原 SQL 引用，不能用指纹或合成 SQL 代替")
            states[metric] = verdict(row,metric)
        if not synthetic and kind == "真实参数模板" and (states["online_guard"] == "是" or states["full_rewrite"] == "是"):
            raise ValueError(msg+"当前在线入口不接受未绑定参数，不能用填参复现实验判定原模板通过或得到候选")
        if states["full_rewrite"] == "是" and states["online_guard"] == "否":
            raise ValueError(msg+"在线门禁已拒绝，不可能生成原模板的在线完整候选")
        normalized.append(dict(template_id=tid,calls=int(calls) if calls else None,total_ms=Decimal(ms) if ms else None,states=states))

    # Stable sort: exact numeric rank descending, and ID ascending on ties.
    normalized.sort(key=lambda r:r["template_id"])
    normalized.sort(key=lambda r:r[rank], reverse=True)
    sample = normalized[:n]
    with localcontext() as ctx:
        ctx.prec = 42  # 18 integral + 9 decimal digits per weight, <=50 selected rows.
        timed = bool(sample) and all(r["total_ms"] is not None for r in sample)
        total = sum((r["total_ms"] for r in sample),Decimal(0)) if timed else None
        coverage = {}
        def pct(a,b):
            return format(Decimal(a)*100/b,".2f") if b else None
        for metric in METRICS:
            coverage[metric] = {}
            for state in STATES:
                matched = [r for r in sample if r["states"][metric] == state]
                weight = sum((r["total_ms"] for r in matched), Decimal(0)) if timed else None
                coverage[metric][state] = dict(count=len(matched), count_pct=pct(len(matched),len(sample)),
                                                ms=format(weight,"f") if timed else None,
                                                ms_pct=pct(weight,total))
        gap_review = gaps_summary(sample, gaps, timed) if gaps is not None else None
    return dict(gap_review=gap_review, sample_kind="synthetic" if synthetic else "workload", rank_by=rank, top_n=n,
                input_n=len(normalized), actual_n=len(sample), selected_ids=[r["template_id"] for r in sample],
                total_ms=format(total,"f") if timed else None, coverage=coverage if sample else None)


def gaps_summary(sample, gaps, timed):
    # Gap mappings are one-to-many. Keep them out of all four coverage denominators.
    weights = {r["template_id"]:r["total_ms"] for r in sample}
    groups, reviewed = {}, set()
    assessed = {k:set() for k in GAP_STATES}
    for line,g in enumerate(gaps,2):
        tid = g.get("template_id")
        val = g.get("total_ms","").strip()
        decision = g.get("decision")
        if tid not in weights or (val and not TIME.fullmatch(val)) or (Decimal(val) if val else None) != weights[tid]:
            raise ValueError(f"对照表第 {line} 行：模板不在入选批次中或耗时与原模板不符")
        if decision not in ("只诊断","可改写","不适用","待评估") or not all(g.get(k,"").strip() for k in ("gap","pattern","reason")):
            raise ValueError(f"对照表第 {line} 行：缺少复核结论、模式、缺口或原因")
        if decision != "待评估" and (not g.get("counterexample","").strip() or not (
                g.get("soar_rule","").strip() or g.get("official_source","").strip() or "未找到对应项" in g["reason"])):
            raise ValueError(f"对照表第 {line} 行：明确结论须附反例和上游依据（或注明未找到对应项）")
        status=g.get("gap_assessment")
        if status not in assessed:
            raise ValueError(f"对照表第 {line} 行：须单独说明原模板缺口是否已经评估")
        assessed[status].add(tid)
        reviewed.add(tid)
        groups.setdefault(g["gap"].strip(),set()).add(tid)
    def weight(ids):
        return sum((weights[i] for i in ids),Decimal(0)) if timed else None
    names = sorted(groups)
    if timed:
        names.sort(key=lambda name: weight(groups[name]), reverse=True)
    fmt = lambda ids: format(weight(ids),"f") if timed else None
    ranked=[i for i in weights if i in reviewed]
    if timed:
        ranked.sort()
        ranked.sort(key=weights.__getitem__,reverse=True)
    return dict(mapping_rows=len(gaps),selected_ids=ranked,order_by="total_ms" if timed else "sample_order",
                by_assessment=[dict(status=k,count=len(ids),ms=fmt(ids),template_ids=[i for i in ranked if i in ids])
                               for k,ids in assessed.items()],total_ms=fmt(reviewed),
                by_gap=[dict(gap=k, count=len(groups[k]), ms=fmt(groups[k])) for k in names])


def load_batch(path):
    batch = json.loads(path.read_text(encoding="utf-8"))
    required = IDENTITY | set(METRICS) | {m+"_basis" for m in METRICS} | {"sanitized_sql_ref","plan_ref"}
    rows = read_rows(path.with_name("top-templates.csv"), required)
    gap_path = path.with_name("soar-gap-review.csv")
    report = workload(batch, rows, read_rows(gap_path,GAP_COLS) if gap_path.exists() else None)
    return batch, rows, report


def compare_frozen(previous, current):
    """Compare validated assessments, not different windows, representatives or weights."""
    old_config, old_rows, before = previous
    config, rows, after = current
    for k in ("batch_id","scope","source","mysql_version","fingerprint_version","timezone",
              "window_start","window_end","rank_by","top_n"):
        if config[k] != old_config[k]:
            raise ValueError("批次定义不同；只支持同一冻结批次的前后判定对照")
    by_id = lambda rs: {r["template_id"].strip():r for r in rs}
    old, new = by_id(old_rows), by_id(rows)
    identity = IDENTITY | {"sanitized_sql_ref","plan_ref","schema_ref","repro_sql_ref","repro_basis","representative_basis"}
    if old.keys() != new.keys() or before["selected_ids"] != after["selected_ids"] or any(
            old[i].get(k,"").strip() != new[i].get(k,"").strip() for i in old for k in identity):
        raise ValueError("模板集合、来源、权重或代表夹具已变，不能作为同批次回归对照")
    result = {}
    with localcontext() as ctx:
        ctx.prec = 42
        timed = after["total_ms"] is not None
        for metric in METRICS:
            groups = {k:[] for k in ("新增","无变化","退化","未评估")}
            for i in after["selected_ids"]:
                a,b = (verdict(r,metric) for r in (old[i],new[i]))
                state = "未评估" if "未评估" in (a,b) else "无变化" if a == b else "新增" if b == "是" else "退化"
                groups[state].append(i)
            result[metric] = {k:dict(count=len(ids), template_ids=ids, ms=
                    format(sum((Decimal(new[i]["total_ms"].strip()) for i in ids),Decimal(0)),"f") if timed else None)
                    for k,ids in groups.items()}
    return result


def main():
    p = argparse.ArgumentParser(description=__doc__)
    mode = p.add_mutually_exclusive_group(required=True)
    mode.add_argument("--fixture",action="store_true",help="复核仓库内的四行合成夹具，不是业务报告")
    mode.add_argument("--batch",type=Path,help="业务批次说明 JSON；从同目录读取 top-templates.csv")
    p.add_argument("--compare-to",type=Path,help="同一冻结批次改动前的 batch.json；只能与 --batch 合用")
    args = p.parse_args()
    if args.compare_to and not args.batch:
        p.error("--compare-to 只能与 --batch 合用")
    try:
        if args.fixture:
            data = summarize(read_rows(HERE/"templates.csv",IDENTITY | set(METRICS) | {"basis"}),"total_ms",4,
                             synthetic=True,gaps=read_rows(HERE/"soar-gap-review.csv",GAP_COLS))
        else:
            current = load_batch(args.batch)
            data = current[2]
            if args.compare_to:
                data["change_from_baseline"] = compare_frozen(load_batch(args.compare_to), current)
    except (ValueError, OSError, csv.Error) as exc:
        p.exit(2, f"基线未生成：{exc}\n")
    print(json.dumps(data,ensure_ascii=False,indent=2))


if __name__ == "__main__":
    main()

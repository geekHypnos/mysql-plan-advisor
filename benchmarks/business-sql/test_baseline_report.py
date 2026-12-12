import csv
import tempfile
import copy
import json
import subprocess
import sys
import unittest
from pathlib import Path

import baseline_report as report

HERE = Path(__file__).resolve().parent
BATCH = dict(batch_id="B1", scope="orders", source="daily aggregate", mysql_version="8.0.44",
             fingerprint_version="digest-v1", window_start="2026-11-01T00:00:00+08:00",
             window_end="2026-11-08T00:00:00+08:00", timezone="Asia/Shanghai", rank_by="total_ms", top_n=20)


def row(i, ms, calls=1, kind="原始字面量"):
    return dict(template_id=i, schema_id="S", fingerprint_id=i, total_ms=ms, calls=str(calls),
                input_kind=kind, source_basis="fixture observation",sanitized_sql_ref="sql/example.sql",plan_ref="plans/example.json")


class BaselineTest(unittest.TestCase):
    def test_checked_in_functional_fixture_and_independent_columns(self):
        data = json.loads(subprocess.check_output([sys.executable, HERE/"baseline_report.py", "--fixture"]))
        self.assertEqual("synthetic", data["sample_kind"])
        self.assertEqual(["S01","S02","S03","S04"], data["selected_ids"])
        self.assertEqual("1030", data["total_ms"])
        for col, n, ms in zip(report.METRICS, [1,2,1,1], ["900","1000","100","900"]):
            self.assertEqual((n, ms), (data["coverage"][col]["是"]["count"], data["coverage"][col]["是"]["ms"]))
            self.assertEqual(2, data["coverage"][col]["未评估"]["count"])
            self.assertEqual("30", data["coverage"][col]["未评估"]["ms"])

    def test_hand_check_and_missing_evidence_does_not_reduce_denominator(self):
        a, b = row("a", "900"), row("b", "100", kind="真实参数模板")
        a.update(full_rewrite="是", full_rewrite_basis="candidate report",online_guard="是",online_guard_basis="accepted")
        b.update(online_guard="否",online_guard_basis="unbound",sql_hit="是",sql_hit_basis="offline report",
                 plan_hit="是",plan_hit_basis="plan finding",full_rewrite="否",full_rewrite_basis="online rejected")
        data = report.workload(BATCH, [b, a])
        self.assertEqual(2, data["actual_n"])
        self.assertEqual(("50.00","90.00"), tuple(data["coverage"]["full_rewrite"]["是"][k] for k in ("count_pct","ms_pct")))
        self.assertEqual("10.00", data["coverage"]["plan_hit"]["是"]["ms_pct"])
        self.assertNotIn("candidate report",json.dumps(data))

    def test_rank_before_truncating_and_distinguish_schemas(self):
        rows = [row(f"T{i:02}", "0.001") for i in reversed(range(21))]
        rows[0].update(total_ms="0.01",schema_id="other",fingerprint_id="T00")
        data = report.workload(BATCH,rows)
        self.assertEqual(21,data["input_n"])
        self.assertEqual(["T20"]+[f"T{i:02}" for i in range(19)],data["selected_ids"])
        self.assertEqual("0.029",data["total_ms"])

    def test_zero_or_missing_time_has_no_weighted_proportion(self):
        for times in [("", "3"), ("0","0")]:
            data=report.workload(dict(BATCH,rank_by="calls"),[row("a",times[0]),row("b",times[1],5)])
            self.assertEqual(["b","a"],data["selected_ids"])
            self.assertIsNone(data["coverage"]["online_guard"]["未评估"]["ms_pct"])
            self.assertEqual("100.00",data["coverage"]["online_guard"]["未评估"]["count_pct"])
        with self.assertRaises(ValueError): report.workload(BATCH,[row("a","")])

    def test_unknown_source_does_not_suppress_independent_plan_evidence(self):
        for kind in ["归一化指纹","合成复现SQL","未知"]:
            a=row("a","7",kind=kind)
            a.update(plan_hit="否",plan_hit_basis="representative plan",plan_ref="fixture/plan.json")
            self.assertEqual(1,report.workload(BATCH,[a])["coverage"]["plan_hit"]["否"]["count"])
            for col in ("online_guard","sql_hit","full_rewrite"):
                with self.assertRaises(ValueError):
                    report.workload(BATCH,[dict(a,**{col:"否",col+"_basis":"only a fingerprint or repro"})])

    def test_duplicate_keys_hidden_below_cutoff_and_missing_basis_are_not_silenced(self):
        rows=[row(str(i),str(i)) for i in range(21)]
        for change in [dict(template_id="1"),dict(fingerprint_id="1"),dict(plan_hit="是"),
                       dict(calls="-1"),dict(total_ms="NaN"),dict(input_kind="guess"),dict(online_guard="no")]:
            bad=copy.deepcopy(rows);bad[0].update(change)
            with self.assertRaises(ValueError): report.workload(BATCH,bad)

    def test_optional_gap_table_is_a_separate_deduplicated_review(self):
        a,b=row("a","50"),row("b","10")
        def gap(t,ms,reason,decision,code):
            return dict(template_id=t,total_ms=ms,pattern="example",gap=reason,decision=decision,
                        gap_assessment="已评估但未覆盖",
                        soar_rule=code,official_source="",reason="test",counterexample="boundary")
        x=gap("b","10","unknown","待评估","")
        y=gap("a","50","offset","只诊断","CLA.003")
        z=gap("a","50","offset","不适用","CLA.007")
        base=report.workload(BATCH,[a,b])
        data=report.workload(BATCH,[a,b],[x,y,z])
        self.assertEqual(base["coverage"],data["coverage"])
        self.assertEqual(["a","b"],data["gap_review"]["selected_ids"])
        self.assertEqual("60",data["gap_review"]["total_ms"])
        self.assertEqual(3,data["gap_review"]["mapping_rows"])
        self.assertEqual(["offset","unknown"],[g["gap"] for g in data["gap_review"]["by_gap"]])
        self.assertEqual("50",data["gap_review"]["by_gap"][0]["ms"])
        # A confirmed gap can still lack a SOAR decision; a known rule does not prove a workload gap.
        cross=[dict(y,decision="待评估"),dict(z,gap_assessment="资料不足待评估")]
        groups=report.workload(BATCH,[a,b],cross)["gap_review"]
        self.assertEqual(["50","50"],[g["ms"] for g in groups["by_assessment"]])
        self.assertEqual("50",groups["total_ms"])
        for bad in [dict(y,gap_assessment=""),dict(y,total_ms="15"),dict(y,template_id="other"),dict(y,counterexample=""),
                    dict(y,soar_rule=""),dict(y,decision="done")]:
            with self.assertRaises(ValueError): report.workload(BATCH,[a,b],[bad])

    def test_frequency_gap_review_does_not_add_known_only_weights(self):
        rows=[row("a","1"),row("b","")]
        g=dict(template_id="a",total_ms="1",pattern="p",gap="g",soar_rule="",official_source="",
               gap_assessment="资料不足待评估",decision="待评估",reason="missing data",counterexample="")
        data=report.workload(dict(BATCH,rank_by="calls"),rows,[g])
        self.assertIsNone(data["gap_review"]["total_ms"])
        self.assertIsNone(data["gap_review"]["by_gap"][0]["ms"])

    def test_time_sample_with_unreported_calls_and_predeclared_frequency_metric(self):
        sample=row("a","1.5",calls="")
        self.assertEqual("1.5",report.workload(BATCH,[sample])["total_ms"])
        with self.assertRaises(ValueError): report.workload(dict(BATCH,rank_by="calls"),[sample])

    def test_confirmed_online_refusal_is_not_an_unassessed_candidate(self):
        a=row("a","15",kind="真实参数模板")
        a.update(online_guard="否",online_guard_basis="unbound placeholder")
        data=report.workload(BATCH,[a])
        for metric in ("online_guard","full_rewrite"):
            self.assertEqual("15",data["coverage"][metric]["否"]["ms"])
        for metric in ("sql_hit","plan_hit"):
            self.assertEqual("15",data["coverage"][metric]["未评估"]["ms"])
        with self.assertRaises(ValueError):
            report.workload(BATCH,[dict(a,full_rewrite="是",full_rewrite_basis="reproduction only")])

    def test_frozen_changes_follow_evidence_not_absolute_coverage(self):
        rows=[row("A","50"),row("B","30"),row("C","19"),row("D","1"),row("E","0")]
        for r,old in zip(rows,("否","是","是","","否")):
            r.update(full_rewrite=old,full_rewrite_basis="old assessment")
        rows[-1].update(online_guard="否",online_guard_basis="unbound")
        new=[dict(r,full_rewrite=state,full_rewrite_basis="new assessment")
             for r,state in zip(rows,("是","是","否","是",""))]
        def batch(rs):
            return BATCH,rs,report.workload(BATCH,rs)
        delta=report.compare_frozen(batch(rows),batch(list(reversed(new))))["full_rewrite"]
        self.assertEqual({"新增":(["A"],"50"),"无变化":(["B","E"],"30"),"退化":(["C"],"19"),"未评估":(["D"],"1")},
                         {k:(v["template_ids"],v["ms"]) for k,v in delta.items()})
        for key,val in (("total_ms","17"),("schema_id","S2"),("plan_ref","release/other.json")):
            changed=copy.deepcopy(new)
            changed[0][key]=val
            with self.assertRaises(ValueError): report.compare_frozen(batch(rows),batch(changed))

    def test_gap_priority_is_duration_not_frequency_if_all_weights_known(self):
        rows=[row("z","1",40),row("b","20",30),row("a","20",20)]
        gaps=[dict(template_id=r["template_id"],total_ms=r["total_ms"],pattern="p",gap="g",
                   soar_rule="",official_source="",gap_assessment="资料不足待评估",decision="待评估",reason="no schema",counterexample="")
              for r in rows]
        result=report.workload(dict(BATCH,rank_by="calls"),rows,gaps)
        self.assertEqual(["z","b","a"],result["selected_ids"])
        self.assertEqual(["a","b","z"],result["gap_review"]["selected_ids"])
        self.assertEqual("41",result["gap_review"]["by_assessment"][1]["ms"])

    def test_evidence_refs_are_local_and_synthetic_reproduction_keeps_its_basis(self):
        a=row("a","2")
        for change in [dict(plan_ref="../raw/log"),dict(schema_ref="/tmp/actual.sql"),
                       dict(repro_sql_ref="fixtures/copy.sql"),dict(repro_basis="synthetic only"),
                       dict(sanitized_sql_ref="https://outside.invalid/sql")]:
            with self.assertRaises(ValueError): report.workload(BATCH,[dict(a,**change)])
        r=dict(a,repro_sql_ref="fixtures/copy.sql",repro_basis="generated locally")
        self.assertEqual("2",report.workload(BATCH,[r])["coverage"]["full_rewrite"]["未评估"]["ms"])

    def test_actual_business_cli_uses_the_intake_header_and_fails_without_partial_output(self):
        with tempfile.TemporaryDirectory() as d:
            path=Path(d)/"batch.json";path.write_text(json.dumps(BATCH),encoding="utf-8")
            samples=path.with_name("top-templates.csv")
            header=(HERE/"intake"/samples.name).read_text().strip().split(",")
            with samples.open("w",encoding="utf-8",newline="") as f:
                writer=csv.DictWriter(f,fieldnames=header);writer.writeheader()
                writer.writerow(row("a","0.001",kind="未知"))
            def run():
                return subprocess.run([sys.executable,HERE/"baseline_report.py","--batch",path],
                                      capture_output=True,text=True)
            out=run();self.assertEqual(0,out.returncode,out.stderr)
            data=json.loads(out.stdout)
            self.assertEqual(("workload",1,"0.001"),(data["sample_kind"],data["actual_n"],data["total_ms"]))
            self.assertIsNone(data["gap_review"])
            samples.write_text(samples.read_text().replace("full_rewrite_basis","typo"))
            bad=run();self.assertEqual(2,bad.returncode);self.assertEqual("",bad.stdout)
            self.assertNotIn("Traceback",bad.stderr)

    def test_window_and_ranking_are_declared_not_inferred(self):
        for change in [dict(top_n=19),dict(top_n=51),dict(timezone="Unknown/None"),
                       dict(window_end="2026-11-10T00:00:00+08:00"),dict(window_start="2026-11-01T00:00:00"),
                       dict(window_end="2026-11-08T00:00:00+09:00"),dict(fingerprint_version="")]:
            with self.assertRaises(ValueError): report.workload(dict(BATCH,**change),[])
        dst=dict(BATCH,timezone="America/New_York",window_start="2026-10-29T12:00:00-04:00",
                 window_end="2026-11-05T12:00:00-05:00")
        empty=report.workload(dst,[])
        self.assertEqual(0,empty["actual_n"])
        self.assertIsNone(empty["coverage"])

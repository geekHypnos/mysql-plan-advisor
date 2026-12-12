import unittest
from acceptance_balance import HERE, build, load


class BalanceTest(unittest.TestCase):
    def setUp(self):
        self.d=load(HERE/"oracle-policy-levels.json")
        self.r=load(HERE/"rewrite-cli-offline.json")
        # These versioned reports predate the current build and are separate
        # historical observations. Use this synthetic label only for unit tests.
        self.r["jarSha256"]=self.d["jarSha256"]="synthetic-unit-test"

    def run_report(self):
        return build(self.d,self.r,"synthetic-unit-test")

    def test_inventory_not_fixture_counts(self):
        r=self.run_report()
        self.assertEqual(sum(r["inventoryCounts"].values()),188)
        self.assertEqual(sum(r["rewriteFixtures"].values()),90)
        self.assertEqual(r["inventoryCounts"]["UPSTREAM_INACTIVE_OR_NOOP"],5)

    def test_wrong_jar(self):
        self.r["jarSha256"]="other"
        with self.assertRaises(ValueError): self.run_report()

    def test_duplicate_diagnostic(self):
        self.d["fixtures"][0]=self.d["fixtures"][1]
        with self.assertRaises(ValueError): self.run_report()

    def test_bad_rewrite(self):
        self.r["fixtures"][0]["comparison"]="invented"
        with self.assertRaises(ValueError): self.run_report()

    def merged(self, change=None):
        from acceptance_balance import supplement
        reports=[load(HERE/"balance-controls"/(k+".json")) for k in ("thresholds","unmasked","single-rewrites")]
        for report in reports: report["jarSha256"]="synthetic-unit-test"
        if change: change(*reports)
        return supplement(self.run_report(),self.d,*reports)

    def test_supplement_updates_only_direct_evidence(self):
        out=self.merged()
        self.assertEqual(out["diagnosticCoverage"]["unionPositive"],116)
        self.assertEqual(out["supplementedCounts"]["OUTSIDE_REPLAY_AND_CONTROLS"],47)
        self.assertEqual(len(out["items"]),188)

    def test_supplement_rejects_wrong_build(self):
        with self.assertRaises(ValueError): self.merged(lambda t,u,r:t.update(jarSha256="other"))

    def test_supplement_rejects_fabricated_level(self):
        with self.assertRaises(ValueError):
            self.merged(lambda t,u,r:next(x for x in t["controls"] if x["fixed"])["verifiedLevels"].update({"CLA.012":"L99"}))

    def test_supplement_rejects_repeated_candidate(self):
        with self.assertRaises(ValueError):
            self.merged(lambda t,u,r:r["controls"][-1]["localRepeat"].update(candidate="SELECT 1"))

    def project(self, change=None):
        from acceptance_balance import projection_evidence
        b=self.merged()
        reports=[load(HERE/"balance-controls"/f"projection-{v}.json") for v in ("8.0.20","8.0.44")]
        for r in reports:r["testedJarSha256"]=b["jarSha256"]
        if change:change(reports)
        return projection_evidence(b,reports)

    def test_projection_only_credits_one_item(self):
        counts=self.project()["supplementedCounts"]
        self.assertEqual(counts["ARCHIVED_DB_CHECKPOINT_REPLAY"],1)
        self.assertEqual(counts["OUTSIDE_REPLAY_AND_CONTROLS"],46)

    def test_projection_rejects_duplicate_version(self):
        with self.assertRaises(ValueError):self.project(lambda r:r.__setitem__(1,r[0]))

    def test_projection_rejects_executed_or_wrong_column(self):
        for patch in ({"executed":True},{"columns":["id"]},{"cliReason":"UNKNOWN"}):
            with self.assertRaises(ValueError):self.project(lambda r:r[0]["steps"][0].update(patch))

    def test_projection_rejects_flag_not_supported_by_ddl(self):
        from verify_fixed_projection import checkpoint
        row=load(HERE/"dual-mysql/8.0.20-upstream-projected.json")["steps"][0]
        row["upstreamIndexCases"]=["ALTER TABLE another ADD INDEX idx_state(state)"]
        with self.assertRaises(ValueError):checkpoint(row,0)

    def check_names(self, change=None):
        from acceptance_balance import name_evidence
        b=self.project()
        r=load(HERE/"balance-controls/name-history.json")
        r["testedJarSha256"]=b["jarSha256"]
        if change:change(r)
        return name_evidence(b,r)

    def test_name_history_adds_only_i20(self):
        counts=self.check_names()["supplementedCounts"]
        self.assertEqual(counts["ARCHIVED_DB_NAME_HISTORY_REPLAY"],1)
        self.assertEqual(counts["OUTSIDE_REPLAY_AND_CONTROLS"],45)

    def test_name_history_rejects_borrowed_server_evidence(self):
        with self.assertRaises(ValueError):
            self.check_names(lambda r:r["histories"][0]["steps"][-1].update(observedServerError=True))

    def test_name_history_rejects_wrong_location_or_archive(self):
        for change in (lambda r:r["histories"][1]["steps"][-1]["location"].update(statementIndex=1),
                       lambda r:r["archives"].pop("8.0.44"),
                       lambda r:r["histories"][1]["steps"][1].update(reasonCode="DUPLICATE_INDEX_NAME")):
            with self.assertRaises(ValueError):self.check_names(change)

    def test_direct_replay_credits_only_requested_dispatch(self):
        from acceptance_balance import direct_evidence, sha
        import tempfile
        from pathlib import Path
        with tempfile.TemporaryDirectory() as d:
            jar=Path(d)/'fixture';jar.write_bytes(b'build')
            before=self.merged();before['jarSha256']=sha(jar)
            args=dict(runner=lambda j,v:dict(cases=21),reference=jar,item=('dispatch','P19'),
                      status='DIRECT_GROUP_CALLBACK_REPLAY',report='directGroupReplay',scope='unit test')
            after=direct_evidence(before,jar,'java',**args)
            self.assertEqual([r['key'] for r,s in zip(after['items'],before['items']) if r!=s],['P19'])
            self.assertEqual(after['diagnosticCoverage'],before['diagnosticCoverage'])
            self.assertEqual(after['directGroupReplay']['jarSha256'],before['jarSha256'])
            with self.assertRaises(ValueError):
                direct_evidence(before,jar,'java',**(args|{'item':('dispatch','absent')}))
            def changed(j,v):
                j.write_bytes(b'replaced')
                return dict(cases=21)
            with self.assertRaises(ValueError):
                direct_evidence(before,jar,'java',**(args|{'runner':changed}))

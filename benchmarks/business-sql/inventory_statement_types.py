"""Materialize the pre-workload baseline from pinned source, not the local rule list."""
import argparse
import csv
import hashlib
import io
import json
import subprocess
import tarfile
from pathlib import Path

from replay_soar import COMMIT, HERE, SHA256, extract

# Lines are SQL literals in upstream tests, not local reconstructed examples.
TEST_TYPES = {
    36: "SELECT", 2023: "SELECT UNION", 919: "SELECT INTO OUTFILE",
    446: "INSERT VALUES", 1131: "INSERT SELECT", 1151: "INSERT ON DUPLICATE KEY UPDATE",
    447: "REPLACE VALUES", 145: "UPDATE", 1802: "UPDATE JOIN",
    144: "DELETE", 1801: "DELETE JOIN", 916: "LOAD DATA INFILE",
    1213: "USE (client delimiter)", 1216: "SHOW DATABASES (client delimiter)",
    2834: "CREATE TABLE", 1764: "CREATE TEMPORARY TABLE", 2835: "ALTER TABLE",
    1355: "CREATE INDEX", 2634: "CREATE UNIQUE INDEX", 2833: "CREATE DATABASE",
    1746: "CREATE VIEW", 1695: "CREATE TRIGGER", 1712: "CREATE PROCEDURE",
    1729: "CREATE FUNCTION", 2159: "TRUNCATE TABLE", 2160: "DROP TABLE",
    2161: "DROP DATABASE",
}

# Additional branches found by reading Vitess sql.y, rule switches and lexical
# rules. These are our synthetic probes, NOT upstream test fixtures.
PROBES = [
    ("DROP SCHEMA", "DROP SCHEMA auditdb", "RuleDataDrop", "SEC.003"),
    ("DROP VIEW", "DROP VIEW v", "RuleDataDrop", "SEC.003"),
    ("ALTER VIEW", "ALTER VIEW dual AS SELECT 1", "RuleCreateDualTable", "TBL.003"),
    ("ANALYZE TABLE", "ANALYZE TABLE dual", "RuleCreateDualTable", "TBL.003"),
    ("DROP INDEX", "DROP INDEX idx ON dual", "RuleCreateDualTable", "TBL.003"),
    ("CREATE OR REPLACE VIEW", "CREATE OR REPLACE VIEW v AS SELECT 1", "RuleForbiddenView", "TBL.006"),
    ("CREATE SCHEMA", "CREATE SCHEMA db DEFAULT CHARACTER SET latin1", "RuleTableCharsetCheck", "TBL.005"),
    ("CREATE TABLE LIKE", "CREATE TABLE dst LIKE src", "RuleNoOSCKey", "KEY.002"),
    ("CREATE TABLE AS SELECT", "CREATE TABLE dst AS SELECT * FROM src", "RuleNoOSCKey", "KEY.002"),
    ("REPLACE SELECT", "REPLACE INTO dst SELECT * FROM src", "RuleInsertSelect", "LCK.001"),
    ("INSERT SET", "INSERT INTO dst SET a=sysdate()", "RuleSysdate", "FUN.004"),
    ("REPLACE SET", "REPLACE INTO dst SET a=sysdate()", "RuleSysdate", "FUN.004"),
    ("SELECT INTO DUMPFILE", "SELECT a INTO DUMPFILE 'fixture' FROM t", "RuleLoadFile", "RES.008"),
    ("SELECT UNION ALL", "SELECT a FROM t UNION ALL SELECT * FROM u", "RuleSelectStar", "COL.001"),
    ("CREATE FULLTEXT INDEX", "CREATE FULLTEXT INDEX idx ON t(a)", "RuleFulltextIndex", "KEY.010"),
    # Keep the conditional inherited-key probes and separately test the directly observable target name.
    ("CREATE TABLE LIKE (target name)", "CREATE TABLE `dual` LIKE src", "RuleCreateDualTable", "TBL.003"),
    ("CREATE TABLE AS SELECT (target name)", "CREATE TABLE `dual` AS SELECT id FROM src", "RuleCreateDualTable", "TBL.003"),
    # Positive lexical advice even when the pinned parser also emits ERR.000.
    ("CALL", "CALL proc(' padded ')", "RuleSpaceWithQuote", "ARG.009"),
    ("CREATE EVENT", "CREATE EVENT ev ON SCHEDULE EVERY 1 DAY DO SELECT ' padded '", "RuleSpaceWithQuote", "ARG.009"),
    ("ALTER EVENT", "ALTER EVENT ev DO SELECT ' padded '", "RuleSpaceWithQuote", "ARG.009"),
    ("SIGNAL", "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=' padded '", "RuleSpaceWithQuote", "ARG.009"),
    ("HANDLER READ", "HANDLER t READ idx=(' padded ')", "RuleSpaceWithQuote", "ARG.009"),
    ("XA START", "XA START ' padded '", "RuleSpaceWithQuote", "ARG.009"),
]

def materialize(archive, java, jar, soar):
    if hashlib.sha256(archive.read_bytes()).hexdigest() != "6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6":
        raise ValueError("unexpected SOAR source archive")
    with tarfile.open(archive, "r:gz") as tar:
        def read(path):
            return tar.extractfile(f"soar-{COMMIT}/{path}").read()
        test = read("advisor/heuristic_test.go")
        if hashlib.sha256(test).hexdigest() != SHA256:
            raise ValueError("wrong pinned test source")
        impl = read("advisor/heuristic.go").decode().splitlines()
    cases = {c.line: c for c in extract(test.decode())[0]}
    fixtures = [cases[n] for n in TEST_TYPES]
    inp = ''.join(json.dumps({"sql": c.sql, "limits": {}}) + '\n' for c in fixtures)
    run = subprocess.run([java, "-cp", str(jar), str(HERE/"StaticReplay.java")],
                         input=inp, text=True, capture_output=True, timeout=120, check=True)
    rows = []
    for c, result in zip(fixtures, run.stdout.splitlines(), strict=True):
        got = json.loads(result)
        rule = c.function.removeprefix("Test")
        lines = [i for i, s in enumerate(impl, 1) if s.startswith("func ") and f") {rule}(" in s]
        if not lines:
            raise ValueError(rule)
        codes = got.get("codes", [])
        ok = bool(set(c.want.split("|")).intersection(codes))
        rows.append([TEST_TYPES[c.line], f"advisor/heuristic_test.go:{c.line}",
                     "advisor/heuristic.go:" + "|".join(map(str, lines)), c.want,
                     got["entry"], "|".join(codes), "SDK_ONLY" if ok else "MISSING",
                     "src/main/java/advisor/cli/Main.java:27 (no workload subcommand at baseline)"])
    extra = subprocess.run([java, "-cp", str(jar), str(HERE/"StaticReplay.java")],
        input="".join(json.dumps({"sql": q, "limits": {}})+"\n" for _,q,_,_ in PROBES),
        text=True, capture_output=True, timeout=120, check=True)
    import tempfile
    with tempfile.TemporaryDirectory() as temp:
        for (kind, sql, rule, want), result in zip(PROBES, extra.stdout.splitlines(), strict=True):
            proc = subprocess.run([soar,"-online-dsn=","-test-dsn=","-report-type=json","-query",sql],
                cwd=temp, capture_output=True, text=True, timeout=15, check=True)
            actual = next(iter(json.loads(proc.stdout).values()))
            if want not in actual:
                raise ValueError((kind,actual))
            got = json.loads(result)
            line = next(i for i,s in enumerate(impl,1) if s.startswith("func ") and f") {rule}(" in s)
            codes = got.get("codes", [])
            rows.append([kind, "synthetic: "+sql, f"advisor/heuristic.go:{line}", want,
                got["entry"], "|".join(codes), "SDK_ONLY" if want in codes else "MISSING",
                "src/main/java/advisor/cli/Main.java:27 (no workload subcommand at baseline)"])
    return rows

if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("archive", type=Path)
    ap.add_argument("--java", default="java")
    ap.add_argument("--jar", type=Path, default=HERE.parents[1]/"target/mysql-plan-advisor-0.1-SNAPSHOT.jar")
    ap.add_argument("--output", type=Path, required=True)
    ap.add_argument("--soar", required=True, type=lambda s: str(Path(s).resolve()))
    a = ap.parse_args()
    rows = materialize(a.archive, a.java, a.jar, a.soar)
    out = io.StringIO()
    writer = csv.writer(out, lineterminator="\n")
    writer.writerow(["statement_type","upstream_fixture","upstream_rule","expected_any","sdk_entry",
                     "observed_codes","baseline_status","workload_evidence"])
    writer.writerows(rows)
    a.output.write_text(out.getvalue(), encoding="utf-8")

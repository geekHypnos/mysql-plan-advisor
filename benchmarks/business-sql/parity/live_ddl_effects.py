"""DDL effects of packaged previews. Only fixed fixture inputs, isolated external mysqlqa, no host DB port."""
import argparse
import json
import re
import secrets
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from check_create_dispatch import audit, shape
from check_rewrite_lifecycle import run as workload
from oracle_rewrites import BUILDS, compare, sha, require_binary
from replay_workload_rewrites import read_cases

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent/"public-cases/percona/live-year"))
from dual_workload import external_engine,run

BASE="CREATE TABLE t(id INT AUTO_INCREMENT PRIMARY KEY,v DECIMAL(8,2)) ENGINE=InnoDB AUTO_INCREMENT=12 COMMENT='qa'"
CHANGES={
    "innodb":(BASE.replace("InnoDB","MyISAM"),BASE),
    "autoincrement":(BASE,BASE.replace("=12","=1")),
    "intwidth":(BASE.replace("INT ","INT(5) "),BASE.replace("INT ","INT(10) ")),
    "dmlorderby":("UPDATE t SET id=id+1 ORDER BY id DESC","UPDATE t SET id=id+1"),
    "truncate":("DELETE FROM t","TRUNCATE TABLE t"),
}
NEGATIVE={
    "innodb":[BASE],
    "autoincrement":[BASE.replace(" AUTO_INCREMENT=12","")],
    "intwidth":["CREATE TABLE t(a INT(5) ZEROFILL)","CREATE TABLE t(a DECIMAL(8,2))"],
    "dmlorderby":["UPDATE t SET id=id+1 ORDER BY id DESC LIMIT 1"],
    "truncate":["DELETE FROM t WHERE id=1","DELETE FROM t LIMIT 1"],
}


def require(condition,message):
    if not condition:raise ValueError(message)


def prepare(args):
    binary_hash=require_binary(args.soar,args.soar_build)
    result=audit(args.archive,args.probe,args.replay,soar_build=args.soar_build)
    result["soarSha256"]=binary_hash
    require(result["jarSha256"]==sha(args.jar),"mixed builds")
    cases=read_cases(args.archive)[0]
    refs=json.loads(args.replay.read_text())["fixtures"]
    invalid=[]
    for c,r in zip(cases,refs,strict=True):
        if r["comparison"]!="NO_OUTPUT":continue
        original,=c.sql
        local,=r["candidateSql"] or [original]
        golden,=c.want
        for q in (original,golden,local):shape(q)
        invalid.append((c.line,original,golden,local))
    samples={}
    for rule,(sql,expected) in CHANGES.items():
        def preview(q):
            return workload(args.jar,args.java,rule,q,True)
        row=preview(sql)
        require([v.strip() for v in row["outputs"]]==[expected],("unexpected preview",rule,row))
        require(not preview(expected)["outputs"],("not idempotent",rule))
        controls=[]
        for q in NEGATIVE[rule]:
            ctrl=preview(q)
            require(not ctrl["outputs"] and ctrl["steps"],("invalid negative",rule))
            controls.append(dict(sql=q,reason=ctrl["steps"][0]))
        with tempfile.TemporaryDirectory() as d:
            if rule in ("truncate","dmlorderby"):
                fixed=subprocess.check_output([str(args.soar.resolve()),"-online-dsn=","-test-dsn=",
                    "-report-type=rewrite","-rewrite-rules="+rule,"-query",sql],cwd=d,text=True,timeout=20).strip()
            else:
                fixed=json.loads(subprocess.check_output([str(args.probe.resolve()),rule,sql],cwd=d,text=True,timeout=20))
        # Only the three constant CREATE variants and the fixed DML alternatives are accepted.
        # Keep identifier and literal case significant; normalize known DDL keywords.
        canonical=fixed.replace("create table t (","create table t(").replace("decimal(","DECIMAL(").replace("comment=","COMMENT=")
        require(compare(canonical,expected) in ("LEXICAL","EXACT") and ";" not in fixed,("unexpected reference",rule,fixed))
        samples[rule]=dict(original=sql,fixed=fixed,local=row["outputs"][0],negative=controls)
    require(sha(args.jar)==result["jarSha256"],"JAR changed")
    return result,invalid,samples


def trial(version,arch,invalid,samples):
    password=secrets.token_hex(16)
    cid=run("docker","run","--detach","--pull=never","--network=none","--platform",arch,
            "--tmpfs","/var/lib/mysql:rw,size=768m","-e","MYSQL_ROOT_PASSWORD="+password,"mysql:"+version)
    try:
        def execute(sql,expect_error=None):
            proc=subprocess.run(["docker","exec","-i","-e","MYSQL_PWD="+password,cid,"mysql","--protocol=TCP",
                "-h127.0.0.1","-uroot","-BN","--raw"],input=sql,text=True,capture_output=True,timeout=30)
            if expect_error:
                require(proc.returncode==1 and re.search(r"ERROR "+re.escape(expect_error)+" ",proc.stderr),
                        ("unexpected mysql error",proc.stderr[:120]))
                return int(expect_error.split()[0])
            if proc.returncode:raise RuntimeError(proc.stderr[:160])
            return proc.stdout.strip()
        for _ in range(120):
            try:
                if execute("SELECT VERSION()")==version:break
            except RuntimeError:pass
            time.sleep(1)
        else:raise RuntimeError("startup timeout")
        execute("CREATE DATABASE fixture")
        def query(sql):return execute("USE fixture; "+sql)
        def create(sql):
            query("DROP TABLE IF EXISTS t; "+sql)
            ddl=query("SHOW CREATE TABLE t").split("\t",1)[1]
            generated=query("INSERT INTO t(v) VALUES(12.34); SELECT id,v FROM t")
            query("START TRANSACTION; INSERT INTO t(v) VALUES(2.34); ROLLBACK")
            return dict(showCreate=ddl,firstRow=generated,rowsAfterRollback=int(query("SELECT COUNT(*) FROM t")))
        def clear(sql):
            query("DROP TABLE IF EXISTS t,log_t; "+BASE+"; CREATE TABLE log_t(id INT) ENGINE=InnoDB;"
                  "CREATE TRIGGER record_delete AFTER DELETE ON t FOR EACH ROW INSERT INTO log_t VALUES(OLD.id);"
                  "INSERT INTO t(v) VALUES(1),(2)")
            result=query("START TRANSACTION; "+sql+"; SELECT ROW_COUNT(),(SELECT COUNT(*) FROM log_t);"
                         "ROLLBACK; SELECT COUNT(*) FROM t; INSERT INTO t(v) VALUES(3); SELECT LAST_INSERT_ID()")
            return dict(zip(("affected","deleteTriggerRows","rowsAfterRollback","nextId"),map(int,result.split()),strict=True))
        def shift(sql):
            query("DROP TABLE IF EXISTS t; CREATE TABLE t(id INT PRIMARY KEY) ENGINE=InnoDB; INSERT INTO t VALUES(1),(2)")
            if sql==CHANGES["dmlorderby"][0]:
                affected=int(query(sql+"; SELECT ROW_COUNT()"))
                error=None
            else:
                error=execute("USE fixture; "+sql,"1062 (23000)")
                affected=None
            return dict(mysqlError=error,affected=affected,ids=query("SELECT GROUP_CONCAT(id ORDER BY id) FROM t"))
        errors=[dict(line=line,errors=[execute("USE fixture; "+q,"1075 (42000)") for q in queries]) for line,*queries in invalid]
        rows={}
        for rule,sample in samples.items():
            check={"truncate":clear,"dmlorderby":shift}.get(rule,create)
            before,fixed,local=[check(sample[k]) for k in ("original","fixed","local")]
            require(fixed==local,("callback and preview diverge",rule))
            if rule=="dmlorderby":
                require(before==dict(mysqlError=None,affected=2,ids="2,3")
                        and local==dict(mysqlError=1062,affected=None,ids="1,2"),"unique key ordering")
            elif rule=="truncate":
                require(before==dict(affected=2,deleteTriggerRows=2,rowsAfterRollback=2,nextId=14)
                        and local==dict(affected=0,deleteTriggerRows=0,rowsAfterRollback=0,nextId=1),"DELETE/TRUNCATE effects")
            else:
                require(before["firstRow"]=="12\t12.34" and local["firstRow"]==("1" if rule=="autoincrement" else "12")+"\t12.34","seed")
                require(before["rowsAfterRollback"]==(2 if rule=="innodb" else 1) and local["rowsAfterRollback"]==1,"rollback")
                require("ENGINE=InnoDB" in local["showCreate"] and "COMMENT='qa'" in local["showCreate"],"options")
                if rule=="intwidth":require(before==local,"display width changed stored definition")
            rows[rule]=dict(original=before,preview=local,equalsFixed=True)
        # Independent fixture-admin oracle for OrderedIndexProbeTest, never supplied SQL.
        history=[]
        for statement in ("CREATE TABLE ordered65(a INT,b INT)", "ALTER TABLE ordered65 ADD INDEX ix(a)",
                          "ALTER TABLE ordered65 RENAME INDEX ix TO iy", "ALTER TABLE ordered65 DROP INDEX iy"):
            query(statement)
            history.append(query("SELECT CONCAT(INDEX_NAME,':',COLUMN_NAME) FROM information_schema.statistics "
                                 "WHERE TABLE_SCHEMA='fixture' AND TABLE_NAME='ordered65'"))
        require(history==['','ix:a','iy:a',''], 'index rename lost coverage')
        return dict(mysql=version,platform=arch,unkeyedAutoIncrement=errors,effects=rows,indexHistory=history)
    finally:run("docker","rm","-fv",cid)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ("archive","probe","replay","jar","output","soar"):parser.add_argument(name,type=Path)
    parser.add_argument("--java",default="java")
    parser.add_argument("--soar-build", choices=BUILDS, default="historical")
    args=parser.parse_args()
    external_engine()
    result,invalid,samples=prepare(args)
    result.update(samples=samples,versions=[])
    for v,arch in (("8.0.20","linux/amd64"),("8.0.44","linux/arm64")):
        result["versions"].append(trial(v,arch,invalid,samples))
        print(v,"OK",flush=True)
    args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n")

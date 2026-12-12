"""Run the public YEAR case on both disposable MySQL releases, only on the specified external Colima profile."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess as sp
import tempfile
import time

def run(*args, data=None, timeout=120):
    proc=sp.run(args,input=data,text=True,capture_output=True,timeout=timeout)
    if proc.returncode: raise RuntimeError(f"{Path(args[0]).name} exited {proc.returncode}")
    return proc.stdout.strip()

def verify_disks(home,storage,volume):
    for relative in ("_lima/colima-mysqlqa/disk","_lima/_disks/colima-mysqlqa/datadisk"):
        disk=(storage/relative).resolve(strict=True)
        if not disk.is_relative_to(volume) or not disk.is_file() or disk.stat().st_dev!=volume.stat().st_dev:
            raise ValueError("disk outside expected volume")
        if not (home/relative).samefile(disk):raise ValueError("runtime is not using the specified external disk")

def external_engine():
    home=Path(os.environ["COLIMA_HOME"]).resolve()
    storage=Path(os.environ.get("MYSQLQA_STORAGE_HOME",str(home))).resolve(strict=True)
    if storage.parts[1:2]!=("Volumes",) or len(storage.parts)<4:
        raise ValueError("expected a dedicated external COLIMA_HOME")
    volume=Path(*storage.parts[:3])
    if not os.path.ismount(volume): raise ValueError("external volume is not mounted")
    verify_disks(home,storage,volume)
    if os.environ.get("DOCKER_CONTEXT") or os.environ.get("DOCKER_HOST")!="unix://"+str(home/"mysqlqa/docker.sock"):
        raise ValueError("refusing unexpected Docker endpoint")
    if run("docker","info","--format","{{.Name}} {{.DockerRootDir}}")!="colima-mysqlqa /var/lib/docker":raise ValueError("unexpected daemon")
    for path in ("docker","containerd"):
        src=run("colima","ssh","-p","mysqlqa","--","findmnt","-n","-o","SOURCE","-T","/var/lib/"+path)
        if src!="/dev/vdb1[/"+path+"]":raise ValueError("unexpected guest storage: "+src)

def wait_for_forward(port,version):
    # The guest can already run SELECT while the host forward is still starting.
    # Probe only the unauthenticated greeting; never retry a workload execution.
    prefix=b"\x00\x0a"+version.encode("ascii")+b"\x00"
    for _ in range(20):
        try:
            with socket.create_connection(("127.0.0.1",int(port)),timeout=1) as sock:
                with sock.makefile("rb") as stream:
                    greeting=stream.read(3+len(prefix))
            if greeting[3:]==prefix:return
            if greeting:raise ValueError("unexpected MySQL handshake")
        except OSError:pass
        time.sleep(0.5)
    raise RuntimeError("MySQL host forwarding unavailable")

def save(path, obj): path.write_text(json.dumps(obj,ensure_ascii=False,indent=2)+"\n")
def trial(version,platform,out):
    public=Path(__file__).resolve().parent
    sql=(public.parent/"grouped-year.sql").read_text().strip()
    jar=Path("target/mysql-plan-advisor-0.1-SNAPSHOT.jar").resolve()
    root,reader=secrets.token_hex(16),secrets.token_hex(16)
    image="mysql:"+version
    container=run("docker","run","--detach","--pull=never","--platform",platform,"--tmpfs","/var/lib/mysql:rw,size=768m",
                  "-p","127.0.0.1::3306","-e","MYSQL_ROOT_PASSWORD="+root,image)
    try:
        def mysql(text,setup=False):
            user,pwd=("root",root) if setup else ("reader",reader)
            args=[] if setup else ["main_year"]
            return run("docker","exec","-i","-e","MYSQL_PWD="+pwd,container,"mysql","--protocol=TCP","-h127.0.0.1",
                       "-u"+user,"-BN",*args,data=text,timeout=150)
        for i in range(121):
            try:
                if mysql("SELECT VERSION();",True)==version:break
            except RuntimeError:pass
            time.sleep(1)
        else: raise RuntimeError("startup failed on "+version)
        mysql((public/"fixture.sql").read_text(),True)
        mysql("CREATE USER 'reader'@'%' IDENTIFIED BY '"+reader+"';"
              "GRANT SELECT ON main_year.* TO 'reader'@'%';"
              "GRANT SELECT ON performance_schema.threads TO 'reader'@'%';"
              "GRANT SELECT ON performance_schema.events_statements_history TO 'reader'@'%';"
              "UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN ('events_statements_current','events_statements_history');",True)
        if mysql("SELECT COUNT(*) FROM trips;")!="300004":raise ValueError("incorrect fixture size")
        port=run("docker","port",container,"3306/tcp").split(":")[-1]
        wait_for_forward(port,version)
        with tempfile.TemporaryDirectory() as tmp:
            d=Path(tmp);profile=d/"profile.json";digest=d/"digest.json";private=d/"private.json"
            save(profile,dict(url="jdbc:mysql://127.0.0.1:"+port+"/main_year",user="reader",sourceSchema="main_year",
                              samples={"BB":dict(schema="main_year",sha256=hashlib.sha256(sql.encode()).hexdigest())}))
            save(digest,{"classes":[dict(attribute="fingerprint",checksum="BB",fingerprint=sql.lower().replace("2021","?"),
                                         query_count=1,metrics={"Query_time":{"sum":"1"}},example={"query":sql})]})
            report=json.loads(run(Path(os.environ["JAVA_HOME"])/"bin/java","-jar",jar,"workload","--mode","compare","--isolated-readonly",
                                  "--password-stdin","--target-profile",profile,"--digest",digest,"--format","json",
                                  "--include-sql","--private-report",private,data=reader+"\n",timeout=155))
            item=report["items"][0]; raw=json.loads(private.read_text())["items"][0]["_private"]
        measure=item["measurement"]
        if not measure["equalResults"] or measure["measuredPairs"]!=8 or item["verification"]["reasonCode"]!="MEASURED":
            raise ValueError((version,item["verification"]))
        candidate,=raw["candidateSql"]
        independent={}
        results=[]
        for side,q in (("before",sql),("after",candidate)):
            select=("SELECT SQL_TEXT, ROWS_EXAMINED, TIMER_WAIT FROM performance_schema.events_statements_history "
                    "WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID()) "
                    "ORDER BY EVENT_ID DESC LIMIT 1;")
            lines=mysql(q+";\n"+select).splitlines()
            observed,rows,timer=lines.pop().split("\t");results.append(sorted(lines))
            if observed!=q or int(rows)!=measure[side]["rowsExaminedMedian"] or int(timer)<=0:raise ValueError("cannot independently confirm counters")
            independent[side]=dict(rowsExamined=int(rows),serverMs=int(timer)/1e9)
        if results[0]!=results[1] or len(results[0])!=measure["resultGroups"]:raise ValueError("independent result mismatch")
        save(out,dict(server=version,platform=platform,fixtureRows=300004,sql=sql,candidate=candidate,measurement=measure,
                      plans={k:raw[k+"FullPlan"] for k in ("before","after")},independent=independent,
                      actualGrants=mysql("SHOW GRANTS;").splitlines(),groups=results[0],
                      jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest()))
        print(version,item["verification"]["reasonCode"],measure["changeAfterMinusBefore"],flush=True)
    finally:run("docker","rm","-fv",container)
if __name__=="__main__":
    external_engine()
    directory=Path("target")/("dual-public-year-"+str(time.time_ns()));directory.mkdir()
    print(directory,flush=True)
    for v,arch in (("8.0.20","linux/amd64"),("8.0.44","linux/arm64")):trial(v,arch,directory/(v+".json"))

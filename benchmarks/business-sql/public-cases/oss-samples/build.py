"""Rebuild from the named upstream GitHub API blob JSONs and the pinned JOB tarball."""
import base64, csv, hashlib, json, re, sys, tarfile
from collections import defaultdict
from decimal import Decimal
from pathlib import Path

source, out, queries = map(Path,sys.argv[1:])
out.mkdir(parents=True,exist_ok=True)
queries.mkdir(parents=True,exist_ok=True)
def write(name, header, rows):
    with (out/name).open("w",newline="") as f:
        w=csv.writer(f); w.writerow(header); w.writerows(rows)

blobs={"009":"7eece5d8e8207d9f412f7b475457ff200482faa1","030":"9bb5dccfad7157b69184398ecbbbfbc26efa7d23","052":"37b556a0d69801f951c12f9cd089ff5c98507e66"}
rows=[]
for n,sha in blobs.items():
    b=base64.b64decode(json.loads((source/(n+".json")).read_text())["content"])
    assert hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()==sha
    totals=defaultdict(list)
    for event in re.split(rb"(?m)^# Query_time: ",b)[1:]:
        secs=Decimal(event.split()[0].decode())
        sql,=re.findall(rb"(?im)^select [^\r\n]+;",event)
        sql=sql.decode(); assert re.fullmatch(r"select (?:\d+|\*|\w+) from \w+;",sql,re.I)
        key=re.sub(r"^select \d+ from","select ? from",sql.lower())
        totals[key].append((sql,secs*1000))
    for i,(key,events) in enumerate(sorted(totals.items()),1):
        tid=f"percona-{n}-{i}";sample=events[0][0];(queries/(tid+".sql")).write_text(sample+"\n")
        rows.append((tid,sha,key,len(events),sum(v for _,v in events),sample))
write("percona.csv",["id","source_blob","shape","events","total_ms","first_observed_sql"],sorted(rows,key=lambda r:(-r[4],r[0])))

commit="a39603662e023e449cb2121997a5034df9e02ebf"
rows=[]
with tarfile.open(source/"job.tar.gz") as t:
    for m in t:
        match=re.fullmatch(r"gregrahn-join-order-benchmark-"+commit[:7]+r"/(\d+[a-z])\.sql",m.name)
        if not match:continue
        assert m.isfile()
        b=t.extractfile(m).read();tid="job-"+match[1]
        (queries/(tid+".sql")).write_bytes(b)
        rows.append((tid,match[1]+".sql",hashlib.sha256(b).hexdigest()))
assert len(rows)==len(set(r[0] for r in rows))==113
write("job.csv",["id","upstream_file","sql_sha256"],sorted(rows))

"""Build the T1 intake from a pinned Percona tarball. Temp SQL is not a client parameter template."""
from collections import Counter, defaultdict
import csv, hashlib, json, re, sys, tarfile
from datetime import datetime, timedelta
from decimal import Decimal as D
from pathlib import Path

explore = sys.argv[4:] == ["--explore"]
arc, out, examples = map(Path, sys.argv[1:4] if explore else sys.argv[1:])
out.mkdir(exist_ok=True, parents=True)
examples.mkdir(exist_ok=False, parents=True, mode=0o700)
commit = "44dc676879a470120e39e39593083854e4248987"
source = f"https://github.com/percona/qan-api/tree/{commit}/test/qan"
prefix=f"percona-qan-api-{commit[:7]}/test/qan/"
pinned_blobs={'003/query_class_metrics': '527d0b569539dcdc33559fdab1c1d62ecf813fef', '003/query_global_metrics': '3b85e69378eb6812008f6439529f8b0241625582', '003/query_classes': '3e109dbe05b3fae09db4fe792a3a463f8d870a33', '003/query_examples': '11f93f8d7ed66f9e5119f26e8b3e2ffb7f0f8f34', 'july1-7/query_classes': '5b0d558166734f147afe69706d13fb6e063c7310', 'july1-7/query_class_metrics': '87ddc09b1db0e354bfba562ee217745f02b2c372'}
with tarfile.open(arc) as t:
    hashes={}
    def rows(name):
        b=t.extractfile(prefix+name+".tab").read()
        assert hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()==pinned_blobs[name]
        hashes[name]=hashlib.sha256(b).hexdigest()
        return [line.split("\t") for line in b.decode().splitlines()]
    m=rows("003/query_class_metrics"); g=rows("003/query_global_metrics")
    canon=rows("003/query_classes"); ex=rows("003/query_examples")
    old=rows("july1-7/query_classes"); twin=rows("july1-7/query_class_metrics")
assert Counter(tuple(r[i] for i in (0,1,2,3,4,6)) for r in m)==Counter(tuple(r[i] for i in (1,3,4,5,6,8)) for r in twin)
begin=datetime(2013,7,1); step=timedelta(minutes=5)
buckets={(str(begin+i*step),str(begin+(i+1)*step)) for i in range(7*288)}
assert len(g)==len(buckets) and {(r[1],r[2]) for r in g}==buckets and all(r[0]=='3' for r in g)
assert len({(r[0],r[2]) for r in m})==len(m) and all(r[1]=='3' and (r[2],r[3]) in buckets for r in m)
classes={r[0]:r for r in canon}; assert len(classes)==len(canon)
# Source scope = query classes with exactly one archived referenced schema, not guessed per-call default database.
target="mpb_recovered"
ids=set()
for r in old:
    assert classes[r[0]][1:4]==r[1:4]
    db=set(re.findall(r'SHOW CREATE TABLE `([^`]+)`\.',r[4],re.I))
    status_db=set(re.findall(r'SHOW TABLE STATUS FROM `([^`]+)`',r[5],re.I))
    if db==status_db=={target}:ids.add(r[0])
agg=defaultdict(lambda:[0,D(0)]);daily=defaultdict(lambda:[0,D(0)])
for r in m:
    if r[0] not in ids:continue
    calls,ms=int(r[4]),1000*D(r[6])
    assert calls>=0 and ms>=0
    for item in (agg[r[0]],daily[r[2][:10]]):item[0]+=calls;item[1]+=ms
assert set(agg)==ids and len({classes[i][1] for i in ids})==len(ids)
tid=lambda i:"Q"+i
order=sorted(ids,key=lambda i:(-agg[i][1],tid(i)))
cols=next(csv.reader((Path(__file__).resolve().parents[2]/"intake/top-templates.csv").open()))
def dump(name,obj):(out/name).write_text(json.dumps(obj,ensure_ascii=False,indent=2)+"\n")
dump("batch.json",dict(batch_id="public-qan-july1-7-s01",scope="QAN 实例 3，查询类关联单一归档 schema S01；只统计已发布的类指标，不等于按每次执行的默认库拆账",source=source,mysql_version="MySQL，原服务端小版本未发布",fingerprint_version=f"上游 QAN class checksum + fingerprint，冻结 {commit}，原采集器版本未知",timezone="UTC",window_start="2013-07-01T00:00:00+00:00",window_end="2013-07-08T00:00:00+00:00",rank_by="total_ms",top_n=20))
with (out/"top-templates.csv").open("w",newline="") as f:
    w=csv.DictWriter(f,cols);w.writeheader()
    for i in order:
        w.writerow(dict(template_id=tid(i),schema_id="S01",fingerprint_id=classes[i][1],calls=agg[i][0],total_ms=agg[i][1],input_kind="归一化指纹",source_basis=f"003/query_classes.tab class_id={i}。QAN 指纹非应用 SQL；日志示例不证明绑定方式。"))
# Only example text retained for a separate replay. Keep upstream SQL private in temp files.
def unescape(s):
    chars={'n':'\n','r':'\r','t':'\t','0':'\0','b':'\b','Z':'\x1a','\\':'\\'}
    return re.sub(r'\\([nrt0bZ\\])',lambda m:chars[m[1]],s)
refs={}
for i in (order if explore else order[:20]):
    matches=sorted((r for r in ex if r[0]==i and r[1]=='3' and '2013-07-01'<=r[3]<'2013-07-08' and r[6] not in ('',r'\N')),key=lambda r:(r[3],r[2],r[6]))
    if matches:
        r=matches[0]; b=unescape(r[6]).encode()
        (examples/(tid(i)+'.sql')).write_bytes(b)
        if explore:
            (examples/(tid(i)+'.fp')).write_text(classes[i][3])
        refs[tid(i)]={'example_ts':r[3],'period':r[2],'sql_sha256':hashlib.sha256(b).hexdigest()}
dump("provenance.json",dict(commit=commit,source_sha256=hashes,global_buckets=len(g),class_buckets=len(m),global_calls=sum(int(r[4]) for r in g),published_class_calls=sum(int(r[4]) for r in m),published_classes=len(classes),scope_classes=len(ids),scope_daily={k:[v[0],str(v[1])] for k,v in sorted(daily.items())},selected_calls=sum(agg[i][0] for i in order[:20]),examples=refs))

# Display-only, anonymized form of the upstream grouping key; never submit it to MySQL.
keywords=set("select insert into update delete set from where and or in limit order by asc desc values as distinct group having like not is null on join left right inner outer count sum lower upper max min sql_calc_found_rows offset explain replace ignore union all".split())
lookup={}
def safe_word(m):
    k=m[0].strip('`').lower()
    if not m[0].startswith('`') and k in keywords:return k.upper()
    return lookup.setdefault(k,"id%03d"%(len(lookup)+1))
with (out/"template-shapes.csv").open("w",newline="") as f:
    w=csv.writer(f); w.writerow(["template_id","calls","total_ms","upstream_fingerprint_sha256","display_only_anon_fingerprint"])
    for i in order:
        fp=classes[i][3]
        assert re.fullmatch(r'[A-Za-z0-9_`\s.,()/*?+!=]+',fp)
        w.writerow([tid(i),*agg[i],hashlib.sha256(fp.encode()).hexdigest(),re.sub(r'`\w+`|\b[A-Za-z_]\w*',safe_word,fp)])

"""Compare the fixed index-advisor callback with current bound grouping proofs."""
import json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('fixed-group-keys.jsonl')


def replay(jar,java):
    ref=[json.loads(l) for l in REFERENCE.read_text().splitlines()]
    specs=[dict(sql=r['sql'],case=str(i),diagnostic='GRP.001',sources=['t']) for i,r in enumerate(ref)]
    specs.append(dict(specs[0],case='missing',missing=True))
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE.with_name('CandidateReplay.java'),REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.CandidateReplay'],input=json.dumps(specs).encode(),timeout=30)
    for spec,expected,line in zip(specs,[r['code'] for r in ref]+['OK'],raw.splitlines(),strict=True):
        obj=json.loads(line);out=obj['diagnostic'];hits=out['hits']
        if obj['case']!=spec['case'] or out['metadataUnavailable']!=('missing' in spec) or [h['code'] for h in hits]!=([] if expected=='OK' else [expected]):raise ValueError((spec,obj))
        for hit in hits:
            spans={loc['metric']:spec['sql'][loc['span']['start']:loc['span']['end']] for loc in hit['locations']}
            if spans!={'fixed_key':'x.a' if 'JOIN' in spec['sql'] else 'a','equality':'x.a=1' if 'JOIN' in spec['sql'] else 'a=1'}:raise ValueError(spans)
    return dict(callbackCases=len(ref),missingCatalogCases=1,liveMysql=False)

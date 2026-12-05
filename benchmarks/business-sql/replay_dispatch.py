"""Feed all pinned grammar cases to the offline Go probe and reject missing or duplicate output."""
import csv
import io
import subprocess
import tempfile
from pathlib import Path
import argparse
from replay_soar import HERE

def replay(binary):
    cases={r['production']:r['sample'] for r in csv.DictReader((HERE/'soar-statement-grammar.csv').open())}
    buf=io.StringIO()
    csv.writer(buf).writerows(cases.items())
    with tempfile.TemporaryDirectory() as tmp:
        output=Path(tmp)/'probe.csv'
        subprocess.run([binary,output],cwd=tmp,input=buf.getvalue(),text=True,capture_output=True,check=True,timeout=120)
        rows=output.read_text().splitlines()
    data=list(csv.DictReader(rows))
    if [r['probe_id'] for r in data]!=list(cases) or any(int(r['registered_nonignored'])<1 or None in r for r in data):
        raise ValueError('incomplete fixed-version dispatch evidence')
    return '\n'.join(rows)+'\n'

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('binary',type=lambda s:Path(s).resolve());p.add_argument('output',type=Path)
    a=p.parse_args();a.output.write_text(replay(a.binary))

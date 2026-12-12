"""I13: trusted metadata transcript into the packaged Java read-side advisor."""
import json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('WidthReplay.java')


def replay(jar,java):
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        output=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.WidthReplay'],timeout=30)
    expected=dict(exact=0,over=765,charUnits=191,dynamic=0,page8k=383,page4k=191,fullComposite=0,oneColumn=0,text=191,blob=765,json=None,missing=191)
    for line in output.splitlines():
        row=json.loads(line);case=row['case'];prefix=expected.pop(case)
        want=[] if prefix is None else [dict(columns=['k','z'] if case=='fullComposite' else ['k'],
            prefix={'k':prefix} if prefix else {},unknownBudget=case=='missing')]
        if row['candidates']!=want:raise ValueError((case,row,want))
    if expected:raise ValueError('missing width controls')
    return dict(scenarios=12,liveMysql=False)

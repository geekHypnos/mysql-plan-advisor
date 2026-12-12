"""I14: compare installed ordered key parts to proposed parts, never by key name."""
import json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('CoverageReplay.java')


def replay(jar,java):
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('WidthReplay.java'),REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        output=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.CoverageReplay'],timeout=30)
    expected=dict(exact=[],leftPrefix=[],reverse=['k','z'],shortPrefix=['k'],invisible=['k'],repeat=['k','z'],noCatalogCover=['k','z'],twoAliases=['k'])
    for line in output.splitlines():
        row=json.loads(line);cols=expected.pop(row['case'])
        if row['candidates']!=([dict(columns=cols,prefix={},unknownBudget=False)] if cols else []):raise ValueError(row)
    if expected:raise ValueError('missing index coverage cases')
    return dict(scenarios=8,liveMysql=False)

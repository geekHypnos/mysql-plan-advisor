"""Run the fixed Java index experiment on the dedicated external test engine only."""
import json
import os
from pathlib import Path
import subprocess
import sys

HERE=Path(__file__).resolve().parent
ROOT=HERE.parents[2]


def verify_engine():
    if os.environ.get('TESTCONTAINERS_HOST_OVERRIDE'):
        raise ValueError("JDBC host override forbidden")
    if not os.environ.get("COLIMA_HOME") or not os.environ.get("DOCKER_HOST"):
        raise ValueError("dedicated mysqlqa engine required")
    sys.path.insert(0,str(HERE.parent/'public-cases/percona/live-year'))
    from dual_workload import external_engine, run
    external_engine()
    for version in ('8.0.20','8.0.44','8.4.4'):
        run('docker','image','inspect','--format','{{.Id}}','mysql:'+version)
    return run('docker','info','--format','{{.ID}}')


def main(args):
    if args:
        raise ValueError("索引实验不接受任何外部目标、SQL、卷或参数。")
    verify_engine()
    env=dict(os.environ,MYSQL_ADVISOR_IT_TMPFS='true',TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE='/var/run/docker.sock')
    subprocess.run(['./mvnw','-o','package'],cwd=ROOT,env=env,check=True)
    verify_engine()
    subprocess.run(['./mvnw','-o','-Pit','test-compile','failsafe:integration-test','failsafe:verify',
                    '-Dit.test=IndexExperimentIT,WorkloadIndexIT'],cwd=ROOT,env=env,check=True)
    output=ROOT/'target/index-v06-summary.json'
    subprocess.run([sys.executable,HERE/'collect_index_v06.py','--runs',ROOT/'target/index-v06',
                    '--output',output],cwd=ROOT,check=True)
    print(output.with_suffix('.md').read_text())
    for v in ('8.0.20','8.0.44'):
        path=ROOT/'target/auto-optimize'/v/'index-experiment.json'
        print(v,'仅限合成夹具，写入成本未知。报告：',path.relative_to(ROOT))
        for case in json.loads(path.read_text())['cases']:
            print('案例',case['ordinal'],'结果一致',case['equalResults'],'建索引 ms',
                  case['installed'].get('buildWallMs','已有键覆盖，不建索引'))
            for label in ('originalKeys','installed'):
                side=case[label]
                for key in ('original','rewrite'):
                    if key not in side:
                        continue
                    trial=side[key]
                    print(label,key,'检查行数',trial['rowsExaminedMedian'],'耗时 ms',trial['serverMsMedian'],
                          '次级索引分配字节',side['secondaryAllocatedBytes'],'计划',trial['plan'])


if __name__=='__main__':
    main(sys.argv[1:])

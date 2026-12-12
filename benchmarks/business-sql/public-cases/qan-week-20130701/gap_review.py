"""Attach representative-only heuristic evidence. Never infer a verdict on the client template."""
import csv,sys
from pathlib import Path
p=Path(sys.argv[1])
def rows(n):
    with (p/n).open() as f:return list(csv.DictReader(f))
by_id={r['id']:r for r in rows('example-review.csv')}
columns="template_id,total_ms,pattern,gap,soar_rule,official_source,decision,reason,counterexample,gap_assessment".split(',')
with (p/'soar-gap-review.csv').open('w',newline='') as f:
    w=csv.writer(f);w.writerow(columns)
    for t in rows('top-templates.csv'):
        if t['template_id'] not in by_id:continue
        r=by_id[t['template_id']]
        for code in r['rule_codes'].split('|'):
            w.writerow([r['id'],t['total_ms'],'QAN 归一化指纹','缺少应用原文/代表计划',code,
                        'https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/rules.go' if code else '',
                        '待评估','仅代表样例命中提示；无业务契约或等价性证据' if code else '静态评审未接受代表样例' if r['status']=='REJECTED' else '代表样例无静态提示；不能排除计划问题',
                        '相同指纹下参数选择性和计划可能不同','资料不足待评估'])

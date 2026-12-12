"""Check nested query and HAVING scopes against pinned SOAR without a database."""
import argparse
from pathlib import Path
from check_dml_membership import check

CASES = [
    ("SELECT d.a FROM (SELECT a FROM u WHERE (u.k=?)) d WHERE EXISTS (SELECT 1 FROM w WHERE (w.a=d.a) AND (w.b=2 OR w.b=3))", True),
    ("SELECT (SELECT x FROM q WHERE (q.id=?)) AS v FROM t", True),
    ("SELECT k, COUNT(*) AS n FROM t WHERE (k>?) GROUP BY k HAVING ((n>1) OR (k=?)) AND (COUNT(*)>?)", True),
    ("SELECT k FROM t GROUP BY k HAVING (SUM(v)>1) UNION ALL SELECT k FROM u GROUP BY k HAVING MAX(v)>2", True),
    ("SELECT a FROM t WHERE EXISTS (SELECT 1 FROM u WHERE (a=1 OR b=2) AND c=3)", False),
]
if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary", type=Path)
    p.add_argument("jar", type=Path)
    p.add_argument("--java", default="java")
    check(**vars(p.parse_args()), fixtures=CASES, sdk_rule="RM_PARENTHESIS", fixed_rule="rmparenthesis")

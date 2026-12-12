"""Classify the three fixed callback strings on small integer multisets (not a MySQL gate)."""
from collections import Counter
import json
from pathlib import Path
import sqlite3

INPUT = Path(__file__).with_name("subquery-join.jsonl")
EXPECTED = [
    ("equal_unique", [(1,)], [(1,)]),
    ("duplicate_rhs", [(1,), (2,), (None,)], [(1,), (1,)]),
    ("null_rhs", [(1,), (2,), (None,)], [(1,), (None,)]),
    ("empty_rhs", [(1,), (None,)], []),
]

def run():
    records = [json.loads(s) for s in INPUT.read_text().splitlines()]
    assert len(records) == 3
    for case, outer, inner in EXPECTED:
        with sqlite3.connect(":memory:") as db:
            for name, rows in (("t1", outer), ("t2", inner)):
                db.execute(f"CREATE TABLE {name} (id INTEGER)")
                db.executemany(f"INSERT INTO {name} VALUES (?)", rows)
            states = []
            for rec in records:
                original = Counter(db.execute(rec["input"]))
                try:
                    actual = Counter(db.execute(rec["fixed"]))
                except sqlite3.OperationalError as ex:
                    if str(ex) != "no such column: t2.id":
                        raise
                    states.append("unbound reference")
                else:
                    states.append("same rows" if actual == original else "different multiplicity")
            expected = ["different multiplicity" if case == "duplicate_rhs" else "same rows",
                        "unbound reference", "same rows"]
            if states != expected:
                raise AssertionError((case, states))
            print(case, *states, sep=" | ")

if __name__ == "__main__":
    run()

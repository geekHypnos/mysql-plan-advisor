join-sort.json is a hand-written MySQL 8.0 format-v1 fixture for the shape of
SELECT DISTINCT a.id FROM a JOIN b ON a.id=b.id ORDER BY a.id.
It was not captured from a server; costs and flags are not optimizer predictions.
Field reference: https://dev.mysql.com/doc/refman/8.0/en/explain.html

world-country.json retains the relevant fields from the MySQL 8.0 manual's
world.country example (same URL; exact server patch version not specified):
EXPLAIN FORMAT=JSON SELECT Name FROM country WHERE Code LIKE 'A%';

runtime-multiloop.tree is a synthetic 8.0-style iterator tree for fractional
per-loop metrics, indentation, scientific notation and an unexecuted child.
It is a parser fixture, not a measured workload.

`fingerprint-length.json` contains synthetic SQL, not business workload data.
The `bytes` values are the lengths of the fingerprints returned by the Percona
implementation vendored in SOAR c12ae96, not the lengths of the SQL strings.
From the project root, recheck with
`python3 benchmarks/business-sql/audit_soar_fingerprint.py /path/to/soar-c12ae96.tar.gz`.
Requires a local Go 1.20+ toolchain for this reference check only. It verifies
the input source digest and uses a disposable build cache without downloading
modules. This checks reference data, not SDK coverage or MySQL performance.

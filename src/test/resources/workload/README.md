# Percona Toolkit 3.7.0 fixed export

Synthetic input, no database connection. Work from this directory with the original
[v3.7.0 script](https://github.com/percona/percona-toolkit/blob/v3.7.0/bin/pt-query-digest)
(SHA256 291f73796972c52038e2a8650afd9f7988af48e8bdd67f118d67d5e8ff61f8d1).
Perl map key order varies; sort JSON keys, retaining original scalar types and array order.

    for fmt in json json-anon; do
      LC_ALL=C TZ=UTC perl "$PT" --config '' --no-version-check --output "$fmt" --group-by fingerprint --order-by Query_time:sum --limit 2 --outliers '' input.slow | python3 -m json.tool --sort-keys --indent 2 > "$fmt.fixture.json"
    done

SHA256 after canonicalization:

    a3aa60dfdd155bf2135530152e6c2c334c9a3c1c26ec5b9a8a9003d10fc773e1  input.slow
    c19803ac582ce50101ee6b7fec2602cfce78f6829017bfe3eea6f022bebc1582  json-anon.fixture.json
    209f964bcba46cc2083365961233856edff88b9dc6648d295fb020adb5ef9ef4  json.fixture.json

Four events, three classes, two imported classes: UPDATE 10.000003 s (two calls)
ranks above SELECT 6 s (one call). Report denominator 18.000003 s; imported
denominator 16.000003 s. The example SQL is not a runtime instruction. In particular
the upstream UPDATE example has an as_select suggestion which must never be executed.

statement-contract.json combines examples attributed to the pinned XiaoMi SOAR Apache-2.0
sources (see META-INF/third-party/soar) with synthetic controls. See the source references
in each row and the adjacent benchmark generators. Rebuild from the project root with:

    python3 benchmarks/business-sql/make_statement_contract.py ARCHIVE --soar SOAR_BIN --output src/test/resources/workload/statement-contract.json

All 103 positives and 103 controls pass through the public workload CLI. Multiple probes may
exercise the same statement type. A fingerprint-policy positive does not count as a
statement-specific semantic rule; DERIVED cases check an unproven key, not a missing key.

## Truncated ranking by a different upstream metric

`ranked-by-rows.slow` changes only the last event from 2 seconds to 30 seconds. Generate the companion fixture from this directory:

    LC_ALL=C TZ=UTC perl "$PT" --config '' --no-version-check --output json --group-by fingerprint --order-by Rows_examined:sum --limit 1 --outliers '' ranked-by-rows.slow | python3 -m json.tool --sort-keys --indent 2 > ranked-by-rows.fixture.json

SHA-256: input `9b474dfa642033a57e1cd01cc49d6582c737ffa17e0e265e821328313850a1d6`; canonical output `1c87a2f5e40723e83d69ce1fc7a0fdf9d23c6463a00192ddd05b24578958592d`.
The one-call 30-second class is absent from classes. Of the 46.000003 report seconds, the only imported template costs 10.000003 seconds (21.74%). The exported global denominator does not make it the report-wide top SQL.

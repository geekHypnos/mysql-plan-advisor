# MySQL Plan Advisor

[简体中文](README.md) · **English** · [v0.7.1](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.7.1) · [CLI & SDK](REFERENCE.md)

[v0.7.1 validation report](benchmarks/business-sql/acceptance/2026-12-25-business-coverage-v071/README.md): checked grouped-count previews and metadata-only sales report analysis. On 33 distinct replay templates, fixed-policy index advice increased from 13 to 26 templates, not 26 verified speedups. No new automatic rewrite recommendation.

[v0.7.0: annual order counts](benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/orders.md) · Opt in with `--auto-shape yearCount` on an isolated read-only replica. In the public replay only the indexed fixture benefited.

v0.6.7: fix a false positive in the SQL privacy test and review eight SOAR differences. No runtime changes. [Offline report](benchmarks/business-sql/acceptance/2026-12-25-soar-fixed-v067/README.md)

[First batch: offline QAN review](benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/README.md): 29 public examples audited offline; no matching snapshot or runtime change.

v0.6.6: separate JOIN lookup edges, suggest local keys for correlated filters, and track offline table recreation. No expansion of automatic execution. [Acceptance report](benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v066/README.md)

[v0.6.5: preview COUNT rewrites for single-table integer filters without execution](benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v065/README.md)

[v0.6.4 acceptance report](benchmarks/business-sql/acceptance/2026-12-23-soar-effective-v064/README.md): range comparison diagnostics and plan threshold fixes. Three MySQL versions tested; 175/183 scoped SOAR checks verified, 8 partial.

Find the MySQL queries worth optimizing first. This Java CLI and SDK ranks query templates by total time and uses the SQL syntax tree and execution plan to diagnose problems. For supported queries, it generates rewrites, compares results, rows examined and timings on an isolated server, and explains why it recommends or skips a candidate.

## Quick start without a database

Run these commands from the repository root with JDK 21 or later and the included Maven Wrapper. The bundled synthetic sample needs no MySQL server, Docker or Percona Toolkit installation.

```sh
./mvnw package
JAR=target/mysql-plan-advisor-0.1-SNAPSHOT.jar
java -jar "$JAR" workload --digest src/test/resources/workload/json.fixture.json --top 2
```

Expect two templates. The first ran twice and accounted for 10.000003 seconds, or 55.56% of total reported time. This is historical time, not projected savings. Offline review does not execute SQL.

For your own workload, use a pt-query-digest JSON report grouped by fingerprint. Add `--format json` for machine-readable output. CLI messages and some report descriptions are in Chinese.

## Choose a command

| Task | Command | Database access |
|---|---|---|
| Aggregate MySQL FILE slow logs | `slowlog` | Offline |
| Rank and review query templates | `workload` | Offline by default |
| Review a statement or enforce a CI policy | `audit` | Offline |
| Inspect SQL and a saved JSON plan | `inspect` | Offline |
| Get an estimated plan and index advice | `analyze` | Metadata and EXPLAIN, no query execution |
| Inspect a runtime plan | `verify` | **Executes the SELECT** |
| Compare the original and generated SQL | `compare --auto-optimize` | **Executes the original and eligible candidates** |

Run `java -jar "$JAR" <command> --help` for options. See the [operations guide](docs/operations-plan.md) for trend monitoring with `watch` and local reports with `serve`.

## Compare a slow query

Assume the isolated test database `app` contains an InnoDB table `orders` with an integer primary key `id` and a DATETIME column `created_at`. Save this query as `query.sql`:

```sql
SELECT id FROM orders WHERE DATE(created_at) = '2024-02-29';
```

Use a dedicated read-only account and supply one password line on standard input for each command. The first command only analyzes the query. The second executes it. Save the private report to a new file and keep it out of Git.

```sh
java -jar "$JAR" analyze --sql-file query.sql --format json \
  --url jdbc:mysql://localhost:3306/app --user reader --password-stdin

java -jar "$JAR" compare --auto-optimize --isolated-readonly \
  --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
  --sql-file query.sql --save-json evidence.json
```

When the column type and date values pass validation, the advisor can replace the date function with a half-open interval that allows an index range scan:

```sql
SELECT id FROM orders
WHERE created_at >= '2024-02-29' AND created_at < '2024-03-01';
```

Read `optimization.decision`. Only `RECOMMENDED` identifies a single winner. The report explains mismatched results, missing counters or insufficient gains. Matching results on one snapshot do not prove equivalence for all data.

## Is this a drop-in replacement for Xiaomi SOAR?

No. The table uses the [pinned SOAR comparison](benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/README.md) (`c12ae96`).

| Capability | SOAR inventory | Current support |
|---|---:|---|
| SQL statement audit | 82 families | Audit entry points for all 82 |
| Diagnostics | 125 IDs | 123 entry points; upstream disables `JOI.003` and `JOI.004` |
| Automatic rewrites | 23 names | 20 active; upstream leaves input unchanged for `innull`, `or2union` and `join2sub` |
| Index advice | 21 behaviors | Entry points for all 21 |
| Dispatch | 19 behaviors | Entry points for all 19 |

The 82 statement families are counted separately. Of the other 188 items, 183 have workload entry points. Audit support does not imply safe execution or identical recommendations. In the historical 64 index scenarios per version, physical advice matched in 38, differed in 24 and was not comparable in two upstream errors.

## v0.6.3: grouped OR and positive IN trials


[Acceptance report](benchmarks/business-sql/acceptance/2026-12-23-automatic-v063/README.md)

Use `compare` or authorized `workload --mode compare` on an isolated read-only database with `--auto-optimize --isolated-readonly` and one explicit shape:

- `--auto-shape orKeys`: group equalities by column on one table (up to two columns). Default rows behavior is unchanged.
- `--auto-shape semiKeys`: positive membership with no inner filter, two same-key OR equalities or an integer IN list. Deduplicate inner keys, not outer rows.

Matching results do not imply a speedup. A measured sample does not establish full SOAR rule parity.

## v0.6.2: test three SOAR rewrites against MySQL

[Three-version validation and remaining gaps](benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/README.md)

Add one `--auto-shape` to the single-query comparison above or to `workload --mode compare`:

|Shape|SOAR rule|What changes|
|---|---|---|
|`joinKeys`|or2in|Merge equalities on the same column in an inner join's WHERE into IN.|
|`semiKeys`|sub2join|Filter and deduplicate inner keys before joining, preserving outer duplicates.|
|`groupFilter`|having|Push exact text key membership below grouping, preserving WHERE precedence and ascending key order.|

Use an isolated read-only database. The limit is 10 templates, one candidate per template. Empty results or incomplete measurements cannot win. Public reports omit SQL. Use `--save-json` for a new private file, or `--include-sql --private-report` for workload. See [examples and limits](REFERENCE.md#automatic-shapes). These restricted paths do not imply every SOAR rewrite is safe to execute.

## v0.6.1: Did the extra index help this query?

[Local acceptance and coverage](benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md)

Prepare two static schemas on **one isolated instance**. Use the same table definition except for one additional ordinary index on the second copy. Use one read-only account for both copies and the required statement counters.

```sh
java -jar "$JAR" compare --auto-optimize --isolated-readonly \
  --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
  --index-schema app_indexed --expect-index idx_created_at \
  --sql-file query.sql --format json --save-json private-new.json
```

Read plans, actual rows examined and server milliseconds in `dualCompare.rounds`, then check `edges`, `readVerdict` and `uncertainEdges`. A/C run the original on each copy; B/D run the same generated rewrite. Without a unique safe rewrite only A/C run. Single-table explicit projections (rows) and restricted groups (`--auto-shape group2`) only. Two cells take up to 36 sample executions; four take up to 72. Metadata, date integrity checks (potentially a full scan), plans and counter requests are additional, within one 120-second deadline. No DDL or write test. Matching results do not establish dataset equality or causality. [Limits and exit codes](REFERENCE.md#dual-index)

## v0.6.0: Which queries could share an index?

Prepare `digest.json` and an independently verified target profile, `isolated.json`. The profile identifies the source schema, read-only account and SHA-256 hashes of approved samples. See the [profile example](REFERENCE.md#workload-profile).

```sh
java -jar "$JAR" workload --mode analyze --digest digest.json --top 20 \
  --target-profile isolated.json --password-stdin --isolated-readonly \
  --soar-index-advice --index-summary --format json
```

- `indexSummary.groups` merges identical physical index definitions and ranks them by total time and call count for templates that still need testing. It never applies index DDL.
- `needsTestCoverage` counts each template once. If A took 70 seconds and B took 20, the total remains 90 seconds even when A also needs another index.
- The separate [index lab](benchmarks/business-sql/auto-optimize/README.md) uses fixed synthetic data only. It measures the original, rewrite alone, index alone and both together, and reports build time, space and write costs separately. It does not accept application database connections.

## Java SDK

```java
var sdk = new advisor.core.MysqlAdvisor();
var report = sdk.analyze(connection, sql, advisor.core.AnalyzeOptions.DEFAULT);
String plan = sdk.explain(connection, sql);
```

## Validation and reference

v0.6.5 was tested against MySQL 8.0.20, 8.0.44 and 8.4.4. Synthetic measurements are not production forecasts. GitHub releases provide source code, not prebuilt JARs.

- [Full CLI and SDK reference (Chinese and English)](REFERENCE.md)
- [Validation report (Chinese)](benchmarks/business-sql/acceptance/2026-12-15-index-v06/README.md) · [JSON](benchmarks/business-sql/acceptance/2026-12-15-index-v06/index-v06-summary.json)
- [Capabilities and limitations (Chinese)](docs/optimization-backlog.md)

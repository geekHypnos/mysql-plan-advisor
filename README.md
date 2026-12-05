# MySQL Plan Advisor (MVP)
## 一条命令拿到诊断、改写与真库对照

在隔离的 MySQL 8.0 InnoDB 副本上使用只读账号（采集实测指标还需可读 performance_schema.threads 和 performance_schema.events_statements_history，并启用语句 history 与计时）：

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare --isolated-readonly \
      --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
      --sql-file query.sql --save-json evidence.json

直接输出原 SQL 的慢因与证据、工具生成的完整优化 SQL、前后索引与计划估算、实际检查行数和服务端耗时，以及本次结果是否一致。可选 --format json；--save-json 保存同一次测量的完整计划和逐轮数据，不覆盖旧文件。**compare 实际执行查询**；analyze 仍不执行输入 SELECT。本轮 compare 支持的形态是单表 SELECT 分组列, COUNT(*) ... WHERE YEAR(日期列)=年份 GROUP BY 同一分组列，不接受任意 SQL 或手填替代 SQL。在线 analyze 新支持这种分组的 COUNT(*)，verify 的执行白名单没有改变。见 [已有 Percona 样本的真库报告](benchmarks/business-sql/public-cases/percona/live-year/README.md)。

## 其他用法

Java 21+, Maven. Build with `./mvnw package`; execute the MySQL 8.0.44
Testcontainers gate with `./mvnw -Pit -Dit.test=AnalyzeIT verify` (requires Docker).
For Colima set DOCKER_HOST to its Unix socket and TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE
to /var/run/docker.sock.

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar analyze \
      --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
      --sql-file query.sql --format json

Supply one password line on stdin via your credential manager. Default format: text.
Use a SELECT-only account. CLI accepts a plain host/port/database URL, not
credentials or driver options in the URL. Both output formats derive from
the same report. No findings means no matching rules, not proof of optimality.

    var sdk = new advisor.core.MysqlAdvisor();
    var report = sdk.analyze(connection, sql, advisor.core.AnalyzeOptions.DEFAULT);
    String jsonPlan = sdk.explain(connection, sql);

For analyze/explain: ordinary EXPLAIN and metadata reads only. Caller-owned connections remain open;
the SDK never commits, rolls back or changes connection settings. The CLI closes
its own connection. Metadata failures are warnings; EXPLAIN failures are errors.

Offline (no JDBC connection or credentials):

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar inspect --sql-file query.sql --explain-file plan.json --format json

Both modes run five plan rules and three structural checks: YEAR or DATE on a filter
column, a literal LIKE pattern starting with % or _, and LIMIT offsets of
10,000 or more by default. SQL evidence uses half-open UTF-16 offsets into
the supplied SQL. In the current whitelist use explicit ESCAPE (e.g.
LIKE '!%abc' ESCAPE '!') for a literal wildcard; backslash-containing
literals remain unsupported. The offline `inspect` command does not generate candidates.

For SQL alone, the separate SDK call `sdk.inspectIndexHints(sql)` returns
single-column hypotheses. For example, `SELECT * FROM sakila.film f WHERE f.length=?`
yields `sakila.film.length` with the original span of `f.length` and a quoted
ADD INDEX **preview**. Status is always `SCHEMA_UNVERIFIED`: this API takes no
connection, cannot confirm a base table or type, and cannot detect an existing
index. Check the real session object, index definitions, width and selectivity
before treating a hint as actionable. It does not measure cardinality, suggest
dropping an index, or run the DDL. These hints are not included in the existing
`inspect`, `analyze` or `verify` reports.

The offline review handles conjunctive column equalities, the first eligible
range per table instance, qualified join keys and simple grouping/ordering
keys. A preserved outer-join side is not a lookup side merely because it occurs
in ON. Ambiguous, merged or possibly correlated names do not identify a table;
mixed-direction sorts and ordering without a WHERE do not yield separate
ordering hints. UNION arms retain separate scopes; for positive IN subqueries
both operands must identify local sources to suggest membership keys. A
mode-dependent double-quoted operand is not treated as either a known string
literal or a bound column. Explicit `USING(id)` is join-key evidence for
each identifiable lookup operand, not a binding for an unqualified `WHERE id=?`.
No offline columns are inferred for NATURAL JOIN. Parameters are fine for this offline review.

For a write, use `sdk.inspectMutationIndexHints(sql)` instead. It inspects
lookup conditions in supported UPDATE/DELETE statements and the source SELECT
in INSERT/REPLACE (including UNION arms). SET targets and destination column
lists are not lookup keys. For example, `UPDATE orders SET note=? WHERE tenant=?`
yields only `orders.tenant`, with evidence pointing into the original UPDATE.
A supported VALUES-only insert returns an empty list. Forms outside this
whitelist (e.g. a subquery in SET or ON DUPLICATE KEY UPDATE) are rejected,
not reported as “no hint”. Neither the write nor the DDL preview is executed.

For SELECTs outside the ordinary EXPLAIN grammar, the metadata-only SDK call
Signed, decimal and scientific numeric predicates are also recognized by the index-only
review, including numeric IN lists and BETWEEN bounds. The metadata path does not
suggest a string-column lookup based on a numeric comparison.

`reviewQueryIndexes(connection, sql, AnalyzeOptions.DEFAULT)` uses the same
SELECT shapes as offline index hints, but requires bound input and rejects
mode-dependent double quotes. It checks current-session persistent tables,
column types and existing indexes. UNION arms have independent bindings and
share one statement-wide limit of three candidates; no SELECT, plan or DDL
from the caller is executed. Its report contains candidates and warnings,
not a simulated EXPLAIN or proof of index use.
For a positive filter such as `tenant IN (7,NULL)`, only 7 can match.
The index reviewer classifies that as one lookup, treats multiple non-NULL
values as a range, and proposes no key for an all-NULL list alone. This does
not remove NULL from the SQL or generalize the rule to NOT IN.

With a borrowed connection, `sdk.reviewMutationIndexes(connection, sql, AnalyzeOptions.DEFAULT)`
returns an `AnalysisReport` containing metadata-backed index candidates and warnings.
For `UPDATE orders SET note='paid' WHERE tenant=7 AND created>=20240101`
(with integer keys), it can suggest `(tenant, created)` rather than two
independent single-column hints. An existing covering index suppresses it.
It does not send the write or an EXPLAIN to JDBC, read table data, issue DDL,
or change connection state. It uses session-visible source tables, not an
INSERT destination's dictionary; VALUES-only writes need no lookup. A
shadowing temporary table or inaccessible dictionary yields a warning rather
than a schema-free guess. Bound review rejects placeholders and mode-dependent
double quotes before JDBC; use the offline entry point for parameterized SQL.
This is not validation of assignments, destination types or write permissions.

Online analyze also returns up to three heuristic index candidates (up to
three columns each by default), with reasons and validation steps, not DDL.
To render a separate, named ADD INDEX preview, explicitly call
`candidate.previewAddIndex("idx_lookup")`. It preserves key-part order and
per-column prefix lengths, accepts simple identifiers only and performs no
JDBC calls. The caller must verify name availability, the current target
schema and engine limits. It does not issue DDL or propose dropping an index.
For SOAR-style naming, `candidate.suggestedName()` uses `idx_` plus the ordered
column names; `suggestedName("ix_")` overrides the prefix. The preferred name
fits the 64-character limit but can collide after truncation. Pass it to the
connection-aware preview below when you need collision checking. For offline
single-column hints, `hint.previewWithPrefix("ix_")` returns a named preview
without changing its `SCHEMA_UNVERIFIED` status or checking the catalog.
For a schema-qualified candidate, `sdk.previewAddIndex(connection, candidate, "idx_lookup")`
also checks the persistent table in the current session and reads all reported
index names. A case-insensitive collision gets the first unused suffix
(`_2`, `_3`, …) within the 64-character limit. Invisible and functional index
names count too. This does not reserve the name, revalidate the candidate's
columns or apply it; review the current definition before using the preview.
A visible
BTREE index suppresses a candidate if its leftmost parts match in order and
each part is full length or at least as long as the proposed prefix.
For a homogeneous multi-column ORDER, its varying sort columns in that
prefix must also have compatible relative directions (all ASC or all DESC).
A column proved fixed by WHERE does not constrain the scan direction.
Mixed-direction ORDER, expressions, ambiguous owners, or a WHERE term that
cannot contribute a lookup do not extend a candidate with sorting keys;
independent filter candidates and diagnostics are retained. When GROUP BY
and ORDER BY coexist, only GROUP BY contributes a suffix. Online analysis can
still offer a sort-only candidate without a WHERE, unlike the offline hints.
This API does not design mixed-direction indexes or guarantee a filesort disappears.
See the MySQL manual on [ORDER BY optimization](https://dev.mysql.com/doc/refman/8.0/en/order-by-optimization.html)
and [STATISTICS.COLLATION](https://dev.mysql.com/doc/refman/8.0/en/information-schema-statistics-table.html).
A varying leading range outside the ORDER list prevents both otherwise identical
indexes from providing that order; suffix direction alone is then not a reason
to recommend a second index.
For example, a utf8mb4 VARCHAR(255) lookup can produce `label(191)`;
JSON keeps `columns: ["label"]` and `prefixLengths: {"label": 191}` separate.
The optional sixth AnalyzeOptions argument, maxIndexColumns (0–16), limits key parts independently of byte budgets and the three-candidate limit. Use 5 for SOAR’s default width; 0 suppresses proposals and skips dedicated metadata review/sampling after input validation.
The last two arguments of `new AnalyzeOptions(rows, filtered, offset,
maxIndexColumnBytes, maxIndexBytes)` set advisory payload budgets (defaults:
767 bytes per part, 3072 total). These are policy thresholds, **not** detected
engine limits or EXPLAIN key_len. Numeric/temporal parts consume the remaining
budget; shortened strings leave two bytes of headroom. Nonbinary prefixes
count characters, binary prefixes count bytes; TEXT/BLOB require a prefix.
No prefix is suggested solely to satisfy a sort or group. Missing size
metadata is reported as unassessed, not zero; without a known unit no LOB
candidate is produced. Check prefix selectivity, storage engine, row format
and page size before experimenting. See the [MySQL prefix index rules](https://dev.mysql.com/doc/refman/8.0/en/column-indexes.html)
and [InnoDB limits](https://dev.mysql.com/doc/refman/8.0/en/innodb-limits.html).
For each table instance, conjunctive filters contribute equality columns first
(including singleton literal IN and IS NULL on known nullable columns), then at
most the first distinct range column (inequalities, multi-value literal IN,
[NOT] BETWEEN, fixed-prefix LIKE or IS NOT NULL on a known nullable column).
GROUP BY / ORDER BY columns may follow; this is not a promise of sort elimination.
String columns compared to numeric literals do not supply lookup terms.
For ENUM/SET, string equality and all-string IN can supply lookup terms;
lexical ranges, LIKE, ordinal/bitmask comparisons, and joins to a different
field do not. BIT accepts unsigned integer predicates within the SELECT
whitelist, not quoted strings. Packed keys are never shortened: ENUM/SET use
the declared member count and BIT the declared bit count, following [MySQL
storage requirements](https://dev.mysql.com/doc/refman/8.0/en/storage-requirements.html).
Sampling budgets ENUM/SET by the maximum label output in bytes, not packed
key size; an unknown output bound means no probe for that column.
No table scan or cardinality measurement is performed by ordinary analyze.
Use an account with table-level SELECT and visibility of all columns and indexes
on the analyzed tables; incomplete privilege-filtered metadata may not be
distinguishable from a complete result. Offline inspect never suggests indexes.

**Outer joins (JOI.003).** Analyze reports a LEFT/RIGHT JOIN only when a
WHERE predicate of the **same block** rejects that edge's null-extended rows.
The finding locates both the join and the rejecting predicate. For example,
`l LEFT JOIN r USING(id) WHERE r.status='open'` qualifies; a filter on
`l.status`, a merged `id`, or `r.status IS NULL` alone is not proof.
One rejecting conjunct suffices; every disjunct must reject the same optional
side. This is diagnostic only: check the intended treatment of unmatched
rows, not an instruction to move WHERE to ON. MySQL can already perform
[outer join simplification](https://dev.mysql.com/doc/refman/8.0/en/outer-join-simplification.html).

**Fixed GROUP BY / ORDER BY keys.** Analyze can report a bound key fixed by
a conjunctive WHERE equality or singleton IN in the same query block. It
distinguishes table instances even in a self-join; an outer-join ON predicate,
a correlated inner filter, OR, or a multi-value IN is not proof. Supported
domains include integer literals, canonical decimal strings for integer
comparisons with absolute value below 2^53, four-digit YEAR values 1901–2155,
and CHAR/VARCHAR equality in a known column collation. Equal sort keys do
not imply identical stored text. Reports locate the key and predicate; they
do not remove GROUP BY or promise a faster plan.

`sdk.reviewGroupByAliases(connection, sql)` diagnoses grouping by a computed
output name in flat SELECT blocks, including individual UNION operands. All
operands are validated before metadata access. Each resolves its own aliases;
only table definitions are shared across operands. For example, with `items(id INT)`,
`SELECT MOD(id,2) AS parity FROM items GROUP BY parity` reports CLA.010;
changing the alias and group key to `id` does not, because the base column
wins. Both the use and its projection definition have source spans. This
metadata-only call reads each relevant persistent table definition once, never
the statement or a plan. Missing/temporary definitions, ambiguous expressions
and wildcard outputs do not prove alias use. Normal online analyze reuses the
definitions it already reads for its existing supported SELECT subset; offline
review never assumes an unseen column is absent.

**Column comparisons (SOAR ARG.003).** Normal `analyze` checks bound WHERE
and JOIN ON operands using the same column metadata read. For a statement
that may fail EXPLAIN (for example, two incompatible column collations), use
`sdk.reviewComparisons(connection, sql)`. This SDK call issues only SHOW
CREATE TABLE and a parameterized column metadata query per persistent table;
it does not read rows, request plans or suggest rewrites/indexes. A type or
known charset/collation difference is reported with separate source spans for
the two operands. The message does not assert a CAST direction or a lost
index. Missing metadata, ambiguous aliases and merged USING columns are not
proof of a mismatch; inspect report warnings when metadata is unavailable.
UNION operands are bound separately. For the supported UPDATE/DELETE read side
or INSERT/REPLACE SELECT source, use `reviewMutationComparisons(connection, sql)`.
It shares the read-source allowlist of the mutation index review; it does not
compare SET/VALUES assignment types, inspect destination-only tables, or execute DML.

The comparison-only entry accepts signed integers, decimals and exponent
notation, including mixed literal IN and NOT IN lists. A NULL member has
no conversion family and does not hide a mismatch in another member. For instance, in
`label NOT IN ('-1.25', -1.25, 4e2)` on VARCHAR, the finding points to the
second item, not its quoted lookalike. Evidence distinguishes the written
decimal from an approximate exponent literal without rounding its source text
(see [MySQL numeric literals](https://dev.mysql.com/doc/refman/8.0/en/number-literals.html)).
A numeric literal compared with a string column keeps the existing
`IMPLICIT_NUMERIC_COMPARISON` code. A fractional or exponent literal compared
with an integer column is a type-family advisory (`ARG.003`), not proof of
loss of precision. Other diagnosed differences also use `ARG.003`.
The full [SOAR literal family table](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/heuristic.go#L290) is opt-in through this entry: even an exact comparison such as DECIMAL = integer may get an informational finding. Ordinary analyze retains its narrower policy. This does not widen analyze, explain or verify. Quoting or unquoting
literals can change results. See MySQL's [comparison conversion rules](https://dev.mysql.com/doc/refman/8.0/en/type-conversion.html)
and [collation coercibility](https://dev.mysql.com/doc/refman/8.0/en/charset-collation-coercibility.html).

**Opt-in cardinality check on an isolated copy (SDK only).** Supply a factory
for a fresh, non-pooled SELECT-only connection to a stable MySQL 8.0 fixture
(no concurrent DDL); the sampler closes it. This is not a flag on normal
analyze or verify and never runs the input SELECT. UNION branches share the
table/row budgets but not their column bindings. For supported DML, use
`sampleMutationIndexCandidates(factory, sql, options, maxRows, minPercent)`
to sample only the read sources. A VALUES-only write has no read sources and
does not open a connection; a write is never passed to the driver.

    var r = sdk.sampleIndexCandidates(isolatedFactory, sql, AnalyzeOptions.DEFAULT,
                                      1000, 5.0); // max fixture rows/table, minimum distinct %
    // r.samples(): table, column, non-NULL distinct count, visible rows
    // r.uniqueColumns(): proven non-null single-column keys, NOT measured counts
    // r.indexCandidates(), r.warnings()

For eligible filter/join columns, each confirmed local InnoDB table receives
at most one aggregate over a derived SELECT with LIMIT (row budget + 1).
The numerator is [COUNT(DISTINCT column)](https://dev.mysql.com/doc/refman/8.0/en/aggregate-functions.html)
under the column's collation; the denominator is COUNT(*) from the same
statement, including NULL rows. For an empty or oversized table there is
no measured ratio: an arbitrary first N is not a representative sample.
A proven single full-column PRIMARY or NOT NULL UNIQUE key can be ranked
without touching its values. For equality and range roles separately, sort
measured columns by descending distinct percentage (stable ties); unmeasured
columns retain their slot. A measured percentage strictly below the explicit
threshold drops the column; zero disables this filter. GROUP/ORDER terms
are not independently reordered. This is a column-level heuristic, not the
selectivity of a particular predicate, a prefix, or a promise of a faster plan.

Limits: 1–4096 rows/table, 4 distinct source tables per request, 8 measured
columns/table, 2 MiB of declared projected payload/table including the extra
row (not a disk or engine memory guarantee). The sampler does not materialize
TEXT/BLOB. Identity, engine, width, permission or budget limitations are
reported rather than replaced with invented counts. Sampling SELECTs request
a 1 s server execution limit and a 2 s JDBC timeout; a timeout fails the call
without retry, not a hard deadline on connection establishment or driver I/O.
[Why LIMIT prevents derived-table merging](https://dev.mysql.com/doc/refman/8.0/en/derived-table-optimization.html).

**Day filter candidate (implementation pending regression and release acceptance).**
For a single persistent table with a bound DATETIME column, a single WHERE
predicate such as `DATE(o.created_at) = '2024-02-29'` can yield
`(o.created_at >= '2024-02-29' AND o.created_at < '2024-03-01')`.
Only the matched predicate is replaced. Its original UTF-16 span identifies
both the finding and the candidate. Invalid calendar days, an unrepresentable
next day, TIMESTAMP, missing metadata and multiple YEAR/DATE matches do not
produce this candidate. Non-NULL source values must be valid complete dates;
neither a SQL mode nor a plan proves this data precondition.
Offline inspection does not infer a column type. No speedup is asserted.
Future acceptance runs use DateRangeRewriteTest and the DateRangeRewriteIT
scenario called by the existing two-version VerifyReleaseIT. The latter compares
both queries on the same read-only snapshot, including duplicate projected
values and NULL. It writes ordinary EXPLAIN and offline comparison evidence
to the version's release-evidence directory, not a timing measurement.

Online analyze may return a PENDING_VALIDATION YEAR_EQ_TO_RANGE candidate for
one YEAR(date_column) = year predicate in a single-table WHERE. Use a known
DATE/DATETIME column and literal year 1000..9998. No query is replaced or
executed by the advisor. For example (Java SDK, SELECT-only fixture connection):

    String original = "SELECT id FROM orders o WHERE YEAR(o.created_at)=2024 ORDER BY id";
    var report = sdk.analyze(connection, original, advisor.core.AnalyzeOptions.DEFAULT);
    for (var candidate : report.rewriteCandidates()) {
        System.out.println(candidate.preconditions());
        System.out.println(candidate.candidateSql());
        System.out.println(sdk.explain(connection, original));
        System.out.println(sdk.explain(connection, candidate.candidateSql()));
    }

Before adoption, check historical data for incomplete dates, then compare both
result sets (including duplicates and specified order) in one read-only snapshot.
Comparing plans alone does not establish equivalence or improvement.

SDK runtime verification (explicitly executes the SELECT):

    var runtime = sdk.explainAnalyze(
        () -> DriverManager.getConnection(isolatedReadOnlyUrl, reader, password),
        original, VerifyOptions.DEFAULT);

Use a new physical connection on each call, never a pool or an application
connection. Use a SELECT-only account on an isolated replica/test server.
Default query budget: 3000 ms; applies to execution, not opening the connection
or completing driver cleanup. Configure connect/socket timeouts in the driver.
On timeout or interruption the verifier attempts cancellation and discards the
connection; a client error is not confirmation that server work has stopped.

### Explicit runtime CLI
On an isolated SELECT-only test server (not a production primary):

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar verify \
      --sql-file query.sql --url jdbc:mysql://localhost:3306/app --user reader \
      --password-stdin --timeout 3s --format json

Unlike analyze/inspect, verify actually runs the SELECT. Accepted query budgets
are positive whole seconds or milliseconds (e.g. 500ms); default 3s. Reports
go to stdout, errors to stderr. Exit 0: report produced (findings allowed);
2: command-line syntax error; 1: validation, input, connection or execution
failure. Never retry a timed-out query automatically.

Local SDK stages: use sdk.parseExplain(json) to inspect an estimated plan,
or sdk.runRules(new AnalysisInput(sql, plan, AnalyzeOptions.DEFAULT)) to run
offline rules. Run mvn -Pit verify to build the executable JAR and execute the
release matrix. The 8.0.20 image requires linux/amd64 (emulation on ARM).
The release IT writes sanitized SQL, plans, JSON, stderr and exit codes under
target/release-evidence/<server-version>/.

Borrowed connections: metadata-based suggestions require SHOW CREATE TABLE to
resolve the name to a persistent table on that same session. If a temporary
table shadows it, the object is a view, or verification is unavailable, only
that table's suggestions are omitted; SQL and plan findings remain available.

On verify timeout/interruption the caller waits at most 100 ms for the cancel
attempt before independently starting physical abort/close, with another
100 ms cleanup grace. Driver cleanup can continue in the background. This
bounds waiting for cleanup, not server execution or connection setup. The CLI
uses a 5 s JDBC connect timeout; SDK connection settings belong to the factory.

Parameter markers: inspect/analyzeExplain accepts unbound ? markers in supported
expressions for offline diagnosis. Online analyze, explain and verify reject
them before JDBC access; a '?' inside a quoted literal is ordinary data. A
diagnosed YEAR or DATE predicate that cannot produce a candidate gives the reason in
its recommendation or in report warnings. Both > and >= are range predicates
for the same ordered-prefix and metadata checks.

### Compare estimated plans (SDK, offline)
For a caller-confirmed original/candidate pair from the same environment:

    String before = sdk.explain(connection, original);
    String after = sdk.explain(connection, candidate.candidateSql());
    var comparison = sdk.comparePlans(before, after); // also accepts two saved JSON plans

Only a matching single-table operator chain yields field comparisons. Other
supported JSON v1 shapes are shown side by side with reasons and local evidence
paths. Missing fields are not zero or false. This does not verify table identity,
result equivalence or actual speed. No JDBC connection is used by comparePlans. In either comparison mode,
`rows_examined_per_scan` has unit `rows/scan`: this is an estimate per scan,
not a measured or cumulative row count.

For offline advisory review without a captured plan, use
`sdk.reviewSql(sql)`. The first SOAR-aligned checks flag wildcard projections
(COL.001) and SELECT blocks reading a table without WHERE (CLA.001). These
are prompts for review, not instructions to change result semantics. This
entry point accepts a single SELECT, never opens a connection and does not
grant permission to execute the input through analyze or verify.

Offline review also reports implicit/redundant aliases, mixed join syntax,
repeated base tables in a join chain, GROUP BY without ORDER BY, mixed sort
directions, ORDER BY RAND, literal/ordinal grouping or sorting, HAVING,
multi-argument COUNT(DISTINCT ...) and single-table DISTINCT star patterns.
These are contextual checks, not proof of poor performance: e.g. HAVING on an
aggregate must not be mechanically moved into WHERE, and a self-join may be
required. These checks do not change the existing analyze/inspect rule set.

Static mutation review is a separate SDK call with no JDBC argument:

    var findings = sdk.reviewMutationSql("UPDATE items SET label = 'archive'");

It accepts a single INSERT, REPLACE, UPDATE, DELETE or TRUNCATE for advisory
inspection. It checks unfiltered UPDATE/DELETE, UPDATE ordering/limit, missing
target columns, batches above 100 VALUES rows, query-sourced writes, duplicate-key
updates and TRUNCATE. It neither executes the statement nor generates executable
DDL. CREATE TABLE and ALTER TABLE are also reviewed for selected DDL advisories; this method does not accept multi-statement input. An empty result
only means none of these checks matched.

For a separate offline DDL candidate, use
`sdk.mergeAlter("ALTER TABLE t ADD a INT; ALTER TABLE t ADD b DATE;")`.
The offline planner accepts independent ADD/DROP/MODIFY/CHANGE/RENAME column
operations, named secondary index additions/removals/renames, and ADD/DROP
PRIMARY KEY in its supported MySQL grammar. Standalone CREATE [UNIQUE] INDEX
and DROP INDEX are normalized to ALTER clauses, preserving uniqueness, key-part
prefix lengths and directions. Column definitions are copied from the source,
including supported literal defaults and comments. For example:

    String batch = "CREATE UNIQUE INDEX ix ON t (label(6) DESC, id); "
                 + "ALTER TABLE t ADD note VARCHAR(30) DEFAULT 'x;y'";
    var candidate = sdk.mergeAlter(batch);
    // ALTER TABLE t ADD UNIQUE INDEX ix (label(6) DESC, id), ADD note VARCHAR(30) DEFAULT 'x;y';

`mergeAlter` still requires at least two statements and exactly one resolved
spelling of the target (backticks may differ; case and schema are not inferred).
`mergeAlterByTable(batch, true)` explicitly accepts regrouping **independent**
tables; it returns one candidate per target in first-seen order, with source
operations in their original order, including singleton groups. Grouping is
all-or-nothing. Each evidence span points into the **whole input batch**.
The planner refuses conflicting column/index names, dependencies on a changed
column, ambiguous default schemas or case, and unrecognized clauses.
Table renames are refused by default. For a single table, `mergeAlter(batch,
true)` explicitly accepts a name change **only as the final operation**:
e.g. `ALTER TABLE t ADD v INT; ALTER TABLE t RENAME TO next_t`.
Both names must use the same explicit schema or both be unqualified. Case-only
renames, cross-schema moves, subsequent uses and explicit DDL policy settings
are refused. The caller must check destination availability and dependencies. Dropping a column alongside dropping or renaming an existing index
requires schema knowledge and is refused. Explicit LOCK and ALGORITHM settings
must match throughout each table group; they appear once in the output,
never silently weakened. This does not prove the requested algorithm is usable.
Validate on the same schema, data and server version: DDL commit boundaries,
error handling, locks, constraints and rebuild costs can change. Nothing is
executed by these methods; never pass these candidates to verify.

For an unpaged top-level UNION tree, `sdk.rewriteUnionAll(sql, true)`
produces a complete offline candidate only when the caller explicitly accepts
duplicate rows. A false contract, mixed set operations, paging or an already
all-UNION-ALL tree is rejected. Parenthesized set operands are included, but a
UNION inside a leaf SELECT’s scalar subquery or derived table is not rewritten:
accepting duplicates in the final result does not authorize changing a subquery’s
cardinality. The report includes the original operator
locations. No database call or performance claim is made.

To audit existing indexes on one known table (separate from suggesting a new index):

    var overlaps = sdk.reviewExistingIndexes(connection, "app.orders");

Only session-resolved persistent tables are inspected. The method issues SHOW CREATE TABLE
and SHOW INDEX on the caller's connection, releases its own JDBC resources and never
issues DDL. EXACT means identical visible BTREE key parts, prefix lengths and
directions; LEFT_PREFIX means the entire shorter sequence is the start of the
other. PART_PREFIX means only the **last** matched column indexes fewer
characters/bytes (e.g. `label(4)` vs `label(12)`), not that the indexes are
interchangeable. `(label(4),id)` does not match `(label(12),id)`.
The potentially redundant side in `overlaps()` is always nonunique.
Physical overlaps where the shorter side enforces uniqueness, including two
identical UNIQUE keys, are in `constraintOverlaps()` instead.
Unsupported definitions are skipped with warnings. Check workload, foreign keys,
index width and privileges independently; an empty result is not permission to drop anything.

To inspect all **visible base tables of one schema** in bounded pages:

```java
String after = null;
do {
    var page = sdk.reviewSchemaIndexes(connection, "app", after, 16);
    for (var table : page.tables()) { /* inspect overlaps AND per-table warnings */ }
    after = page.nextAfter();
} while (after != null);
```

Use the exact catalog spelling; null schema selects only the connection's
current database, never all schemas. A page size of 1–32 bounds table reviews.
A binary name cursor, with one extra listing row for lookahead, avoids OFFSET,
COUNT(*) and case-insensitive skips. Reuse the same schema and a stable
catalog (no concurrent DDL) across pages; there is no cross-page snapshot.
Listing errors throw, not an empty last page. Views are excluded and even
catalog-listed tables are checked for temporary shadowing on the same session.
No table rows are read and the connection's database is not changed.

Offline `reviewSql` reports ARG.008 for a logical OR in a plain SELECT, even
if no equivalent IN is available. A disjunction across different columns is
not itself a reason to put them in one IN list or evidence of a full scan.

For rewrites, analyze recognizes WHERE and JOIN ON regions of a flat SELECT
that contain only OR-ed equality/positive-IN predicates. The metadata-aware
sequence also handles these regions independently in UNION operands.
Each list groups by the **bound table instance and column**, not the spelling
of the name. A self-join therefore cannot combine the two aliases' columns;
an ON comparison stays on the same join even for an outer join. Constants
and bound column types must agree (integers, or string literals on CHAR/VARCHAR);
`IS NULL`, mixed types and unproved bindings are not converted. For example
`a=1 OR b=9 OR a IN (2,3)` becomes `a IN (1, 2, 3) OR b=9` for integer
columns. Within pure disjunctions the first occurrence determines group order;
each list retains literal spelling, order and repetitions. Never combine terms
across AND. Analyze offers one independent full-query candidate per eligible
region; the OR_TO_IN sequence step applies disjoint, proved regions together.
No timing claim follows from fewer OR branches. See the [MySQL IN comparison
rules](https://dev.mysql.com/doc/refman/8.0/en/comparison-operators.html#operator_in).

To see the read side of a supported DML without executing it, use
`sdk.previewDml("UPDATE orders SET state=2 WHERE id=1")`. Its
`ACCESS_PREVIEW_ONLY` SQL is a SELECT, not an equivalent rewrite of the
write: it does not predict locks, triggers, assignment cost or affected rows.
Single-table UPDATE/DELETE preserve filters, sort and limit; INSERT/REPLACE
expose the source SELECT, including supported UNION chains, parentheses and
global ordering/limits. Only literal VALUES rows (or offline markers/DEFAULT) return a labeled placeholder,
not a plan for writing rows. Flat joined UPDATE and target-list
`DELETE a,b FROM ...` also preserve the original JOIN/WHERE scope; duplicate
join matches are not affected-row counts. Joined assignments must target
visible aliases and use simple literals, parameters or qualified columns.
Both `DELETE targets FROM ...` and `DELETE FROM targets USING ...` accept
plain visible target names. Subquery assignments and joined ORDER/LIMIT are refused. These are offline read previews only.

Offline review distinguishes NULL-containing IN lists from long lists (default
threshold: more than 10 elements), literal LIKE patterns from regex predicates,
and explicit ESCAPE characters from wildcards. It can also flag unordered LIMIT,
UNION deduplication, SYSDATE and nullable COUNT arguments. These findings describe
conditions to inspect, not proof of a scan or permission to change semantics.

To combine offline SELECT rewrites, enable specific rules, for example:

    var seq = sdk.rewriteSelect("SELECT k FROM t WHERE 1=1 HAVING k>?",
        java.util.EnumSet.of(SelectRewriteSequence.Rule.HAVING,
            SelectRewriteSequence.Rule.ALWAYS_TRUE, SelectRewriteSequence.Rule.RM_PARENTHESIS));

The final candidate here is `SELECT k FROM t WHERE k>?`. Each enabled rule
runs once in SOAR registration order, irrespective of the Set's iteration order.
Each step exposes its input SQL and either a candidate (with evidence offsets
into that step's input) or a refusal reason. With no applied rules the final
candidate is empty. Selecting `UNION_ALL_ACCEPT_DUPLICATES` explicitly accepts
a change in row multiplicity; `ORDER_BY_NULL_ACCEPT_UNORDERED` explicitly accepts
unordered groups. Neither is enabled implicitly.

When a rule needs schema, supply a caller-owned connection; e.g.:
```java
var seq = sdk.rewriteSelect(connection, "SELECT id FROM orders HAVING id=1 OR id=2",
    java.util.EnumSet.of(SelectRewriteSequence.Rule.HAVING, SelectRewriteSequence.Rule.OR_TO_IN));
```
If the current session resolves `orders.id` to a persistent integer column,
the result is `SELECT id FROM orders WHERE id IN (1, 2)`. No EXPLAIN or user
SELECT is issued. STAR_TO_COLUMNS, OR_TO_IN, SUB_TO_JOIN, DISTINCT_STAR and
COUNT_STAR reuse their individual schema proofs; without a connection they
record a refusal instead of guessing. With a connection, unbound parameters
are rejected before any request. Only rules explicitly selected are attempted.
Later rules may decline an intermediate SQL shape; no step claims equivalence
or measured benefit. No write, connection-state change or automatic retry.

To combine **single-statement** DML, DDL and SELECT rules, use the same
dispatcher through `rewriteStatement(sql, rules)`, or pass a borrowed
connection as the first argument for metadata-only rules:

```java
import static advisor.core.StatementRewriteSequence.Rule.*;
var r = sdk.rewriteStatement("UPDATE t SET v=3 WHERE 1=1 AND ((k=2))",
        java.util.Set.of(DML_TO_SELECT, ALWAYS_TRUE, RM_PARENTHESIS));
var out = r.outcome().orElseThrow(); // SELECT * FROM t WHERE k=2
// out.status() == ACCESS_PREVIEW_ONLY: not a substitute for UPDATE.
```

Rule order matters: enabling DML_TO_SELECT first converts the write into a
read preview. A later INSERT_COLUMNS or TRUNCATE then has **no write target**
and records a skip. Omit DML_TO_SELECT to generate write candidates instead.
ALWAYS_TRUE and RM_PARENTHESIS can also clean the outer WHERE of a single-table
UPDATE/DELETE directly, without touching SET or ORDER BY, removing the entire
WHERE, or changing a limited write. CREATE TABLE engine, initial sequence,
and legacy integer display width each require their own explicit opt-in.
The final outcome carries all successful stages' preconditions; offsets remain
local to each step. A failed step does not discard previous output. No rule
runs a write, even when a connection is supplied; analyze/verify still accept
only their original SELECT subset. Use `mergeAlter` separately for a batch.

For a saved MySQL TRADITIONAL EXPLAIN, call
`sdk.inspectTraditionalPlan(text)`. Accepts tab-separated batch output, a bordered table or vertical mysql CLI output (\G); rows stay in input order and findings point to
`rows[n]`. Configure access/select types and estimated rows/filtered thresholds
via TraditionalPlan.Options. No JDBC is used and missing fields are not zero.
Use parseExplain for JSON and verify for runtime TREE; these are different formats.
The JSON parser preserves paths through `buffer_result` and the GROUP BY,
ORDER BY, HAVING, optimized-away and UPDATE-value subquery lists, including
each array index. Seeing a table there does not establish that it ran. These
additional operators are not eligible for single-table field pairing.
For a flat table-access view use `sdk.parseExplain(json).tableAccesses()`.
Each row is the original parsed table node with its JSON path, in traversal
order (not measured execution order). Repeated aliases stay separate.
`keyLength()`, `refs()` and `partitions()` retain reported values; a missing
key length is not zero. No TRADITIONAL id, select_type or Extra is invented.
`plan.explainAccessTypes()` explains observed JSON access modes in Chinese;
its Set overload changes highlighting only. Repeated terms list all their node
paths. `plan.reviewTableAccesses(TraditionalPlan.Options.DEFAULT)` separately
screens access types, estimated rows, filtered percentages and absent lookup
references using SOAR's thresholds and first-row exception. A missing reference
is anchored to the reported table name, not a fabricated JSON cell. Neither
call executes SQL or changes the default findings returned by analyze.

For a live tabular plan, `sdk.explainTraditional(connection, sql)` sends only
`EXPLAIN FORMAT=TRADITIONAL` for a validated SELECT. Live and saved plans
share row rules and a Chinese glossary of observed `select_type`, `type` and
`Extra` terms. Repeated terms point to all matching rows; glossary entries
and highlights are not diagnosis hits. Unknown markers remain in the raw row.
For example, `Using index condition` denotes index condition pushdown, not
necessarily a covering index. See [MySQL EXPLAIN output](https://dev.mysql.com/doc/refman/8.0/en/explain-output.html).

To opt in to extra session data:

```java
var result = sdk.explainTraditional(connection, sql, TraditionalPlan.Options.DEFAULT,
        new TraditionalPlan.Capture(true, true, 9999)); // warnings, cost, strict cost threshold
```

Use this connection exclusively for the duration of the call. Warnings are
read first, then session status, with no changes to autocommit, isolation or
read-only settings. Warning messages may contain expanded SQL and sensitive
literals: both supplements are off by default. As in the pinned SOAR reader,
code 1681 is not retained. A successful warning read with no retained rows is
`[]`; a failed read is `null` with its field in `session.unavailable`. A failed
EXPLAIN is an error, not a reason to read stale session data. A session
[Last_query_cost](https://dev.mysql.com/doc/refman/8.0/en/server-status-variables.html#statvar_Last_query_cost)
is an optimizer estimate, not elapsed time or evidence for a particular node.
A returned zero is distinct from an unavailable cost. No query results are
fetched and no EXPLAIN ANALYZE is issued by this method.

For offline CREATE TABLE review, `sdk.rewriteCreateEngine(sql, true)` adds or
replaces the engine with InnoDB; `sdk.resetCreateAutoIncrement(sql, true)`
changes an explicit sequence start to 1. Pass true only after checking engine
compatibility or identifier allocation requirements respectively. Neither API
executes DDL. They return complete pending-validation SQL with original-source
evidence and reject unsupported options, ambiguous edits, and no-op requests.

For a SELECT over base tables (including each operand of UNION / UNION ALL), `sdk.expandSelectStar(connection, sql)`
expands `alias.*`, `table.*`, and explicit `schema.table.*` at their original
projection positions. A leading bare `*` is also supported for one table and
flat joins (including `USING` and `NATURAL`). Repeated projections and
duplicate output labels are retained. For example, `SELECT r.*, l.id FROM
lhs l LEFT JOIN rhs r USING(id)` expands **only** the visible columns of
`r`; the physical table name does not remain visible under an alias.

Each UNION operand binds aliases independently, including when the same alias names different tables in different operands. The expanded widths must agree; otherwise no candidate is returned. The method validates all star owners before any JDBC request. Each targeted
physical table is checked once in the borrowed session. For a bare star
over a merging join, one generated zero-row join obtains the actual order,
labels and source of each visible column. Synthetic aliases distinguish
self-join sides; only identifiers and join shape are used, never application
predicates or values. Qualified stars still read their own table projection. It never executes the supplied SQL or
candidate, changes connection settings, or closes the connection. Re-generate
after schema or privilege changes. Derived tables, scalar subqueries, ambiguous owners or driver metadata that
does not identify a unique origin are refused. The [merged projection is not
the concatenation of both table projections](https://dev.mysql.com/doc/refman/8.0/en/join.html).
This metadata-only grammar does not extend the online analyze/explain/verify
allowlist.

`sdk.rewriteUnorderedGroups(sql, true)` produces an offline ORDER BY NULL
candidate for grouped query blocks without an explicit order. The flag means
that group output order does not matter to the caller. Existing ORDER BY clauses
stay in place. In a UNION, an unparenthesized grouped arm is wrapped before
adding its local ORDER BY NULL; a set-level ORDER BY stays on the set. Pagination,
locking clauses and non-UNION set operations are not supported. This is not a
claim that adding the clause reduces sorting on a given MySQL version.

`sdk.removeDmlOrderBy(sql, true)` returns a pending, offline UPDATE/DELETE
candidate after removing an outer ORDER BY on a single target without LIMIT.
Sort keys may be direct columns or column IS [NOT] NULL (explicit NULL placement). The caller must establish that write order does not matter
(e.g., for unique constraints or triggers). Orders inside subqueries are
preserved. The method does not execute either statement.

`sdk.nameInsertColumns(borrowedConnection, sql)` uses the same read-only
visible-column lookup for INSERT INTO and REPLACE INTO with no target column
list. Each literal VALUES row, or the explicit projection of a supported
SELECT source, must match the visible target width. Source stars, unbound
parameters and trailing write modifiers are rejected. Only the target's
metadata is read; the source SELECT, original write and candidate are never executed.

To opt into reading source metadata, use
`sdk.nameInsertColumnsFromProjection(connection, sql)`. For example, with
`INSERT INTO archive SELECT s.* FROM live AS s` it obtains ordered visible
columns from the two persistent tables, checks equal width, and inserts **only**
the target list. It never runs the source query. For a bare star in a
USING/NATURAL join it uses the merged projection, not the sum of the table
widths. The default method and automatic INSERT_COLUMNS step remain target-only.

To expand the **source SQL itself**, explicitly enable STAR_TO_COLUMNS in
`rewriteStatement` on an INSERT/REPLACE SELECT. Only the source wildcard
spans change; existing target lists are retained and their width is checked.
When also enabled, INSERT_COLUMNS runs afterwards on the explicit projection
and names a missing target list. For example, `INSERT INTO dst SELECT s.* FROM
src AS s` can yield the full explicit target and source lists in two steps.
The steps read table metadata but never run the write or source SELECT.

For a short, otherwise supported INSERT/REPLACE, use
`sdk.previewInsertPrefix(connection, sql, List.of("film_id", "title"))`
**only when the caller knows those are the intended columns**. The source
width must match that list, and those names in that order must match a strict
prefix of the current target's visible columns. The result is labeled
`WRITE_REPAIR_PREVIEW_ONLY`: the original could fail for wrong arity,
whereas the candidate may write data. Inspect omitted columns, defaults,
constraints, generated values and triggers; REPLACE can reset an existing
row. The normal `INSERT_COLUMNS` rule never opts into this repair, and neither
API executes a write.

`sdk.rewriteCountStar(borrowedConnection, sql)` handles one or more direct
COUNT(column) projections on a persistent table, or qualified COUNT(alias.column)
projections on flat joins or in individual UNION operands. On an outer join,
only a column from a preserved table instance can be replaced. Counts from
null-extended sides stay as written, even if their physical column is NOT NULL.
Qualification, including `COUNT(schema.table.id)`, must match the visible owner. A zero-row
column lookup proves nullability: only proven NOT NULL arguments become
`*`; a nullable column or an existing COUNT(*) stays as written. Existing
aliases stay in place. For matching unnamed counts, one additional zero-row probe per source binding
obtains the server's original labels (including case, spacing and
duplicates); the candidate makes these labels explicit. The probe uses only
the validated aggregate projections and table binding, never application
filters. DISTINCT aggregates, full joins and ambiguous owners are not covered. Neither
the original query nor the candidate is executed; no speedup is implied.

`sdk.removeDistinctStar(borrowedConnection, sql)` returns a candidate for a
single-table SELECT DISTINCT with no LIMIT and a visible wildcard (including a
qualified `alias.*`, alone or with direct columns), only when the wildcard output
contains every part of an InnoDB primary key or a UNIQUE key on explicitly
NOT NULL integer, DATE, DATETIME or fixed-point DECIMAL/NUMERIC columns. Each
part of a composite unique key needs this proof. It checks the session's CREATE definition and the
actual zero-row projection; it cannot use a hidden key component. A nullable
unique key alone cannot justify removing DISTINCT (multiple NULL rows can
otherwise collapse). Unknown engines or missing metadata are not proof.
With both STAR_TO_COLUMNS and DISTINCT_STAR enabled, the first step preserves
DISTINCT while expanding the wildcard. The second can remove DISTINCT from
the explicit qualified projection only after rechecking that it covers **all**
current visible columns and a complete key. It does not infer that an
arbitrary explicit column list is unique.

`sdk.pushHaving(sql)` moves a row-level HAVING filter to WHERE in a
single-table non-aggregate SELECT. Both predicates are parenthesized when a
WHERE already exists. Only directly projected, unaliased columns are accepted;
symmetric comparisons, simple IN/BETWEEN and NULL tests can move without
inferring a type. The offline overload does not guess column types for grouped queries.

For grouped queries, `sdk.pushHaving(connection, sql)` and the borrowed-connection
`HAVING` sequence rule read column metadata only. For example, in
`SELECT v, COUNT(*) AS n FROM t GROUP BY v HAVING v>=2 AND n>1`, an integer
`v` allows `WHERE (v>=2) GROUP BY v HAVING n>1`. Direct group-key NULL
checks, same-domain scalar comparisons, literal `[NOT] BETWEEN` ranges and
homogeneous literal `IN` / `NOT IN` predicates can also move;
NULL list members, duplicates and the original spelling are preserved.
Direct COUNT(column), and SUM/AVG/MIN/MAX of exact numeric inputs, may remain
in the SELECT or HAVING; no aggregate predicate is moved to WHERE. MIN/MAX
on exact text domains can also remain. Floating-point accumulation is not
assumed independent of row visitation order. Integer keys require integer literals. For strings the strict rule accepts
BINARY/VARBINARY or CHAR/VARCHAR with `utf8mb4_0900_bin`. It does not assume
that case-insensitive or PAD SPACE groups have a unique displayed value. Every
group key must have a supported exact domain or be constrained to NULL by a
top-level conjunct. A mixed aggregate/key OR stays intact. Text-to-number
comparisons, shadowing temporary tables, alias collisions, ROLLUP, pagination
and unbound parameters do not justify a grouped rewrite. The candidate is
not executed, and no runtime improvement is implied.

`sdk.previewTruncate(sql, true)` offers a **non-equivalent DDL alternative**
for a bare single-table DELETE FROM only. It preserves the qualified target
and never connects or executes. The flag is necessary because implicit commit,
rollback, DELETE triggers, and auto-increment behavior differ; privileges,
foreign keys and application expectations must be checked separately.

The two offline predicate rules below also operate on each UNION operand.
They edit a predicate in its own WHERE or JOIN ON; neither moves an ON
condition into WHERE, and a constant join condition is never deleted.

`sdk.removePredicateParentheses(sql)` removes redundant boolean grouping in
the outer WHERE while preserving AND/OR precedence, literal text and parameter
order. It does not simplify arithmetic, IN lists or function argument lists.
This is an offline readability rewrite, not evidence of a faster plan.

`sdk.removeTrueFilters(sql)` simplifies the outer WHERE using [MySQL's
three-valued AND/OR semantics](https://dev.mysql.com/doc/refman/8.0/en/logical-operators.html).
For instance, `0 OR col=?` keeps `col=?`; `1=1 OR 2=3` drops the
entire SELECT filter, **not** just its true branch. An entirely constant
false or unknown compound becomes `0` or `NULL`. Exact integers, Boolean
literals and equality/inequality of identical plain strings are proofs;
mixed-type conversions and collation-dependent comparisons are not.
The rule never discards a column, parameter, function or subquery because
the other operand is absorbing. Write rewrites still cannot remove the
entire WHERE. Evidence spans refer to the original statement.

`sdk.normalizeIntegerWidths(sql, true)` is an opt-in legacy DDL formatting
rule. It preserves bare INT and INT(10/11), normalizes other explicit INT
widths to 10 and BIGINT widths to 20. It rejects ZEROFILL definitions.
Use only for a target that supports and requires display widths; no table is
modified and the candidate does not reduce integer storage.

The membership rewriter also accepts an EXISTS or NOT EXISTS conjunct with
one or more AND-connected equalities between qualified inner and outer keys.
The comparison domain must match independently for every pair. Only a direct
inner column or integer literal is accepted as its projection. Additional
inner-only filters stay inside the membership test. Positive EXISTS preserves
multiplicity by grouping the complete inner key tuple unless it contains a
whole unique key (index order does not matter for this proof); NOT EXISTS
uses LEFT JOIN with the local filter in ON and tests the inner key for NULL.
Unlike NOT IN, an outer NULL survives NOT EXISTS with ordinary equality.
Correlations under OR, repeated inner key columns and non-equality correlations are refused.

`sdk.joinMembership(borrowedConnection, sql)` can turn a positive, top-level
IN subquery (including one AND term) into an INNER JOIN when both operands
are integers, or have matching DATE, DATETIME or fixed-point declarations,
and the inner table is a confirmed InnoDB base table. String collations,
floating-point keys, TIMESTAMP and cross-family coercions are not inferred. A complete
single-column PRIMARY or UNIQUE key permits a direct join. Otherwise the
candidate filters the inner rows first and groups by the matching key before
joining, so repeated inner keys never multiply outer rows. It does not apply
DISTINCT to the outer projection; repeated outer results stay repeated. A nullable UNIQUE key is sufficient here:
NULL never matches the join equality, and FALSE and UNKNOWN both drop the row
at this positive WHERE position.

One base table per query block is supported. A sole outer wildcard is rendered
as `outer_table.*` to keep the inner columns out of the result. Direct projected columns,
simple local comparisons to literals (including AND/OR), and column ordering
are retained. Unqualified names must resolve to the local table; ORDER BY
output names resolve to their source columns before introducing the join.
For example, `SELECT id FROM orders WHERE region IN (SELECT code FROM regions
WHERE enabled=1)` can generate a join on `orders.region = regions.code`
with `WHERE regions.enabled = 1` if the metadata proves the preconditions.
Row-valued membership is supported when the outer column tuple and the
inner projection have the same width and every corresponding pair has a
proven compatible domain. For tuple NOT IN, NULL in one component does
not veto every outer row: a definitely unequal component makes that inner
row irrelevant. Empty inner results preserve all outer rows for NOT IN.
No row constructors are added to the online execution whitelist.

For a top-level `NOT IN`, the candidate uses a LEFT JOIN. If both keys are
proven NOT NULL, only unmatched rows pass. Otherwise the join also matches
comparisons that would yield UNKNOWN, and an explicit non-null match marker
distinguishes them from an empty inner result. This preserves, in particular,
a NULL outer key with an empty inner set. The null-aware alternative may cost
more; compare plans before adopting it. Membership inside OR,
correlated/unknown columns, ambiguous output names, parameters and inner
LIMIT are not rewritten. The API reads current
session table definitions, never table rows, and does not execute the candidate
or infer a speedup.

Offline DDL review also checks table comments, explicit engine and charset
choices, initial auto-increment values, DUAL table names and view definitions.
The table-option checks apply to fully recognized CREATE options only; omitted
charset is not treated as a mismatch. These findings neither execute DDL nor
prove that the table design is slow.

Column-definition review flags more than two declared TEXT/BLOB columns in a
CREATE, column-level charset/collation overrides, direct string defaults on
large objects, explicit atypical integer display widths, BOOLEAN declarations
and numeric precision choices. DECIMAL is an exact type: its advice concerns
precision/scale, not floating-point rounding. No DDL is executed or rewritten.

Offline SELECT review also checks excessive table counts within a query
block, explicit cross-schema joins, DISTINCT over joins, repeated DISTINCT
use, LIMIT directly inside a positive IN subquery, and use of != rather
than <>. These are diagnostics, not automatic rewrites or speed estimates.

WHERE review reports the source of constant integer conditions, reversed
integer BETWEEN bounds, chained equalities, and a column directly used in
a function or arithmetic operation on the left of a comparison. A finding in
an OR branch is not a verdict about the entire filter. The integer truth test
is shared with the optional constant-filter rewrite. String findings are **diagnostic only**:
plain single-quoted ASCII words such as `'a'` convert to zero in a boolean
context (conversion can warn); identical single-quoted strings can be compared
without assuming a collation. Other spellings, escapes, and parameters are not
assumed equivalent. Double quotes around an expression with boundary spaces
prompt a mode check, not a trim: under ANSI_QUOTES they delimit identifiers.
Numeric literal evidence in column comparisons and INSERT VALUES distinguishes
exact decimals (0.00001) from approximate scientific notation (1e-5) without
assuming the destination column type.

DDL review also checks explicit foreign keys, more than ten declared
table-level indexes, keys wider than five columns, new uniqueness constraints
on existing tables, FULLTEXT indexes and idx_/uk_ naming. These checks use
DDL definitions, not live row counts, and do not remove indexes or scan for
duplicate values.

For a parsed, explicit CREATE TABLE definition, primary-key review distinguishes
no declared row key, a composite key, a nonstandard type/signedness and an
integer primary key whose values are not auto-assigned. A UNIQUE key avoids
the missing-row-key diagnostic but does not imply that an online migration
will succeed. CREATE TABLE LIKE/AS and executable comments are not used as
proof of key absence. Application-assigned identifiers can be intentional.

Within a CREATE TABLE column/constraint list, mutation review recognizes both
UNIQUE KEY and UNIQUE INDEX. The compatibility path is limited to table-level
constraint tokens and preserves original evidence offsets. It is not used for
query execution, rewrite rendering, or JDBC input validation.

Mutation review distinguishes joined writes from ordinary IN subqueries and
flags an AND at the root of an UPDATE assignment (possibly a mistaken comma).
DELETE, TRUNCATE and DROP also carry a recovery-planning reminder. These
findings neither execute a write nor create or verify any backup.

SELECT review recognizes explicit index/join/cache hints and
SQL_CALC_FOUND_ROWS. It flags a directly projected SUM(column) whose result
can be NULL and grouping/ordering across explicitly qualified table instances
in the same query block. None of these findings establishes that a filesort
occurred or that removing a hint would improve execution.

With verified integer column metadata, analysis can identify a GROUP BY or ORDER
BY key fixed by a conjunctive literal equality in a single-table WHERE. The
finding points to both the key and its predicate. It does not remove GROUP BY
(which can change empty-input aggregation), guess projection-alias bindings,
or treat an outer-join ON equality as a row filter.

`sdk.reviewUpdateKey(connection, sql)` checks the assignment targets of a
single-table or flat joined UPDATE against the current session's persistent table definitions.
Qualified SET targets bind to the named table instance; an unqualified name must occur
on exactly one instance. A self-join shares one metadata read, not one namespace. It
issues SHOW CREATE TABLE only. Reading a primary key on the right of SET or
in WHERE does not count as assigning it. Missing metadata or a temporary
shadow refuses the review; an empty finding list is not used for those cases.

`sdk.reviewAlterLobCount(connection, sql)` projects the number of TEXT/BLOB
columns after a proposed single-table ALTER and flags counts greater than two
(COL.007). It reads SHOW CREATE TABLE on the borrowed connection and **does
not execute the ALTER**. For example, if `t` already has two TEXT columns,
`ALTER TABLE t ADD COLUMN payload BLOB` returns a finding with count 3 and
the original table-name span. Independent ADD/MODIFY clauses with simple
integer, date/time, VARCHAR(n) or TEXT/BLOB types and DROP COLUMN are supported. A
temporary shadow, unavailable definition, conflicting column, or unsupported
clause rejects the whole review rather than returning “no findings”. This is
a column-count projection, not a check that MySQL would accept the DDL.

The offline `reviewMutationSql(sql)` distinguishes changing a table's
default charset/collation from actually converting its character columns
(`CONVERT TO CHARACTER SET`). Column-level charset declarations do not
trigger this table-level warning. It also flags dropping a foreign key in
a standalone or multi-clause ALTER. Neither rule generates or executes DDL.

Both offline review entries recognize simple chained equalities in WHERE, e.g.
`a=b='abc'` (RES.009). Comparison equality is left-associative, not a test that
all three operands are identical; see [MySQL operator precedence](https://dev.mysql.com/doc/refman/8.0/en/operator-precedence.html).
The review retains original source spans, does not mistake UPDATE assignments
for comparisons, and does not emit a rewrite or change online SQL admission.

For DDL review, `reviewMutationSql(sql, maxFingerprintBytes, allowedCollations)`
accepts a case-insensitive collation allowlist. The default is empty: explicitly
setting a table/database collation prompts review (TBL.008), not a claim that
the collation is invalid. Omitted settings do not infer server defaults. Simple
CREATE DATABASE/SCHEMA character options are supported, including version-guarded
dump **options only**; a finding inside such an option states the version guard.
No comment is executed. ALTER TABLE also checks explicit charset/engine choices
and named ADD KEY / ADD UNIQUE KEY prefixes.

For per-team DDL policy, use the offline overload below. A custom policy does
not grant permission to rewrite, change engines, or execute DDL.

```java
var policy = new DdlReviewPolicy(Set.of("utf8mb4"), Set.of("utf8mb4_bin"),
        Set.of("innodb"), Set.of("float", "double"), "ix_", "uq_");
var findings = sdk.reviewMutationSql(sql, policy, ReviewLimits.DEFAULT);
```

List entries are case-insensitive; index prefixes are case-sensitive and the
empty prefix permits any name. An empty engine set permits any *explicit*
engine; a missing CREATE TABLE engine is still reported. Empty charset and
collation sets approve no explicit settings; an empty discouraged-type set
disables COL.018. The type policy inspects declarations, not words in comments.


`reviewSql` and `reviewMutationSql` identify actual subqueries (SUB.001)
and function calls inside them (SUB.006), with original SQL spans. SUB.004
uses SOAR's default score: start at one, add one per subquery, warn when
the score exceeds five. Five independent scalar subqueries therefore trigger
it even though none is nested in another. CTE definitions, parentheses on
UNION branches and redundant parentheses do not themselves increase the
count. None of these findings implies a correlated execution or recommends
replacing a subquery with a JOIN without checking the plan and row semantics.

Offline expression review also checks filtered COUNT in its own SELECT block
(FUN.002), the mode-dependent double-pipe operator (FUN.003), and unquoted
date-shaped subtraction such as `WHERE d < 2018-01-10` (LIT.002). LIT.001
flags an IPv4-shaped prefix in quoted text, not a verified address or proof
of a storage type. LIT.003 asks about a possible list of IDs for text-typed
ID columns and REGEXP/RLIKE on ID columns; scalar string IDs remain valid.
These are diagnostics, not automatic SQL/schema changes. For double pipes
see the [MySQL SQL mode reference](https://dev.mysql.com/doc/refman/8.0/en/sql-mode.html#sqlmode_pipes_as_concat).

For compound keys (KEY.004), review checks the declared parts of each
individual index/constraint, including anonymous MySQL table-level indexes.
It does not combine independent indexes or reorder key parts. SOAR JOI.006
uses the same subquery-presence test as SUB.001; one SUB.001 finding covers
both, without recommending an unconditional JOIN rewrite.

RES.001 flags an uncovered projection in a grouped query block. For example,
`SELECT region, rep, SUM(amount) FROM sales GROUP BY region` points to
`rep`, not to the argument of SUM. This is a request to check whether each
group determines one representative, not a recommendation to add `rep` to
GROUP BY: doing so could change the number of rows. The review does not
infer uniqueness from an unknown schema. See
[MySQL's GROUP BY rules](https://dev.mysql.com/doc/refman/8.0/en/group-by-handling.html).

TBL.001 flags an explicit partition layout in supported CREATE TABLE and
ALTER TABLE definitions and suggests checking pruning with the actual
predicates. Dropping or truncating an existing partition is not the same
event. The RANGE compatibility path validates both the CREATE prefix and
the full partition definition offline; no synthetic ALTER is sent to MySQL.

**Offline naming and NULL review.** Both SDK review paths locate the original
tokens for non-ASCII identifiers (KWR.004), identifier style (STA.004),
whitespace after a qualifier dot (STA.002), and explicit NULL (COL.011).
For example, `SELECT '列' AS c` does not flag an identifier; using 列 as the
alias does. These findings are not performance measurements.

DDL review also checks declared table/column names against the pinned
SOAR keyword and English singularization dictionaries (KWR.002/KWR.003);
this is not the current server's reserved-word list. SEC.002 flags text or
binary columns whose own name mentions password/pwd for review, without
reading stored credentials or asserting that they are plaintext. Its finding
does not include the column default.

The keyword and inflection data are vendored as a small offline resource.
Run `python3 benchmarks/business-sql/audit_soar_names.py ARCHIVE` to verify
the snapshot against the pinned SOAR source archive without unpacking it.
Upstream license and notice files ship under `META-INF/third-party/`.

`reviewMutationSql` also recognizes single MySQL `CREATE TRIGGER`,
`CREATE PROCEDURE`, and `CREATE FUNCTION` declarations offline (FUN.007–009).
Evidence covers only the declared name, not the definer or body. A finding
identifies a declaration header, not a server-valid routine: procedure and
function headers alone are sufficient. Simple bodies and bounded, unlabeled
`BEGIN ... END` bodies are accepted; client `DELIMITER` scripts, executable
comments and trailing statements are not supported. No JDBC, body analysis,
or rewrite is performed.

For SOAR LIT.004, call `reviewClientDelimiter(text)` on raw client text starting
with `USE` or `SHOW DATABASES`. The default terminator is `;`; a second argument
sets a literal terminator. Trailing whitespace is not removed before checking
the suffix. The finding locates the command keywords only. This is a text lint,
not script parsing or a relaxation of the online SQL guard.

For file transfers (SOAR RES.008), use `reviewMutationSql` for
[`LOAD DATA [LOCAL] INFILE`](https://dev.mysql.com/doc/refman/8.0/en/load-data.html)
and `reviewSql` for
[`SELECT ... INTO OUTFILE/DUMPFILE`](https://dev.mysql.com/doc/refman/8.0/en/select-into.html).
Either returns a file-operation finding whose evidence is the keyword alone;
it does not read a file, return its path, execute SQL, or propose a rewrite.
`SELECT ... INTO @x, @y` retains ordinary query diagnostics without this
finding. This is a single-statement, offline subset, not server-side syntax
validation: filenames and format strings must use single quotes, and nested
file destinations, executable comments and scripts are not supported.

### Per-call review thresholds

Pass immutable overrides to the offline SDK without changing defaults for another
request. Each rule fires strictly **above** the limit; zero is a real limit, not
a switch to disable the rule. This does not change CLI, analyze or verify policy.

```java
var limits = new ReviewLimits(Map.of(ReviewLimits.Limit.IN_ITEMS, 20,
                                    ReviewLimits.Limit.VALUES_ROWS, 250));
sdk.reviewSql(sql, limits);         // SELECT
sdk.reviewMutationSql(sql, limits); // separate offline DML/DDL entry
```

Defaults: 2048 normalized fingerprint bytes, 10 IN items, 100 VALUES rows,
5 key parts (including referenced foreign-key lists), 10 table-level index or
constraint declarations (not physical indexes), 40 table columns, 2 TEXT/BLOB
columns, 5 distinct table names, 5 DISTINCT uses, 5 root-plus-subquery nodes,
and 1024 VARCHAR characters. JOI.005 counts unqualified source-table names
across a statement (including subqueries) once and skips a top-level UNION,
as in the pinned SOAR callback. This is not a join-depth limit.
`reviewAlterLobCount(connection, sql, limits)` uses the same LOB threshold;
only the metadata read touches JDBC. The IN-list rules for NULL and length
inspect the same parsed expression in SELECT, UPDATE, DELETE and INSERT/REPLACE
sources, including JOIN conditions. IN subqueries are not counted as lists,
and a CHECK constraint is not a query filter.

### Fingerprint length (SOAR CLA.012)

`reviewSql(sql)` and `reviewMutationSql(sql)` warn when the **normalized**
length exceeds 2048 bytes, not when the original SQL is long. Use
`reviewSql(sql, maxFingerprintBytes)` or the corresponding mutation overload
to set the limit; equality does not warn. For example, a long string literal
in a simple predicate counts as one placeholder. A finding reports a numeric
byte count, not the SQL or the normalized text.

The built-in counter handles a subset of validated SQL (including simple
projections, joins, comparisons, and bounded IN/VALUES lists). It deliberately
does **not** substitute raw length for unknown legacy normalization behavior
such as comments, arithmetic, NULL, explicit ASC, or compact `IN(1)`. An
absent finding therefore does not prove that every SQL shape was evaluated.

If your collector supplies the actual **Percona fingerprint text**, call
`reviewPerconaFingerprint(fingerprint, maxBytes)` instead: it counts UTF-8
bytes without normalizing a second time. Its evidence path refers to the
fingerprint input, not a span of original SQL. Do not pass a hash, a MySQL
performance_schema digest, an unidentified template, or raw SQL here. No
Go runtime, additional CLI, database, or network access is required by the SDK.

For the optional SOAR-style covered-index removal preview, call
`previewDropCoveredIndex(connection, "db.orders", "ix_a", "ix_ab", true)`
**after** the covering index exists. The flag confirms that the caller has
reviewed foreign keys, index hints, workload and DDL effects; the SDK does not
check those dependencies. This reads the current session's table definition
and indexes, and returns DDL text only for an ordinary index that is a strict
left prefix of the named visible BTREE. Use the catalog spelling of both names.
A proposed ADD, a unique key to remove, a shadowing temporary table or an
unconfirmed cover does not qualify. Normal reports do not emit DROP statements.

### 从 pt-query-digest 报告开始（离线）

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --digest digest.json --top 10 --format json

接受按 fingerprint 分组的单份 JSON / JSON-anon（[3.7.0 实物夹具](src/test/resources/workload/README.md)）。
按导入模板累计秒数降序，不按代表样本耗时排序；报告全局分母缺失或小于导入总量时改用导入分母。
逐条输出审核结果、证据位置和阶段状态；默认不回显代表 SQL、不连接数据库。离线排名不是全库排名，
静态诊断也不是实测慢因。在线模式有单独的授权步骤：

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --digest digest.json --mode compare \
      --target-profile isolated.json --isolated-readonly --password-stdin --format json

目标配置独立于聚合报告，由操作者核实隔离副本、只读账号及单一来源库。示意（哈希占位符须替换）：

    {"url":"jdbc:mysql://localhost:3306/clone","user":"reader","sourceSchema":"app",
     "samples":{"AB":{"schema":"app","sha256":"<64位小写十六进制>"}}}

哈希对象为独立来源确认的**完整代表 SQL** 的 UTF-8 字节，须与 example.query 完全一致（不自动去空白或添加分号）；不能直接从可能已截断的报告计算然后批准自己。不在名册、来源不明、未绑定、多语句或显式跨库目标均不执行。账号须有直接 SELECT 权限，SHOW GRANTS 若包含未认可权限或活动角色则拒绝。数据库连接只取目标配置，不接受报告附带的命令。--mode analyze 不运行输入 SELECT；对允许的 UPDATE、ALTER 及 CREATE TABLE … LIKE 只读取相应持久表定义，不提交写语句。--mode compare 只运行已有的只读分组 YEAR 白名单，整批 120 秒，到期停止后续连接。需要逐次计数时还须允许读 performance_schema.threads、events_statements_history 并由管理员预先启用相应 consumer；缺失实测不填零。

默认展示脱敏候选；需要完整 SQL 和完整计划时同时指定 --include-sql --private-report /path/to/new-report.json。本地文件创建权限 0600，不覆盖既有文件；stdout 仍脱敏。退出 0 可包含明确说明的未覆盖项，退出 1 表示运行故障或结果不一致，2 表示输入/参数无效。固定类型覆盖与数据范围见[逐项矩阵](benchmarks/business-sql/soar-type-matrix.csv)。双版本 workload 真库验收已通过，见[完整结果与适用范围](benchmarks/business-sql/acceptance/2026-12-05-workload-dual-mysql/README.md)。

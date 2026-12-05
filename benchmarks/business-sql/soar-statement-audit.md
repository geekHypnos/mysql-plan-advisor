# T0：SOAR 审核类型的实施前基线（盘点中）

证据针对 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b，非所有版本。生成物 [逐项矩阵](soar-statement-audit.csv)，[重放脚本](inventory_statement_types.py)。这里记录实施前的观测，与将来的 workload 发布验收分开。归档 SHA-256 为 6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6。

- 上游 CLI 在 cmd/soar/soar.go:180–218 创建审核对象、记录语法错误，再分发注册规则；语法错误与实质建议可以同时出现。因此不能把 parser 的 statement 列表直接当审核分母，也不能仅以 ERR.000 当作有诊断。另有元数据审核与批量合并路径。
- 首轮对账覆盖 27 条由 advisor/heuristic_test.go 的上游正例确定的类型/子类型，及 15 条从规则与 vendored Vitess sql.y 的 DDL 分支等补出的合成探针。后者逐条用编译自归档的 SOAR CLI（禁用 online/test DSN）确认目标规则出现，然后用本地 JDK 25 重放全部 42 行。未访问 MySQL。上游 CLI 的架构为 amd64（旧版 vendored bigfft 不含 arm64 汇编），构建时只运行原版 genver.sh 生成版本常量。
- 本地 cli/Main.java 注册 analyze、compare、inspect、verify，没有 workload。独立执行打包 CLI 的 workload 命令返回 2。因此实施前 workload 已支持为 0，不把旧命令或 SDK 的成功算作通过。SDK_ONLY 表示同一输入至少命中一个上游预期诊断，非整类完全等价；MISSING 表示该路由未复现这个问题，不代表该类型所有规则都没有实现。此阶段没有测试候选和真库能力。
- 目前 35 个 SDK 命中，7 个缺口。DROP INDEX 返回了 SEC.003 而没有命中探针对 dual 名称的检查；CREATE TABLE AS SELECT 可报查询风险，但不能据此计为通过该探针。上游对 CREATE TABLE LIKE 给 KEY.002 并不证明源表没有主键；补实现时不能制造“确定缺键”的错误结论，须检验语义前提，或选择同类型中有业务意义、可证实的等价问题。
- 盘点尚未冻结：还需核对跨语句词法规则、不同解析入口、元数据专用与多语句上下文，以及上游仅解析无诊断的类型。SET、DO、CALL、EXPLAIN、ALTER DATABASE、DROP TRIGGER 的个别普通探针只有 OK 或 ERR.000，不足以证明整个类型不可审核。不能以当前 42 为最终分母。

从项目根目录重放（传入固定源码归档、该归档构建的 SOAR 可执行文件以及基线 JAR）：

    python3 benchmarks/business-sql/inventory_statement_types.py ARCHIVE --soar SOAR_BIN --java JAVA21_OR_NEWER --jar BASELINE_JAR --output /tmp/soar-statement-baseline.csv

矩阵中的上游行号均相对固定源码树；synthetic 表示本地编写的探针而非上游测试。本地基线不执行任何输入 SQL。

## 第二轮：检查上游语法分支与跨语句诊断

[独立交叉表](soar-statement-grammar.csv)不是另外 53 种可相加的类型。它以固定 TiDB grammar 的顶层 Statement 所有非空分支为起点，另取 Vitess 特有/管理入口；生成器在缺失 TiDB 分支时直接失败。每行记录 grammar 行号、合成 SQL、固定 SOAR 离线 CLI 的默认结果与调低长度阈值后的独立结果，再与基线 SDK 实测比对。加强操作和标识符样本后，18 行复现同类诊断；27 行在基线 SDK 未命中；8 行该样例只证明通用指纹长度策略可触发，不证明有独立语义审核。每项只描述实际输入。配置阈值的结果不冒充默认发现。空语句由 CLI 跳过，不计为 SQL 类型。

例如 SET、DO、PREPARE、GRANT、EXPLAIN 都可在默认配置下复现 ARG.009，位置应取原始文本里的带空格字面量。grammar、42 行规则矩阵与这张交叉表有重叠，不相加作为发布分母。重放：

    python3 benchmarks/business-sql/inventory_grammar.py ARCHIVE --soar SOAR_BIN --java JAVA21_OR_NEWER --jar BASELINE_JAR --output /tmp/grammar.csv

## 当前入口与能力分层

[逐类型矩阵](soar-type-matrix.csv)按审核分发而非按命中规则数计数。[程序](canonical_statement_matrix.py)将同一 SQL 类型在规则样例和解析器样例中的重复观测映射到一行；保留所有原始 ID 和来源，不将一条阳性断言理解为该类所有规则等价。当前固定口径共 82 行：77 行复现可定位的诊断（含词法规则）；另外 5 行的固定控制语句已逐个核实适用的指纹策略，**不是独有的慢因诊断**。固定版源码、SOAR 输出、SDK 基线与打包后的 workload 实测分开保存；不以日期代替版本。普通成立但只在较低策略阈值下触发的，不当作默认风险。

元数据和批量分支复核（位置均在 c12ae96）：advisor/index.go:89–144 的 DDL/DBDDL/USE 处理和 1020–1046 的五个环境规则涉及已有的 SELECT、UPDATE、ALTER 等类型，不是五种新语句。cmd/soar/soar.go:337–352 的 ALT.002 依赖连续 DDL，而按指纹聚合的输入没有原始顺序；不能据此宣称重建一批 DDL 或合并 ALTER。database/explain.go:538–553 的写语句和读取分支也不授权本程序执行 DML。duplicate-key-checker 以数据库而非一条输入 SQL 为对象，不计作一个 SQL 类型。未归入解析器类型的原始文本可能仍触发通用词法审核；词法命中不认证语法有效。

当前交叉表（103 个正向观测）及测试控制：[CLI 回放](soar-workload-current.csv)、[控制用例生成器](make_statement_contract.py)、[运行 103 对正反例的 CLI 合约测试](../../src/test/java/advisor/cli/SoarStatementAuditContractTest.java)。CLA.012 使用固定 SOAR 实际输出的指纹，低阈值命中、默认阈值不命中；不以虚构指纹拼出通过结果。两项条件性诊断有自己的代码，不改写为 KEY.002。

### 2026-12-05：不能把上游的语法错误或 OK 误判为没有审核

- 在相同版本、默认配置下，对括号 SELECT、CREATE/DROP GLOBAL BINDING、DESC/DESCRIBE 的实际参数做正反例：保留字面量两端空格时上游给 ARG.009，去除后不再命中。此前的简单样本仅观察到长度策略。这里验证的是具体的词法审核，而非完整理解语句语义。
- 补入两套 grammar 枚举之外的实际审核输入：CALL、CREATE EVENT、ALTER EVENT、SIGNAL、HANDLER READ、XA START。这六例同时产生 ERR.000 和 ARG.009；后者不是语法错误，不能从审核清单排除。workload 在原 SQL 上标出该字面量，并不允许它们进入在线执行。
- [上游 CLI 的正反例结果](soar-upstream-controls.csv)与本地 CLI 合约独立。USE 和 SHOW DATABASES 是分发差异：上游普通 CLI 不输出 LIT.004，但其 heuristic_test.go:1207 附近直接调用 RuleAddDelimiter；[独立原版规则探针](probe_soar_delimiter.go)在禁用数据库操作的情况下实际得到两组 LIT.004 / OK。不要将这两行记录为上游命令行命中。

### 对 15 个原仅有长度证据的类型复核

- 9 类管理语句可对真实标识符触发 STA.004，例如 `RENAME TABLE tenant__events TO events`。用同一类型且更正命名的语句作反例；也测引号内字符串、注释不是标识符。不把命名规范说成耗时原因。
- Vitess 的 ALTER VSCHEMA ADD/DROP TABLE 及 ON … DROP VINDEX 有目标表字段（sql.y:1327–1353）；默认规则 RuleCreateDualTable（heuristic.go:2466）实际读取它。用表名 dual 与普通表名作对照，限定库名或索引名叫 dual 不触发。CREATE TABLE LIKE / AS SELECT 也补了同类型正反例，不替换或删除原有的键前提检查。
- 剩余 5 类：BEGIN/START TRANSACTION、COMMIT、ROLLBACK、KILL、UNLOCK TABLE(S)。[固定版本两套解析器的分发实录](soar-grammar-dispatch.csv)记录上游实际 AST 根、Vitess 遍历节点和 125 个未忽略注册项的直接分发结果。[13 个固定语法形式](terminal-statement-controls.tsv)来自 parser.y 的 BeginTransactionStmt / CommitStmt / RollbackStmt / KillStmt / UnlockTablesStmt，含 KillOrKillTiDB 和 TablesTerminalSym 的展开。在这些输入上，事务/解锁没有列或表谓词，KILL 仅携带会话编号。heuristic.go:1907 检查归一化指纹字节数；index.go:1020–1046 的五条元数据规则没有针对此类目标的检查。运行[上下游对照](soar-terminal-controls.csv)：默认没有实质命中，显式收紧配置只命中 CLA.012；workload 明示检查范围，从不执行控制命令。该结论仅用于列出的合法固定词形；不把追加其他 SQL、任意版本扩展或语法错误放进这个分支。
- 复现上游分发时，将 [Go 探针](probes/dispatch/main.go) 单独放入固定归档 GOPATH 工作副本的 cmd/mpa-dispatch-probe/，按该版本的构建方式编译，然后运行 replay_dispatch.py BINARY OUTPUT。用 replay_terminal_shapes.py 提供 --soar、--java、--jar 和 --output，可独立产生双端配置对照。均不建数据库连接。

[上游测试语句族复核](soar-heuristic-fixture-families.csv)：独立扫描固定版 heuristic_test.go 中可提取的全部 349 个正/反断言，逐行映射到 27 个已列入矩阵的语句族。两个非该格式的函数分别测试依赖元数据的 ALTER 和服务器错误格式；不把 349 个断言当作 349 种语句。重放：`python3 benchmarks/business-sql/check_soar_fixture_families.py ARCHIVE OUTPUT`。

# T1 功能基线 v1（合成，不是业务覆盖率）

本批四行的次数和毫秒都是手算权重，不是生产数据、实测耗时或节省时间；无观测时间窗，不用于启动 T3。CSV 的“真实参数模板”是模拟已确认来源的测试类别，并非声称采集过真实业务。S01 使用 MySQL 8.0.44 发布验收的固定 SQL、计划及报告（项目 release 目录，建表定义见 VerifyReleaseIT）；S02 使用手写参数模板和合成扫描计划，不声称是优化器对绑定值生成的计划。其余两条没有原文证据。fixture 引用从项目目录解析。各取一个样本，不代表其他参数分布。

## 复核
现在可用标准库脚本复算四项覆盖率和缺口对照，不需要数据库或 JAR：

```sh
python3 benchmarks/business-sql/baseline_report.py --fixture
(cd benchmarks/business-sql && PYTHONDONTWRITEBYTECODE=1 python3 -m unittest test_baseline_report)
```

输出以 `sample_kind: synthetic` 标记本批。`selected_ids` 是排序后的模板而非候选列表；`coverage` 的四个指标分别给出是/否/未评估的模板数、毫秒和占比。另列 `gap_review` 的映射行数与唯一模板权重，不改变覆盖分母。业务批次请按[交接说明](intake/README.md)另行准备。

- S01 的 analyze.json 分别查看 findings、rewriteCandidates。S02 使用 MVP JAR 执行 inspect，输入 fixtures/paged.sql 和 fixtures/scan.json，与 fixtures/paged.inspect.json 比对。SQL Finding 和计划 Finding 分开计；已确认未绑定参数在线被拒，不能因为离线命中而算在线支持。
- 模板按 CSV 主键计一次，不按 SOAR 对照行数计。只取 S01/S02 手算：候选覆盖 1/2，有候选者的权重为 900/1000。四行按文件顺序统计：在线门禁、SQL 命中、计划命中、完整候选的“是”分别为 1/4、2/4、1/4、1/4，对应权重 900、1000、100、900，分母均为 1030；各列未评估均为 2/4、权重 30/1030。
- 缺元数据的独立检查：对 S02 的 SQL 用合成字面量替换参数后离线 inspect，仍能检查扫描计划；因为没有在线元数据，不把实验产生的结果回填到原模板。S03/S04 不做在线参数推断。
- [SOAR 官方规则定义](https://github.com/XiaoMi/soar/blob/master/advisor/rules.go)用于复核分页 CLA.003。对照表不是新规则实现。

## 替换成业务基线时
独立保存一版，不覆盖本夹具。记录数据源、连续七天的起止与时区、预选与实际 N、MySQL 版本及脱敏 schema/索引。以匿名 schema + 同版本指纹去重，累计毫秒降序、并列按稳定模板 ID 截取 20–50 个；样本不足不补造。只提供次数则不算耗时占比。保留选取代表计划的依据。每份输入按来源单独标注（含确定的字面量原文）；映射与原始日志不入库，检查 SQL 和 JSON 谓词。缺耗时或总耗时为零不报耗时覆盖，未评估也不能移出分母。没有合规来源则停在功能基线。

真实业务数据另见 [空白交接模板](intake/README.md)，请复制到独立批次填写，不覆盖合成样本。

## SOAR 静态断言回放（与 T1 业务指标分开）

在项目目录运行以下命令。使用 JDK 21+；若默认 `java` 版本不同，给脚本传 `--java /path/to/jdk/bin/java`。只用已存在的固定提交 tar.gz，不解包、不编译或执行上游代码，不运行 SQL，也不需要数据库。

```sh
mvn -o package
python3 benchmarks/business-sql/replay_soar.py /path/to/soar-c12ae96.tar.gz --output /tmp/soar-static-replay.csv
diff -u benchmarks/business-sql/soar-static-replay.csv /tmp/soar-static-replay.csv
(cd benchmarks/business-sql && PYTHONDONTWRITEBYTECODE=1 python3 -m unittest test_replay_soar)
```

[记录](soar-static-replay.csv)每行对应固定提交 [advisor/heuristic_test.go](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/heuristic_test.go) 中一个实际参与断言的字面量（含 Go 字面量拼接），`line` 指向其起始行。脚本校验源码 SHA-256，只读取可完整识别的直接调用及断言循环；对已核对的 7 个函数，也识别支配回调的常量阈值设置（包含保存、恢复原值的形式）。CSV 的 `upstream_config` 写明原变量和数值；每次调用独立，不继承其它测试的全局状态。注释掉的 SQL 不计，跳过的函数及理由打印到标准输出。并非执行 Go 测试；配置无法对应时不按默认值回放。另有两项不纳入静态回放：带环境的 COL.007 走只读表定义专测，ERR.002 测试错误消息格式，没有待优化 SQL。

- `MATCH`：正例命中断言允许的任一编号，或反例未命中该回调的目标编号；其它规则的结果并不要求为空。`MAPPED_MATCH` 单列经登记的同义行为（KEY.008 → CLA.007；仅在 RuleNestedSubQueries 回调中将 JOI.006 对应到 SUB.001），不伪作原编号命中。
- `MISS`、`FALSE_POSITIVE`、`UNSUPPORTED` 分别表示该本地入口未给出目标编号、反例误报、输入被拒；`ERROR` 为意外异常并使脚本失败。没有运行 analyze、verify 或元数据规则；不是全项目能力判定。原始输入不复制到 CSV。
- 序号命中也不证明语义、定位或建议正确；仍需独立正反例与目标版本的实库验证。部分上游期望本身需要审查，如不能把一个任意字符串字面量都当作恒真布尔条件。此表不能代替真实负载占比，更不能估算节省耗时。

**4 条静态 MISS 逐例复核**（固定提交的 `heuristic_test.go` 行号；不修改原断言、不计为通过）：

| 上游行 | 原断言 | 本地判定与可复核证据 |
|---|---|---|
| 369 | 算术投影别名 `col`，`GROUP BY col` 应报 CLA.010 | 表有 `col` 时优先使用输入列；若没有，投影的减法本身也引用了缺失的 `col`。不能据别名报计算分组。[两种表定义的测试](../../src/test/java/advisor/mysql/GroupAliasReviewTest.java)。 |
| 371 | `FROM_UNIXTIME(col) cola … GROUP BY cola` 应报 CLA.010 | 缺 schema 无法判定；元数据入口在输入有 `col` 且没有 `cola` 时能报，存在同名输入则不报。[归属与证据测试](../../src/test/java/advisor/mysql/GroupAliasReviewTest.java)。 |
| 875、876 | `WHERE 'a'`（有/无 LIMIT）应报 RES.007 恒真 | 普通非数值字符串在此布尔位置转为零，WHERE 不保留行；本地报 RES.006，不移除谓词。LIMIT 不改变其真值。[离线测试](../../src/test/java/advisor/core/LiteralAndSourceReviewTest.java)、[双版本验收用例](../../src/test/java/advisor/mysql/VerifyReleaseIT.java)；用例不等于已在本轮实测。 |

历史 UNSUPPORTED 的 4 项（TestRuleAddDelimiter，第 1213、1215、1216、1219 行）已在当前源码改走独立的离线 LIT.004 文本检查，不再误投写语句入口。用例含三条命中和一条已带分隔符的反例；待新 JAR 回放后再报告结果，不改历史 CSV。

## 无库单列索引：固定输入回放

[逐输入结果](soar-noenv-index-inputs.csv)来自 SOAR 的 [common.TestSQLs](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/common/cases.go)，即其 [TestIndexAdviseNoEnv](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/index_test.go#L389) 遍历的输入列表。先校验固定源文件 SHA-256，保留原 Go 行号，再按语句选择 SDK 入口。两者均不发 JDBC 请求。

| 固定输入 | 本地入口 | 有建议 | 无建议 | 不适用 |
|---|---|---:|---:|---:|
| 63 SELECT | `inspectIndexHints` | 51 | 12 | 0 |
| 4 UPDATE、5 DELETE | `inspectMutationIndexHints` | 9 | 0 | 0 |
| 4 INSERT、4 REPLACE | 同一写语句入口，只看读取来源 | 0 | 8 | 0 |
| 4 ALTER、1 CREATE | 无读取侧索引条件，不送入上述入口 | 0 | 0 | 5 |

共核对 116 处原 SQL 的证据切片，其中 SELECT 94 处。8 个 INSERT/REPLACE 样本没有可建议的读取条件；另有带条件的 INSERT…SELECT 正例。SET 目标、目标列清单不会被当作查找条件。不同 UNION 分支独立解析；显式 `USING(id)` 的列可指向可定位的连接操作数，但合并后的 `WHERE id=?` 不因此被强行分给某张表；第 144 行的双引号也不猜测字符串或标识符。

这是**固定输入回放，不是与上游逐条结果一致的证明**。上游的 [NewAdvisor](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/index.go#L89) 检查测试 DSN；上述测试关闭在线 DSN，但仍尝试构造测试环境并打印非空结果。golden 没有逐 SQL 对应标识，包含环境相关的库名和散粒度。本表不计入 349 条静态断言或 90 条改写断言；无建议不代表实际数据库无需索引。

```sh
# 项目目录先运行 mvn -o package，然后进入 benchmarks/business-sql
PYTHONDONTWRITEBYTECODE=1 python3 replay_noenv.py "$SOAR_ARCHIVE" --java "$JAVA_HOME/bin/java" --output /tmp/noenv.csv
cmp soar-noenv-index-inputs.csv /tmp/noenv.csv
```

## SOAR 改写断言回放（不执行 SQL）

[逐行结果](soar-rewrite-replay.csv)对应固定提交的 [rewrite_test.go](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/ast/rewrite_test.go)。基准读取压缩包中的测试、批量输出 golden 和默认配置，校验各文件 SHA-256；不解包，不运行上游 Go，不连接 MySQL。先在项目目录构建当前 JAR，再在本目录运行：

```sh
export PYTHONDONTWRITEBYTECODE=1
python3 -m unittest test_replay_soar test_replay_rewrites
python3 replay_rewrites.py "$SOAR_ARCHIVE" --java "$JAVA_HOME/bin/java" --output /tmp/rewrite.csv
cmp soar-rewrite-replay.csv /tmp/rewrite.csv
# 按上游源文件行号查看原输入、期望和实际 SQL，不需要在仓库复制完整上游语料
python3 replay_rewrites.py "$SOAR_ARCHIVE" --java "$JAVA_HOME/bin/java" --show-line 546
```

**分母是 90 个上游用例，不是 90 类能力。** 保留 17 个单语句回调测试的各条断言、1 个多 ALTER 批次（18 条输入、5 个期望分组）及 12 个默认组合用例；同一 SQL 在不同断言中出现不去重。另有 3 个测试不计入调优回放：未注册的 groupbyconst、格式化、打印注册清单。组合只启用默认配置中已注册的调优项，按 SDK 注册顺序执行，不要求执行辅助分号格式化。批量比较不依赖分组输出顺序，但不调换组内操作。输入及输出哈希是 UTF-8 紧凑 JSON 字符串数组的 SHA-256。

- **EXACT 1 / LEXICAL 28**：实际得到候选，原文一致或经保守分词后相同（空白、一个结束分号、有限关键字大小写）。保留标识符大小写、引号、字符串和运算符；不忽略注释。两类均不证明结果等价或性能提升。
- **DIFFERENT 22**：有候选但文本不同。不能一概算缺陷，也不能一概算兼容。14 个 DML2Select 断言现在均生成只读预览；7 个按分词一致，另外 5 个保留了源 `INNER JOIN`，2 个保留 `DUAL` 大写。不能用预览行数推断写入行数。
- **NEEDS_SCHEMA 21**：没有足够的表结构证明；即使上游断言期望空串，也不把缺元数据算通过。上游若提供列名表，只用其明确的列名和顺序，并单列“假设持久表”；不编造类型、索引、非空性或数据。MISSING_FIXTURE_FACTS 表示一次有列序的回放还需要其他事实。
- **NO_CANDIDATE 17 / REFUSED_INPUT 1**：SDK 没有给出候选或拒绝整个输入。看同一行的 upstream_action 区分预期不改、预期空输出或预期改写。例如第 174 行用 5 个值对 7 个可见列，默认不凭空补目标列。12 个相关断言（4 个独立、8 个组合）在原回放仍是 NO_CANDIDATE：它不代表调用方已确认写入意图。[独立修复预览的测试](../../src/test/java/advisor/mysql/InsertColumnsTest.java)覆盖这 4 种来源的显式前缀映射；其输出不是等价改写，不回填回放通过数。整个 mergealter 批次中索引名冲突，不返回部分结果。
- `ACCEPT_*` 和分表独立性只在这个基准中显式选择，不代表业务已批准。需要区分文本差异与上游语义问题：第 453 行的 `1=1 OR 2=3` 为真，而上游期望只剩 `2=3`。匹配这个输出反而会改变行集。现在 alwaystrue 的 17 个断言中有 10 个分词一致、4 个刻意不同、3 个无候选；第 453、457、465 行的常量树恒真，第 485 行保留真 OR 分支及列比较，不将原查询误收窄成只剩列比较。见[三值边界和参数测试](../../src/test/java/advisor/core/BooleanFilterTest.java)。

349 条静态诊断断言、真实业务四项覆盖率、MySQL 双版本结果验证和本表是**四种不同证据**；不能合并计分。

补充排查可在上述回放命令增加 `--probe-missing-schema --output /tmp/rewrite-probe.csv`。该模式只为上游没有提供列夹具的单项元数据规则传入空目录替身，不连库、不猜表结构。若规则在查表前就认定形态不适用，保留 NO_CANDIDATE；若实际尝试查表但无事实可用，记 MISSING_FIXTURE_FACTS。两者均不算通过。默认组合与已提供的列夹具不变。补充模式不能覆盖冻结 CSV。[2026-12-02 空目录探针结果](acceptance/2026-12-02-no-db/rewrite-probe.csv)已单独归档，不改变标准回放计数。

### 61 个历史非文本匹配用例的逐条对账

[差异清单](soar-rewrite-triage.csv)按固定提交的测试名、行号和输入 SHA-256 关联原 90 行 CSV。每行给出处置依据及本地用例源码；源码链接不是执行记录。此次没有运行 SDK。用下面的命令只核对已有证据，不重跑测试、不连接数据库、不改写任何基线：

```sh
PYTHONDONTWRITEBYTECODE=1 python3 reconcile_frozen_rewrites.py "$SOAR_ARCHIVE"
```

- 18 个旧候选的文本已从固定输入和列夹具复原，逐条命中冻结候选哈希：6 个星号投影、5 个 CREATE 选项/宽度、7 个写语句读侧预览。说明旧程序具体输出了什么，不是当前版本的等价性证明。
- 12 个 INSERT/REPLACE 的预期是修复列数不一致的写入，而非等价优化；10 个上游断言不要求实际改变 SQL；7 个是输入不成立或上游期望会改变语义；1 个多 ALTER 批次包含索引名冲突。
- 10 个断言需要额外表结构证明（3 个 HAVING、2 个 DISTINCT、5 个 OR 转 IN）；另 3 个成员子查询的期望是空串，不提供可比较的 SQL。后者应用独立行集、NULL 和重复值夹具验收。两类均不填造固定源中不存在的元数据。

对账没有把任何一行改判为通过。下一次若允许运行，先用当前 JAR 做同一 90 行回放，保留原 29 个文本匹配项的退化，再用独立的、有明确来源的结构夹具验证候选。不要为了让旧文本相同而改变 SQL 语义。

13 项优先用例已有[冻结输入及预期](../../src/test/resources/fixtures/soar-rewrite-13.json)和[隔离验收源码](../../src/test/java/advisor/mysql/SoarRewriteFixtureIT.java)。对账脚本核实这些 SQL、行号、规则与固定 Go 断言一致。表定义、数据和预期行数由本项目独立构造，不代表上游 Sakila 或生产。复用 VerifyReleaseIT 每个版本已有的容器，单设小 schema；同一只读快照核对列标签、行数、含 NULL 的重复行及约定顺序。10 项另比上游非空候选，3 项空字符串不作为 SQL 执行。只有整组成功才写该版本的 `soar-synthetic-rewrite-13.json`；此次未运行，不改变历史 90 行 CSV。

获准回放后，将新构建产生的标准回放 CSV 作为 `--current /tmp/current-rewrite.csv` 传给上述对账命令，输出 JSON 差异。按上游行号比较全部 90 项，同时校验输入/预期哈希、配置和夹具，拒绝将空目录探针与标准回放横比。原文本匹配项失去匹配或候选状态变化时返回退出码 1；同为 DIFFERENT 但候选哈希变化、仅理由变化等也会单列。退出码 0 **只表示旧匹配项没有上述回退**，不是所有候选语义等价或版本验收结论。对账工具不构建 JAR，当前 CSV 必须由调用方独立新生成。

标准回放和空目录探针都必须另存，不能覆盖历史 CSV。对账会校验历史 CSV 的 SHA-256（统一换行）；输入损坏、历史基线变更或夹具不一致退出 2，不作为回归或通过计数。

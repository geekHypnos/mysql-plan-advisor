# 实施记录：固定版 SOAR 对齐（进行中）

## T0 · 无库基线

- [oracle.py](oracle.py) 对固定归档的 349 个原始 SQL 分别调用 SOAR 的最终 JSON 与 fingerprint 输出，使用所得 fingerprint 和相同 SQL 构建 digest，再调用本项目打包的 workload。库连接均关闭。按 fixtureId、SQL 哈希、实际 SOAR/JAR 二进制哈希定位，不依赖机器路径。Go 测试中的 callbackExpectation 是断言条件，不冒充实测回调。未覆盖的环境型夹具仍待补。
- [基线](oracle-default.json)：349 个单指纹报告，205 个编号集合相同，144 个有缺项或额外项；**不计为逐规则通过率**。等级、位置、证据等价未据此验收。此基线使用加入规则策略之前的 JAR。
- [当前 SDK 直接回放](sdk-current.csv)：343 MATCH、2 MAPPED_MATCH、4 MISS、0 UNSUPPORTED。旧报告的 4 个不支持项是 delimiter 分派，当前入口已消除。剩余四处为分组计算别名两处、MySQL 将非数字字符串条件转假两处；用兼容诊断注明上游行为，不应将非数字字符串误改写为真。需与真实元数据/结果对照。
- 复现：在此目录运行 `python3 -m unittest test_oracle`，再执行 `python3 oracle.py ARCHIVE SOAR_BINARY JAR --java JAVA --output OUTPUT`。SDK 回放使用上一级的 replay_soar.py。上游输出和本地结果变化时保留基线、新输出和差异，不能直接覆写后视为通过。

## T1 · 规则策略第一批

- 新增可选 `workload --soar-rule-policy`，默认忽略 COL.011；`--soar-ignore-rules 'SUB.*,KEY.002'` 替换忽略列表。按固定版顺序处理六组冲突，并在 suppressedFindings 中保留原因及完整原始发现。不开启时原报告结构不变，不改变排名、不执行额外 SQL。仅实现过滤与冲突归并，不是完整 SOAR 诊断模式；尚未实现 SQL/指纹黑名单。
- SoarRulePolicyTest、WorkloadCommandTest、WorkloadOnlineCliTest 共 14 个用例通过。未做全量回归或双版本 MySQL 验收。后续工作按主计划推进，T0/T1 及后续阶段均未整体关闭。

## T0 重复性与 T2 第一批实现

- 同一 SOAR/JAR 的第二次 349 条全回放与基线逐字节相同（cmp 退出 0）。
- 新 `--soar-rewrite` 接出既有 StatementRewriteSequence，并添加 standard、delimiter 和三个固定版无动作项。22 个单语句名称已可选择，**可选择不等于 22 项均通过验收**。mergealter 需要独立有序 DDL 输入，未计入。旧矩阵是改动前的基线。
- 离线无 JDBC；analyze 仅在既有样本证明、目标身份和账号准入通过后复用当前连接读取所需字典；compare 暂不接受指定规则。预览区分访问替代、语义变化、格式调整和待验证候选；批次排名不变。公共输出仅显示掩码 SQL，完整候选和中间版本只进入显式私有报告。
- 新 SDK 的 standard 用 AST 渲染并核对标记、大小写及函数括号紧邻关系，不丢弃注释；是受约束的格式化，不声称与 Vitess 字面格式相同。delimiter 可独立使用受限的自定义标点终止符，CLI 组合目前使用分号。

本批运行 mvn -o test 退出 0；Surefire 当前 119 个测试类、1570 个用例，无失败、错误或跳过。此次为无库回归，不作为双版本验收。

## 有序 DDL、索引读侧与第一轮双库验收

- 独立的有序 DDL 数组已接入 workload：ALT.002 定位数组下标及目标名区间；即使合并因依赖冲突或缺少确认被拒，诊断仍保留。mergealter 的完整预览只写私有报告。单条样本不反推批历史；跨表不自动重排。并非所有 MySQL DDL 形态已验收。
- T3：`--soar-index-advice` 接入 SELECT/写语句无库读侧。固定 85 条输入通过[打包 workload 对 SDK 的逐条复核](workload-index.csv)，检查目标表列、原文证据、零执行状态；不能冒充对上游真实统计的等价率。analyze 已接入写读侧只读元数据和按表的 ADD DDL 预览，含已占用名字避让；多个待建候选相互重名仍保守拒绝。
- 新 SoarParityIT 在 [MySQL 8.0.20](dual-mysql/8.0.20.json) 和 [8.0.44](dual-mysql/8.0.44.json) 通过。运行前宿主机核对系统盘和 datadisk 同在外盘，来宾 Docker/containerd 均在 /dev/vdb1。测试中 CLI 用 SELECT-only 账号；单独的测试管理员应用候选：合并 ALTER 后表定义与顺序执行一致、同名索引自动避让、行数和值保持。只证明本次夹具，并非全产品发布门。

## T1 配置与 T4 传统计划、优化器 trace

- WorkloadSettings 接入 11 种固定版静态数值阈值、DDL 字符集/排序规则/引擎/禁用类型/索引名前缀、索引宽度预算与传统计划配置。作用域限本次请求；格式错误、重复属性或负阈值 fail closed。READ 侧索引与 ALTER 元数据使用同一请求配置。
- 指纹黑名单按固定版的精确相等或大小写不敏感、首次非空 RE2 匹配；原文过滤另名，不能把两种来源混作一项。使用固定的 RE2/J 1.9，而非回溯式正则。被排除的行继续参与排名，但不访问 JDBC。本地 JSON 配置接口不声称兼容任意 SOAR 配置文件。
- 上一轮固定配置的 349 例回放：287 条最终编号集一致、62 条有差异（启用了 ignore/conflict；此前原生基线 205/144）。COL.014 已区别二进制类型解析器隐含标记与显式字符集声明。集合相同依然不代表严重度/证据/语义通过。
- [90 个改写断言的 workload 离线回放](workload-rewrite-offline.csv)：1 EXACT、28 LEXICAL、26 DIFFERENT、34 无适用候选、1 有序输入拒绝；每行可追溯规则步骤与输入/期望/候选哈希。此轮没有加载表字典，不能由结果推断有字典能力或真库等价性。
- 传统计划 P01–08 和 TRA.001 已接至显式 analyze。公开输出只展示词条、筛查数值与行路径；告警正文、完整计划与 trace 只进入显式私有报告。受限字节数、query 对应性和权限分别检查，不把截断 trace 当作完整证据。PRO.001 分阶段 profiling 尚未接通。
- 本批全量无库回归 1590 项通过；外盘专用 MySQL [8.0.20](dual-mysql/8.0.20-observations.json) 和 [8.0.44](dual-mysql/8.0.44-observations.json) 各一次端到端通过。验证了过滤、计划行/级别、会话成本、私有 trace JSON 和既有有序 DDL/索引预览；不是整套 SOAR 发布验收。

- [当前逐项入口分类](current-entrypoints.csv)：与四张冻结表 188 个键一一对应，保留各自验收标准。`check.py` 校验没有遗漏、重复或缩小标准。入口数不是等价验收通过数。
- P13：显式 `--soar-profile` 已复用准入的原 SQL 预热，按水位和 SQL 身份定位会话阶段；无法唯一匹配就不给阶段。8.0.20 / 8.0.44 的 WorkloadReleaseIT 已通过（结果一致，8 对交替计时）；尚未覆盖任意 SELECT 或 DML。
- I11/I12：显式 `--soar-index-sample-rows` 与最小百分比接入 analyze；隔离快照的真实行数、去重非空值与唯一键元数据证明分别输出。增加同表两行、两个非空值的双版本 IT 断言；专门覆盖多个唯一键形态的 workload 真库夹具仍待补。
- 上一批 profiling / 有界采样的全回归完成：1592 个单元测试、9 个集成用例，失败/错误/跳过均为 0。两版分别记录了原查询预热阶段、8 对测量、结果一致，以及两行两 distinct 的采样证据：[8.0.20](dual-mysql/8.0.20-sampling-profile.json)、[8.0.44](dual-mysql/8.0.44-sampling-profile.json)。这是合成夹具，不能外推业务收益。
- KEY.008 不再仅用 CLA.007 代报：同一排序的方向切换给出独立索引建议，不推断 MySQL 8 一定 filesort。STA.003 对未显式命名的表级普通/唯一索引分别检查前缀，不虚构名字或误报列内联约束。两规则与既有索引定义专项共 48 项通过。
- 修复后固定二进制与 workload 对同一批 349 例完整回放：291 个编号集合相同，58 个不同（上轮 287/62）。L285、L2595 的 KEY.008 和 L1357、L3134 的 STA.003 已分别收敛；不是用缩小样本分母换取改善。剩余的缺项和本地额外项按编号列在[差异表](diagnostic-differences.csv)，可用 `python3 diagnostic_differences.py oracle-policy.json` 复现。该统计不证明等级、原文证据或动态建议等价。
- I18/P12：workload analyze 新增显式 schema 索引分页。每批只读目标映射的一个 schema，各表分别给出普通键/约束重叠、不完整定义或 ERR.003；没有准入的模板不查字典。动态 IDX 编号只在本页展示，不作跨页键。I17 的明确复核三元组已能预览已存在的严格覆盖，拟议替代不能据此直接 DROP。
- I17 新增拟建键的分步建议：只与同库同表已确认的普通键比对，要求升降序和前缀长度逐列一致且为严格左前缀。元数据不足、约束键和不同方向不返回计划。每条计划链接到原候选 ADD 的结构化证据位置；建成前绝不生成 DROP 文本。两版真实 CLI 夹具同时覆盖已建与未建替代，并在 CLI 结束后核实原索引仍在。脱敏证据：[8.0.20](dual-mysql/8.0.20-index-review.json) / [8.0.44](dual-mysql/8.0.44-index-review.json)。本轮专项双版本用例 2 项通过，前置无库 1603 项通过。二次复核额外加固：再次读取时若任何定义不完整，也不输出 DROP 预览。
- 上批已有索引审核的最终全量回归：1604 项单元、9 项真库集成全部通过，无跳过。
- I20：显式 analyze 的索引审核可检查输入 ADD/CREATE 指定的名字。索引列相同但名字不同不报；不可见索引仍占名，临时表遮蔽、读取不完整和空可见清单不返回肯定结论。报告给出标识符原文跨度、持久表字典来源和对应错误号 1061，未执行输入 DDL。
- I21（部分）：显式有序输入增加独立的条件性索引名字典。复用同次 DDL 解析的 AST 和原文坐标；CREATE 后推演指定名字的 ADD、DROP、RENAME，重名止步，未知历史不补造事件；同一 CREATE 中重名也可定位到第二个定义。记录不等于 MySQL 已执行每一步。完整列字典及用演进后 schema 分析后续 SELECT 是独立未完成项。
- 本批 1609 项单元测试及 SoarParityIT 两版专项全部通过。每版既比对真实持久表上的同名/异名，还在一次性表上分别执行同一批声明、添加、删除、改名，独立管理员最后实际收到 1061；被验程序没有执行 DDL。[8.0.20](dual-mysql/8.0.20-index-names.json) / [8.0.44](dual-mysql/8.0.44-index-names.json)。这是本夹具的行为证据，不代表任意有序 DDL 都已建模。
- I21：`--ordered-index-probe` 可在有序侧车的指定下标处审核 SELECT；与 ALT.002 等批次功能复用同次 DDL 解析，按检查点的表/列归属与已声明索引调用原生 IndexAdvisor。早期检查点不看随后的变更。支持部分 CREATE 快照、ADD/MODIFY/DROP/RENAME 列、索引增删改名和表改名；未知前置操作停止推演，缺表与缺列分别报告。只做声明结构推演，不模拟数据、代价、权限或 DDL 是否成功。
- I21 物理字典对照：[MySQL 8.0.20](dual-mysql/8.0.20-projected.json)、[8.0.44](dual-mysql/8.0.44-projected.json)。每版 2 种列 × 3 个时点，实际字典与打包 CLI 的整个候选一致：加列后建议，建覆盖键后不重复建议，删键后恢复建议；400 字符 utf8mb4 列的候选前缀均为 191（当前每列 767 字节预算）。全量无库 1616 项通过。物理字典对照和固定 SOAR 对照分开记账。
- 固定 SOAR 二进制本轮也在两版本真实的双实例中逐步对照：来源连接只有 SELECT；从源表复制到独立测试实例后，先查、再加索引查、再删索引查。直接读取上游 SELECT 指纹的 JSON 规则和 ADD INDEX 文本，而非以 SDK 代替上游。随后用最终打包 workload 离线复放这三步，每版分别得到“新增 state / 无新增 / 新增 state”，逐步一致。见 [8.0.20](dual-mysql/8.0.20-fixed-probe.json)、[8.0.44](dual-mysql/8.0.44-fixed-probe.json)，原始脱敏上游观测也随附。最终仅增加投影失败原因（例如 1060、1061 只作条件性说明，非实测服务端错误）后的打包无库回归 1617 项通过。未据此宣布全部虚拟环境或改写行为等价。

## T4：显式候选的双版本实测与 P19 未注册函数

- 打包 workload 可用 `--mode compare --soar-rewrite or2in` 在同一只读快照比较显式规则序列的最终候选；候选路径回指完整报告。不执行仅改变格式、改变语义、超界或无法确认持久表身份的候选。详见项目 README 的“指定 SOAR 改写”。
- [8.0.20](dual-mysql/8.0.20-explicit-compare.json)、[8.0.44](dual-mysql/8.0.44-explicit-compare.json)：独立管理员另查原 SQL 与候选，均得两个相同 NULL 行和一个空字符串行。两侧均用 idx_bucket 的 range，实测扫描中位数均为 3；JSON 分列记录实际耗时，不用估算替代，不外推到业务负载。
- **P19** 新增独立离线兼容预览，不加入 23 项上游注册表。固定 Go 回调与打包 CLI 的[21 项逐例结果](direct/group-results.json)覆盖常量、序数、负整数、嵌套、占位符、混合键和不应删除的 NULL、负小数。扩展用例区分双引号字面量（固定回调方言）、具名参数、位串、十六进制、括号表达式和包含注释符号的字符串；若删除区间里有真正的注释，CLI 拒绝预览。复现：用固定源码的 GOPATH 构建 `direct/group_oracle.go`，再运行 `python3 direct/replay_group.py ORACLE JAVA JAR`。比较约定只忽略这批夹具中逗号后及右括号前的空白，不是任意 SQL 格式等价证明。
- 两个版本分别验证了为何不能执行 P19：空输入上，按常量分组的 COUNT(*) 返回零行；删去分组后返回一行 0。只有测试管理员执行反例，工具本身离线，仅显示语义改变预览。此次 1623 项无库用例及 WorkloadReleaseIT 两版本专项通过（未作为全产品发布验收）。

## T1：区分 LIT 文本回调、注册分派和原生建议

- 在显式 `--soar-rule-policy` 中，LIT.003 按固定版 CLI 去除普通注释，并按固定文本模式匹配；原文证据保留原 SQL 的区间。命中字符串字面量只称为文本线索，不宣称是列类型。LIT.004 的直接回调仍由原生 SDK/workload 支持；上游注册入口是 RuleOK，不作为固定策略的有效发现。被替换的原生发现保留在 suppressedFindings 中。未开启固定策略时不改变行为。
- [新版完整 349 例固定二进制对照](oracle-policy-literals.json)、[按编号汇总的差异](diagnostic-differences-literals.csv)。相对于上一份 291/349，本次 301/349 例最终编号集合一致，48 例尚有差异。逐行对照有 11 个样本改善、0 个新增差异，其中 1 个仍缺 ERR.000。编号一致不等于位置、等级或性能收益一致。

## P10：实际隔离库的建模错误，不以声明推演代替执行

- 显式 `--ordered-scratch-mysql` 在另建的无网络容器中按序执行审核白名单内的 CREATE/ALTER；同批第一条真实错误即停。默认不建立容器，不读来源库，不向 analyze/compare 借用会话发 DDL。Docker 或会话失败不是 MySQL 诊断。按固定 ignore 策略禁用 IDX 阶段时，不建立临时库。既有 `indexProbe` 标为条件性推算，不覆盖真实错误字段。
- 固定上游二进制使用只读来源数据库及另一个一次性测试实例；本地调用打包 CLI、再建独立空实例，从有序 DDL 重建相同初始结构。每版三个对照：不存在的外键依赖 1824 → ERR.001/L0；重复索引 1061 → IDX.001/L2；保留字作未引用列名 1064 → ERR.001/L0。第三例也先由固定版离线报告实际取得 ERR.000，再确认有测试库时以 ERR.001 替代，同一条语句未重复计为两种错误。L0 是上游报告等级，并不表示 DDL 成功。
- [8.0.20 实际观测](dual-mysql/8.0.20-build-errors.json) / [8.0.44 实际观测](dual-mysql/8.0.44-build-errors.json)。两版 PinnedSoarVirtualOracleIT 均通过，各样本容器删除得到确认。暂不支持自动克隆任意来源字典、通用 DDL 或真实业务数据，不以六个实例结果宣告整项行为在任意环境等价。
- 最终工作区打包及 1628 项无库回归通过，失败/错误/跳过均为 0；打包类内容与本轮 349 例回放所用构建一致。专项以外的真库全套未在本轮重跑。

## T1：固定版字面量、分组别名、重复表名与主键回调

- 显式固定策略与原生诊断共享已有单次 SELECT/DDL 解析，不新增数据库请求。裸字面量 WHERE 和直接字面量比较按固定回调取值；不把字节相同/不同当作数值转换或排序规则证明。分组名与计算别名只做上游式名称匹配，保留两处原文位置，与基于字典的真实绑定分开。重复表名按原始大小写、不带库名跨查询块比较；顶层 UNION 不冒报。固定表级主键回调只返回最后一个码，和从列级声明推导 MySQL 实际主键不同。显式排序规则的 TBL.008 属直接回调，不冒充固定默认分派。未开启固定策略时保留原生判断。
- [新 349 例回放](oracle-policy-scopes.json)与[前次](oracle-policy-literals.json)逐个核对 fixtureId 与固定上游输出。17 个用例的差异缩小，无新增缺码或多码；其中 15 个最终编号集合已一致，2 个仍有别的差异。现为 316/349、剩余 33。详见[剩余编号与夹具](diagnostic-differences-scopes.csv)。不能外推等级、列归属、线上命中率或改写等价。
- 另设[21 个独立正反控制](scope-controls.json)，每例明确只比较哪些规则。用 `check_scope_controls.py SOAR JAR --java JAVA` 重跑，可验证二进制哈希、真实上游回调和打包 CLI；包含引号字节、保留的大小写、库名差异、UNION、主键定义和分组别名。无库打包回归 1634 项通过，未重跑真库集成。

## P09/T1：固定方言拒绝、静态 DDL 分派与读侧投影

- 复核固定源树的 TiDB 语法与 SOAR 报告分派。程序只为可定位的已知拒绝形态生成 ERR.000/L8；标为 FIXED_PARSER_GRAMMAR，不伪造服务端错误号。该路径不依赖外部 SOAR 程序，未尝试完整实现旧 TiDB 语法。既有黑名单、样本截断、ignore/conflict、SQL 掩码、在线执行准入不变。
- 区分固定 Vitess 回调不能遍历的语句与本地可解析的 AST。例如未加括号的连续等号可以提示 RES.009，但不会把经过本地修复后才生成的通配符提示冒充固定输出；原生证据保留在 suppressedFindings。相反，INSERT ... SELECT 的真实通配投影现可从同次读侧 AST 定位，COUNT(*) 不算。
- CREATE VIEW 的 KEY.002 是固定版 CREATE 文本回调，不触发视图索引建议。独立 CREATE INDEX 不冒充索引前缀的表约束分派；CREATE 上的原生 LOB 数量诊断不冒充固定注册表中的 COL.007，ALTER 字典诊断不受此过滤影响。
- [完整回放](oracle-policy-dialect.json)、[剩余差异](diagnostic-differences-dialect.csv)、[27 个独立正反例](dialect-controls.json)。用 `check_scope_controls.py --dialect SOAR JAR --java JAVA` 复现正反例。与前轮 316/349 相比，18 个样本差异缩小，17 个最终规则编号集合完全对齐，无新增缺码或多码，现为 333/349；原有 8 个缺 ERR.000 的样本均已逐例对齐。本轮 1638 项无库测试通过，未运行真库测试。此数字不代表完整语法、自动改写或索引建议等价率。

## 固定策略静态诊断：关闭剩余 16 个样本的编号差异

- [固定二进制与打包 workload 的逐例报告](oracle-policy-grouped.json)：349 个不同输入均可比，349 个最终诊断编号集合相同。[差异清单](diagnostic-differences-grouped.csv)仅有表头。不同输入不等于不同规则。
- [39 个定向正反控制](grouped-controls.json)逐例比较指定规则。覆盖分组表达式和查询块、别名分词、双竖线和连续比较、DDL 部分解析与裸标识符、COUNT/SUM 常见形态。复现：`python3 check_scope_controls.py SOAR JAR --grouped --java JAVA`。固定关键字以源归档检查；不改变原生策略的语义。
- 无库打包测试 1643 项全部通过。未重跑 MySQL；本轮不证明完整指纹语法、诊断严重度与定位、改写或索引等价。

## T0/T2：两个实际命令的离线改写输出（不以 Go 断言代替最终 CLI）

固定源码归档、固定二进制和本地 JAR 的 SHA-256 见[逐条记录](rewrite-cli-offline.json)。输入限于 90 个公开源码夹具；SOAR 显式禁用两侧 DSN，workload 不提供 JDBC。比较完整上游 stdout 和私有候选；没有候选不偷偷换成原 SQL。复现：`python3 oracle_rewrites.py ARCHIVE SOAR JAR --java JAVA --output /tmp/rewrite-cli.json`。

|观察结果|用例数|含义|
|---|---:|---|
|完全相同 / 仅词法匹配|4 / 34|匹配本批完整 SQL，不代表结果或性能验证|
|两边有输出，词法不同|11|7 例 DML 预览涉及 INNER JOIN 与 JOIN、DUAL 拼写；另 4 例为 alwaystrue，应独立比结果|
|本地无候选，上游有输出|31|19 例上游原样或仅格式变化；12 例上游确有词法变化，涉及 having、countstar、distinctstar、or2in。缺字典不能判成功|
|上游成功但不输出 / 上游非零退出|8 / 2|8 例 CREATE 的独立回调有断言但 CLI 未打印；2 例分别为 COUNT(DISTINCT *)、有序批在第 9 条被拒绝，错误文本不视为候选|

最小的非等价反例是上游第 453 行：`WHERE 1=1 OR 2=3` 应保留所有行；固定版打印 `WHERE 2=3`，本地删除恒真条件。对含一条非空输入的 COUNT(col)，两个候选应分别得到 0 和 1（逻辑推导，非本轮真库测量）。不把照抄上游当作等价优化。真正需要兼容的语义差异应走显式、不可执行的预览。

离线元数据型改写的公开 JSON 和文本现在按规则说明缺哪项证明，例如列归属/比较类型、COUNT 列非空、投影唯一性或可见列顺序。使用固定模板，不泄露查询值；完整 SQL 仍只进入显式私有报告。

## T1：严重度，以及上游非全局位置

- 固定策略从固定源码的 125 个注册项读取默认严重度，不覆盖运行时已有的等级，也不为未知码编造等级。未启用固定策略的原生报告不变。包内映射由 `check.py` 与源归档逐项校验；文本和 JSON 都显示已知等级。
- [打包 workload 对固定 SOAR 的 349 个输入](oracle-policy-levels.json)：最终编号集合全部一致。上游按语句去重后共 872 个非 OK 规则项；本地保留多个证据位置，共 959 个发现。逐个检查每个本地发现与同一语句、同一上游编号的等级，全部一致。复核：`python3 check_levels.py oracle-policy-levels.json`。125 个注册诊断中本批只实际命中 106 个，不能给未命中的 19 项记行为通过。
- 固定版的 Position 为 0 时默认表示全局建议，不算精确位置；本批 21 个非零位置可直接比较（ASCII、无注释或前导空白）。修复前：9 个同起点、5 个落在范围内、7 个落在范围外。为五种固定回调补上原文文本匹配跨度后，[21 个均有同起点的本地证据](diagnostic-location-offsets.csv)，没有用回调文本替换 AST 证据。包内另测含汉字、移除注释后原文坐标及重复字符串。这个对照不证明任意 Go 字节偏移与 Java UTF-16 下标能直接互换。
- 无库打包回归 1646 项通过；本轮不含 MySQL 实测。

## T2：90 个固定输入以外的五个注册名

- [10 个独立双 CLI 单规则控制](rewrite-single-controls.json)：innull、or2union、join2sub 的六个输入上游原样返回，本地报告 UPSTREAM_NO_OP；standard 的两例词法一致；delimiter 缺分号时两边完全一致，已有分号时上游回显、本地不给新候选。对自身第一次输出重试，上游均不再改变，本地均不再产生候选。复核：`python3 check_rewrite_controls.py SOAR JAR /tmp/controls.json --java JAVA`。
- [逐项实测索引](measured-offline.csv)分开列出 125 个注册诊断和 23 个注册改写的当前入口、样本、等级/结果与限制。组合内出现不当作单规则通过，19 个在本次报告中没有阳性的注册诊断也保留。各行仍须满足四张冻结表的验收条件；索引建议不在该离线表的分母内。

## T2/T4：12 例真库核对（打包 workload，而非只调 SDK）

- 从 90 个双 CLI 输入精确选择所有 `NO_LOCAL_CANDIDATE` 且上游 `DIFFERENT` 的 12 例。代表 SQL 来自固定源码，对照候选来自固定二进制的离线原始输出；库结构和数据是独立构造的测试夹具，不是上游生产数据。复核脚本 `python3 check_metadata_rewrites.py ARCHIVE` 同时检查源归档、用例身份与两版报告。报告：[8.0.20](dual-mysql/8.0.20-metadata-rewrites.json)、[8.0.44](dual-mysql/8.0.44-metadata-rewrites.json)。
- 实施中发现并修复 workload 入口缺口：普通 EXPLAIN 的语法白名单比元数据改写窄。现在 analyze 单独选择 having、distinctstar 或 countstar 时可使用独立的单表元数据路径；先核对样本签名、来源库、参数和完整语法，再打开连接核实身份和权限，最后用准备好的 AST 和原文跨度读取必要字典。该路径不会向服务器提交原 SQL、候选或其 EXPLAIN。compare 的执行白名单不变。
- 各版 10 个有效用例均获得本地候选。在稳定只读快照独立执行原 SQL、固定 CLI 候选及本地候选，核对 JDBC 列标签、类型与包含 NULL/重复的行；3 个有 ORDER BY 的 HAVING 用例按序核对，另 7 个按多重集核对。带可见主键的 DISTINCT 正例不推广到任意表。
- 两个原始 COUNT 例不能验等价。329 的原查询及固定版候选均收到 1056，GROUP BY 1 指向计数投影；333 的原查询限定名无来源，收到 1054，固定版生成的 COUNT(tb.*) 收到 1064。以上错误号仅来自测试夹具。本程序由结构预检分别给出 AGGREGATE_GROUP_ORDINAL / UNRESOLVED_COUNT_QUALIFIER，不冒充来自业务服务器的错误。
- 三个额外控制不混入 12 例分母：已证非空的 COUNT 列可以替成星号并保持计数 3；可空列按列计数为 1、按行计数为 3；无唯一键的表 DISTINCT 返回 2 行、去掉 DISTINCT 返回 3 行。后两例 workload 不生成候选，并给出公开的、与具体条件相关的原因。
- 五个 OR→IN 例直接由 `workload --mode compare` 生成结果、两侧普通计划、实际检查行数与服务端耗时，每侧按 8 次配对测量取中位数。独立会话再核对本条 SQL 的 performance_schema 计数。两版、五例的前后访问都是 ALL，扫描中位数均为 7 → 7，耗时有升有降。不把等价或微小计时差当作性能收益。

## T2：固定 alwaystrue 的显式语义差异

- 固定回调按字面量字节比较，并将已判真的子条件从 AND **及 OR** 中移除。默认原生规则不采用这个行为。显式接受 `alwaystrue` 只在离线单规则路径生成完整私有预览；不在 analyze/compare 中执行。程序保留输入位置和风险说明。当前实现处理简单单块 SELECT 及受支持单表 UPDATE/DELETE 的 WHERE 内的括号、AND/OR、列以及不需转义的字符串/十进制整数字面量比较，不宣称覆盖全部 SQL 表达式。
- [固定二进制与打包 workload 的 26 个对照](fixed-true-controls.json)：17 个上游回调输入全覆盖，再加 5 个字节比较/操作符控制和 4 个仅展示不执行的写语句控制。22 个输出的完整候选词法相符；4 个上游仅格式化原输入、本地未生成候选；本地第二次应用均不再生成候选。复现：`python3 check_fixed_true.py ARCHIVE SOAR JAR /tmp/fixed-true.json --java JAVA`。
- 在 4 个既有差异样本上，使用工具的**普通离线**及**显式兼容离线**模式生成完整 SQL，随后由独立 SELECT-only 测试连接在同一只读快照逐条执行：两版 MySQL 上，原查询和普通候选的 COUNT 都是 3；固定 CLI 和本地兼容预览在 453、457、465 都是 0，在 485 都是 1。证明两种行为不能互换，并非优化提速证据。[8.0.20](dual-mysql/8.0.20-fixed-alwaystrue.json)、[8.0.44](dual-mysql/8.0.44-fixed-alwaystrue.json)。

## T2：7 个 dml2select 词法差异

- 537/543/546/552/555 为 JOIN 与 INNER JOIN 拼写，573/576 为 DUAL 大小写。在两版一次性库中，7 个输入均由打包 workload 离线生成 ACCESS_PREVIEW_ONLY 候选；测试只读账号独立执行其 SELECT 及固定版 CLI 的 SELECT，逐列比较标签、JDBC 类型和结果多重集，7/7 一致。测试管理员另行执行原写语句，记录影响行数，回滚并核对三张表恢复原始数据；业务程序从未执行写语句。自增序列不作为可回滚数据断言。
- 例如用例 543 的预览读到 3 个 JOIN 行，但真实 DELETE 影响 5 行。预览相同不是读写等价。报告：[8.0.20](dual-mysql/8.0.20-dml-preview.json)、[8.0.44](dual-mysql/8.0.44-dml-preview.json)。结合恒真规则的 4 例，既有 90 例离线报告中 11 个 DIFFERENT 都已分类。用 `python3 check_rewrite_mismatches.py ARCHIVE` 复核；保留原有词法差异，不篡改历史回放为全绿。

## I12：唯一键统计捷径、可空列反例与固定策略

固定二进制在两版 MySQL 的独立来源/测试容器运行，按上游实际调试事件确认是否走单列唯一键捷径、是否进入 ColumnCardinality；不把进入例程等同于一定发出 COUNT。打包 workload 在只读目标上分别运行默认和显式 `--soar-index-fixed-unique`。独立管理员用一次性服务器 general_log 逐条核对样本聚合 SQL，和程序报告的 aggregateRequests 一致。

|4 行真实夹具|固定 SOAR|本地默认|本地显式兼容|
|---|---|---|---|
|单列主键 / 非空单列唯一键|跳过|结构证明，0 次聚合|同默认|
|可空单列唯一键，2 个非空值、2 个 NULL|跳过，按 100% 排名|1 次聚合，实测 2/4=50%|0 次聚合，100% 只记为未测量的兼容假设|
|双列复合唯一键，只筛首列|进入散粒度例程|1 次聚合，2/4=50%|同默认|

报告：[8.0.20](dual-mysql/8.0.20-unique-sampling.json)、[8.0.44](dual-mysql/8.0.44-unique-sampling.json)。`python3 check_unique_sampling.py` 校验四种键、两种策略、两版实库；不声称其他键预算、前缀索引或任意业务统计已验收。本批无库 1651 项通过，固定恒真预览与唯一键专项 4 项（两版各 2）通过；DML 路径预览另有两版各 1 项通过。

## T1：默认语料之外，实际触发了哪些规则？

同一打包 JAR 重新跑固定二进制：349/349 条默认输入最终编号集合一致，959 条本地发现的严重度一致，21 个非零位置与原文 span 起点相同。另跑 34 条阈值、7 条忽略/冲突、10 条预期无编号对照（见本目录 README）；Maven 无库测试 1652 个通过。未运行新一轮 MySQL，不据此扩大在线验收范围。

修复两处最终输出差异：显式固定版模式中，同一 IN 元组遇 NULL 不再同时报告长度告警，后续兄弟谓词可以替换该回调的结果；关闭 SUB.001 后能显示 JOI.006，仍受 JOI.002 冲突约束。原生模式仍保留各自独立的 IN 证据；两种模式都不自动改写子查询。

按注册编号去重，原 349 条有 106/125 个阳性，加入显式配置对照后为 **116/125**。这是阳性覆盖，不是功能完成率。剩余 9 项分两组：

- ALT.002 需要有序批次；ARG.003、CLA.016、GRP.001 需要在线上下文；COL.007 需分开核对 ALTER 的字典分派和 CREATE 的静态回调。不能从单语句离线样本推断缺实现，也不能直接算通过。
- JOI.003、JOI.004 的默认分派禁用；LIT.004 注册了 RuleOK；TBL.008 的固定注册回调不是直接的排序规则检查。用阴性证明它们没有错误输出，不造出上游不会发的阳性。

尚待扩展的具体语义边界：FUN.001 本轮正反例仅验证 WHERE 中函数位于比较左侧/右侧；上游还检查 BETWEEN 的上下界及非 WHERE 位置。必须用这些上下文对照 AST 节点，不能以首次命中该编号当作完整实现。

### FUN.001：恢复固定二进制后完成无库回归

对同一打包 JAR 比对了 35 个 [函数操作数正反例](function-controls.json)，含上游嵌套测试表中的五条原始 SQL。新增 JOIN、投影、HAVING、ORDER BY、写语句及 BETWEEN 两侧操作数；保留原生诊断与固定版语法提示的区别。全量回放发现六条未加括号的连等式曾多报 FUN.001：固定 Vitess 无法解析原句，不应依据本地为恢复解析而插入的括号报告该回调。已修正，显式括号对照保留。

本次无库测试 1656 项全部通过；349 条默认输入的编号、严重度和 21 个非零位置重新通过，34+7+10 条阈值/忽略/不发编号对照也使用同一 JAR 重跑。动态编号、写语句真实效果及双库发布门禁不在本次验收范围。固定二进制丢失时，需自行设置历史构建目录 MPA_REFERENCE_BUILD_ROOT（发布版不提供原机路径），在记录的 macOS Go 工具链运行 `sh restore_reference.sh ARCHIVE`；先核对归档，再核对可执行文件 SHA-256，不接受仅版本号相同的构建。

### ALT.002：有序批次不是单语句 JSON 命中

固定提交的 cmd/soar/soar.go 只在 rewrite 分支统计重复目标；固定 CLI 默认 JSON 并不因为输入两条同表 ALTER 就打印 ALT.002。对[六个批次](ordered-alter-controls.json)分别运行真实的 JSON、mergealter 文本输出和本地打包 workload。核对单表一条/两条/三条、不同表、交错顺序和大小写差异。本地 findings 的 basis 是 ORDERED_TARGET_LOCATIONS，逐一验证目标原文和零基批次下标；它不是固定 JSON 的阳性。上游会折叠大小写，本地不在未知服务端配置下把 T 和 t 当作同一表。无 consent 不执行 DDL，审核不依赖生成候选。

修复：固定版规则策略同样适用于有序旁路，提供注册等级 L2；忽略 ALT.* 时原文位置进入 suppressedFindings，单独请求的 mergealter 预览不受影响。1657 项 Maven 无库用例通过；本次未启动数据库。复现：在本目录执行 `python3 check_ordered_alter.py SOAR_BINARY JAR --java JAVA`。

### COL.007：CHANGE COLUMN 的最终定义，而不是新增列计数

SDK 与 workload 元数据预检共用同一实现，现支持受限的 CHANGE [COLUMN] old new type；在内存中移除旧列、校验新名不覆盖已有列并按新类型计数。同一批次重复引用已改名列、占位符、跨库 workload 目标仍拒绝；审核仅发 SHOW CREATE TABLE，不提交 ALTER。JDBC 替身覆盖改成大字段、改回普通字段、缺失源列和目标名碰撞。固定源码计数回调[三条实测](direct/lob-counter.jsonl)对应阈值 2 的边界、变更后超限和低于阈值（[探针](direct/lob_oracle.go)）。其输入是变更后的 CREATE 定义，不是固定 CLI 的无库 ALTER JSON，不增加离线阳性编号数。

无库 1659 项通过。VerifyReleaseIT 已加入由测试管理员在对照表执行同样 CHANGE、只读连接检查字典数量和原表未改的用例；本轮未启动 MySQL，不能算双版本通过。

### CLA.016：反引号标识符与同表多个别名

SDK 与 workload 的字典审核现在按分开的 schema、表、别名和列组件绑定带反引号的简单标识符，不去掉整条 SQL 的引号。混用 `t` 和 t 的自连接只读一次物理表定义，两侧仍是不同的表实例；证据保留赋值左侧的原文。workload 不重定向显式 schema；无效限定名、隐藏原表名和占位符的反例不发 JDBC。完成 1661 项无库回归，新增双版本自连接用例已编译但本轮未实跑。

固定源码的 [FindAllCols 实测](direct/update-key-operands.jsonl) 还揭示一项语义差异：在 SET v=id 中该阶段同时收集 v 和 id，而 WHERE id=1 的 id 不进入集合。它不是最终在线 CLA.016 的观测结果；须在同一字典、相同主键和权限下比较后才可声称上游报告等价。原生审核不把右侧读取误称为给主键赋值。[探针](direct/update_key_operands.go) 在固定源码树 cmd 下编译以解析相同 vendor 依赖。

### ARG.003：EXPLAIN 本身因列排序规则冲突失败时仍能给出字典证据

workload analyze 通过原有的样本证明、目标身份、只读账号和超时门禁后，如果普通 EXPLAIN 抛出 MySQL 1267，使用同一已准入 AST 和连接，只读持久表标识及列定义；不重试查询、执行样本或为其生成虚构的计划、扫描行数或耗时。报告保留退出码 1、PARTIAL/EXPLAIN_COLLATION_CONFLICT、mysqlErrno 和可唯一绑定的字符集/排序规则差异及两侧原文 span。1267 是已观察的服务器错误，字典差异不是该错误唯一根因的证明。临时表遮蔽时不报告持久表列证据；普通权限错误不触发这条降级；不改变 compare 的执行边界。

无库回归 1662 项通过；WorkloadReleaseIT 新增独立管理员 EXPLAIN 对照及真实只读账号打包 workload JSON/退出码用例。该双版本用例本轮仅编译，未启动 Colima，不登记为真库通过。

### GRP.001 / CLA.005：固定列通过投影别名被引用

在同一查询块中，GROUP BY / ORDER BY 若确定引用唯一的直接列别名，现在可以复用已绑定投影节点和 WHERE 常值证明。保留原有优先级：GROUP BY 先找输入列，ORDER BY 先找输出别名。报告列出键引用、约束谓词和投影来源三个 span；不把别名本身当成物理索引列。重复输出名、通配符可能引入同名输出、计算表达式、元数据不明均不走这条推断。不删除 GROUP BY 或生成改写。

无库回归 1663 项通过。双版本 VerifyReleaseIT 加入真实 YEAR 列和重复记录的对照：GROUP BY 应返回一行而 ORDER BY 仍返回两行。本轮仅编译，没有运行 MySQL；这条改进不代表固定版在线分派已等价。

### delimiter：自定义客户端分隔符可由 workload 直接输出

离线示例：`workload --digest input.json --soar-rewrite standard,delimiter --client-delimiter '$$' --include-sql --private-report private.json --format json`。分隔符是最后的客户端格式步骤，不是服务端 SQL；analyze / compare 不接受该参数。继续使用 SDK 的受限标点和标记冲突检查，不开放任意文本作为后缀。纯格式规则也能处理 JSqlParser 接受的单条 SHOW 等非调优语句；不把它们纳入在线执行白名单。公共报告仍脱敏，完整结果只在新建的私有报告中。

[固定版与打包 JAR 的逐字对照](client-delimiter-controls.json)覆盖 $$、//、|| 三种终止符；[复现脚本](check_client_delimiter.py)。无库 Maven 1665 个测试通过。本功能不需要 MySQL，不表示 SQL 性能发生变化。

### 无候选时：公开文本与 JSON 均解释当前改写步骤

workload 不再按“只含中文”等字符特征判断异常消息是否可公开。对固定原因使用精确常量，对未知原因使用规则专属的公开说明，不拼入 SDK 或驱动的原始异常；私有报告保留排查细节。缺元数据、语句不适用、上游空操作、未确认语义变化分别说明。实际打包 CLI 验证带 WHERE 的 DELETE 不生成 TRUNCATE，两个公开格式都写明“仅接受无条件单表 DELETE”，未泄露样本字面量。全量无库 Maven 1666 项通过。此项改动不扩大执行边界。

### 90 条改写回放：八条 CREATE 的 CLI 空输出和直接回调分别验收

使用当前打包 JAR 重新回放固定版全部 90 个夹具。普通 rewrite CLI 在 innodb / autoincrement / intwidth 的 8 个 CREATE 输入上退出 0 但没有输出，不将此现象当作“不支持”或“无修改”。[直接调用固定版回调](direct/create_rewrite.go)的全部 8 个结果逐字等于上游 Go 的期望。按这些夹具的封闭语法单独核对表名、列名、类型、显示宽度、NOT NULL、列自增、引擎和表自增起点；6 项本地有候选、2 项无须更改，最终定义字段均相同。再次执行上游回调不改变这些字段。不作为任意 DDL 或真实服务器接受该定义的证明。

[逐项证据](direct/create-rewrite-controls.json)；[复核脚本](check_create_dispatch.py) 接收固定归档、用相同 GOPATH/vendor 编译的直接回调探针和 rewrite-cli-offline.json。其他 11 个差异的历史双版本分类也已重新核对，没有把 4 个不等价改写记成优化成功。

### Ordered rewrite: fixed parser rejection vs. partial callback output

In the public 18-statement TestMergeAlterTables batch (line 633), the fixed rewrite
CLI exits 1 at statement 9. Calling ast.MergeAlterTables directly instead returns
five target groups matching its Go golden, **not** a rewrite of the complete
batch: singleton callback controls show no output for statement 9 (column rename)
or 12–14 (table renames). See direct/merge-rewrite-controls.json; reproduce with
direct/merge_alter.go built in the pinned vendor GOPATH (darwin/amd64,
CGO_ENABLED=0), then run check_merge_dispatch.py ARCHIVE PROBE. No DDL executed.
The workload CLI locates the first locally unsupported input (now statement 18,
`drop index idx_b(b)`, exit 2; before terminal table rename support it stopped at 12). It does not print the rejected SQL or emit a partial
candidate. These are distinct dispatch outcomes, not full batch rewrite parity.

For a single target, ordered workload merge with explicit mergealter consent
also supports a terminal ALTER TABLE rename in all three MySQL spellings.
The preview retains the original spelling; its parser-only normalization is not
executed. Changed scope, case-only renames or a rename before later operations
do not produce a candidate. See OrderedDdlTest and MergeAlterTest.

Explicit independent-target grouping is available from workload as well as the
SDK. The default still preserves batch order; --independent-ddl-targets
requires offline mergealter consent and cannot activate scratch execution.
check_ordered_alter.py compares both packaged CLIs: distinct tables with one
operation each and interleaved two-operation groups retain every clause in
per-target order; T/t is refused locally rather than adopting the fixed
callback’s unconditional case folding. See ordered-alter-controls.json.
These controls prove offline preview behavior, not MySQL schema equivalence.

Ordered name history and the query checkpoint now recognize the same three
single-table ALTER rename forms. On an unambiguous move, the old name no longer
supplies keys and the new name retains its declared indexes. Case-only renames
do not establish table identity. OrderedDdlTest covers both names and an index
collision after the move. These are conditional projections, not server errors.

SoarParityIT now includes a two-stage check in its existing disposable 8.0.20
and 8.0.44 fixtures: interleaved ALTERs vs. the workload CLI’s private per-table
candidates, then original vs. merged terminal rename. It compares literal
SHOW CREATE TABLE results and all seeded rows after each stage and checks that
the old table is absent after the rename. Both candidate shapes have been
replayed through the packaged offline CLI; the new live assertions are pending.

Standalone single-pair RENAME TABLE is now admitted by ordered review.
check_ordered_alter.py also records a fixed CLI case that drops the rename
entirely. With explicit merge consent the local preview retains it as a
terminal ALTER clause. Multi-pair input is rejected as a whole; mixed schema,
case-only or nonterminal moves are not offered as a single-table candidate.
The 8.0.20/8.0.44 disposable integration fixture now includes the standalone
form as a third stage; live proof remains pending.

OR-to-IN now tests the AST shape before reading the column dictionary. In the
seven pinned TestRewriteOr2In cases, five offline workload steps still require
ownership/type proof; the inequality and IS NULL controls instead report a
missing applicable predicate. No SQL is generated without proof. Eligible
regions retain their original nodes and spans for the dictionary-backed step.
The borrowed-connection control rejects structurally impossible input, including
a UNION, without calling any JDBC method.

Countstar now prepares its structural proof before asking for column metadata,
including for offline rule sequences. The two pinned countstar fixtures produce
AGGREGATE_GROUP_ORDINAL and UNRESOLVED_COUNT_QUALIFIER in the offline workload
step, matching the existing analyze admission reasons rather than suggesting a
database connection would make the input valid. A plain COUNT(*) is already
in the desired form. Null-extended columns are not eligible even when the
underlying column is NOT NULL. A potentially valid COUNT(column) still needs
metadata. check_predicate_preflight.py checks these two original fixtures and
all seven fixed or2in fixtures against the packaged offline workload; see
predicate-preflight-controls.json. No results or performance were measured.

Fixed distinctstar can now be requested independently as an unproven offline
semantics-change preview. It only edits the AST-located top-level star
projection, not literals or arbitrary SQL text. Normal metadata-backed proof is
unchanged. check_distinct_preview.py checks the default and explicit workload
outputs against the fixed CLI on all six upstream fixtures: two previews match
lexically, three fixed identity outputs correspond to no local candidate, and
COUNT(DISTINCT *) has fixed CLI exit 1 and no local candidate. See
distinct-preview-controls.json. This is not a claim of row equivalence.

Grouped HAVING now also supports an explicitly unverified offline preview of a
single-table predicate over direct grouping keys. It shares HAVING token/AST
validation and clause splicing with the metadata-backed rewrite. No aggregate
or aggregate alias is moved. Original WHERE and moved OR expressions keep their
precedence. Normal mode retains all metadata/collation requirements.
check_having_preview.py compares all three pinned Go inputs against the fixed
binary: its HAVING output equals its golden, and its standard rendering of each
local candidate equals that output. See having-preview-controls.json. These are
structural comparisons, not live result or latency evidence.

An explicit offline or2in compatibility preview now keeps parentheses as
separate rewrite regions. It shares AST term parsing and source binding with
the proven rule, groups same-spelling columns and deduplicates original literal
spellings. Ordinary or2in still needs metadata and remains the only route for
online comparison. check_having_preview.py --rule or2in replays all seven Go
cases: five private candidates and two unchanged inputs have the same fixed
standard rendering as the fixed or2in CLI and its golden. See
or-preview-controls.json. No live execution or timing is implied.

COL.007 can now project grouped ADD [COLUMN] (definition, ...) alongside
other supported ALTER clauses. Each member is checked against its AST column
name before reading the persistent definition. DECIMAL precision/scale commas
do not split the list, and incompatible scales, repeated names and unadmitted
members reject the whole projection. AlterLobReviewTest verifies only SHOW
CREATE TABLE is issued. direct/lob-counter.jsonl includes fixed Go callback
controls on the resulting definitions (3 vs. 2 large columns with threshold 2);
this is not evidence that the fixed CLI emitted COL.007 on offline ALTER.
VerifyReleaseIT includes an independent server-applied grouped ALTER on a
disposable control table; this new live check has not been run.

I15/I16/I19: same-table workload ADD previews now allocate names against one
case-insensitive set of installed and pending names. A single-column (a_b)
and a composite (a,b) no longer suppress each other's output; if idx_a_b is
installed, they become idx_a_b_2 and idx_a_b_3. Identical ordered column/prefix
definitions are emitted once. No slot is reserved or index installed. One SHOW
CREATE identity check and one SHOW INDEX read per table; invalid groups or
temporary shadows do not produce combined DDL. 64-character truncation, suffix
collisions and complete catalog reads are covered by unit tests. The separate
85-input offline workload/SDK replay remains byte-identical. SoarParityIT
includes applying the generated group on a disposable control in each version;
live runs of this new case remain pending.

I01/I02/I15: offline workload hints now honor the per-invocation index-prefix
for both SELECT and mutation read sides, as the fixed buildIndexWithNoEnv does
when a source table is known. Names are explicitly not checked against a
catalog. A reserved/unrepresentable preferred name leaves the underlying
unnamed hint intact. A zero key-part budget suppresses the offline suggestions,
not the diagnosis or ranking. replay_index_advice.py now checks the rendered
DDL for default and custom prefixes across all 85 pinned inputs, while verifying
column locations, unchanged target sets, and zero execution. These assertions
do not prove cardinality or name availability.

### Fixed no-environment index advisor probe

`direct/index_noenv.go` calls the pinned Go advisor itself (not archived
golden text). It uses an empty default schema, disconnected connectors and no
subqueries; only AST construction uses the constructor's required enabled
flag. Both DSNs are disabled for advice. The 34 observed outputs for 17 SQL statements and two index prefixes are in
`direct/index-noenv.jsonl`. Run `python3 benchmarks/business-sql/parity/direct/replay_index_noenv.py target/mysql-plan-advisor-0.1-SNAPSHOT.jar` with the project's Java (or pass `--java`). This compares the packaged workload's full DDL strings without folding identifier case, reason codes and non-execution status. Fourteen SQLs match under both prefixes, including filtered sorting, grouping, first range, prefix LIKE, IN, UPDATE and no-hint controls. For three unqualified statements (SELECT equality, UPDATE equality, GROUP BY), the workload emits an extra unverified hint; the pinned harness with an empty default schema emits none. These six prefix/case combinations are explicit local extensions, not parity passes. This is neither a live metadata check nor a blanket statement about other SOAR configurations.

DMLORDERBY: with explicit order-independence consent, the SDK and workload
now also remove a pure column order from the direct WHERE [NOT] EXISTS
query of a single-table UPDATE/DELETE. Independent outer order edits carry
separate original-source spans. The inner block must be unpaginated and
unlocked; expressions with parameters or function calls are not removed.
Deeper orders, including a nested LIMIT, are retained. Two generated workload
previews and one LIMIT no-change control compared equal after fixed Go standard
rendering to the pinned dmlorderby output. DmlOrderRewriteTest checks the exact
SQL/evidence and negative cases. This is not a write-execution test; other
subquery placements are not claimed.

DMLORDERBY membership extension: WHERE boolean AND/OR/NOT and parentheses
may contain sibling [NOT] IN and [NOT] EXISTS predicates. Inspect their
immediate plain SELECTs independently, without descending into their own
queries, scalar expressions or deeper blocks. An ineligible order stays intact
even if a sibling changes. The reparse checks the order lists per block.
check_dml_membership.py compares the packaged private preview with the
pinned binary on mixed siblings, NOT IN, and an unchanged paginated EXISTS.
DmlOrderRewriteTest checks exact spans and preservation of a scalar subquery
and an order expression that calls a function. Offline evidence only.

RMPARENTHESIS: an offline-only rendering mode now admits HAVING comparisons
and removes redundant predicate parentheses on individual SELECT/UNION branches.
It preserves aggregate arguments, binding position and required boolean grouping;
it does not push HAVING into WHERE. Existing shared JDBC/rewrite guards do not
inherit the HAVING admission. A fixed-binary/packaged-workload comparison on
WHERE plus grouped HAVING, a two-branch UNION, and a required-parentheses
negative produced two matching candidates and one matching unchanged input.
PredicateParenthesesTest checks spans, precedence, placeholders and guard isolation.

RMPARENTHESIS also visits predicates of admitted derived tables, scalar
subqueries and EXISTS subqueries, and ON predicates inside parenthesized
joined sources. Original source spans are reported in lexical order. The
subquery, source group and function argument delimiters themselves are never
removal targets. No JDBC guard was broadened. check_nested_parentheses.py
compares four generated workload previews and one precedence-preserving
no-change control with the fixed binary (includes the earlier HAVING controls).

SUB2JOIN now checks its actual AST and candidate shape before reporting missing
metadata. An absent conjunctive membership, multiple memberships, or an EXISTS
without a qualified equijoin key yields a public structural reason instead of
asking for a database that could not resolve the problem. Valid shapes still
require session-specific definitions, domain checks and duplicate/NULL handling.
Outer SELECT DISTINCT survives positive and negative membership rewrites; ORDER
BY must name an output column (including a resolved alias) or use the wildcard
projection. Non-projected order keys are rejected before reading definitions.
SubqueryJoinTest and WorkloadRewriteTest exercise the offline/captured-JDBC
boundaries. VerifyReleaseIT adds a duplicate-producing outer projection where
DISTINCT should reduce three rows to one; this new live control is pending.

SUB2JOIN / DISTINCTSTAR: canonical SHOW CREATE definitions now recognize
BINARY(n) and VARBINARY(n), n=1..255, as separate byte domains keyed by
kind and declared length. No implicit conversion between widths, binary
and nonbinary strings, or floating point is accepted. Nonunique membership
still groups the inner values; nullable keys do not prove DISTINCT redundant.
Tests cover both domains, mixed types, nullability and the width boundary.
VerifyReleaseIT includes byte keys differing by case, trailing zero and space,
plus duplicates and NULL, for positive and negative membership. The new
server control still needs both MySQL versions; no speedup is inferred.

### What fixed sub2join actually returns with columns present

`direct/subquery_join.go` calls RewriteSubQuery2Join in the pinned Go tree
with an in-memory column catalog; no database is opened. For the three exact
TestRewriteSubQuery2Join queries, `direct/subquery-join.jsonl` records:
IN becomes a comma join (can multiply rows); NOT IN becomes a comparison to
an out-of-scope t2.id; NOT EXISTS remains a NOT EXISTS. These are different
from the empty NewSQL assertions in the upstream test with its DSN disabled.
Run `python3 benchmarks/business-sql/parity/direct/check_subquery_join.py`
for four SQLite integer-bag controls. They reproduce the duplicate and binding
issues, not MySQL plan/latency evidence. SubqueryJoinTest checks the three local
outputs (grouped inner keys, nullable match marker, anti-join respectively).
VerifyReleaseIT checks both local and fixed outputs against the original
on duplicate and NULL data; this new two-version gate has not run. Fixed-string
identity is intentionally not the release criterion for these cases.

COUNTSTAR: a top-level conjunct of the form column IS NOT NULL proves non-nullness
after WHERE filtering, even on the null-extended side of an outer join. Bind the
filter to the same table instance and column in the same SELECT branch. Do not
use an ON condition, an OR alternative, another alias, or a sibling UNION branch
as proof. Emit the filter's original source span alongside the count argument.
Persistent-table identity, column existence and output-label checks still apply.
CountStarTest covers positive, negative, scope and temporary-shadow cases.
VerifyReleaseIT has populated and empty post-join controls (5 vs. 0) on both
configured server versions; the added controls have not yet run on MySQL.

SUB2JOIN is now reachable through the isolated workload analyze metadata-only
fallback, including DISTINCT membership outside ordinary EXPLAIN admission.
The structural preparation used by the SDK retains the original evidence and
validated table/column bindings. This fallback admits only unqualified local
table identifiers in both blocks, requires a single selected rule and attested
sample, and does not apply to compare. The captured JDBC sequence includes
identity, grants, session protection and SHOW CREATE only; it reads a self-join
definition once. WorkloadOnlineCliTest covers a generated candidate, temp
shadow, missing attestation, qualified inner/outer table, parameter, multiple
statements and locking/read-mode boundaries. No MySQL run implied.

STAR2COLUMNS: workload analyze can prepare local wildcard expansion for all
admitted SELECT/UNION arms before opening the metadata-only connection. It
checks every physical source (including a join not projected) for a persistent
table before using the existing zero-row projection reader. No sample, candidate
or EXPLAIN is submitted, and compare admission is unchanged. Tests include a
cross-schema final arm, bad alias, self-join metadata reuse, temporary shadow
and exact JDBC trace. Offline explicit-column projections report that there is
no wildcard instead of asking for metadata. This does not attest live timings.

INSERTCOLUMNS: explicit isolated analyze can now name local INSERT/REPLACE
target columns without executing the write or the read source. The prepared
target and all SELECT/UNION operands are parsed and checked for local physical
names before opening a connection. The build confirms the target identity,
resolves source widths (including wildcard projections) and checks visible
target width. Repeated tables share the request-local metadata cache. Mismatch
does not invoke prefix repair. CLI captured-JDBC controls include multirow
VALUES, a self-source wildcard, foreign target/arm, parameters, trailing write
clauses, temporary target and compare refusal. No new live gate claimed.

### Packaged metadata-route release gate (pending for the current build)

MetadataRewriteParityIT now includes five extra independently attested classes
(904–908): DISTINCT membership, self-join wildcard expansion, nullable COUNT
filtered by IS NOT NULL, multi-row INSERT, and REPLACE with a wildcard SELECT
source. Require zero exit, public/private matching locations and verification,
and REWRITE_METADATA_ONLY. Compare labels, JDBC types and row bags for the three
read controls independently of the CLI. Compare exact candidate text for the
two write previews; never submit the writes. The historic 12 original cases
and three contrast controls keep their own denominators.

After running MetadataRewriteParityIT on both versions, stage each fresh report
as VERSION-metadata-rewrites.json in a separate evidence directory. Run
`python3 benchmarks/business-sql/parity/check_metadata_rewrites.py ARCHIVE --evidence DIR --require-local-routes-for-jar JAR`
to check version, packaged artifact identity, presence of all routes, original
source fragments and typed outcomes. Without the JAR flag the command verifies
historical baseline controls only. Historical evidence does not pass the new
gate. The verifier's negative tests use synthetic reports, not server results.

I01/I02/I03: the shared index-only AST now treats MySQL <=> as equality, not
as a vector operator. Literal on either side, bound peers, offline placeholders,
and NULL are distinguished. The metadata path treats <=> NULL like IS NULL,
without suggesting a lookup on a NOT NULL column. A numeric comparison on a
text key is not treated as an indexed text lookup. No execution guard was
widened. Three new qualified upstream Go controls (two SELECT, one UPDATE)
match packaged workload DDL in both prefix configurations, in addition to the
original corpus. This is target/DDL evidence, not an observed optimizer choice.

I03/I04: packaged analyze with explicit index advice now falls back to the
metadata-only SELECT index grammar when ordinary EXPLAIN admission declines
a local sample. All table names from all branches are checked before opening
the target connection. No compare fallback, sample submission, EXPLAIN or
index installation. Existing bounded sampling, if explicitly enabled, uses
the SELECT path (not mutation parsing). The public report separates
INDEX_METADATA_ONLY from a measured plan and reports PARTIAL_METADATA on
missing definitions. WorkloadOnlineCliTest verifies capture/rejection;
SoarParityIT adds the packaged null-safe predicate and sampling control on
both server versions. The latter control has not yet run on MySQL.

Combined workload requests no longer discard a separately admitted index
review when a metadata-only rewrite handles the sample. The same attested
example is preflighted against both grammars before opening the existing
read-only target. A local UNION star expansion and INSERT ... SELECT naming
can now report both rewrite and catalog index suggestions, without explaining
the input or applying either suggestion. An index grammar refusal is explicit
in catalogIndexAdvice; the independently valid rewrite survives. The combined
verification code is INDEX_AND_REWRITE_METADATA_ONLY, not measured equivalence.
WorkloadOnlineCliTest checks both reports, captures the JDBC statements and
rejects unbound input before connection. No new MySQL measurements claimed.

Reverse partial success: for an attested SELECT outside ordinary EXPLAIN
admission, an inapplicable or unprepared rewrite no longer suppresses an
independently admitted catalog index review. The report keeps INDEX_METADATA_ONLY
for verification and reports each rewrite reason separately. A rewrite without
its own prepared metadata route runs offline only: it never receives the
connection opened for the index review. Tests include explicit-column UNION
arms, a metadata-dependent COUNT in a rewrite sequence, and rejection of
parameters, locks and foreign schemas before opening a connection.

### Boolean truth predicates: offline index-advice parity

For `a IS [NOT] TRUE/FALSE`, the pinned disconnected IndexAdvise callback
suggests a single-column index in all eight qualified-table/prefix cases.
Four more conjunctions under both prefixes confirm that truth tests produce
separate single-column hints without consuming the first range slot. The
packaged workload matches those previews: 44 fixed matches and six previously
recorded local extensions across the 50-record replay. Evidence
identifies a truth test, not equality to 0 or 1. With dictionary metadata,
only numeric or BIT columns are considered; the predicate never proves a
fixed ORDER BY prefix. Neither index creation nor improved runtime was tested.

### Negated predicates: disconnected index callback

The pinned callback suggests an index for NOT LIKE 'foo%' and even '_foo',
but not '%foo'. The offline report labels these as unverified NOT LIKE
heuristics rather than evidence for a usable range; metadata-backed advice
does not infer a range from them. NOT BETWEEN 1 AND 4 and NOT IN (1,2)
are positive and negative controls respectively. The new ten outputs match
under both prefixes (54 fixed matches, six local extensions in total).

For LIKE '_foo', LIKE '_', LIKE '' and NOT LIKE '', the disconnected callback
emits a hint; for LIKE '%' it emits none. Workload reproduces all ten records
across both prefixes (64 fixed matches plus six previously recorded extensions).
Positive LIKE suggestions without a fixed literal prefix are explicitly tagged
as heuristic; the metadata-backed range policy is unchanged.

For rmparenthesis with DISTINCT operands of UNION ALL, the pinned CLI removed
both WHERE predicate groups while retaining both DISTINCT modifiers and UNION
ALL. The packaged workload private report reproduced this candidate (original
case/spacing preserved). The ordinary online SELECT and locking-clause guards
were not extended; this is an offline formatting comparison, not a timing test.

Derived UNION sources now receive the same offline predicate-group review
without removing the derived-table delimiters or changing the alias. Replay
both DISTINCT/UNION fixtures with `direct/replay_parens.py SOAR JAVA JAR`;
the script checks exact pinned CLI text and exact source-preserving workload
candidates independently. Locked inner branches and INTERSECT remain rejected.

The same traversal now handles UNION inside an explicitly aliased scalar
projection and inside EXISTS. All four fixed/workload replay pairs pass.
Predicate edits leave subquery delimiters and UNION vs UNION ALL untouched;
scalar cardinality is not asserted and no subquery was executed.

The formatting traversal also covers IN, NOT IN and NOT EXISTS over UNION
subqueries. Scalar memberships require a known one-column RHS; a wildcard or
multiple output columns cannot establish it. Correlated names and negation
remain verbatim. Seven fixed/workload pairs pass; this does not authorize
executing or converting these predicates to joins.

Result gate for the UNION/subquery cases: direct/replay_parens.py also checks
the packaged candidates and originals against seven explicit row/label oracles
using SQLite in memory (NULL, duplicates, empty inner set and correlation).
VerifyReleaseIT uses the same fixture in each existing MySQL release container,
plus preservation of MySQL error 1242 for a multirow scalar subquery. Those two
live runs remain pending; the SQLite checks cannot establish MySQL behavior.

Java static-rule parity resumed: ARG.001/002 in SELECT review use the existing
LIKE AST and the pinned callbacks' literal-endpoint checks in fixed policy only.
An internal wildcard can trigger ARG.002; this does not authorize replacing
LIKE with equality. check_like.py checks codes, levels and original predicate
spans in 14 pinned-vs-packaged controls, without enabling the Go adapter.
The complete 349-case offline replay again matched code sets and levels.

ARG.001/002 now use the same original expression-tree walk for SELECT and
write-side expressions in fixed policy, rather than relying on SELECT visitor
coverage. Seven additional fixed executable controls cover UPDATE assignments,
DELETE filters, INSERT/REPLACE SELECT, ORDER BY and negative cases. Evidence
uses the full LikeExpression span, not the parser production starting at LIKE.
No write or query is executed to generate these findings.

ARG.011 fixed policy now checks comparison AST nodes in the shared expression
walk and records a single full predicate, including assignments, WHERE, ORDER
BY and INSERT SELECT. check_not.py compares 26 packaged Java cases with the
pinned CLI: NOT IN/LIKE/RLIKE/REGEXP vs NOT BETWEEN, NOT EXISTS, IS NOT NULL
and general boolean negation. It never rewrites a negative condition.

ARG.007 in fixed workload policy follows the pinned SELECT word check rather
than claiming a regex was evaluated. check_pattern_words.py covers literals,
quoted identifiers, comment stripping, UTF-16 offsets after emoji, RLIKE vs
REGEXP, top-level vs nested UNION and a non-SELECT. Native AST advice remains
independent. The 13 cross-executable controls and full 349-case code/level
replay passed without any database connection.

Fixed-policy ARG.009 now locates the raw quote token rather than treating its
spelling as a decoded SQL value. The packaged workload matches 13 independent
fixed CLI controls on doubled quotes, ASCII vs full-width spaces, variables,
introducers and comments. The 349-case code/level replay remains green; two
duplicate ARG.009 findings no longer appear in the active report.

ARG.010 fixed-policy evidence now locates the explicit INDEX hint list in
supported table sources and UPDATE targets. It no longer treats SQL_NO_CACHE,
STRAIGHT_JOIN or FORCE KEY as fixed callback hits; native policy is unchanged.
A narrow token/parse fallback covers DELETE t FROM t USE INDEX(ix) without
executing or rewriting it. check_index_hints.py verifies 12 fixed/workload
pairs, including top-level UNION and negative grammar controls.

ARG.012 fixed policy counts INSERT/REPLACE SET as one input row even with
multiple assignments. VALUES tuples are counted, not columns; SELECT sources
do not get a guessed row count. The workload emits the actual input count and
unit with a target-table source location. check_batch_rows.py verifies 24
fixed-vs-Java cases at limits zero, one and two with both databases disabled.

For fixed-policy SUB.002 the last operator of the top-level union chain must
be bare UNION. Evidence locates that separator rather than the entire set;
nested and explicitly DISTINCT operators are not callback positives. SUB.003
requires top-level SELECT DISTINCT and multiple comma-separated FROM items,
not simply two tables in an explicit join. Native diagnosis and rewrite
permissions are unchanged. check_set_scope.py passed all 14 pinned-vs-Java
controls; the default 349-case code/level corpus still matches.

SEC.002 fixed policy checks eligible CREATE/ADD/MODIFY/CHANGE column
definitions and matches password/pwd anywhere in the parsed DDL tokens, not
just in that column name. Evidence is the keyword span, not its containing
identifier or string value. LONGTEXT/LONGBLOB alone do not qualify. The
native same-column advisory remains separate. check_password_text.py passed
13 dual-executable offline controls, including Unicode offsets and SQL comments.

Fixed-policy KWR.001 compares the upstream scanner token value (keyword,
case-sensitive quoted identifier or decoded string), independent of statement
type. Exact source spans distinguish a literal from a SELECT modifier. Native
modifier review remains unchanged. check_pattern_words.py includes 13 packaged
workload/fixed CLI controls; the full 349-case code/level corpus still passes.

Fixed-policy JOI.001 classifies comma-separated FROM operands within each
SELECT block, including read-side SELECTs inside writes. Two explicit join
groups separated by a comma do not trigger it. Native review is unchanged.
check_mixed_join.py compares 12 SQL cases with the pinned offline binary,
including parentheses, derived tables, nested SELECTs, UNION and DML.

Fixed-policy JOI.002 tracks case-sensitive unqualified source table names across
SELECT blocks and UPDATE/DELETE sources, not INSERT destinations. An omitted
FROM contributes Vitess's implicit dual; a root UNION bypasses this callback.
check_duplicate_join.py compares 14 packaged-workload cases to the pinned CLI;
the 349-fixture code/level corpus also passes. This is a name-based diagnostic,
not proof that a join can be removed.

Fixed-policy JOI.007/008 share statement-wide explicit JOIN evidence (including
joins inside read-side subqueries). JOI.008 separately checks source schema
keys: case-sensitive names, default/implicit dual and derived-table markers,
not the INSERT destination. A comma alone is not an explicit JOIN.
check_join_context.py compares 16 cases to the pinned executable, checks
source spans and verifies the suppressed JOI.007 remains available when
JOI.008 takes precedence. Native review retains its block-local advice.

JOI.005 fixed policy counts implicit dual alongside explicit source tables.
DIS.001 fixed policy counts case-insensitive ASCII-bounded DISTINCT words in a
top-level plain SELECT, including quoted text but not ordinary comments. Its
evidence marks the first word above the limit, not a claimed dedup operation.
check_count_boundaries.py compares 23 packaged-workload cases at the default
threshold and with zero/one overrides against the fixed executable.

DIS.002 fixed policy inspects function nodes across queries and writes.
The upstream prefix/printed-comma test does not require DISTINCT or multiple
aggregate arguments. Commas in nested calls and quoted values can trigger it;
CAST, substring FROM and LIMIT/OFFSET have comma-producing Vitess print forms.
Native advice still requires COUNT(DISTINCT ...) with multiple arguments.
check_count_comma.py compares 25 cases, levels and evidence ranges; five JUnit
cases guard the distinction between fixed-policy and native review.

Fixed WHERE/HAVING callbacks now inspect read-side SELECTs of DML, once per
rule per statement. An unfiltered UPDATE/DELETE root takes precedence over a
nested missing WHERE, but does not suppress an independent HAVING. A bare
dual source is exempt; an alias, schema qualifier or index hint changes the
fixed callback's FROM spelling. CREATE VIEW/TABLE query bodies do not become
Vitess SELECT roots for these callbacks. check_filter_scope.py compares 20
cases, levels, multiplicity and evidence against the pinned executable; 349
corpus code sets and levels remain unchanged.

RES.005 fixed policy uses the existing UPDATE parse-tree tokens to inspect only
the assignment list. Nested conditions, BETWEEN, && and literal/identifier
text that formats with lowercase " and " can trigger the callback; JOIN ON,
outer WHERE, ORDER BY and comments are not assignment evidence. Native review
keeps its root boolean expression heuristic. check_set_and.py compares
18 packaged CLI cases, including the located token, with the pinned executable.

Fixed RES.006/007 inspect expression nodes across SELECT lists, joins,
filters and DML, emitting at most one finding per callback per statement.
Only a plain SELECT root can trigger the bare-WHERE literal shortcut.
Comparison uses literal payloads (including numbered bind markers), not SQL
coercion. BETWEEN follows the pinned signed Atoi convention (invalid or
nonliteral bound contributes zero, overflow saturates). These diagnostics do
not participate in predicate rewrite proofs. check_literal_scope.py compares
29 offline cases with the pinned executable.

Fixed CLA.002 matches a direct order term with the case-sensitive Vitess
function name rand (qualified and seeded calls included). CLA.003 uses a
successful signed decimal conversion of the offset, strictly above 1000.
Both callbacks follow read-side query blocks, not global UNION ordering or
pagination. The workload fallback for a two-argument write LIMIT validates
the write prefix with a single row count solely to locate the original
offset, never to execute SQL or attest MySQL syntax validity.
check_random_offset.py compares 27 cases, levels and located expressions.

Fixed CLA.004/005 inspect direct SQLVal keys, including positional/named
parameters, once per rule per statement. Parenthesized expressions/tuples,
NULL, booleans and compound keys do not become direct literals. Uses the
shared fixed literal classifier for read-side GROUP BY and existing ORDER BY
scopes; native and metadata-backed advice are not replaced. The 27
check_literal_keys.py controls compare final codes/levels/occurrences and
verify evidence points to the literal itself, not trailing token whitespace.

Fixed CLA.008 and RES.002 share the query-block ORDER BY presence check for
GROUP BY and LIMIT, respectively. They visit read-side SELECTs inside DML,
report once per rule, and do not borrow an outer ORDER BY or treat a global
UNION LIMIT as its final branch's limit. ORDER BY NULL counts as an explicit
clause, not proof of deterministic output. check_missing_order.py exercises
19 fixed binary vs packaged workload controls, including DDL exclusions,
local vs global clauses, and statement-local deduplication.

Fixed CLA.006 compares direct GROUP/ORDER column qualifier spellings across
the statement (the unqualified name is its own category; schema names do
not distinguish identical table qualifiers). CLA.007 likewise notices two
sort directions across separate order lists. Both expose the two source
expressions; neither establishes a physical table identity or a missing
index. Native block-local advice remains independent. check_order_qualifiers.py
compares 27 cases with the pinned CLI and checks both evidence spans.

Fixed KEY.008 compares printed fragment suffixes within one ORDER BY, unlike
the statement-wide CLA.007 direction check. Includes default directions,
NULL/rand direction omission, nested function commas, CAST formatting and
quoted values; this evidence is not a physical index recommendation. The 28
check_index_sort_spelling.py cases compare the pinned binary to the packaged
Java workload and check locations for single- and two-expression triggers.
This is not a general-purpose Vitess expression serializer.

FUN.004 fixed policy compares the actual function node's unquoted final name
with lowercase sysdate. A qualified routine is not proof of a built-in call;
evidence points to one call, not a recommendation to replace it with NOW().
Includes parsed SET assignment expressions and excludes global UNION ordering,
tested window syntax, and DDL query bodies. check_sysdate.py compares 23
packaged workload cases against the pinned offline binary.

LCK.001/002 now distinguish a direct SELECT input from a UNION or scalar
subquery inside VALUES and locate the duplicate-key clause. REPLACE can
yield both a Vitess callback and a TiDB parser rejection in the pinned
binary: these are independent observations, not server errors or observed
locks. check_write_source.py compared 23 controls and the packaged CLI.

[当前构建离线余额表](acceptance-balance.json)按 188 个功能键列出本轮两套回放的证据及逐项发布标准。106 个诊断编号在默认样本获得同码同级阳性；18 个有效改写注册名有单规则输入（不保证结果匹配）；5 项上游禁用或空操作。其余 59 项没有这两套回放的直接单项证据，不等于未实现，也不否定专项及历史真库证据。用同一 JAR 先生成 oracle.py --rule-policy 和 oracle_rewrites.py 的 JSON，再运行 acceptance_balance.py DIAG_JSON REWRITE_JSON JAR OUTPUT；不接受混用 JAR 或更换样本分母。本表不是发布签核。

2026-12-12：同一构建补入 34 个阈值、7 个忽略策略和 10 个单规则改写对照。
重新生成 acceptance-balance.json 时在原命令末尾加 `--controls balance-controls`。
inventoryCounts 保留原两套回放的分母；supplementedCounts 另计专项证据，不用反例冒充阳性。
新增直接证据涉及 10 个诊断编号和 2 个有效改写注册名。尚未被这五套离线报告直接
覆盖的是 47 项（7 个诊断、21 个索引行为、19 个分派行为），并非剩余缺陷数。

I21 另附当前 JAR 的双版本历史观测回放。原始固定 CLI 输出必须精确指向 fixture.probe_t(state)，并与建表、加索引、删索引这三个检查点的标志一致。当前 workload 在两个版本各返回“建议、已覆盖、再次建议”，均为 executed=false。余额表命令再加 `--projections balance-controls`：这只给 I21 增加一类证据，未被这些报告直接覆盖的项目由 47 变为 46；不改变当前版本尚未跑完整真库发布门禁的结论。

I20：verify_name_history.py 在无 DSN 模式中重放历史 IT 的两个合成 DDL 序列，校验
同名不同列、同列不同名、删除后复用、改名和大小写冲突的结果与错误位置。两版历史
build-errors 与 index-names 报告分别记录实际 1061 和条件诊断，两者不混算。余额表
命令另加 `--name-history balance-controls/name-history.json`，只为 I20 增加离线重放
证据，未被本组报告直接覆盖的项从 46 变为 45。不代表本构建连接了数据库。

### 直接回调与默认分派：LIT.004、TBL.008

- `direct/client_delimiter.go`、`direct/table_collate.go` 调用固定版 Go 回调生成同目录 JSONL；Java 测试只读取这些期望值，无 Go 或数据库运行依赖。
- `ClientDelimiterTest` 对照 14 条原始文本（包括自定义分隔符、垂直制表符及 SHOW DATABASES 前缀）；`DdlOptionParityTest` 对照 10 个数据库、表和列选项。引号内排序规则名称仍需完整匹配；证据定位原始 SQL 的名称，不含引号。
- 回调可命中不代表固定版默认 CLI 也应输出该编号。此处不更改默认分派，不以直接回调替代 workload 默认分派验收。

### 无默认库时的离线索引目标

在 workload 同时开启 `--soar-index-advice --soar-rule-policy` 时，离线索引阶段使用空默认库的固定回调语义，不从不带库名的单表自动补全未限定列。未开启固定策略时保留原生单表推断。若原始列通过表别名限定，但无库名，上游有时生成针对别名的 ALTER；本工具在 validation 说明差异，只预览针对来源表的 DDL，绝不执行。此选项不更改在线目录核验。

固定版 IndexAdvise 无连接回放覆盖 41 条 SQL × 2 个前缀：固定策略下 80 条与上游相符，2 条为上述别名目标差异；原生模式另有 8 条来自单表列推断。不将差异计作完全兼容。

### GRP.001：空安全等值与仅元数据审核

固定回调 `direct/group_const.go` 对 10 个查询调用 IndexAdvise 和 RuleGroupByConst，结果保存在 `direct/group-const.jsonl`。包括普通等值、单值/多值 IN、范围、OR、IS NULL、空安全等值和自连接另一侧。Java 侧用已知列定义核对分组键与谓词证据，不把直接回调视为默认 CLI 的在线分派。

workload 的仅索引元数据分支也可报告绑定成立的固定分组或排序键，例如整数列 `WHERE id <=> 314 GROUP BY id`。不为此扩展普通 EXPLAIN 或 verify 的准入语法，不删除分组，也不执行样本。

### CLA.016：固定回调的 SET 读取和实际赋值

`direct/update_key.go` 在固定源码上用预置的 PRIMARY(id) 和 UNIQUE(v) 索引目录调用完整 RuleUpdatePrimaryKey，不连接 MySQL；单列唯一索引使回调无需采样。8 条输出在 `direct/update-key.jsonl`。workload 固定策略在同样的 SHOW CREATE TABLE 测试定义上核对最终编号和位置。SET 右侧读取主键也会命中（含算术和函数参数），WHERE 单独引用不会。指标 `primary_key_read_in_set` 明确区分读取与赋值，默认原生策略仍只审 SET 左侧。不给子查询套用外层字典，也不在临时表遮蔽时复用持久表定义。此处不是双版本真库验收。

### ALT.002：有序输入的计数与合并分开

`direct/alter_targets.go` 对 13 条 DDL 采集固定版 rewrite 分支所用的受影响表键（非 CLI 最终展示的诊断），其中 DROP INDEX 和表重命名不计，CREATE INDEX 和 RENAME INDEX 计入，库表名折叠小写，但不同库仍分开。workload 的 `--ordered-ddl --soar-rule-policy` 在同一批次对照计数所依据的原始语句位置。诊断包含大小写不同的同名目标时也不扩大 mergealter 的准入；原生审核、索引历史与合并依旧使用原始大小写。没有有序输入时，不从耗时排名推断批次。

### COL.007：带列位置的 ALTER

在已支持的简单 ADD/MODIFY/CHANGE 列定义中可用 FIRST 或 AFTER 列名。通过当前会话 SHOW CREATE TABLE 验证 AFTER 锚点存在且不是自身；无需为计数重排列。无法确认时不给局部计数。workload 报告包含预计 TEXT/BLOB 列数、当前阈值和 executedDdl=false。扩充的 `direct/lob-counter.jsonl` 对照的是固定回调在结果定义上的计数，不是实际执行 ALTER。覆盖超过阈值和等于阈值两侧。

### ARG.003：空安全等值的元数据审核

MySQL 的 `<=>` 在 JSqlParser 中对应 CosineSimilarity。按比较表达式绑定两侧列，检查列定义和字面量类别；NULL 本身不是转换证据。workload 固定策略在普通 EXPLAIN 不支持、但本库比较审核能接纳的 SELECT 上可只读字典，不要求打开索引建议。若已进入仅索引元数据分支，则复用同一批定义。报告展示操作数类型/字符域和位置，不显示字面量。固定策略把字符串列与数值比较的原生编号映射为 ARG.003 并保留 nativeCode；忽略规则按固定编号工作。普通 EXPLAIN、compare 和 verify 不因此放宽。

### or2in：保留相邻过滤条件，限制 OR 合并范围

显式、仅离线的兼容预览支持在其他 WHERE 条件旁合并 OR，例如 `price BETWEEN 10 AND 20 AND (id=1 OR id=2)`。未参与合并的条件取自原 SQL，不把 BETWEEN 的 AND 当作逻辑分叉。固定回调不是按列名全局聚合：`a=1 OR b=1 OR c=1 OR a=2` 不合并。程序依照相邻 AST 节点范围生成预览；无实际替换则不返回候选。既有需要字典的原生改写路径和在线验证边界不变。

新增 16 条固定版 CLI 输出见 `direct/or-contexts.jsonl`；每行用固定二进制在空工作目录执行 `-online-dsn= -test-dsn= -report-type=rewrite -rewrite-rules=or2in -query <sql>` 可复现。除新增样例外，打包 workload 的上游 7 条原始回放由 `check_having_preview.py --rule or2in` 独立核对。

### countstar：原生证明与固定文本分开

新增显式、仅离线的 countstar 预览。按函数和列 AST 替换直接参数末端的列名，保留原限定符和源位置，不替换字符串里的 COUNT 文本；无需执行 Go 或连接数据库。11 个固定版 CLI 样例见 `direct/count-projections.jsonl`。两条 GROUP BY 1 上游样例的特殊输出仅可在显式接受非等价文本时看到；普通路径仍返回结构原因。固定版输出可能语法无效、计入 NULL 或改变投影标签，不能作为真库验证或收益证据。

### 无字典索引：排序后缀、含 NULL 的 IN 与反向 BETWEEN

固定版 IndexAdvise 按 IN 的原始元素个数区分单值和范围，包括 NULL；BETWEEN 即使上下界反向也占用第一个范围位置。两者只在显式固定策略的无字典建议中这样处理，结果标记为启发式，不表示查询能匹配行，更不代表索引有收益。普通模式和在线索引依据不变。
本轮扩大到 65 条 SQL × 两种前缀：固定策略 128 项相符，2 项仍保留来源表名而非上游别名。原生模式 106 项相符，另 8 项为单表补全、14 项为谓词语义差异、2 项为别名目标差异。参见 direct/index-noenv.jsonl 与双模式打包回放脚本。

### 无默认库的索引别名：分别核对两种输出

固定策略下，workload 的每条无库建议带有 `fixedReferenceTargets`：从同一次 AST 列绑定记录固定版显示的表拼写和按配置前缀生成的 DDL，并标为仅对照、未执行。自连接的多个别名可归到同一个来源表建议；来源表上的 `ddlPreview` 不使用别名。原生 workload 不输出这组对照。69 条 SQL × 两个前缀的固定显示 DDL 按关键字正规化后与无库 IndexAdvise 回放 138/138 相符；来源表建议在 10 项别名场景故意不同，不算字典或线上路径等价。

### 当前构建余额：区分无字典索引与数据库门禁

重新运行默认固定策略的 349 条诊断和 90 条普通改写输入，并为相同 JAR 重新生成阈值、忽略规则、单规则改写、历史投影与索引名回放。生成余额表时追加 `--noenv-index --java <java>`，它对实际 JAR 再运行两种策略和两个索引前缀，并校验原 SQL 中的列位置。新增的 DELETE、仅 SET、仅 VALUES、INSERT SELECT 与 REPLACE SELECT 对照均不提交样本 SQL；写入目的表不会被误报为查询来源表。

本轮 74 条输入 × 两个前缀，固定版参考 DDL 对照 148/148。I01/I02 有此专项证据；台账仍有 43 项未被台账收录的这些回放覆盖，而非“43 项未实现”。默认回放不含显式接受语义变化的兼容预览。余额表不是发布签核，也不把历史 MySQL 观测算作当前构建真库验收。

### 区分固定版 CLI 错误和本地改写拒绝

90 条改写回放中，`CLI_ERROR` 的退出码来自**固定版 SOAR**，不代表 Java workload 崩溃。第 598 行的 `SELECT COUNT(DISTINCT *) FROM film` 在固定版被拒绝；Java 普通和显式 distinctstar 路径均检查直接投影的 COUNT 参数 AST，返回不生成候选的具体原因，而不是建议补唯一键元数据。合法的 `COUNT(DISTINCT col)` 和字符串里的相同文本不会误报。第 633 行是独立的有序 ALTER 批次，固定版在第九条报错；不能用单语句 distinctstar 的验收抵扣它。

固定双 CLI 的 90 条输入再次离线回放：[两条固定 CLI 错误及当前 Java 结果](direct/rewrite-cli-refusals.json)。有序 18 条 DDL 的本地拒绝现在可机器读取：指定 `--format json` 时以退出码 2 返回，stderr 的 `source=ordered-ddl` 和零基 `statementIndex=17` 指向第 18 条；stdout 为空，不写私有候选文件。它与固定版 CLI 在第 9 条拒绝是两个独立观测，不能把本地解析边界报告成服务器错误。文本模式保留从 1 开始的提示。

### 访问预览的固定版拼写：七项差异已复核

对照固定版生成的读侧 SELECT，Java 通过 Join AST 只省略显式 INNER，不更改外连接、过滤字面量或证据原文；INSERT/REPLACE 的直接 SELECT 来源只将无限定、无别名的 DUAL 伪表规范为 dual。对同一构建回放 90 项，原先 7 条 dml2select 差异均变为词法匹配。默认输出现在剩余 4 条 DIFFERENT，均为 alwaystrue；显式接受可能改变语义的预览另行回放了 26 条，不能作为默认等价改写。[同构建输出和输入哈希](direct/access-preview-spelling.json)。这些计数不包括真库验收，也未把没有候选的输入计为匹配。

### 固定版 LIKE：区分一元表达式和 SQLVal

ARG.002 不把带符号的小数、科学计数法或位运算当作无通配符常量；不带符号的数值和具名参数按非字符串 SQLVal 处理，参数名本身以下划线结尾不算通配符。整数前的多个一元加减号在固定版被折叠；Java 在固定策略的离线解析失败时按原位置折叠这类符号，并重新解析完整语句，生成证据仍索引原 SQL。该解析兼容路径不用于改写、参数绑定或 JDBC。用 check_like.py 对打包程序与固定二进制比较 42 条用例的编号、级别及 Java 证据范围；另回归默认 349 条诊断夹具。

### CLA.003：按固定版检查带多个符号的分页偏移

两种分页写法均按偏移操作数判断，例如 `LIMIT - -1001,1` 与 `LIMIT 1 OFFSET + +1001` 都命中 CLA.003。等于 1000、折叠后为负数或超出有符号 64 位范围不命中。静态审核只修改解析副本中的符号 token，保留原长度与注释，报告的证据是原偏移表达式；不会把此语法修复传给在线查询。check_random_offset.py 含 45 个与固定二进制对照的排序及偏移用例，包括两种分页写法各 9 个新增边界。

### ALT.002：有序视图 DDL 的计数不是合并授权

固定版 rewrite 分支用 AlterAffectTable 计算目标，CREATE VIEW 和 CREATE OR REPLACE VIEW 对同名视图也会重复计数。Java 的有序审核现在在固定策略中按视图目标（不是 SELECT 来源表）报告 ALT.002 和原始位置。原生表目标不增加此命中。批次包含视图定义时，即使显式选择分表合并也整批返回 VIEW_DDL_NOT_MERGEABLE，不会排除视图后再发出部分改写。固定版默认单条 JSON 诊断与这个独立的计数入口不能混算。

重新编译固定版 direct/alter_targets.go 生成 21 个目标，打包程序从独立 sidecar 读取并复核五组重复目标、等级和所有位置。运行 direct/replay_ordered_targets.py JAR --java JAVA；[专项结果](direct/ordered-target-results.json)。重建同一 JAR 的全量余额时可随 --controls 添加 --ordered-targets；不以专项结果覆盖旧版本的整表统计。

### 同一构建的 188 项余额更新

运行 `python3 replay_balance.py ARCHIVE SOAR JAR NEW_OUTPUT_DIR --java JAVA` 会重新生成默认诊断、普通改写、专项对照和汇总；输出目录必须尚不存在。离线重放历史库观测并不重新连接 MySQL。台账只给有序 DDL 的 ALT.002 和未注册 P19 各增加一项专项证据，不把前者加入默认单条诊断阳性数，也不把后者加入 23 条注册改写。P19 同时核对默认不启用、显式候选对应的源区间、无候选原因和不可执行标记。

当前 188 项中仍有 41 项未纳入这些回放（6 项诊断、17 项索引、18 项分派）；不是 41 个未实现功能。普通改写 90 条中 4 条逐字匹配、41 条词法匹配、4 条不同、31 条无本地候选、8 条固定 CLI 无输出、2 条固定 CLI 报错。该表不代表发布验收。

### P16：规则冲突按固定回调穷举，而非只数语句

固定提交的 MergeConflictHeuristicRules 引用 11 个不同编号。direct/conflict_sets.go 按位掩码枚举 2,048 个子集，将每次直接调用后的编号排序并输出 JSON 行；其完整输出摘要与顺序在 direct/conflict-sets.json。direct/ConflictReplay.java 是仅测试用的驱动，使用同一个 JDK 的 javac 临时编译，调用当前 JAR 内的真实分派类；没有复制删规则的逻辑，也不进入产品 JAR。逐组对照最终编号，另验证每个初始命中都保留在活动或被抑制的证据中。两个真实 SQL 分别在默认与忽略主导规则时对照两个 CLI：忽略 KEY.007 后 KEY.002 显现，忽略 SUB.001 后 JOI.006 显现。

在原同构建证据上重新生成余额（含 --conflicts），仅 P16 新获专项覆盖；尚无这些回放证据的是 40 项：6 项诊断、17 项索引、17 项分派。不将组合数计为新增规则，也不代表在线索引或真库验收。

### P15：过滤规则、黑名单与 OK 显示

通过固定版 17 次 CLI 调用冻结精确编号、大小写敏感前缀、星号、OK 特例，以及指纹的精确 / 正则 / 无效正则 / 零长度匹配结果。打包 workload 对照同一输入，另测仅匹配原文的本地扩展，黑名单不改变调用次数和累计耗时。固定策略支持 JSON ignore-rules；命令行覆盖文件、不跨请求保留。已完成但无可见发现时使用独立的 fixedNoFindingDisplay，不造一个 OK 诊断。--ignore-blacklist 将该专项归入 P15。重跑同一构建所有余额用例后，39 项尚无该台账收录的回放（诊断 6、索引 17、分派 16）。本次未运行 MySQL。

### P01–P05：按固定版真实回调对照保存的计划

固定版 ExplainAdvisor 内部的 select_type、access_type、ref、rows、filtered 筛查结果并不等于最终 EXP.000 展示文本。这里用 Go 的编译期 overlay 将 direct/explain_screen_overlay.go 映射为固定源码 advisor 包下的额外文件 parity_screen.go，只读取原包的五个回调结果，不更改回调；以该 overlay 编译 direct/explain_screen.go。用 `python3 direct/screen_cases.py PROBE` 重建 direct/explain-screen.json。运行时的 Java 产品不需要 Go。

--plan-screen 对打包 SDK 输入 6 组 TRADITIONAL 和 5 组 JSON 计划，逐表核对命中规则、Java 证据路径、字段和值。包含单表与多表首行、空/非空 ref、select_type 在 JSON 中不可用、空筛查列表、行数和 filtered 阈值边界。对照发现并修复：列表同时含空串与非空项时，原 Java 会把空枚举字段误认为匹配项。不会把估算扫描量标为实测。合成输入验证的是算法，不是当前 MySQL 实例的采集结果。

### P06：分开固定版文本解读和原生计划解读

同一份已取得的 TRADITIONAL 行可用 `withFixedGlossary(options)` 生成固定策略的解释视图。workload 同时开启 --soar-explain 和 --soar-rule-policy 时使用它，不多发 JDBC 请求。它按固定提交的字典和原始 Extra 子串匹配，保留 Using index condition 和长 Impossible WHERE 的两个特例；SelectType 可触发筛查，但解释项不高亮。子串匹配可能只是参数中的文字，显示命中不能证明发生相应操作。原生解释仍使用分号、括号边界和新版 MySQL 的补充术语；原始计划、告警、行位置和脱敏边界不变。

direct/glossary_oracle.go 调用固定版 ExplainInfoTranslator，仅冻结词名、分类与高亮，不复制上游解释段落。--glossary 用 63 条合成行覆盖固定字典 61 个术语，对照全表解释顺序、逐词的来源行和高亮，同时保证空 key 等展示项不产生额外告警。该专项不证明真库采集或性能改善。

### P07/P08：同会话警告与成本，区分缺失和中止

固定版依次获取计划、SHOW WARNINGS、last_query_cost，忽略 1681，并仅对严格大于阈值的成本告警。Java 的公开报告只保留警告编号；获取到的 lastQueryCost 总是附带 cost units，包括零值，不是时间单位。权限不足或格式错误可单独标为 unavailable；若遇到超时、取消或会话失效，必须结束本次在线操作，不能再用同一连接读取下一项或把超时标为成功。

--session-transcripts 取 8.0.20/8.0.44 历史验收记录的警告编号与成本，以严格限制 SQL 顺序的 JDBC 替身调用打包 SDK 和 workload 报告生成器。分别验证关闭、两项开启、恰等阈值、空警告、权限不足、取消、成本为零和成本缺失。JDBC 替身不模拟服务器计算成本，也不证明当前驱动能取消阻塞调用；不能替代双版本现场验收。

### I19：按目标表归并，保留跨库边界

固定版本的 `IndexAdvises.Format()` 可以用 `direct/index_format.go` 离线调用（stdin：
IndexInfo JSON 数组）。输入 b.t/k0、a.t/k1、b.t/k2 时，实测输出两个动态编号，
a.t 单动作，b.t 两个 ADD 保持输入顺序。另一个反例 ab.c 与 a.bc 在上游因直接拼接
数据库名与表名而被归成一个编号，甚至仅留下一个目标的 DDL；不模仿这个错误。
Java 以带分隔符的已校验目标分组；报告中的 IDX 编号仅用于展示。IndexGroupNamingTest
覆盖跨库同名、拼接碰撞、权限不足时仅降级当前表，以及身份读取超时时停止后续请求。
这些是格式化与 JDBC 边界用例，不等同于本轮真库索引收益验证。

验收台账的 `--index-format` 用四组输入核对打包 Java 的动作与固定回调输出：
空输入、单表、跨库同名表、多段拼接碰撞。碰撞组仅冻结上游错误分组数，不固定未定义的幸存 DDL。
`--index-names` 独立核对 I15：两版历史 fixture.tasks 输出，以及不可见键占名、
64 字符、自定义前缀和同一报告内的名称冲突。两类回放均拒绝执行 DDL；
I15 不比较上游随机后缀的字面值，不保证显示的名字在应用时仍可用。

### I11/I12：选择性统计、唯一键与实际请求数

`replay_balance.py` 的 `--index-sampling` 步骤调用打包的采样 SDK 和 workload 报告生成代码，
分别核对提交的聚合请求数、非 NULL 不同值数、总行数与候选列序。低于阈值才剔除，空表和超预算
保持未知，不把未知报告成 0%。对主键、非空唯一、可空唯一与复合唯一分别比对两种策略；
两版历史真库记录独立统计过服务器收到的聚合请求数。可空唯一的 SOAR 快捷路径只作为显式排序
假设，不是实测 100%。当前回放使用 JDBC 替身，不以回放耗时代替 MySQL 执行耗时。

### I13：引擎与用户配置共同限制键宽

确认持久表身份后，在已有列字典查询中按完全一致的 schema/table 读取 InnoDB
实际行格式和实例页大小，不另发 JDBC 请求，也不从全局默认行格式推断已有表。
取引擎和用户配置两者较低的上限；允许 COMPACT/REDUNDANT 的 767 字节单列上限与
实例整键上限不同。没有可靠字典时保守预算为 767/768，并注明待核实。
见 [MySQL 8.0 InnoDB Limits](https://dev.mysql.com/doc/refman/8.0/en/innodb-limits.html)。
直接回放 12 种形状，另有复合键余量单测。键宽筛查不是实际建索引成功的证明。

I14 用同一受限字典替身额外验证 8 组有无建议的结果。相同列序或覆盖左前缀才抑制，
反序、已有短前缀或不可见键不当作覆盖；重复谓词及双别名不会生成两份相同的拟议键。

### I03/I04/I05/I09：从固定版语法树到已绑定的候选列

`direct/predicate_oracle.go` 在固定版源码树中调用 FindWhereEQ、FindWhereINEQ、
FindJoinCols；冻结的是补齐元数据**之前**的列名集合，不是上游在真库上建议的索引。
`--index-candidates` 在同一批 25 条语句上调用当前打包 workload 的准备与字典审核入口，
逐条检查源表、列序、字典请求及不生成候选的情况。两边的集合差异逐例保留原因：
歧义或缺列、USING 公共列、外连接查找侧、最多一个范围键、LIKE 缺少固定首字符。
对 UPDATE JOIN、DELETE、INSERT/REPLACE SELECT 只读来源表元数据；VALUES 不发 JDBC。
该证据不代表在两端执行了样本或验证了索引收益。

### I17/I18：分页字典与替代索引

`--index-inventory` 从打包的 schema 审核入口读取两页共四张表；同一会话的临时表不使用
持久表字典，单表无权限标记读取失败，超时则停止分页。对已有索引分别检查等长重复、严格
左前缀和方向；唯一键与主键的重叠单列在约束结果中，不列为可替代的普通键。未来 ADD
只能形成手工复核步骤，不输出 DROP。显式已经复核的已安装索引对在返回预览前再次读取
字典；身份或覆盖关系变化则不返回 DDL，也不把该页标为成功。当前回放没有实际执行 DDL。

### LIT.004 / TBL.008：默认注册与直接检查不能混计

`--text-routes` 比较固定 CLI 注册结果的编号/级别（17 条），并将两个直接回调的
固定输出与原生 workload 的命中、缺席及 SQL 字符位置逐条对照（14+10 条）。
原始客户端分隔符诊断可以独立离线使用，匹配客户端文本不证明 SQL 语法有效。
ALTER 的字符选项按已识别子句定位原值，而不是把字符集诊断笼统定位到表名。
重建注册结果：用 direct/replay_text_routes.py --freeze 指定已校验的固定版二进制。

### CLA.016 / COL.007：有表定义时才给结论

`--metadata-callbacks` 用当前构建的 workload 元数据入口及公开报告渲染核对两项规则。
同一组 UPDATE 分别在原生和固定兼容策略下检查：给主键赋值返回 PRIMARY_KEY_ASSIGNMENT；
固定版也检查 SET 右侧，仅读取时返回 PRIMARY_KEY_READ_IN_SET；只出现在 WHERE 不命中。
另比对八组最终 CREATE 定义与从原定义投影 ALTER 后的 LOB 数量，核对正反例、阈值和位置。
临时表遮蔽及 SHOW CREATE 被拒绝均为无法确认；不是没有风险。回放只允许向 JDBC 提交一次
SHOW CREATE，没有提交 UPDATE 或 DDL；这不是在服务器试建表的结果。

GRP.001 用固定 IndexAdvisor 的分组键回调作对照（不是同名的启发式常量表达式回调）。
同表同块的分组键被 WHERE 等值固定时，报告同时定位 WHERE 与 GROUP BY；
不同别名、多值和 OR 不给同一结论。缺持久表字典时另外验证无已证明命中并保留元数据告警。

### ARG.003 / I10：比较域诊断与目标表绑定

`--comparison-domains` 用固定版 TestRuleImplicitConversion 的 6 个正例、1 个反例及
额外的字典边界，共回放 20 个请求。非数值字符串列与数值比较可在原生模式报告
IMPLICIT_NUMERIC_COMPARISON，固定模式映射 ARG.003 并保留 nativeCode。JOIN ON 的
左右定义分别定位；显式 USING 只有一个书写位置，在同一位置记录两个已绑定输入的类型。
不可唯一定位的链式公共列不派给任一侧。两库同名表在 SDK 中按完整身份查字典；
workload 拒绝跨库重定向。遮蔽、拒读或无法证明类型时不猜测转换方向、扫描行数或收益。
这些是固定源码断言及合成 JDBC 字典回放，不是本轮 MySQL 实测。

### P12：按可见基础表页核对 ERR.003

`--index-inventory` 用同一字典回放检查两页：第一页有一张读失败、一张完整；
第二页有一张未确认为持久表、一张完整。核对每页游标、请求上限、四种状态计数及逐表结果。
另以字典变化使 DROP 复核失败，确认其不会增加读表失败数。
本项验证的是打包程序对部分失败的处理；两版 MySQL 的已有记录仅用于索引建议对照，
本轮没有新跑真库。仅能报告当前账号可见且本页实际列出的表，不能推算无权枚举的表数。

### I16：对 ADD INDEX 预览重新解析

打包 workload 对带反引号的目标表、保留字列、多字节列及列前缀生成预览，字典回放仅放行
SHOW CREATE TABLE 和 SHOW INDEX。全量台账回放将实际输出交给固定 SOAR 的 TiDB AST
解析器，逐项检查解码后的库、表、索引名、列序及前缀长度（而非去除引号再比较文本）。
SDK 同时检查无效名称及空格边界。此项只验证预览；没有扩大用户 SQL 的在线准入范围，
也不将合成字典或 AST 重新解析计作 MySQL 真库执行。

### I06：相同物理索引保留各查询块的绑定来源

`direct/index-sources.json` 通过打包 workload 的绑定与目录预览检查六例：自连接同键/异键、
相关子查询、UNION 重用别名同键/异键、未限定歧义列。验证完整候选列、逐候选来源集合、
表身份和未执行标记。另在离线 Java 测试确认 UNION 两分支不会分别从 0 重新编号。
这些检查使用受限字典回放，不证明优化器会选择候选索引。

### I07/I08：分组与排序键的选择与拒绝原因

打包程序对 direct/index-suffixes.json 的 14 个输入检查复合键的准确列序、目标、来源及拒绝原因；
其中 10 例另行与固定版本的无库输出比较列集合，不把无库的单列建议当作同一复合键。
direct/index-suffixes-result.json 是该专项运行的结果，不替代全量双程序台账。

### P14：optimizer trace 会话失败和回执归属

WorkloadTraceTest 以只允许本条普通 EXPLAIN 和跟踪控制语句的 JDBC 替身，逐一核对完整、
截断、空行、多行、另一条语句和权限不足。每次写入新状态先清除旧的私有 trace，
不清除其他私有报告字段。驱动通过 SQLState 返回的超时须终止会话任务；
关闭跟踪失败也不能返回“可继续”的普通功能降级。此处为无库回归，不是新跑的真库结果。

### P13：预热 profiling 的归属与失败优先级

WorkloadProfilingTest 核对当前预热只执行一次；历史基线含无效查询号时，不读取可能属于旧查询的阶段；
出现多个同文本的新查询时不猜测归属。阶段缺失或含负耗时时不发布部分计时。
驱动同时返回超时状态和可降级错误号时，超时优先，不再执行预热。这是 JDBC 回放，不是本轮真库运行。

### P11：普通 EXPLAIN 拒绝与在线失败分开归因

仅在普通 JSON EXPLAIN 的 executeQuery 收到服务器错误号时标记该阶段。权限拒绝与其他
服务器拒绝各有原因码，workload 只公开错误号，不输出驱动原文；1267 仍可单独复核列定义。
超时优先，参数未绑定和目标库不符都不是 ERR.002。WorkloadOnlineCliTest 从 CLI 入口检查
退出码、公开报告和实际提交的语句。该组验证使用 JDBC 替身，不是新跑的数据库验收。

### P10：DDL 依赖与会话失败的归因

`--scratch-errors` 将打包程序对 MySQL 错误号、SQLState 与语句位置的分类与两个版本
的历史 build-errors 报告逐项核对。1824 只表示被引用表无法打开，不断言该表一定不存在；
1061 保留 IDX.001 的优先级。超时、中断、事务回滚、鉴权与连接故障单独处理，
不输出 ERR.001 或服务器原始错误文本。该专项不启动容器。

### P09：解析器错误与关键字抑制

固定策略使用词法 token 的原始范围区分引号内的 /*! 与真正需要版本解释的注释。
前者不再掩盖同一 SQL 的独立语法限制，后者仍不猜测。--parser-dispatch 以打包 workload
复查固定版的 17 个归档用例，检查 ERR.000 的出现、等级、位置及非服务端来源；
另比较 KWR.001 生效及被忽略时同一输入的输出。此处不声称实现了完整 MySQL 语法解析器。

### P17：候选索引列数默认值的配置隔离

原生模式的候选上限为 3 列，固定版策略为 5 列。此前只要提供一个空配置文件就会切换到
5 列，而仅启用固定策略反而保留了 3 列。现在按策略取默认值，不按配置文件是否存在切换。
WorkloadSettingsDefaultsTest 对不存在的配置、空配置、只改前缀、显式 0/1/3/5/16 以及
同一配置的不同策略视图进行核对。DDL 诊断的 KEY_PARTS 阈值仍独立于原生候选上限。

P17 的打包 CLI 专项另见 direct/ddl-policy-controls.json。9 个语句分别使用默认配置、
自定义清单、空清单和再次默认，断言引擎、字符集、排序规则、禁用列类型及普通/唯一键名前缀，
共 36 次逐规则核对。该专项检查本地配置语义；台账只有同时给出同构建的固定版阈值对照
时才接受 --ddl-policy，不将本地预期声称为两端实测。

P13/P14 的 --session-observations 专项直接加载本次 JAR，限制可发出的 JDBC 请求。
对 8 个回放检查 warmup 调用次数、阶段归属与数值、超时、权限、过期 trace 和截断字节数；
按版本核对 4 份历史真库报告及其摘要。合成阶段秒数仅用于测试序列化，不是当前服务器耗时。

### LIT.001：固定文本回调与原生列分析的边界

固定版会匹配引号后的四组数字，并不验证地址或列类型。DDL 的列 COMMENT、字符串内部的双写引号也可能命中；普通 SQL 注释会被移除，数字前有其他字符则不命中。固定策略现在可在没有原生告警时独立生成该项，并将首次匹配映射回原 SQL。原生模式不增加这些文本告警。FixedDialectPolicyTest 检查等级、去重、原文位置和模式隔离。

普通离线回放中“上游改变文本、Java 未生成候选”的 12 条，不是 12 个缺实现：
显式离线预览分别覆盖 having 3 条、or2in 5 条、distinctstar 2 条、countstar 2 条。
前三组由 check_having_preview.py 和 check_distinct_preview.py 与固定二进制比较；
最后两条由 WorkloadRewriteTest 对照 direct/count-projections.jsonl。
这些证据只证明按请求可以复现文本；不改变默认改写的准入，也不把预览当作结果等价或加速证明。

### STA.001、LIT.002：文本命中不等于比较或日期运算

固定 CLI 在字符串、反引号名称和 DDL 注释值中同样能命中 `!=`，但不检查已移除的普通 SQL 注释。固定日期回调分别查四位和两位年，并检查紧邻前缀；例如 `SELECT 'log:2024-1-2'` 命中，而日期直接跟在引号或换行后不命中。兼容策略复现这些区别，保留被隐藏的原生证据；新生成的文本告警不把字符串内容解释为表达式。原生 AST 审核不变。

`replay_balance.py` 现同时运行 `check_literal_callbacks.py`，用固定二进制与同一 JAR 对照 STA.001、LIT.001、LIT.002 的 18 条语句，检查规则是否出现、等级及上游非零位置。证据在 [literal-callbacks.json](balance-controls/literal-callbacks.json)，不计入 349 条固定样本的命中数。


### FUN.003、ALI.002、COL.011 和 ARG.006：区分匹配文本与语句类型

固定策略下，前三条可以命中字面量；COL.011 要求 NULL 两侧有空白，且默认被忽略。
ARG.006 先区分普通 SELECT 与顶层 UNION、写语句，再匹配文本；子查询中的命中并不要求最外层 WHERE 实际包含空值判断。
报告将文本位置与原生 AST 证据区分开，不用文本命中生成改写。上述固定分支不替代原生模式。

同一打包 CLI 的 literal-callbacks 专项现覆盖 7 条规则、42 条 SQL；
两端显式使用相同的忽略列表以观察 COL.011，默认隐藏与原生模式则由 FixedDialectPolicyTest 单独核对。

### 语句入口的全规则对照，不只查目标规则

`audit_statement_diagnostics.py` 把语句类型和语法样本（含重复类型和不同语法形态）分别送给固定 CLI 和同一构建的 workload，对每条比较全部编号和等级；没有单条上游报告时记为不可比。输入用 SHA-256 标识，不把样本数当作语句类型数。[专项报告](balance-controls/statement-diagnostics.json)独立于 349 条启发式规则样本。基线 103 条中 83 条一致、20 条有差异，集中在固定解析器 ERR.000、CREATE TABLE LIKE/AS SELECT 和 DROP 的 SEC.003；本地扩展也保留在差异中。该脚本是差异清单，不将“成功生成报告”当作全通过。

FUN.007–009、TBL.006–007 的固定规则匹配文本，而非判断是否真的定义了对象。按固定顺序优先定位 CREATE VIEW，再检查 REPLACE VIEW。专项已扩展到 12 条规则、63 条 SQL；真实 DDL、SQL 数据中的字样、注释、前后缀和对象定义选项分开核对。原生模式不改变。

### 103 个语句入口样本：关闭全规则编号/等级的 20 个差异

固定解析器不支持的语句族按词法位置报告 ERR.000；与仅因目标表名是未限定、未引用的 DUAL 而报错的情形分开。例：ANALYZE TABLE t 与 ANALYZE TABLE db.dual 不因此报错。固定策略不把 DROP INDEX / DROP STATS 算作 SEC.003 数据删除；原生提醒保留。ERR.000 不代表 MySQL 服务器返回错误。

对无显式列定义的 CREATE TABLE LIKE / AS SELECT，从 CREATE AST 的表选项判断是否明确声明了许可引擎，不在 SELECT 字符串中找 ENGINE；固定 KEY.002 匹配声明文本，原生的条件性检查另存，不据此断言继承到的表没有主键。兼容分支不生成 DDL 或索引建议。

全规则集合与等级的[同构建专项](balance-controls/statement-diagnostics.json)从 83/103 提升至 103/103。replay_balance.py 启用 --require-match，样本减少到 103 以下、任一项不可比或存在编号/等级差异均失败。这是所列输入的离线验收，不是新一轮真库验收。

### FUN.002、FUN.005、FUN.006：区分 SELECT 过滤与聚合指纹回调

固定版只有 FUN.002 要求 SELECT 本层有 WHERE；FUN.005 和 FUN.006 读取的是示例 SQL 归一化后的文本，INSERT…SELECT、UPDATE 子查询、CREATE VIEW 也可能命中。兼容实现只为这两个回调投影文本，不拿 digest 中调用者提供的指纹替代样本，也不输出或用该投影重新排名。IN 和 VALUES 的括号列表不参与匹配（包括被折叠的子查询）；VALUES 之后的 ON DUPLICATE KEY UPDATE 单独审核。对函数名后缀的文本命中不是识别到真实 COUNT/SUM 调用的证明。

诊断的位置区分实际匹配的样本片段和固定回调随后在原文查找的锚点。例如 SQL 字符串里的 count(a) 可能决定上游位置，却不是触发匹配的表达式。专项扩至 14 项编号、80 条输入；FixedAggregatePolicyTest 另查原文定位、公开报告不含参数值、写语句不生成候选或实际耗时。上述核对不代表实现了完整的 Percona 指纹算法。

### 用改写样本独立验证诊断（不是再次比较改写文本）

从固定版 90 个改写用例取出 107 条输入（批次逐条审查，不推测批内数据库状态），不启用改写，对比默认 workload 兼容诊断与真实固定 CLI 的完整规则编号和等级。初次为 103/107：目标列表 DELETE … USING 遗漏两条告警；COUNT(DISTINCT *) 遗漏两个独立解析器回调；RENAME COLUMN 和带列清单的 DROP INDEX 遗漏固定语法错误。现将 [107 条专项](balance-controls/rewrite-input-diagnostics.json) 作为 replay_balance.py 的硬门槛，和原有 103 条语句入口样本分别统计，不相加计算覆盖率。

固定模式的 DELETE 审核仅在原解析失败后复用已有的等长目标列表转换，读侧 join 和 WHERE 的位置仍指向原文，不生成写语句。聚合参数中的星号通过 AST 判断；固定语法错误不标作服务端错误，普通 COUNT(*) 不受影响。不完整的 ALTER 语义审核若只得到了固定语法证据，报告 PARTIAL 而不是宣称完成了语义审核。

### 固定 common.TestSQLs：诊断和索引 DDL 独立核对

同一个已校验摘要的 common/cases.go 提供 85 条输入。打包 CLI 的[完整诊断规则和等级](balance-controls/index-input-diagnostics.json)从 84/85 修复到 85/85。CLA.010 原生模式剥离单元素括号以识别计算分组；兼容模式按分组表达式渲染结果判断，不把所有括号或谓词等同于计算，读取 SELECT / DML 子查询的同一 AST，仍不推测投影别名的实际列归属。

[索引 DDL 专项](balance-controls/index-common-ddl.json)比较固定的无库 IndexAdvise 与 workload 的比较专用 DDL，不比较生产物理键。79 条获得上游观察（其中 20 条有非空建议），67 条相符，12 条尚有差异，集中于外连接与 STRAIGHT_JOIN 的两侧、USING 的公共列和 WHERE 中的列对列等值。6 条涉及递归子查询，上游内部再次构造 advisor 时需要环境，本无库探针不调用，不按无建议计数。direct/index_common_cases.go 在固定 GOPATH 源码下编译运行，使用空 Connector；direct/audit_common_index.py 用源码行号、原 SQL 和顺序校核冻结结果。诊断对齐不表示索引对齐。

### 无库索引：关闭 common.TestSQLs 的 12 个 DDL 展示差异

固定回调对 ON 中跨表的列等值可以展示两侧，对 USING 的直接表操作数按源表名展示；WHERE 中的列对列等值不能当作同一来源。Java 在现有 QueryFacts 上区分这三种来源，不改变原生或在线物理候选的选择。即使参考目标对应外连接的保留侧，也不把它追加到物理 suggestions。无法挂在既有建议上的对照单列在 indexAdvice.unattachedFixedReferences，含原文位置、comparisonOnly=true、executed=false；同一个参考目标和列不重复展示。它们不能作为 ALTER 的执行清单。

[固定 DDL 对照](balance-controls/index-common-ddl.json)现为 79/79；其余 6 条无库上游不具备对照条件。另用同一 Go 探针的 --join-controls 生成 8 条补充对照，覆盖别名、库限定、复合 JOIN 前缀、USING 重名及 WHERE 对列。重放会在缺失、额外或重复的 DDL 出现时失败。所有比较均为建议文本对照，不是索引成本或性能的实测。

### 默认改写差异：16 条分开验收，不作为缺失功能数

[同一 JAR 的逐条结果](balance-controls/rewrite-residuals.json)把 90 条默认回放中的 12 个“上游改动、本地无候选”和 4 个“双方候选不同”按上游源码行号定位，再对显式兼容入口重放。10 条（HAVING 3、OR 转 IN 5、去 DISTINCT 2）无元数据时默认不给候选，显式预览与固定输出一致或经固定格式化器后相符。4 条 alwaystrue 的固定版预览可以复现，但不应替代默认候选：[8.0.20](dual-mysql/8.0.20-fixed-alwaystrue.json) 和 [8.0.44](dual-mysql/8.0.44-fixed-alwaystrue.json) 的历史对照分别记录了计数从 3 变为 0 或 1。另 2 条 COUNT 的 GROUP BY 1 指向聚合投影，其中一条还有未定义的表限定名；Java 拒绝生成改写，不宣称文本兼容。replay_balance.py 现在检查这 16 条的集合、默认原因、输入摘要和显式入口；集合变化必须重新审核。这不是当前构建的真库结果，也不代表其余样本的语义等价。

### 普通 EXPLAIN 已取得，不等于持久表元数据完整

对普通 SELECT 的在线 analyze，回归用临时表遮蔽同名持久表时，原路径虽然正确跳过目录读取，却报告了 NO_CATALOG_CANDIDATE。现在计划侧单独携带此次 MetadataReader 的告警数；catalogIndexAdvice 报 PARTIAL_METADATA，保留成功取得的估算计划，不生成针对被遮蔽表的 DDL。改写被拒绝的原因不计入这个数。这样递归索引真库对照不会把未确认的本地元数据误作“无建议”。WorkloadOnlineCliTest 覆盖普通 EXPLAIN 路径，与仅查询元数据的路径分别验证。

### 递归样本的在线准入与物理表查找

在不打开连接的情况下，以来源库和目标库均为 sakila 的独立样本证明调用 workload 准入：66、67、69、73 进入普通 EXPLAIN；47 和 48 在 JDBC 前被拒绝。47 带有显式库限定；48 的双引号操作数可能因 SQL 模式不同而表示标识符。两项不能因为没有 DDL 就算与上游一致。外盘恢复也不自动消除这些差异。

66 的多层派生表别名与最内层 film 同名。通用 TablesNamesFinder 的最终集合会全局减去派生名，导致字典请求漏掉 film。现在在已经通过 SELECT 白名单的 AST 上只收集 FROM/JOIN 的物理 Table 节点，列限定名与派生别名不算物理表；普通计划、字典索引、抽样及有序 DDL 检查点共用这一结果。不通过执行原查询来猜列归属。回归覆盖同名多层嵌套、独立 JOIN 操作数、未声明的物理表，以及在线 analyze 对内层等值条件生成绑定到实际表的索引预览。

### 47、48：不执行样本的字典审核

47 只在独立证明的来源库与目标 URL 的库名逐字一致、每个限定表都属于该库时进入索引字典审核；会话身份与只读权限仍先实测。大小写不同、跨库、样本哈希不符、compare 均不能使用这个通道。48 的双引号只有在**来源会话**被独立证明按字符串解释时才建立等长的 AST 解析视图；保留原始样本哈希与位置，不向 JDBC 发送该视图。字面值含转义、引号或相邻字符串时不做该转换。未知模式或 ANSI_QUOTES 不能按字符串猜测。夹具只证明合成来源会话的模式，不断言采集历史 SQL 时的模式。

两个新通道只读字典；即使同时请求索引抽样也返回 CATALOG_ONLY_ADMISSION，不采样、不执行代表 SQL、不生成执行计划。固定六条原 SQL 逐条通过离线准入测试，其中四条可以 EXPLAIN，两条走上述受限通道。这是路由及 JDBC 边界测试，不是索引建议相符证明。

### 递归索引建议双版本复验

[新构建实测](../acceptance/2026-12-12-recursive-fix/README.md)：两版逐条比较均 6/6 相符。与 79 条无库对照的取证方式不同，不合并为统一覆盖率。固定策略不从成员子查询自动构造两侧连接键；仅单表、无分组、无限制行数、非 DISTINCT 的通配派生输入可以回溯分组列。显式投影通过局部可见范围和词典检查后，只把对侧真实表的查找键作为独立候选，不向 LIMIT 内推谓词；保留外连接查找侧限制、类型校验、键宽、已建索引和抽样阈值。独立派生查找最多增加 3 个候选名额。原生策略与改写绑定不使用上述证明。

### 188 项复核：补单条件正反例，区分观察与验收

[逐项复核表](release-rows.json)按清单和编号关联 188 项原始标准，183 项有 workload 入口、2 项上游未启用、3 项上游空操作。当前 36 条诊断增加了[成对输入](balance-controls/diagnostic-pairs.json)：一处替换改变触发条件，分别核对两个实际 CLI 的全部可见编号与等级，并检查目标证据。两次运行输出逐字节相同。87 项 NEEDS_PAIR_REVIEW 表示尚未纳入这份专项，不表示没有其他测试或未实现。该专项不替代直接函数、字典或实库验收。

本轮在 CREATE TABLE dual 和 CREATE TEMPORARY TABLE 上查出差异。固定策略区分未限定且未引用的 dual、限定名和引用名；解析器不接受时保留可触发的其他回调，不把本地额外的表/列诊断冒充固定输出。原生模式不变。此前 21 项双版本实测属于上一个 JAR；新构建的结果须另验。

### 分区表独立诊断与改写生命周期复核

同一构建见[双版本实测](../acceptance/2026-12-12-partition-review/README.md)。固定模式读取已识别的分区布局之前的表选项，避免漏掉 CLA.011 和 TBL.002；原生策略及 DDL 改写仍要求验证完整选项。未凭分区语句自动扩大执行范围。

[逐行表](release-rows.json)的 125 条诊断中：114 条默认、2 条双方显式忽略 SUB.001 后对照（COL.011、JOI.006），[232 条输入](balance-controls/diagnostic-pairs.json)的可见编号和等级集合一致，两次回放逐字节相同。独立的 349 条原始夹具中，固定 CLI 提供非零位置的 21 项与本地起点一致。另 7 项是有序脚本 ALT.002、字典或绑定回放 ARG.003/CLA.016/COL.007/GRP.001、注册和直接回调分离 LIT.004/TBL.008，列明成对输入，不冒充默认 CLI 对照。其余 2 项上游未启用。

[23 项改写](balance-controls/rewrite-lifecycle.json)分别检查关闭、启用、反例与再次应用，两次回放一致。16 项有离线候选，其中 12 项与固定版完全或词法一致，mergealter 的表名引用和分号空格不同，innodb、autoincrement、intwidth 固定 CLI 无输出，按独立 DDL 预期验证。4 项需字典：star2columns、insertcolumns、sub2join、countstar；后者固定版会将 COUNT(a) 变成 COUNT(*)，本地缺非空证明时不做。另 3 项上游空操作。上述差异保留，不将离线无输出计入等价。既有 90 条改写回放与 16 项差异复核仍分开统计。

执行 `replay_balance.py` 可重建本轮离线账本。发布边界：正反输入齐备不等于逐行 D/R/I/V 所有门禁满足，尤其是依赖历史投影/模拟字典的索引及分派行为、上游无输出或改变语义的改写不能只用静态用例签署全量等价。

### R 门禁 · DDL 与 DML 副作用

[外盘双版本实测](../acceptance/2026-12-12-partition-review/README.md)补齐 innodb、autoincrement、intwidth、truncate、dmlorderby 的固定输入副作用对照。8 条固定源 CREATE 在两版均因自增列无键报 1075；有键补充样本独立取证。验证了移除 UPDATE 排序导致唯一键冲突和 TRUNCATE 不可回滚的反例。离线生命周期回放新增七项单语句语义确认开关及不可执行标志检查。测试夹具执行固定输入不授予 workload 写入权限。

### R 门禁 · SELECT、补列和 23 项实测索引

[双版本实测与限制](../acceptance/2026-12-12-partition-review/README.md)及[逐项定位](../acceptance/2026-12-12-partition-review/rewrite-index.json)。新增 17 个固定 CLI SELECT 输入，补测补列预览的多行写入、替换冲突、生成列、不可见列及拒绝路径。校验脚本按构建和版本区分真实结果、保留原文、非等价预览与不支持场景。913 不带 FROM 的 REPLACE 常量 UNION ALL 在线补列未支持；固定版 RewriteInsertColumns 的投影计数仅分派 Values 和 Select，不将 Union 当作普通 Select。此处不承诺任意集合操作补列。

### I 门禁 · JOIN 边界、采样与双版本实测

[当前构建的实际差异、前测及回归证据](../acceptance/2026-12-12-index-policy/README.md)。在列绑定时保留 JOIN 边编号，0 表示 WHERE。固定兼容策略按绑定和边分组，避免把同一表不同 ON 或 WHERE 拼成联合键；原生策略不变。两版均修复 #130、135，#111、112、114、115 仍有差异，#133、134 有上游错误。check_live_indexes.py 核对当前构建、版本、未执行标志、采样次数、DDL 顺序和差异白名单；不能将回归断言通过记为全部 MATCH。前一轮的验收目录保持不变。

### I05 外连接的独立参考视图

[双版本 45 条逐项记录](../acceptance/2026-12-12-outer-reference/README.md)。仅在固定兼容策略启用、两个操作数均已绑定且兼容时，单独收集非查找侧等值键。复用原有宽度、键覆盖和列数预算，独立于采样、替换和实际建议。8 个外连接对照一致，不改变自连接和集合操作的物理边界。

### I06 同表显示归组与物理列绑定

[双版本 55 条对照](../acceptance/2026-12-12-binding-reference/README.md)。用同一 AST 根块集合和已绑定索引桶生成仅供比较的 fixedReferenceView，不重新解析 SQL。JOIN 按边分开，过滤按顶层分支取列；不把嵌套子查询当作顶层 UNION，也不跨物理表。#151 固定版跨表并列，记录实际差异。对照视图不是物理建议；普通 SDK 与采样候选不使用归组结果。

### P01–P19 同构建核对与 JSON 筛查入口

[双版本实测](../acceptance/2026-12-12-plan-screen/README.md)及[逐项证据来源](../acceptance/2026-12-12-plan-screen/dispatch-index.json)。workload analyze 的 --soar-explain 现在从已有原始 JSON 计划提取 jsonPlanScreen，按原节点路径筛查，不增加 JDBC 请求。传统行号和 JSON 路径不混用，缺少 select_type 明确说明。两版独立核对会话请求次序、阈值、列错误与权限、可见页、profiling 和 trace。check_live_dispatch.py 关联同一构建的 19 项离线回放和实际采集范围；ERR.003 的字典异常仍为受控回放。V 另需补齐默认 YEAR 对比报告中机器可读的指标来源与单位，不能只依赖验收文档解释。

### V、P12、I06 与 T5 同构建复验

[双版本逐项报告](../acceptance/2026-12-12-release-audit/README.md)更新了上节待办。默认 YEAR 和显式 or2in 使用同一计数来源、范围、单位和有效样本契约；撤权得到不可用原因，不推算提速。P12 增加真实字典变化导致的 1146 对照，错误表不吞掉邻表。I06 扩展到每版 64 个索引对照：#151 的跨表展示仅出现在显式兼容视图，#155–163 区分限定列、未限定列和字典顺序，实际建议仍按真实表绑定。#133–134 独立关闭上游 EXPLAIN 作对照，不能覆盖最初的错误。audit_build.py 校验同构建台账、集成套件、逐版证据及改写输入计数；188 项是可追踪的条目数，不是等价通过数。

### D · 注册示例、隔离规则和字典正反例

[注册表示例与实测记录](../acceptance/2026-12-12-registry/README.md)。从已锁定 SHA-256 的 advisor/rules.go 中按注册键读取 Case，不按 SQL 去重，也不假设示例一定命中自身。新增 `audit_statement_diagnostics.py --corpus registry` 和 `--corpus grammar`，前者覆盖 125 条注册记录，后者覆盖 113 个语法对照。首轮 7 条注册示例有差异，修复了派生表缺别名、逗号错误、保留表名、内联主键后错误的列清单、未完成列定义及以非 ASCII 裸词开头的说明文本。对仅能解析到部分表定义的上游行为，区分依赖完整定义、来自另一套解析器、来自建表文本的检查。静态兼容解析不向在线准入提供改写后的输入。

`check_diagnostic_pairs.py --isolated` 仅在本次对照时忽略非目标编号和独立的解析错误，保留默认全规则回放。若只忽略另外 124 条规则，有 5 个样本还会报告 ERR.000，这不是另一条注册规则。按编号和正反极性关联两次运行，要求等级和位置不变。PlanDispatchIT 另由只读用户通过打包命令复核四对字典诊断，检查 general_log 和表状态。诊断规则、语法示例和物理索引动作不混成一个百分比。

### 写入型 SELECT 的两步预览

[本次双版复核](../acceptance/2026-12-12-write-projection/README.md)更新了先前的 913 结论：原先拒绝的原因是投影中的 NULL 字面量，并非无 FROM 或 UNION ALL。只在元数据投影检查中接受该字面量，不扩大可执行 SQL 的范围。914–917 为本地补充测试，不计入上游的 90 个改写输入。

workload 对本库写入复用投影布局和单次调用的表定义、可见列缓存，先检查所有分支和目标宽度，再发布候选。第二步引用第一步私有版本；目标表在来源投影之前，原目标表名的位置不变。没有已验证的本库元数据时，不额外借用索引检查连接尝试改写。应用侧不执行写入；一次性夹具逐条核对预定 SQL 后才在事务里对照，最终回滚。

### I11 / P17：采样阈值与行数保护

[双版本实测](../acceptance/2026-12-12-sampling-budget/README.md)。对应固定源码 advisor/index.go 的 mergeIndex 和 database/mysql.go 的 ColumnCardinality。请求级配置支持 min-cardinality 与 max-total-rows，后者不允许扩大 CLI 授权。显式兼容时只将已证实超限的列按 50% 参与排序，不复用未知分数；未启用时保持结构建议。固定二进制与 Java 分别建库，按行数上限与最低百分比关联四个对照，另有两个默认策略控制。在通用日志中核对保护请求与聚合次数。保留上游表状态估计与本地有界一致性快照的差异。

### R / countstar：本库 JOIN 和 UNION 的工作负载入口

[合成样本 918–922](../acceptance/2026-12-12-count-blocks/README.md)补充了 901、902、906 的单表对照。SDK 的同一次 COUNT 匹配负责判定保留侧、可补空一侧和 WHERE 证明；工作负载元数据入口先验证每个分支及全部表，再按物理名字缓存同一连接上的表定义。未计数表、未改写分支也检查临时表遮蔽。输入超出普通分析范围、且外连接计数在结构检查时已被拒绝，仍可在没有 JDBC 的情况下输出具体原因。单条规则的元数据许可不授予批量组合或 compare。

I15、I19 早期清单中的限制以本文件实际验收记录为准：同一批建议已经在内存中避让名称，未在数据库预留；动态编号按真实目标分组，不复制固定版拼接库表名导致的错误合并。历史证据索引使用当时的边界说明，不回写归档数据。

### R / P18：SELECT 投影组合

[923–929 双版本对照](../acceptance/2026-12-12-select-projections/README.md)。在元数据回退中仅放行 star2columns 配合 distinctstar、countstar 或二者。读取前校验整条语句和表来源；同一次调用内按物理表复用表定义与可见列，不跨调用存储。按注册顺序重新解析已改写的 SQL，失败步骤不推进证据版本。没有星号时，仅为可独立审核的单一后续规则准备元数据请求。证据校验器的 --require-select-projections 防止两版同时丢失整组用例。不扩大 compare 执行权限。

### D / ALI.001–003：同名别名及转义标识符

[52 个输入前后对照](../acceptance/2026-12-12-aliases/README.md)。固定策略的 ALI.003 改由 QueryExpressionReview 在已有投影、来源和写目标遍历中检查，不构造新的查询块树。普通审核逻辑独立保留。连续反引号在固定诊断分词与离线 AST 上视作标识符的一部分，证据定位仍使用原文。原版本 20 个最终规则集合差异归零。此结果仅限列出的输入。

### D / ARG.004–005、CLA.009：列表谓词与 UNION 排序边界

[103 个输入前后对照](../acceptance/2026-12-12-membership/README.md)。依据固定源码 advisor/heuristic.go 的 RuleIn、RuleOrderByExpr 以及 Vitess Union.walkSubtree，按 AST 身份跳过全局排序项，保留分支内的排序与过滤。排序计算表达式检查复用固定分组回调收集的投影与排序文本，不改变普通审核的查询块判定。专项从 35 条差异降至 0 条，不代表任意表达式格式化等价。

### R / or2in：写语句及 UNION 的显式离线预览

[26 个合成样本](../acceptance/2026-12-12-or-writes/README.md)。单表 UPDATE、DELETE 复用 WriteWhereRewrite 的外层谓词和目标表节点。INSERT/REPLACE SELECT 和 UNION 用原语句分支解析列归属，按输入坐标保存证据。新增形状只适用于显式语义预览，不改变普通 OR_EQ_TO_IN、元数据校验或执行许可。实测为 22 个候选和 4 个不适用对照；不将文本对齐算成写入效果一致。

该构建的 DmlPreviewParityIT 已在两个 MySQL 版本通过。测试夹具用固定摘要锁定原文与两份预期 SQL，18 条写入、4 条集合读取均做三方对照。check_or_writes.check_effects 检查最终行、受影响行数、读取数量及回滚，后续同构建验收如附带该证据则将其列到 or2in 的 previewDmlIds。未开放 workload 执行写入。

### R / sub2join：普通候选和固定版对照

[双版 28 条对照](../acceptance/2026-12-12-subquery-reference/README.md)。普通候选和仅供比较的文本复用成员谓词 AST、作用域检查与输入位置。普通模式按字典校验，显式离线参考模式单独复现固定回调在完整列目录假设下的文本和风险。28 条正常改写三方核对 SDK、CLI 及原文结果；固定回调 12 条结果不同，10 条存在引用错误，不作为优化建议。

### I / T5：物理索引差异与同构建验收

[双版本报告](../acceptance/2026-12-12-index-effects/README.md)。RecursiveCommonIndexIT 用虚拟库独立 schema 验证全部 25 个差异，check_live_indexes.index_effects 验证索引集合、执行计划、结果多重集摘要、语句级检查行数。#148 增加非空控制后仍落后。不能把展示一致算作物理索引建议等价。

### I / R：同表双侧过滤、字典规则再次输入

[双版本实测](../acceptance/2026-12-12-self-join/README.md)。#148 由三个单列改为两个按别名绑定的联合索引，非空控制检查 24 → 7 行。原 25 个差异继续按同一组复测，#148 已属物理一致。字典规则 904–907 的禁用、首次、二次与反例逐项核对；区分准入拒绝和规则不适用，不把拒绝当作二次改写成功。

### I05、I06 / T5：组合外连接与同构建复验

[复验报告](../acceptance/2026-12-12-join-edges/README.md)。原实现有外连接保留侧时提前返回，不再合并同表别名；按别名重排还会打乱多条件 ON 的列序。固定策略复用已绑定的操作数顺序，保留侧只进比较视图；先按连接边与物理表分组，整组已覆盖时允许返回空的完整对照。新增 12 条双版本对照，并检查修复前后实际候选、数据摘要、固定版 DDL 不变。审计现关联 7 组静态回放、字典改写生命周期和 28 项固定版成员查询效果。

### R / or2in：JOIN 上的固定版回调

[20 个正反例与双版结果](../acceptance/2026-12-12-or-joins/README.md)。显式预览复用普通 OR 规则的基础表形状检查和来源绑定，分别在各连接边和查询块处理常量项。固定回调只替换父节点可接收的 OR，直接 ON 根与括号内 OR 分开核对。原始 UTF-16 位置不随前一处替换而偏移。普通优化的类型证明和在线准入不变。

### standard / delimiter：保留隐式列名，识别已有客户端边界

按 AST 查询块定位无别名投影，保留原文；按 token 和间隙区分分组括号、函数调用、引号内容与已有终止符。重复执行不得继续追加。见[修复前后 34 条 CLI 回放和两版 MySQL 标签对照](../acceptance/2026-12-12-surface/README.md)。上游格式化不保证保留列标签，不能只比较规范化文本。

### 同构建双版本复核

[最新逐项验收](../acceptance/2026-12-12-workload/README.md)包含上述格式化与 JOIN 修复，离线两轮 21 份摘要一致，重新执行双版本 30 项集成测试和独立 YEAR、DDL 夹具。固定版展示、实际建议和实测收益分别判断。不能将有效入口数解释为完全等价数。

### 列与键的原文定位、注册回调及双版本验收

[本轮报告与复现命令](../acceptance/2026-12-12-ddl-locations/README.md)。DDL 定位复用已解析 AST 的 token 链，按定义边界区分各列和键，改变位置而非合并建议。349 条输入的 953 条诊断均保留，公开记录碰撞从 79 降到 0。直接回调两轮各 240 次，区分 116 个注册项的成对对照和 2 个未启用项的独立控制。7 个特殊入口不纳入普通回调的分母。重新核对 82 类语句、23 个改写生命周期、21 项索引行为、19 项分派及双版本实测。

## v0.6.3 · 按有效行为而非入口计数

见[同构建证据及差距](../acceptance/2026-12-23-automatic-v063/README.md)。183 项中 116 项限定 CLI 正反例已验证，67 项部分覆盖（7 项特殊诊断、20 项改写、21 项索引、19 项分派）。重点补齐 or2in 多列和 sub2join 内键过滤与无过滤形态；两入口同一原文按交集计，20/58 条完成，净增 10 条、4 种结构。固定原例和目录回放均不外推生产收益；索引与分派仍需按完整必要模式补充证据。

## v0.6.4 · 候选版

使用固定归档、重建件及旧包，设置 MPA_SOAR_ARCHIVE、MPA_SOAR_ORACLE、MPA_V063_JAR。运行 `python3 benchmarks/business-sql/parity/effective_v063.py "$J" --offline-v064`。旧命令按旧合同执行。离线不读人工填写的通过状态。真库收集器的 `--v064` 复用 v0.6.3 夹具，单独检查原 20 项两入口三版本，不把夹具中相对 v0.6.2 的差值当成本版增量。见[当前范围](../acceptance/2026-12-23-soar-effective-v064/README.md)。

新验收在独立检出中运行，指定 MPA_SOAR_BUILD=archive-c12ae96-go1266。完成集成测试、固定回调和表面行为回放后，同一 target 需包含 surface.json、subquery-references.json、ddl-effects.json、soar-v064.json 和各套件原始输出。DDL 参数依次是归档、探针、回放、JAR、输出、固定程序，另传 --soar-build。执行：

```sh
python3 benchmarks/business-sql/auto-optimize/collect_automatic_v062.py --v064 \
  --soar target/soar-v064.json --runs target/automatic-v063 \
  --output target/automatic-v064-summary.json
```

verify_v064.py 复核同一候选构建、单一运行目录、固定来源、元数据正反例与字典请求、双版专项和三版原文计量。离线文件不能代替真库输入。P19 只证明独立回调预览，I05 等保留差异见报告。

## v0.6.5 · 双口径复核

沿用 v064 固定参照、旧包及夹具，增加 MPA_V064_JAR（验收包 SHA 见计划）。AutomaticShapesIT 在设置该变量时对三个版本分别执行同一合成 COUNT 探针，核对旧/新打包命令及 SDK。仅测试夹具显式比较结果。缺探针时 v065 汇总失败。check_fixed_true.py 使用 --soar-build archive-c12ae96-go1266 输出 target/fixed-true65.json；live_ddl_effects.py 另核对索引重命名。其余同 v064。

```sh
python3 benchmarks/business-sql/auto-optimize/collect_automatic_v062.py --v065 \
  --soar target/soar-v065.json --runs target/automatic-v063 \
  --output target/automatic-v065-summary.json
```

effective.rows.status 为固定兼容结论，effectiveStatus 为限定任务结论。counts 下的 compatibility、effective 分别展示 total（183）和 remaining（原 8 项）。原合同发生新差异时停止复核，不自动改分。versions.*.business 的两个入口不可相加；原基准中的 old 与 newlyMeasured 仍指历史实验版本，不是 v065 增量。新增 COUNT 预览独立记录，不加入 58 条分母。

### v0.6.6 — 有效合同与固定行为分开计量

在 v0.6.5 验收环境另指定已核验的 MPA_V065_JAR；自动汇总入口使用
`collect_automatic_v062.py --v066 --runs target/automatic-v063 --soar target/soar-v066.json --output target/automatic-v066-summary.json`。
保留 v065 的原始四态，新增 previousEffective。旧语义的 25 个索引效果对照全部保留；
第 116 条新增的 peers(a) 必须为块 1 的物理候选，实测为第 26 条且固定兼容仍记 MISMATCH。
三版本 effective66 必须来自当前同一包、同一运行的非聚焦夹具。sub2join 只补等价证据，
不把预览升级为自动收益；有序 DDL 仅推演已知结构，非完整虚拟环境。

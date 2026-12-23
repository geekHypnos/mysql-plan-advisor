# MySQL Plan Advisor v0.6.3 设计：让更多 SOAR 原例进入自动比较

2026-12-23 · 待审核，未实施。基线 [v0.6.2 / 20f297d](https://github.com/geekHypnos/mysql-plan-advisor/tree/v0.6.2) · [实施计划](../plans/2026-12-23-soar-automatic-v063.md) · [已发布验收](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/README.md)

## 1. 要解决的缺口

已有兼容预览，不代表程序可以安全执行候选。先回答两个问题：同一条原文在上个版本是否已经可测？如果不能，本版能否在不改变返回结果、权限和默认执行范围的前提下补上？目标是新增可复核的比较，不是增加规则名称或强求提速。

固定 [SOAR c12ae96 的 rewrite_test.go](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/ast/rewrite_test.go)，不追 master。以 [23 项入口](../../../benchmarks/business-sql/parity/current-entrypoints.csv)、[58 条原文及合成对照](../../../benchmarks/business-sql/auto-optimize/automatic-v062.tsv)、[逐例结果](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/automatic-v062-summary.json)为准。版本号、规则名、来源、行号、输入摘要保留，不能换投影或改参数凑覆盖。

|自动实测口径，每个 MySQL 版本|原文数|完整计量|安全拒绝|未试|
|---|---:|---:|---:|---:|
|上游 or2in / sub2join / having|13|3|0|10|
|项目 JOIN 扩展|20|3|5|12|
|项目子查询扩展|25|2|6|17|
|合计|58|8|11|39|

8/58 中有一个空集，计量不等于推荐。另 11 条合成样本不并入。90 条离线回放、兼容预览的 50 条标准化一致和 8 条原样返回都不是这个分母。39 条未试不等于 39 个实现缺陷。已拒绝的样本也不一律永久排除。

### 1.1 23 项改写逐类处置（不是对齐率）

|SOAR 注册名|本版决定与理由|
|---|---|
|or2in|优先补上游单表多列 OR；已验收的 JOIN 不改 ON/WHERE 作用域。|
|sub2join|只扩大正向 WHERE IN 的内层过滤和无过滤情况。固定上游星号、否定原例作为拒绝对照，不能用项目扩展替代。|
|having|218/222/226 已测，保留有序结果、原 WHERE 括号、精确文本域回归。|
|star2columns、distinctstar|保留字典/预览能力；星号展开要证明列序、不可见列、标签、宽度和唯一性，本版不新建投影绑定机制。|
|countstar、alwaystrue、rmparenthesis、orderbynull|保留现有受限实现。可空计数、三值逻辑、运算优先级和顺序语义不能由样本相同来证明，暂不扩展。|
|unionall|不能假设分支互斥或无重复；不把改变重复行数的改写送入自动比较。|
|standard、delimiter|序列化或分隔符，不计查询性能改写。|
|dml2select、insertcolumns、dmlorderby、mergealter、innodb、autoincrement、intwidth、truncate|沿用审核、元数据或离线预览，不把访问预览当写入等价，不执行 DML/DDL。|
|innull、or2union、join2sub|固定版空操作，保持原样，不虚报新增。|

### 1.2 冻结的优先样本

编号 go 为上游行号，semi 为 [25 条上下文文件](../../../benchmarks/business-sql/parity/direct/subquery-contexts.txt) 的 1 起始行号。下表是目标，不是新版本实测结论。

|优先级|原文|预期与计数|
|---|---|---|
|P0 A|go720、734、738、742、746|720 先用 rows 验证既有能力。734 保留单项并合并另一列；738/742/746 两组分别合并，括号变体只算一个结构。|
|P0 B|semi9、25、12|内层同键整数等值 OR（不同值序只计一个结构），或原有整数 IN 列表。内层谓词原样保留，不能叠加第二次 or2in。|
|P0 B|semi1、2、4、17|无内层 WHERE；先试旧 semi、semiKeys。原限定方式、显式标签和分号均不得手工改掉。旧 semi 已能处理的只记回归。|
|负控|go725、730、508、513、518；semi3、15、18、19、20、21、24|不等式混合、IS NULL、星号、否定和未经证明的相关条件均不得自动执行。这里只限定新入口，不删除已有离线预览。|
|延后|semi5、7、8、10、11、13、14、16、23；所有未放行 JOIN|DISTINCT、外层残余过滤、其他内层操作符、排序、EXISTS、外连接 ON、多表重绑定分别留缺口。先做原文基线，不以提前扩大范围消除失败。|

全 58 条逐项核对，未改变的旧入口也跑基线。旧 11 个拒绝中 semi9 允许变为可测，其余不得无故放宽。既有 semi 的别名路径若已能处理某例，不为统一入口重写该路径。

## 2. 最小实现

只复用现有解析、列绑定、候选签发、计量和报告。A 和 B 各生成至多一个候选，互不组合。不上通用重写框架、递归优化器、成本模型或新配置层，不引入 SOAR 运行时依赖。

### A. 单表按列分组的 OR

现状：OrToIn.replacement 已按绑定键分组；OptimizationCandidates.sameInteger 为默认 rows 要求所有项是同一列。不要直接删除该保护，否则旧命令会自动执行更多 SQL，且 rows 的公开输出与受限形态不同。

选择：只增加一个显式 `--auto-shape orKeys`，沿用 AutomaticShape.expanded 和受限输出，不扩展默认 rows 或把无 JOIN 的 SQL 塞入 joinKeys。若基线已覆盖所有目标则取消此入口。单列已有 rows 能力不算新增；orKeys 也可承接同格式的单列回归。

- 仅单查询块、单张无库名前缀、无别名的持久 InnoDB 表；1–8 个无别名直接列，WHERE 整体仅为一个 OR 区域。拒绝 DISTINCT、JOIN、子查询、排序、分组、截断、变量、函数、锁及额外 AND。沿用 SelectGuard 逐 token 校验，不对原文做正则替换。
- 只准 2–16 个直接列 = 非负整数字面量，最多两列，至少一列重复。逐项证明同一块和物理表，按绑定列身份分组；每个整数用该列自己的有符号/无符号域检查，不要求不同列同类型。未知、溢出、字符串、NULL 常量、表达式和源 IN 列表拒绝。可空列允许。
- 预检仅确定形态与引用集合。在线复用 SqlRules.Matches.orToIn 唯一结果、位置和已有候选生成逻辑，不重复遍历找第二套匹配。按首次出现顺序排组；单项保留等值，重复组保留原值次序、重复次数，列间仍为 OR。重新解析 Q1，核对 FROM、投影、每组列与值序列、完整 WHERE、无新增尾句；只校验物理表集合不够。
- 等价依据：纯整数等值析取可按 OR 的结合律与交换律分组；单列 IN 与原析取同真值，列为 NULL 时仍为 UNKNOWN。禁止将不同列的值塞入同一 IN，也不能将组间 OR 改成 AND。

例（go738，展示格式不参与指纹计算）：

```sql
SELECT country_id FROM city WHERE col1=1 OR col2=1 OR col2=2 OR col1=3;
SELECT country_id FROM city WHERE col1 IN (1,3) OR col2 IN (1,2);
```

### B. 复用 semiKeys，不增加第二个子查询入口

原有外层 WHERE 必须为整个正向单键 IN，外层、内层分别一张不同表。保留原来一至两个简单比较的 AND；仅增加以下互斥形态，不能任意嵌套：

1. 无内层 WHERE。仅内层允许缺失；不要向 MembershipJoin.conjuncts 传 null。groupedKeys 的过滤参数传 null，Q1 同样不得有内层 WHERE。
2. 两项同一内键的直接整数等值 OR，或该键 IN (2–16 个非负整数)。只剥无语义的单层包裹，不把 OR 当 AND 展平。禁止 NOT、NULL、跨列、外层引用、混合 AND/OR、隐式类型转换。沿用 MembershipJoin.filter 的绑定限定输出，不额外改写内部 OR。
3. 内键和外键须同整数域、符号一致；逐字面量检查范围。未限定列必须实际存在于所属块，不能回退绑定到外表。表别名不得遮蔽或碰撞 mpa_keys。保持投影、显示标签、内外键对应及去重位置。原有 semiKeys 案例不受新分支的单键过滤限制。

```sql
SELECT id FROM t1 WHERE id IN (SELECT id FROM t2 WHERE id=1 OR id=2);
SELECT t1.id FROM t1 INNER JOIN
  (SELECT t2.id FROM t2 WHERE t2.id=1 OR t2.id=2 GROUP BY t2.id) AS mpa_keys
  ON t1.id=mpa_keys.id;
```

先过滤再按内键分组，避免内表重复放大外表；不对外表去重。正向 WHERE 只保留 TRUE，NULL 与空内集均不产生错误匹配。不能将此证明用于 NOT IN、SELECT 列中的布尔值或外层 OR。Q1 复核内层过滤树、限定名、操作符、常量序列、GROUP BY、ON 和投影；不只比较 SQL 字符串。若支持某种写法需改动全局表达式语法，先停该子项并复审。

## 3. 入口、安全及报告

- 使用现有 compare 或 workload --mode compare，必须显式 --auto-optimize、--isolated-readonly 和指定形态；不得联用 replay、双库、索引实验或写操作。workload 只接受目标配置中独立授权的实值样本，不以归一化指纹替代。无效语法、未绑定参数及无授权先拒绝，不发业务请求。
- 借用连接不改变事务状态；CLI 使用专属只读快照。复用持久表证明、临时表遮蔽检查、元数据锁、定义复核。签发仅限本次连接的一条 Q1，跨连接、篡改、失败或重复消费失效。新形态不执行 EXPLAIN ANALYZE，不自动应用改写。
- 沿用 10000 字符/512 token、8 列、单字段 256 字节、10000 行、总计 2 MiB；每模板预热一对和正式八对，最多 18 次业务执行；Top 1–10、整批 180 次/120 秒，服务端 5000 ms，JDBC 最多 5 秒且不超过剩余整秒。超时独立废弃连接。新场景不新增业务查询做一致性核对。
- 保留候选中的 soarRule、edits、planNotes、计划块与选键证据。沿用 OR_EQ_TO_IN / POSITIVE_IN_SEMIJOIN。不能生成、不能验证、结果不同、无收益和证据不足分别显示；先复用现有原因码，只有无法指明操作时才加固定原因和下一步。公开报告不写 SQL、库表、索引名、行和原始错误；完整 Q0/Q1 仅存新建私有文件。
- 逐轮比较类型化行袋、重复次数、NULL、列序、标签及类型。相同连接、完整 SQL_TEXT 和新 EVENT_ID 才接受服务器计数。保留估算与整句实测的区别，不能配对时并列。沿用 6/8 胜、耗时中位数至少减少 1 ms 且 10%、检查行中位数不增加。空集、告警、截断、结果不同、计量不全无赢家。0 推荐可接受，不能把扫描减少直接当成提速。

## 4. 完成标准与止损

每版独立对比同一输入、数据及授权。对 58 个身份以集合计算：旧可测、现可测、新增、回退、安全拒绝、未测；额外区分原未测但旧版可测。完整计量要求 Q0/Q1 一致且计量齐全，空集另标。按原文计覆盖、按冻结结构计新增、按非空完整模板计推荐与明显回退。两入口、版本、参数、括号、纯限定名或别名差异不重复加分。

若 12 条全部通过且旧 8 条不回退，固定集合将从已证实的 8/58 变为至少 20/58（上游 8/13、JOIN 3/20、子查询 9/25）。这是已验证覆盖目标，不能把增加的 12 条全部当成新增代码能力。

目标：每版上述 5 条上游 OR 和 7 条项目 IN 原文均双入口完整计量；另保留原 7 个锚点及 13 条专项正例。新增非空结构至少 4 个（多列 OR 两类、内层 OR 与 IN 各一类），其中至少 2 个来自上游原文。无过滤只作补齐和回归，不依赖它冲门槛。发布要求无旧路径回退、无误推荐、无隐私或越权问题。先由 T27 判定目标是否成立；如已由旧版覆盖、参考行为不符或成本过高，提交差异复审，不能换例或降低阈值。下一版再评估星号、外层残余条件、其他 JOIN 和分组，不在本版预埋空开关。

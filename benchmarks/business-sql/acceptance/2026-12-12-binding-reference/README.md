# 同表别名和集合分支索引对照 · 2026-12-12

构建 SHA-256：`e1b392fee4d3110431e44f6c543ec0ff6a0370ffbccb17077db3fda4c4891c64`；固定 SOAR c12ae96；外盘 mysqlqa：[8.0.20](8.0.20.json)、[8.0.44](8.0.44.json)。每版 55 个输入，前后两次同一源快照、相同 SQL、物理索引和上游 IDX 输出；无源表变化。前测用上一版 JAR，新增用例首先在 #145 失败。

|口径|一致|有差异|不可比较|
|---|---:|---:|---:|
|只读 catalogTables 物理建议|35|18|2|
|对照视图（包含物理结果未变化的样本）|52|1|2|

- #111、112、139–144：额外纳入 additionalFixedReferences。只用于固定版对照。
- #114、115、145、146、148、149、152–154：使用 fixedReferenceView **替代**物理列表做对照。同一张表按连接边或顶层过滤条件归组，保留来源别名与块编号。#146 和 #149 验证 b,a 顺序，#148 验证 ON 和 WHERE 是不同的键。#147、150 重复列不产生额外键。
- #151：tickets.a 与 peers.b 分属不同表，固定版却展示 tickets(a,b)。Java 保留两个独立建议，未将 peers.b 当作 tickets 的条件，明确记差异。
- #133、134：固定版输出 ERR.002，不可比较，不计入 52。

运行 mvn -o package（1857 项）及外盘预检后的 mvn -o -Pit test-compile failsafe:integration-test failsafe:verify -Dit.test=RecursiveCommonIndexIT（4 项），另用 parity/test_live_indexes.py 检查版本、构建、来源、列顺序和标记。专项测试，不替代发布构建的全量回归。

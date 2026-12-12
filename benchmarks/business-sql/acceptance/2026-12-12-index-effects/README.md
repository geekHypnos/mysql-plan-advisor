# 固定 SOAR 同构建回归与索引实测

固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b；JAR SHA-256 `569b926baec89da00f484a8a55792d5f645fb1afd99b7a424b1c1b7f37e5c757`。仅归档合成及公开样本的脱敏证据，不包含 JAR。

[全量集成](integration.json) 15 个套件 30 项成功，未跳过。[离线回归](regression.json) 1,037 个输入核对编号与等级，另有 116 对隔离用例；[两次回放](offline-repeat.json) 对照 21 份文件摘要。[188 项逐行证据](evidence-index.json)是功能索引，不是通过率。固定策略不启用 JOI.003、JOI.004，innull、or2union、join2sub 在固定版无实际改写。

## 索引

[8.0.20](8.0.20-catalog-boundaries.json) 和 [8.0.44](8.0.44-catalog-boundaries.json) 的 cases 各 64 项，物理建议 37 一致、25 不同，另 2 项固定版报 ERR.002。后两项单独禁用上游 EXPLAIN 后索引一致，不能改记原结果。仅供对照的展示口径为 62 一致、2 不可比，不会用于建索引。

indexEffects 对每项差异在一次性虚拟库的独立 schema 重建三套表。baseline 仅有主键和 covered(a,b)，fixed 另建固定版建议索引，physical 另建本项目建议索引。仅夹具管理员按限定表列重建索引，不执行外部 DDL 文本。每表 1,000 行，含 NULL、重复值。普通 EXPLAIN 不强制索引；按同一线程的 SQL_TEXT 核对 Performance Schema 语句级 ROWS_EXAMINED。结果为单列整数，按保留 NULL 和重复的多重集比较。单次 serverMs 仅供复核，不据此断定速度提升。

两版各 25 条结果均一致。与 fixed 比，physical 在 14 条上检查行数更少，10 条持平，1 条更多。#115 的 UNION ALL 从 1,004 降至 13。#111 两套建议都从原始 2,000 增至 4,799，不能据此推荐直接上线。#148 自连接中，固定版采用 (a,b) 和 (c,a)，本项目按连接和过滤分别推荐单列，检查 20 行而非 4 行；原夹具无结果。

## 改写

[90 个输入](rewrite-inputs.json)中，4 个文本相同、41 个仅词法差异、19 个上游无实质变化、10 个另有显式预览、2 个无效分组拒绝、4 个语义不等价，另有 8 个上游无输出、2 个 CLI 报错。详见[逐规则结果](rewrite-index.json)。[子查询对照](subquery-references.json)与[两版](8.0.20-subqueries.json)[真库证据](8.0.44-subqueries.json)分开记录普通改写和非等价固定版预览。

独立 YEAR 样本每版 300,004 行，交错 8 对，结果相同的 74 组；全表扫描变为 ix_trip_day 范围扫描。以下中位数不是索引差异组的收益。

|MySQL|检查行数 原 → 新|服务器耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|37.703 → 3.864|
|[8.0.44](8.0.44.json)|300,004 → 5,477|30.437 → 2.951|

## #148 非空结果追加复测

全量集成完成后，同一 JAR 另跑 RecursiveCommonIndexIT#catalogBoundaries。每表增加 3 行，构造同一个 y 匹配两个 x 的情况。[8.0.20](8.0.20-matching.json)、[8.0.44](8.0.44-matching.json) 均返回 1001、1002，三组检查行数分别为 2,006、7、24。差距可复现。后续应在同一查询块同一别名内组合等值过滤列和连接列，并核对已有前缀键，不能把所有别名或 UNION 分支的列合并。

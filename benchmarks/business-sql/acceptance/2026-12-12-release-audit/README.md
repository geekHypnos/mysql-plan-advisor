# 固定 SOAR 同构建验收 · 2026-12-12

**验收范围：**固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b 和 JAR SHA-256 `f9d900609d352f91a3e942fb5b32b19234ed026d2f20557dbe8ef63bc6f9b6fd`。两个一次性 MySQL 版本使用同一套合成夹具，外盘 mysqlqa，数据在 tmpfs。归档没有原始通用日志、授权、私有报告或 JAR。

[188 项逐行证据](evidence-index.json)按 125 个诊断编号、23 个改写名、21 项索引行为、19 项分派能力列出。它是索引，不是通过率：183 项有 workload 入口；JOI.003、JOI.004 在固定策略未启用，innull、or2union、join2sub 为上游空操作。命令可调用不等于任意输入等价。

## 诊断与改写

- [离线回放](../../parity/acceptance-balance.json)的 349 个输入逐条比较最终编号集合和等级。重复本地位置不按多条上游规则计算。[诊断正反例](../../parity/release-rows.json)包括 114 对单条件、2 对特定配置和 7 对特殊通路。未把上游无效或未启用的项计为本地命中。
- [改写取证](rewrite-index.json)覆盖 23 个注册名，并结合 [DDL 副作用](ddl-effects.json)与 [90 个输入的离线结果](rewrite-inputs.json)区分完整候选、不适用、上游无输出、语义差异和拒绝。不能将预览算作已执行的等价改写。例如 unionall 会保留重复，truncate 不能回滚，删除 UPDATE 排序会引起唯一键冲突；这些只在固定夹具中验证，不向 workload 增加写权限。#913 的常量集合操作补列仍未获支持，不能把拒绝说成等价改写。

## 索引

[8.0.20](8.0.20-catalog-boundaries.json) 与 [8.0.44](8.0.44-catalog-boundaries.json) 每版 64 项，包括一个阳性控制。以下按同一组输入分别给出两种视角，不相加。

|口径|一致|差异|上游错误不可完整比较|
|---|---:|---:|---:|
|实际物理建议|37|25|2|
|固定版展示（仅供对照）|62|0|2|

- 物理候选按真实表、别名、连接边和块分别绑定。25 个差异包含 8 个外连接、9 个同表多绑定、8 个跨表未限定列的展示差异。额外参考或替代展示不用于采样、替换、DDL 执行或收益判断。
- #151、155、158–163：固定版数据库字典的同名列结果复用最后一个对象，没有 ORDER BY。仅在确认多表顶层 UNION 的简单未限定过滤列时读取字典，校验实际可见列集；展示同时保留真实表、别名、块、显示表和顺序未保证标记。#156、157 使用表名或别名限定后不走此分支。两次运行同一构建的物理候选和展示相同，不承诺任意环境下行序稳定。
- #133、134：原始上游输出带 ERR.002，不改写成成功。只读账号独立普通 EXPLAIN 报 1142，夹具管理员普通 EXPLAIN 有结果。另用同一 SOAR 关闭 EXPLAIN 的独立对照，两条索引建议均一致。上述证据不等于上游虚拟库回退时的错误也是 1142。
- 两版本的源表定义与行快照均未改变。需要试建键和验证失效的操作只由夹具管理员在临时实例执行。

## 分派与实测

[19 项分派证据](dispatch-index.json)区分 CLI、SDK 回放和额外的真库观察。P12 使用进程内 CLI、真实 MySQL 和受控时序：在 SHOW INDEX 前管理员改名，驱动返回 1146，失败表标 ERR.003，仍报告邻表重叠键；进程退出码为 1。P01–08 通过服务器通用日志核对普通 EXPLAIN 与会话收集的次序。P13 仅复用已准入预热；P14 只读普通 EXPLAIN trace。

[8.0.20 计数](8.0.20-counters.json)和[8.0.44 计数](8.0.44-counters.json)覆盖 YEAR 及 or2in 的授权和撤权对照。撤销夹具账号的性能历史读取权限后仍比对结果；有效样本为 0/8，值、差值与提速比为 null，拒绝将结果一致误报为性能改善。

### 公开 YEAR 查询复现

固定 300,004 行合成数据，同一条公开查询形状；将 `YEAR(trip_day)=2021` 改为 `trip_day >= '2021-01-01' AND trip_day < '2022-01-01'`。两版均返回相同的 74 组结果，普通计划从 ALL 变为 ix_trip_day 上的 range。预热后交错执行 8 对，以下为语句级实际计数和服务器耗时中位数，不是计划估算，也不代表业务库收益。

|MySQL|ROWS_EXAMINED 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|36.622 → 3.695|
|[8.0.44](8.0.44.json)|300,004 → 5,477|27.858 → 2.845|

### 判定与复查

Java 单测 1,862 项、[集成测试](integration.json) 15 套 30 项，无失败、错误或跳过。离线改写 90 项中，4 项完全一致、41 项词法一致、31 项无本地候选、8 项上游无输出、4 项不同、2 项 CLI 报错。词法一致不证明等价，无候选也不等同于缺少 31 条规则。4 项不同均为 alwaystrue；[8.0.20](8.0.20-fixed-true.json) 与 [8.0.44](8.0.44-fixed-true.json) 实测默认保留原结果，显式预览复现上游改变结果的行为。#913 在固定版 ast/rewrite.go 的 RewriteInsertColumns 中也没有 Union 投影计数分支。

当前构建通过上述范围的回归，不宣称所有物理建议、默认改写与 SOAR 等价。以下从 benchmarks/business-sql/parity 执行，SOAR_ARCHIVE 指向固定提交源码包，JAR 必须与报告散列一致。历史复核需同时检出本次 parity 台账。

```sh
d=../acceptance/2026-12-12-release-audit
j=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
python3 check_live_indexes.py --union "$d" "$j"
python3 check_live_dispatch.py "$d" "$j"
python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$d" "$j"
python3 audit_build.py "$d" "$j" | diff - "$d/evidence-index.json"
```

### 离线复测与改写差异归因

同一构建分别用两个新输出目录运行两次 `replay_balance.py`。[18 对文件的 SHA-256](offline-repeat.json) 全部一致，包括 349 条诊断、90 条改写、14 份控制和两份台账。该重复性只针对离线回放，不要求真库时延相同。

[逐行归因](evidence-index.json) 的 rewriteOutcomes 按输入行号关联[显式规则对照](../../parity/balance-controls/rewrite-residuals.json)及两版真库证据。默认无本地候选的 31 项拆分如下：

- 8 项固定版也未改变原文，11 项仅有词法层面差异。
- 10 项离线缺字典，显式模式可生成预览；提供对应字典后，having 3 项、distinctstar 2 项、or2in 5 项在两版夹具的列名、类型和行结果一致。
- 2 项原 SQL 本身被 MySQL 拒绝：#329 分组序号指向聚合表达式，#333 限定名无法解析。不记为等价通过。详见 [8.0.20](8.0.20-metadata-rewrites.json)、[8.0.44](8.0.44-metadata-rewrites.json)。

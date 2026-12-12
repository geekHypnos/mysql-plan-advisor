# 计划筛查与动态分派：双版本回归

JAR SHA-256 `5b8fb2cb3fe4fc83f5aff7913f6ad2f577c50fde15aef568478febda7e28fa9a`，固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b。仅在外盘 mysqlqa 的一次性实例执行，测试行放在 tmpfs。版本取自 SELECT VERSION()。归档不含连接配置、授权、私有报告或原始日志。

## 动态分派

[19 项证据索引](dispatch-index.json)中的 replay 表示同构建对照的离线证据；dualMysql 记录额外的真库覆盖，不是逐项通过标志。P09、P15、P16、P18 主要为离线策略，不把固定回调或 JDBC 回放写成两版真库等价。

- P01–P08：[8.0.20](8.0.20-plan-dispatch.json)、[8.0.44](8.0.44-plan-dispatch.json)。每版 6 种配置。通用日志只保留必要请求的类型和顺序，不是全部 JDBC 往返数。默认只发 JSON EXPLAIN；显式开启后另发 TRADITIONAL EXPLAIN，读取 JSON 筛查不再提交 EXPLAIN。会话开关开启时，SHOW WARNINGS 紧随传统 EXPLAIN，其后再取 Last_query_cost。两个版本单表都估算 4 行，行数阈值 3/4 命中、5/0 不命中；成本等于阈值不告警。多表计划第一行不报空 ref 和高 filtered。JSON 不猜 select_type，不以传统行号代替 JSON 节点路径。
- P10–P12：隔离 DDL 失败检验 1824、1061、1064 与清理结果；普通 EXPLAIN 的权限不足 1142、列错误 1054、排序规则冲突 1267 保持阶段可区分。部分可见页只枚举 2 张可见基础表，未列出的表不计入失败；一张只有不完整信息，另一张仍能报告重叠键。真正的 ERR.003 读失败由受控字典回放验证，不把不可见表冒充读异常。
- P13、P14、P19：[8.0.20 预热与副作用](8.0.20-observations.json)、[8.0.44 预热与副作用](8.0.44-observations.json)；[8.0.20 trace](8.0.20-catalog.json)、[8.0.44 trace](8.0.44-catalog.json)。PRO.001 仅取已准入原 SQL 的预热。TRA.001 仅对普通 EXPLAIN 取 trace。删除常量分组可将空输入从零行变成一行，夹具管理员独立验证，程序只提供不可执行预览。
- P17：本轮在线实测计划选项；DDL 策略、阈值、黑名单和冲突见同构建 [离线账本](../../parity/acceptance-balance.json)。未声称支持 SOAR 任意 YAML 配置。

## 索引与改写

[8.0.20 索引矩阵](8.0.20-catalog-boundaries.json)与[8.0.44 索引矩阵](8.0.44-catalog-boundaries.json)每版 55 例。物理建议 35 一致、18 差异、2 不可比较；仅在单独的兼容展示口径下为 52 一致、1 差异、2 不可比较。#151 不混合不同物理表上的列；#133、134 上游另报 ERR.002。[23 项改写索引](rewrite-index.json)含非等价预览、原文无效、上游无操作和拒绝场景，不能将条目数当作等价优化数。

## YEAR 公开样本复测

300,004 行合成数据，74 组结果一致，8 对交错实测。执行计划由 ALL 变为 range，使用已有 ix_trip_day。以下为 performance_schema.events_statements_history 的语句级 ROWS_EXAMINED 和 TIMER_WAIT 换算的服务端毫秒中位数，非节点估算值。独立连接另行复核。不要跨版本比较绝对耗时。

|版本|实查行数|服务端耗时|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|36.859 → 3.687 ms|
|[8.0.44](8.0.44.json)|300,004 → 5,477|28.331 → 2.900 ms|

注意 observations.json 是另一组小表测试：两版均减少两行实际检查，但耗时中位数反而略升。程序报告“本次未测得提速”。不能把索引命中等同于实测提速。

## 复核

运行 mvn -o package（1858 个单测），外盘预检后执行 mvn -o -Pit test-compile failsafe:integration-test failsafe:verify（[15 套件 30 项](integration.json)，零失败、零跳过）。使用同一 JAR 运行 replay_balance.py、dual_workload.py、live_ddl_effects.py。以下复核在 benchmarks/business-sql/parity 运行，需原构建及固定源码归档；重打包后若构建哈希不同需重采。

```sh
D=../acceptance/2026-12-12-plan-screen
J=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
python3 check_live_dispatch.py "$D" "$J"
python3 check_live_indexes.py --grouped "$D" "$J"
python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$D" "$J"
```

结论：本构建专项和回归通过；有明确的上游差异及仅回放覆盖的路径，不是 SOAR 全量等价证明。

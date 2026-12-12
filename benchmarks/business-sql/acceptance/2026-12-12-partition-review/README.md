# 分区表诊断修复后双版本验收 · 2026-12-12

同一 JAR SHA-256：`aed3d006fce468d670b1274b5dfa339dbebb63cfb7322a06bd45c564a0c42866`。固定 SOAR c12ae96。外盘 mysqlqa；测试数据在一次性实例 tmpfs。运行 `mvn -o package`，然后在外盘预检通过的环境运行 `python3 benchmarks/business-sql/public-cases/percona/live-year/dual_workload.py` 和 `mvn -o -Pit failsafe:integration-test failsafe:verify`。仅保留合成数据、公开 SQL、计划和汇总，不保留权限、连接设置及原始 XML。

| MySQL | 实扫行数中位数 | 服务端耗时中位数 | 递归索引建议 |
|---|---:|---:|---|
| [8.0.20](8.0.20.json) | 300,078 → 5,551 | 38.442 → 3.995 ms | [6/6 + 阳性对照](8.0.20-recursive-index.json) |
| [8.0.44](8.0.44.json) | 300,004 → 5,477 | 29.680 → 3.107 ms | [6/6 + 阳性对照](8.0.44-recursive-index.json) |

公开 YEAR 查询在 300,004 行合成数据上，每版预热一对、交错测量八对。两端均为 74 组相同结果，独立会话核对结果和实际扫描行数。普通计划均从 ALL 转为 range，使用已有 ix_trip_day。不要跨平台比较绝对耗时。递归索引对照为 47、48、66、67、69、73；没有执行建议 DDL。

首轮 8.0.20 通过，8.0.44 Java 退出 1，未留存足以确认原因的错误信息。增加宿主端口握手版本预检后从头重跑两版，表中仅列第二轮。预检不发送凭据、不重复执行 workload。另有 [12 个集成测试套件共 21 项](integration.json)，0 失败、0 错误、0 跳过；不是每个测试都参数化了两个版本。

结论：这批样本与回归通过；不将样本结果外推为所有 SQL 的收益或 SOAR 全量等价。

## 建表与写操作改写：固定回调、Java 私有预览和实际结果

[双版本 DDL 与 DML 证据](ddl-effects.json)与上文 JAR 相同。每版只在禁用网络、不发布端口的一次性容器内执行固定测试语句。每个候选从打包 workload 的私有报告获取，先比对常量白名单，再分别执行原文、固定 SOAR 输出与本地预览。两版均得到下表结果。这里的 `equalsFixed` 只比较预览和固定版，**不表示与原文等价**。

| 规则 | 原文 | 改写后 | 结论 |
|---|---|---|---|
| innodb | MyISAM 回滚后保留 2 行 | InnoDB 回滚后保留 1 行 | 事务行为变化 |
| autoincrement | 首行编号 12 | 首行编号 1 | 列自增属性仍在，编号变化 |
| intwidth | INT(5) | INT(10) | SHOW CREATE 和首行一致，DECIMAL(8,2) 未变；ZEROFILL 不改 |
| dmlorderby | 主键 1、2 按降序加一，得到 2、3 | 去掉排序报 1062，仍为 1、2 | 无 LIMIT 也可能产生唯一键冲突 |
| truncate | DELETE 影响 2 行、触发 2 次，回滚后 2 行，下个编号 14 | 影响 0 行、触发 0 次，回滚后 0 行，下个编号 1 | 不能作为等价优化执行 |

固定版的 8 条 CREATE 样本都只有未建键的自增列。两版执行原文、固定回调输出和 Java 输出（无候选时保留原文）均报 1075，不以相同错误认定建表成功。另用有主键的有效对照实测建表行为。三项 CREATE 规则的固定 CLI 不打印输出，因此直接调用固定版 Go 函数，原始 8 条逐条核对 Go 测试预期；其余两项用固定 CLI。

复现：在固定源码的 GOPATH 包内编译 [create_rewrite.go](../../parity/direct/create_rewrite.go) 为探针；本轮使用 GOARCH=amd64、CGO_ENABLED=0、GO111MODULE=off。用同一构建完成离线 replay_balance.py 后，在配置好外盘 mysqlqa 的环境运行：

```sh
python3 live_ddl_effects.py "$ARCHIVE" "$PROBE" "$REPLAY/rewrites.json" "$JAR" "$OUTPUT" "$SOAR" --java "$JAVA_HOME/bin/java"
```

[离线改写开关对照](../../parity/balance-controls/rewrite-lifecycle.json)另核对七项单语句风险改写：未显式接受时必须返回 SEMANTIC_CONSENT_REQUIRED，明确接受后的候选也只能标记为不可执行的语义变化预览。

## 改写实测补充：23 个注册名的证据位置

[逐项索引](rewrite-index.json)中的 source 是两版文件名的后缀（ddl-effects 为双版共用文件）。索引只表示有观测记录，不是 23 项等价通过。JAR 与上文相同。最初的 21 项集成测试统计不包含新增的 SelectEffectsIT；本次另跑下列五套测试，两轮各 10 项、0 失败、0 跳过。两轮 10 份 JSON 除 OR 改写的实测服务端耗时外一致，保留后一轮。先前 5 项 DDL/DML 对照独立计数。

|证据|8.0.20|8.0.44|核对内容|
|---|---|---|---|
|SELECT|[报告](8.0.20-select-effects.json)|[报告](8.0.44-select-effects.json)|17 个输入，含 3 个上游空操作规则。对比列标签、JDBC 类型、保留 NULL 的结果多重集；原文有确定排序时再比顺序。|
|字典改写|[报告](8.0.20-metadata-rewrites.json)|[报告](8.0.44-metadata-rewrites.json)|12 条固定输入、3 条独立对照、10 条本地路由。原始 329 和 333 无效，不能计入结果等价。|
|写转读|[报告](8.0.20-preview-dml.json)|[报告](8.0.44-preview-dml.json)|7 个只读预览与固定版同行同列；独立事务执行原写入后回滚，预览行数不代表写入影响行数。|
|恒真过滤|[报告](8.0.20-fixed-true.json)|[报告](8.0.44-fixed-true.json)|4 个反例的默认候选均与原文同为 3 行，显式兼容预览复现上游 0 或 1 行的变化。|
|合并 ALTER|[报告](8.0.20-mergealter.json)|[报告](8.0.44-mergealter.json)|原文与本地预览在独立库逐阶段比 SHOW CREATE 与行数据；未据此声称所有上游 ALTER 均可合并。|

- SELECT 的 17 条输入中，7 条生成候选，10 条保留原文。原文、固定版和本地输出在同一只读快照核对。第 3 条 UNION 去重后 5 行，改成 UNION ALL 后 12 行（含两条 NULL）；只与固定版输出一致，绝非等价优化。其余 16 条样本结果相同。带注释的格式化对照保留原文，不以语义相同冒充文本相同。
- 写入仅由一次性库的测试管理员执行，程序账号只有 SELECT。909 多行 VALUES、910 从表读取的 REPLACE SELECT、911 生成列 DEFAULT 分别影响 2、3、2 行；检查存储值和回滚。8.0.44 另查不可见列默认值，8.0.20 不测该语法。912 列数不足，原文报 1136，拒绝候选。913 不带 FROM 的 REPLACE SELECT 常量 UNION ALL 仍为 UNSUPPORTED_ONLINE_SHAPE，不能算补列成功。
- 首次扩展写入用例时测试建表缺失，导致未确认持久表；补齐独立夹具后复跑。913 和从表读取的 910 分开记录，未将不支持的原始输入替换成通过输入。

复现：外盘预检后在项目根目录运行（使用已打包的同一 JAR，固定版 SOAR 由测试资源快照提供）：

```sh
mvn -o test-compile
mvn -o -Pit -Dit.test=SelectEffectsIT,MetadataRewriteParityIT,DmlPreviewParityIT,FixedAlwaysTrueIT,SoarParityIT failsafe:integration-test failsafe:verify
cd benchmarks/business-sql/parity
python3 freeze_select_effects.py "$SOAR" | cmp - ../../../src/test/resources/fixtures/soar-select-effects.json
python3 check_live_rewrites.py "$ARCHIVE" ../acceptance/2026-12-12-partition-review "$JAR"
```

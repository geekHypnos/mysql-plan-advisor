# 运维扩展 · 双版本验收记录

工作区构建，不等于公开发布。与[自动优化验收](../2026-12-12-auto-optimization/README.md)是不同的构建和测量轮次。[脱敏证据](controls.json) · [复核命令](../../../../docs/operations-plan.md)

- 离线构建：Java 1960 项，Python 35 + 84 项，均通过。打包后独立运行慢日志全链路、CI 退出码与本地 Chromium 三项验收，均通过。
- 外盘专用 mysqlqa、临时数据库、合成数据；MySQL 8.0.20 / 8.0.44 共 17 个套件、34 项通过，0 失败、0 错误、0 跳过。8.4.4 未纳入本报告，完整三版检查因缺少 CompatibilityIT 如期拒绝。
- DATE 等值改为半开范围，同一 ix_created_at 从 index 变成 range，结果一致，两版实际检查行数中位数均从 12000 降至 2。8 对正式轮次的服务端耗时中位数如下，非端到端时间。

|MySQL|原文 ms|改写 ms|程序判定|
|---|---:|---:|---|
|8.0.20|1.478113|0.200793|RECOMMENDED|
|8.0.44|0.998298|0.105480|NO_GAIN，节省约 0.893 ms 未达到 1 ms 绝对门槛|

这不是版本间性能排名，也不是生产收益。不能因为扫描量降低就绕过推荐门槛；保留两次构建的不同判定，不挑选最快一轮。JAR SHA-256 见 controls.json，不附二进制文件。

## 复核完整样本，不只看 DATE

同一个构建重放固定七天公开报告：29 个指纹，累计 21656.188422 秒；前 20 个共调用 226331714 次。20 个缺实值示例，另 9 个未入选。没有把占位符拿去执行，weeklySavings 保留 null。

|版本|合成样本|完成八对计量|推荐|未达门槛|无法比较|另验索引实验|
|---|---:|---:|---:|---:|---:|---:|
|8.0.20|23|16|5|11|7|14|
|8.0.44|23|16|2|14|7|14|

每版 7 个不可比样本分别为无匹配、未绑定、结果超限、缺元数据、缺计数权限、可空 COUNT 和非唯一排序。另核对错误候选、同值异序、超时和临时表遮蔽。计量逐候选重算中位数、轮次顺序、胜次数及最终决策；索引实建前后核对数据摘要和 12 条别名 JOIN 的候选物理键。两个版本的脱敏批量报告均由本地 Chromium 实际加载，核对 8 张模板卡片、DATE 决策、检查行数差值和 SQL 位置，未显示日期实值。

公开源码基于 [v0.2.0 的脱敏导出](../../../../docs/public-export.md) 叠加运维变更，保留测试字面量替换。controls.json 的 javaSourceSha256 与 jarSha256 指原始测试构建，不代表字节可复现。独立重编译公开源码时核对了两个构建的 4341 个 ZIP 条目，文件名与逐项解压内容完全一致，归档整体散列不同。公开工作树另跑 1960 项 Java、119 项 Python、CI、管道和浏览器测试。

## FILE 导入修复（独立构建）

初次用 MySQL 8.0.44 写出 FILE 后按库筛选，只有第一条 SET 被接受。3 条 SELECT 的 USE 均被服务端省略，断开连接的 Quit 又被判为截断。mysql-file-v2 限定同文件连续、同用户主机和连接 Id、具有时间戳的记录可沿用上下文。切换连接、拒收或退出后不沿用。版本边界不允许旧基线直接参与趋势判定。

[修复构建实测](live-file.json)：8.0.20、8.0.44 各 5 条事件，4 条 SQL（含会话 SET）、1 条退出，3 条 SELECT 被归入同一指纹，累计时间与各自原始日志逐条相加完全一致，未拒收。时间仅用于核对解析，不比较版本性能。1963 个 Java 测试、打包后 CI 和管道回归通过。此构建与上面的首轮 controls.json 不同，不能借用首轮的验收结果。

### mysql-file-v3：Percona 记录边界

[v2 复核结果](v2-controls.json)来自与 live-file.json 同一构建，两版 34 项通过。随后按项目既有清单读取三份固定 Git blob。009 夹具的记录头为 User 和 Thread_id，早先只识别 User@Host，导致 2001 条中只有最后一条被识别。v3 同时识别这两种记录头，并区分在 Query_time 之后作为本条元数据出现的 Thread_id。需要重建 v1/v2 基线。

[固定夹具回放](v3-percona.json)：三个文件分别导入，2382 次、5 个文件内模板，546616.217 ms；按原始事件独立核对每组调用量、耗时、最近秩 P95/P99 及 workload 排序。此数值仅为测试数据核对，不是同一业务窗口或优化节省量。未发布原始慢日志。

[真实 FILE 核对](v3-file.json)：8.0.20 与 8.0.44 各 3 次同指纹 SELECT，计数与 Query_time 求和均匹配，Quit 单列。v3 候选另跑 1965 项 Java、119 项 Python、打包 CI 和导入管道验证。各构建以对应 JSON 的 jarSha256 区分，不能混用。

[2026-12-13 v3 双版本回归](v3-controls.json)：与 v3-file 和 v3-percona 使用相同构建。17 个套件 34 项通过、无跳过，浏览器核对两版报告通过。每版 16 例完成计量、7 例不可比；8.0.20 推荐 5 例，8.0.44 推荐 2 例。DATE 样本均从 12000 行降至 2 行，8.0.20 中位耗时 1.510201 → 0.202606 ms（推荐），8.0.44 为 0.978934 → 0.126291 ms（低于绝对收益门槛）。本文件不含 8.4.4 验收。

### 固定版 SOAR 回归

[本次构建的独立回放摘要](v3-parity.json)：两次从已校验的固定版源码包、可执行文件与 v3 候选 JAR 重新生成 18 份离线产物，逐件字节一致。188 个入口的逐项记录与 v0.2.0 相同（183 项有 workload 入口、2 项上游未启用、3 项空操作）。103 条观测归并为 82 类语句，其中 77 类有定位审核，5 类验证策略。另跑 13 个控制语句探针。349 个诊断输入和 90 个改写输入的回放不代表物理索引或改写行为完全等价。既有差异不按通过计。

复核命令（每个输出目录必须不存在，输入为固定版，详见 [parity](../../parity/README.md)）：

    b=benchmarks/business-sql
    jar=target/mysql-plan-advisor-0.1-SNAPSHOT.jar
    python3 "$b/parity/check.py" "$ARCHIVE"
    python3 "$b/parity/replay_balance.py" "$ARCHIVE" "$MPA_SOAR_ORACLE" "$jar" target/repeat-1
    python3 "$b/parity/replay_balance.py" "$ARCHIVE" "$MPA_SOAR_ORACLE" "$jar" target/repeat-2
    diff -qr target/repeat-1 target/repeat-2
    python3 "$b/replay_workload_types.py" "$ARCHIVE" --soar "$MPA_SOAR_ORACLE" --jar "$jar" --output target/type-observations.csv
    python3 "$b/replay_terminal_shapes.py" --soar "$MPA_SOAR_ORACLE" --java "$JAVA_HOME/bin/java" --jar "$jar" --output target/terminal.csv

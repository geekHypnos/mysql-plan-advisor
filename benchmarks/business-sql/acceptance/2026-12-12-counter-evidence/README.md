# 语句级实测和索引页读失败专项

构建 SHA-256 `fe1744aced1e1b67f4f06c83bf46b95cd622625518a71746947c8cd3cebc915a`。外盘一次性实例：[8.0.20](8.0.20.json) / [8.0.44](8.0.44.json)。WorkloadReleaseIT 和 PlanDispatchIT 双版本通过。仅为这一构建的专项，不是发布签署。

- 对 YEAR 分组和 or2in 行投影，先测有权限的 8 对，再由测试管理员撤掉夹具账号对语句历史表的 SELECT。后者仍完成结果比较，两个指标的有效样本数都是 0/8，缺失值、差值和提速比为 null；覆盖率的完整实测数为零。publicYear 是独立的 300,004 行数据对照。
- 索引页使用进程内 CLI 与真实 JDBC。在将要发出 SHOW INDEX 时，夹具管理员在另一连接将 aa_race 改名；随后向 MySQL 真正提交该 SHOW，捕获并原样传递 1146，未模拟错误。页返回 ERR.003 并保留 bb_stable 的重叠键。只读工作连接不做任何 DDL。
- 复核：在 parity 目录运行 `python3 check_counter_evidence.py ../acceptance/2026-12-12-counter-evidence /path/to/original.jar`。

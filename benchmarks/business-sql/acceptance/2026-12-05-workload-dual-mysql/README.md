# 发布验收：workload / MySQL 8.0.20、8.0.44（2026-12-05）

**结论：通过本轮 MVP 发布门，可发布。** 未执行发布、推送或生产库改动。固定 SOAR 类型矩阵不等于每条 SQL 都可改写；在线实测仍限白名单形态。

## 环境与门禁

专用 Colima 配置 mysqlqa 的系统盘和独立 Docker 数据盘经宿主机 df 核实均在外盘 /dev/disk6s1，启动时约 127 GiB 可用。虚拟机 findmnt 显示 /var/lib/docker 为 /dev/vdb1[/docker]、/var/lib/containerd 为 /dev/vdb1[/containerd]，两者共用外盘上的 datadisk。未使用内盘默认实例或其他业务实例。已有镜像 8.0.20 为 linux/amd64，8.0.44 为 linux/arm64；不横比两版本的绝对耗时。

完整 `./mvnw -o -Pit verify`：1,561 项无库测试 + 7 项真库集成测试，零失败、错误或跳过。[构建摘要](suite.txt)、[JAR SHA-256、退出码与版本](manifest.json)。两版本的三项混合模板均按原位输出：UPDATE 有诊断但不执行、YEAR 查询有改写及实测、无样本模板给出原因。每版 inspect/analyze/verify 成功返回 0，故意超时返回 1。

## 同一公开查询形态 / 合成 300,004 行

在各自全新的专用容器上加载[同一夹具](../../public-cases/percona/live-year/fixture.sql)；使用同一个既有日期索引，无建索引优化。凭据由临时程序生成；审核账号只授予业务 schema SELECT 和语句计数所需的两项 SELECT。[复现程序](../../public-cases/percona/live-year/dual_workload.py)从 workload 报告读取真实候选；不向工具传入替代 SQL。完整计划、各轮计数与独立查询的分组结果：[8.0.20](8.0.20/public-year.json)、[8.0.44](8.0.44/public-year.json)。

两版均从全表扫描 ALL 切到 ix_trip_day 的 range。两边各预热 1 次、交替执行 8 对；每对在同一只读一致性快照中比较结果多重集，均得到相同 74 个分组，另用独立连接复核结果和实际检查行数。表中行数为语句级 ROWS_EXAMINED，时间为服务端 TIMER_WAIT 换算的分侧中位数，不是估算或客户端耗时。

| MySQL | 实际检查行数（改写前 → 后） | 中位耗时 ms（前 → 后） | 耗时下降 |
|---|---:|---:|---:|
| 8.0.20 | 300,078 → 5,551 | 130.975 → 11.751 | 91.0% |
| 8.0.44 | 300,004 → 5,477 | 154.516 → 10.172 | 93.4% |

工具生成的 SQL：

```sql
SELECT route_code, COUNT(*) FROM trips WHERE (trip_day >= '2021-01-01' AND trip_day < '2022-01-01') GROUP BY route_code
```

小表反例（5 行，结果均为相同两组）：8.0.20：7 → 5 行，1.157 → 1.264 ms；8.0.44：5 → 3 行，0.644 → 0.769 ms。小表即使少检查几行也没有测得提速；大样本收益不能外推为生产承诺。

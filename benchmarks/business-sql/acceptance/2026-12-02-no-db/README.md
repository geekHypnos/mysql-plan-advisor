# 2026-12-02 无库验收

**结论：无库回归通过，不等于 SOAR 全行为对齐或真库发布验收通过。**
使用本机 JDK 25（项目目标 Java 21）、缓存依赖和固定 SOAR 提交 c12ae96ca63adac5eda38ca07b6d0fdf33a8552b。没有启动 Docker 或连接数据库。
受测 JAR SHA-256：`0920f7ba0a784e17938bd9245153292d3c9baf1b04b1f6e3f709b08cea0011aa`。

| 检查 | 结果 |
|---|---|
| Maven 离线 `mvn -o -DskipITs test` | [1514 条，失败/错误/跳过均 0](unit-final.log)。其中 DateRangeRewriteTest 21 条，包含本轮新增的临时表遮蔽模拟连接反例。 |
| Python 用例 | [30 条全部通过](python.log)。[四模板基线](synthetic.json)仅是合成夹具，不是业务覆盖率。 |
| 固定静态断言 | [349 项](soar.csv)：343 原断言匹配、2 同义映射、4 MISS。原先 UNSUPPORTED 的 4 条分隔符用例全部 MATCH。两条 GROUP BY 别名缺绑定证明，两条 WHERE 'a' 的上游恒真判断不采纳，详见[既有逐项分析](../../README.md)。另有两个上游函数未纳入此回放。 |
| 无库索引 | [85 个输入](noenv.csv)：60 有建议、20 无建议、5 不适用。与冻结 CSV 逐字节相同，不是与上游的索引等价率。 |
| 改写 | [90 项](rewrites.csv)：1 EXACT、28 LEXICAL、22 DIFFERENT、21 NEEDS_SCHEMA、17 NO_CANDIDATE、1 REFUSED_INPUT。[对账](delta.json)：77 项不变、13 项仅理由改变，旧文本匹配和候选状态无回退。这不是结果集等价性验证。 |
| 打包 CLI | 分别读取历史 8.0.20 / 8.0.44 存档计划执行 inspect，两次退出 0、JSON 相同。[证据](inspect.json)的 UTF-16 区间 [26,44) 精确指向 YEAR(created)=1900，未产生无元数据改写。未在线运行 analyze/verify。 |

固定上游字典、指纹、规则注册及计划术语校核见[审计输出](audit.log)。精确回放命令和口径见[基准说明](../../README.md)。真实七天业务负载、双版本实库等价性和收益不在本次结论内。

**补充：空目录探针。** 对同一 JAR 运行 `replay_rewrites.py --probe-missing-schema`，核对全部 90 行的源行、输入和预期哈希。标准回放的 21 个 NEEDS_SCHEMA 中，15 个实际尝试读取夹具未提供的元数据；另 6 个没有进入缺失元数据的分支就未产生候选（COUNT_STAR：329、333；DISTINCT_STAR：598、606、610、615）。其余 69 项的结果类别未变。[探针明细](rewrite-probe.csv)仅用于区分阻因，不计入匹配或真库验收。

**干净构建复核：** 在不含 target 的临时源码副本运行离线 `mvn -o -DskipITs clean test`，[1,514 条全部通过，无跳过](clean-test.log)。全新生成的 advisor/ 下 204 个类及资源与前述受测 JAR 逐文件比对一致。临时目录已释放，未动用数据库。

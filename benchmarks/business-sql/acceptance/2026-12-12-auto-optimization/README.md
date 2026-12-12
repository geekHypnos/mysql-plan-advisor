# MySQL 自动优化受限验收 · 2026-12-12

测试环境：外盘专用 mysqlqa，临时容器的数据目录使用 tmpfs；MySQL 8.0.20（linux/amd64）和 8.0.44，严格模式、UTC。受测 JAR SHA-256：`864d9ea6b4a6e4491312d33a24d88a3d12222d1b9f111e001f639a99e9bd08f3`。验收时为未提交的工作区快照；发行不含 JAR。见[源文件摘要与固定样本](auto-optimization.json)、[8.0.20](8.0.20-auto.json)、[8.0.44](8.0.44-auto.json)。源摘要按 pom.xml 及排序后的 src 下 Java 文件计算，算法见 [collect.py](../../auto-optimize/collect.py)。

## 实测能否推荐

每版本 23 条独立合成控制（12 条基础与 12 条扩展共用一个 YEAR 样本），另外有错误候选、顺序差异、超时和同名临时表控制。两版均有 16 条完成八对计量、5 条达到推荐门槛、11 条无明显收益。其他 7 条分别为无改写、未绑定参数、结果超限、缺元数据、缺计数权限、COUNT 可空、排序非唯一。不可实测不等于没有收益。以下是服务端每条语句中位数，未包含连接、日期完整性检查、读计划、采集指标的开销。

|案例|8.0.20 检查行；ms|8.0.44 检查行；ms|程序结论|
|---|---|---|---|
|DATE 等值改为半开区间|12,000 → 2；1.676 → 0.282|12,000 → 2；1.301 → 0.177|RECOMMENDED；同一 ix_created_at 从全索引扫描变为 range，两版均胜 8/8|
|DATE + OR，仅列组合改写 C3|4 → 2；0.234 → 0.257|4 → 2；0.138 → 0.146|三个候选全部 NO_GAIN|
|整数等值内连接|10 → 6；0.390 → 0.445|10 → 6；0.197 → 0.247|NO_GAIN|
|延迟回表分页|1,010 → 30；0.339 → 0.503|1,010 → 30；0.263 → 0.408|有序结果一致但更慢，NO_GAIN|

同一合成 DATE 控制在开发期 8.0.44 上曾只降约 0.91 ms，当时正确返回 NO_GAIN；不把本次过线视为稳定收益。三候选由另一连接按线程回读完整事件，核对一次一致性快照、回滚、执行顺序及 32 个正式计分事件。错误候选只在测试内部替换，预热即淘汰。时间门槛不是显著性检验；多轮测试与离线回放并行时有资源竞争。

## 索引四格实验

每格 50,000 行，结果均相同。原 SQL 包含 DATE(created_at)，改写使用同一天半开区间。原键只有主键；新增键为 created_at。

|条件|实际检查行数（两版）|8.0.20 ms|8.0.44 ms|
|---|---:|---:|---:|
|原键、原文|50,000|11.338|10.521|
|原键、改写|50,000|12.755|8.847|
|加键、原文|50,000|12.289|8.701|
|加键、改写|50|1.547|0.568|

两版建键墙钟耗时分别约 86.9、85.9 ms；次级索引分配各增加 1,589,248 字节，写入成本未知。别名连接 201–212 按同构建的物理建议独立核对键列及顺序，12 条均实际使用新键，但两版分别只有 2 条、1 条耗时中位数更低，不等于符合推荐门槛。213 原有复合键已覆盖，不重复建键。实验初次三表连接结果超限；保留一万行硬限制，只把 peers 夹具固定为 100 行后完整重跑，未截断结果。实验不是面向任意业务库的索引执行器。

## 公开样本和发布边界

公开 QAN 七天 [旧版](../../auto-optimize/baseline.json) 与 [新版](../../auto-optimize/after.json) 同源、同哈希、同排名。29 条仅为指纹，累计 21,656.188422 秒；Top 20 全部 NO_SAMPLE，另 9 条 NOT_SELECTED。推荐覆盖 0/29，不代表优化无效，也没有可外推的周节省量。旧版独立 YEAR 用例属于公开 SQL 的合成复现，不计入七天收益。

**结论：在上述白名单内，本地验收通过，可作为显式开启的受限功能发布。** 不表示已经公开推送、生产环境收益达标或与 SOAR 全部行为等价。原有 YEAR 复现实测均返回 74 组、8 对指标完整：8.0.20 检查行数 300,078 → 5,551，36.668 → 3.816 ms；8.0.44 为 300,004 → 5,477，28.246 → 2.777 ms。见[独立计数 8.0.20](8.0.20-counters.json)和 [8.0.44](8.0.44-counters.json)。

- 1,944 个无库 Java 测试、119 个 Python 测试通过。指定的 68 个 Java 测试属于前者，不重复计数。[17 套 34 项集成测试](integration.json)零失败、零跳过。另跑双版本 YEAR 与固定版 DDL 验证。
- 固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b，[188 项对照](evidence-index.json)、[21 份离线产物重复校验](offline-repeat.json)、[1,037 个诊断控制](regression.json)、[116 组直接回调](callbacks.json)。[103 条观测](soar-workload-current.csv)归并为 [82 类语句](types.csv)，77 类有定位、5 类仅验证指纹策略；不是 82 类都可执行或改写。
- 既有差异保留：64 个索引场景中物理键建议 38 同、24 异、2 个上游不可比；12 个别名连接中物理建议仍有 10 异。试验验证本地建议，不是与上游一致的证明。JOI.003/004 回调无命中，innull、or2union、join2sub 原样返回。更多边界见[缺口清单](../../../../docs/optimization-backlog.md)。
- 开发期对照修复了多分号进入单条路径、批量文本缺少决策和超时丢失已完成轮次。正式验收只取本次构建；没有归档账号密码、DSN、样本结果行、私有计划或 JAR。

## 复核步骤

在项目根目录，先配置专用外盘测试环境、已缓存的 Maven 依赖、固定版 MPA_SOAR_ORACLE 和 JDK（本次为 JDK 25，编译目标 Java 21）。只在确认隔离副本和专用 Docker 实例后跑真库。

    ./mvnw -o package
    python3 benchmarks/business-sql/auto-optimize/freeze.py target/mysql-plan-advisor-0.1-SNAPSHOT.jar --auto
    PYTHONPATH=benchmarks/business-sql/public-cases/percona/live-year python3 -c 'from dual_workload import external_engine; external_engine()'
    mvn -o -Pit test-compile failsafe:integration-test failsafe:verify
    (cd benchmarks/business-sql && python3 -m unittest discover -q)
    (cd benchmarks/business-sql/parity && python3 -m unittest discover -q)

重新构建时 JAR 散列可能不同；须在自己的工作副本用新构建重建 after.json，再运行 python3 benchmarks/business-sql/auto-optimize/collect.py target/auto-audit 生成本次摘要。不要覆盖已归档的发布证据。固定版对照的外部参照仅用于测试，不是产品执行依赖。详见[对照说明](../../parity/README.md)。

公开归档中的合成字面量及相关摘要是脱敏导出件。原始源码摘要、公开源码摘要、复核范围见[导出说明](../../../../docs/public-export.md)。

# 慢 SQL 从采集到验收：实施方案与剩余缺口

目标是让程序回答三个问题：哪些模板消耗的总时间最多？具体慢在哪里？换成哪条 SQL 有证据证明更好？先提供离线分析，真库验证必须另外选择隔离副本。不要把“能解析”“有建议”“已验证”“确有收益”合并成一个覆盖率。

[完整缺口台账](optimization-backlog.md) · [自动比较验收](../benchmarks/business-sql/acceptance/2026-12-12-auto-optimization/README.md)

## 交付顺序和验收条件

1. **B01–04 数据入口。** 原始 FILE 文件 → 流式读记录 → 按库、占位符类型、词法指纹聚合 → 先按累计秒数降序，再用校验码稳定排序。已聚合的 pt-query-digest JSON 仍直接走 workload。固定语料要能还原 100 次、5050 秒、P95 95 秒、P99 99 秒，区分大小写不同的表、绑定模板和实值。坏记录必须有原因，窗口不完整不得归因或报警。
2. **B05、B08、C05 审核。** 同一个 Java 分析器提供单语句门禁和批量诊断。CI 检查新增问题和定位，不连数据库。五类控制命令仅报告能证实的语句意图；本地策略独立编号，不冒充上游诊断。
3. **B06、B07 验收和发布。** 8.0.20、8.0.44 完整回归，8.4.4 单独走打包命令与自动比较两组测试。三版不能互相替代。核对结果、计划、实际行数和计时，拒绝越权、超时和不可比方案。只发布脱敏源码、测试、说明及验收证据；构建哈希按版本记录，不附 JAR。远端提交和标签读回一致才算发布。
4. **C01–04 本机运维。** 先只读看报告，再按实例显式开启固定目标的分析。验证未授权、跨实例、并发、取消、脱敏、移动端和退出。巡检只比较本地文件；去重、确认、恢复和静默都要经过重启测试。没有启用系统定时任务。
5. **真实收益仍待输入。** 获取经授权的连续七天同源原始样本、参数和脱敏快照，确认时区、轮转连续性、采集阈值及缺失时段。用全量模板数、全量累计耗时作两套分母，分别报告诊断、候选、可测、一致、推荐；未入 Top N、缺参数、未知和超时都不能从分母消失。成功用例需关联同一模板和参数分层的改写前后报告。合成夹具、单次实测或窗口均值下降均不等于业务节省。

## 可复现操作（项目根目录，POSIX）

先执行 ./mvnw package。示例目录 private-operations 必须本地保管，不得加入 Git。以下用两个不重叠、等长、同一采集源的 UTC 窗口；每个文件只传一次，不拼接被轮转切断的 SQL。

    umask 077
    mkdir -p private-operations
    d=private-operations
    advisor() { java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar "$@"; }
    advisor slowlog --file "$d/first.slow" --from 2026-12-01T00:00:00Z --until 2026-12-02T00:00:00Z > "$d/base.json"
    advisor slowlog --file "$d/second.slow" --from 2026-12-02T00:00:00Z --until 2026-12-03T00:00:00Z \
      --baseline "$d/base.json" --private-digest "$d/input.json" > "$d/current.json"
    advisor workload --digest "$d/input.json" --top 10 --control-facts --format json > "$d/report.json"
    advisor watch --baseline "$d/base.json" --current "$d/current.json" --state "$d/state.json" --once

- slowlog 可重复 --file，可选 --schema 和 --user。按 [from,until) 过滤。complete 仅代表未发现拒收记录，不能证明日志未丢失或采集阈值相同。缺筛选维度不猜测。MySQL FILE 可能只在切换库时记录 USE。mysql-file-v3 仅在同文件、相邻记录具有同一完整 User@Host 和连接 Id、均含 SET timestamp 时沿用最近的库名；显式库名覆盖，换连接、缺 Id、退出、拒收或轮转均清空上下文。inferredSchema 统计沿用次数，administrative 单列正常 Quit，不进入 SQL 耗时。请重新生成旧版基线，不跨版本比较。未知库下不要混合多实例。仅接受 UTF-8、分号及换行结束的子集，不支持 general log、抓包、压缩包或 SQL 模式推断。
- 单条上限 65536 字节，最多 10000 组、保留指纹与样本文本合计 200 万 Java 字符。精确最近秩分位数仅取完整组；全局超过 25 万次后受影响组置空，仍统计调用量和总耗时。公开 JSON 只给不透明指纹；哈希不是加密。私有文件含首个实值示例，只能新建，权限 0600；占位符无实值示例。指纹不是 SQL，亦不保证与 Percona checksum 相同。
- 趋势默认两边各至少 10 次，均值变化达到 20% 判变动。累计耗时变化 = (新次数 − 旧次数) × 旧均值 + 新次数 × (新均值 − 旧均值)。零基线、模板消失和低样本单列。不写回基线，回退时重新指定旧文件。巡检可去掉 --once 并指定 --interval-seconds 300；--mute-until 用 UTC 时间，--ack 用已发告警 checksum 并加 --once。停进程即停巡检。告警写 stdout，非持久消息队列。
- 审核与比较分离。需要实测时按 [自动比较](../README.md) 为授权副本生成匹配的样本清单；不要把原始慢日志直接送到在线入口。未推荐时保留原因和指标缺失，不填零。

### CI 和规则

    sh benchmarks/business-sql/operations/ci-audit.sh "$d/query.sql" > "$d/audit.json"
    sh benchmarks/business-sql/operations/ci-audit.sh "$d/query.sql" "$d/approved.json"

脚本使用可信构建，默认 ALL 和 --fail-unsupported。0 放行，3 阻断，2 输入或配置无效；流水线应拒绝所有非零值。基线必须来自受保护分支，不可由待审变更自行批准。文件限一条、少于 10000 个 Java 字符；SQL 文本变更后重新审核全部问题。MPA_BLOCK 可设 COL.001 等固定编号，MPA_POLICY 指向策略文件，例如：

    {"version":1,"rules":[{"id":"LOCAL.STAR","all":["COL.001"],"block":true},{"id":"LOCAL.STOP","control":"KillStmt","block":false}]}

ALL 会阻断所有新增命中，包括本地提示；按指定编号阻断时本地规则另按 block 决定。组合只引用已有规则或五类控制事实，不加载外部可执行插件。

### 本机控制台

在 private-operations/service.json 放置配置，令牌通过环境变量 MPA_REPORT_TOKEN 注入，使用独立随机值（例如 32 字节随机数的十六进制表示）。不在配置中保存令牌或 JDBC 密码。

    {"version":1,"instances":[{"id":"shop","tokenEnv":"MPA_REPORT_TOKEN","report":"report.json"}]}

    advisor serve --config "$d/service.json" --port 0 --per-minute 60

浏览器打开 stdout 打印的回环地址。API 使用 Authorization: Bearer，GET /api/instances、GET /api/shop/report、POST /api/shop/audit（UTF-8 单条 SQL）。配置文件相对路径基于配置所在目录。仅同时配置 targetProfile、digest、passwordEnv 时允许空请求 POST /api/shop/analyze，固定 Top 10，不接受请求指定 JDBC 或执行改写。POST /api/shop/cancel 的 202 仅表示请求中断，不证明底层驱动已停止。一个实例同一时刻只运行一个任务，同令牌共享授权；审计仅记操作元信息。限本机使用，非公网多租户平台。

## 回归入口

    ./mvnw package
    python3 benchmarks/business-sql/operations/verify_pipeline.py
    python3 benchmarks/business-sql/operations/verify_ci.py
    python3 benchmarks/business-sql/operations/verify_ui.py

界面验收需要本地 Playwright 和 Chromium。真库测试仅在确认隔离引擎与数据盘位置后运行；-Pit 的 CompatibilityIT 固定 8.4.4，不下载 latest 代替。缺少版本、超时或跳过均不得宣称通过。

专用引擎上确认已准备好镜像、固定 SOAR 参考程序与隔离配置后，在同一 JAR 上依次执行：

    ./mvnw -Pit test-compile failsafe:integration-test failsafe:verify '-Dit.test=*IT,!CompatibilityIT'
    python3 benchmarks/business-sql/operations/evidence.py --controls-only
    ./mvnw -Pit test-compile failsafe:integration-test failsafe:verify -Dit.test=CompatibilityIT
    python3 benchmarks/business-sql/operations/evidence.py

第一次导出必须明确写 NOT_ASSESSED，第二次必须包含全部 36 项；脚本校验报告时间、套件集合、构建哈希和固定数据摘要，重算八轮中位数。原始 complete.json、profile.json、应用日志和测试 XML 不可上传。

    python3 benchmarks/business-sql/operations/verify_ui.py --measured 8.0.20
    python3 benchmarks/business-sql/operations/verify_ui.py --measured 8.0.44
    python3 benchmarks/business-sql/operations/verify_ui.py --measured 8.4.4

带 --measured 时只使用同一构建的合成真库报告。evidence.py 另回放公开七天指纹，核对原始分母与不可测原因，按版本校验 23 条自动比较控制和四项安全反例。8.0 两版额外复核各 14 个索引实验；8.4.4 兼容性测试不含该实验，不能外推。

### 真实 FILE 日志验收

    python3 benchmarks/business-sql/operations/live_slowlog.py 8.0.20 8.0.44 8.4.4

仅在专用外盘 mysqlqa 环境运行。脚本使用已缓存的指定镜像、无外网的临时容器与 tmpfs，不接收连接地址；只移除本次创建的容器。读取服务器实际日志，核对切库、三次同模板查询、退出、次数和累计秒数。原始内容不归档。8.4.4 需独立容器验证，不能用 8.0 输出代替。

### 固定 Percona 原始夹具交叉验证

准备 [percona.csv](../benchmarks/business-sql/public-cases/oss-samples/percona.csv) 的三份 source_blob，按各自 Git blob SHA 命名，放在本地私有目录。下列命令使用 GitHub CLI 读取公开测试数据，核对脚本本身离线运行。

    umask 077
    mkdir -p private-operations/percona
    for blob in 7eece5d8e8207d9f412f7b475457ff200482faa1 9bb5dccfad7157b69184398ecbbbfbc26efa7d23 37b556a0d69801f951c12f9cd089ff5c98507e66; do
      gh api "repos/percona/percona-toolkit/git/blobs/$blob" -H 'Accept: application/vnd.github.raw+json' > "private-operations/percona/$blob.slow"
    done
    python3 benchmarks/business-sql/operations/percona_file.py private-operations/percona

mysql-file-v3 支持 Percona 夹具的 # User:、# Thread_id: 和 Schema:，不把缺少时间戳的原始事件用于时间窗趋势。逐文件校验 Git blob 标识，独立提取事件和耗时，核对五个模板的实值示例、精确分位数、调用量、总耗时以及进入 workload 后的名次和标识。三个文件独立，不合成业务时间窗；不承诺通用指纹与 pt-query-digest 字节相同。

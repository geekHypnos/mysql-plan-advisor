# v0.6.7 业务收益裁决 / Business-value review

2026-12-25 · **仅完成差异核验及测试修复，不是新版本真库验收。** [设计和八项对照](../../../../docs/superpowers/specs/2026-12-24-soar-fixed-v067.md) · [计划](../../../../docs/superpowers/plans/2026-12-24-soar-fixed-v067.md)

## T50 样本与基线

独立检出 v0.6.6（7fd78741），核对设计中的提交、历史摘要、计划中的旧包及固定程序 SHA-256；SOAR 自报 c12ae96c，归档 SHA-256 6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6。冻结 effective.rows 按 category + key 无重复：175 VERIFIED、8 PARTIAL；effectiveStatus 为 183 VERIFIED。合同内有效不代表任意 SQL 等价。不是本轮重新评分。

|来源（相对 benchmarks/business-sql）|输入行|D 宽筛|C 宽筛|确认目标|
|---|---:|---:|---:|---:|
|public-cases/qan-week-20130701/template-shapes.csv 展示指纹|29|0|0|0|
|public-cases/oss-samples/percona.csv 首条 SQL|5|0|0|0|
|public-cases/percona 顶层 .sql，含改写和控制|5|0|0|0|
|auto-optimize 下 business-v04、controls、extended、group-page-v05、automatic-v062 的内联 SQL|40+12+12+16+11|0|0|0|
|automatic-v062 的引用原文：固定 ast/rewrite_test.go、parity/direct 下 or-join-cases.txt、subquery-contexts.txt|13+20+25|0|1|0|

按 CSV/TSV 解析，取 display_only_anon_fingerprint、first_observed_sql、sql 或 sourceSql；占位符 - 按 source、line 取原文（Go 取反引号内输入），58 条逐条校验 sha256。大小写不敏感的包含判断：distinct 与星号、count 与 <> 或 != 同时出现，不要求顺序；go725 是 country_id 子串而非 COUNT 函数。来源间可能重复，不相加估算业务覆盖率。JOB 清单只有文件名和摘要，未计入。指纹非原文，不推断 DDL；未命中不证明线上不存在。

## T51/T52 对照及停止决定

关闭两个 DSN，按设计命令重放五次均退出 0，输出同设计第 3 节。旧 SDK 在独立 JVM 只加载已核验旧包及测试夹具、JUnit，不加载本轮主类。用 StarExpansionTest.connection 模拟 users_demo 的 SHOW CREATE 和可空列元数据；以下次数为模拟 executeQuery，不是数据库实测。

|样本|固定规则|旧受检 SDK|请求数|
|---|---|---|---:|
|D1 / D2|D1 删 DISTINCT；D2 本轮未跑固定版|均无法证明非空唯一键|各 1|
|D3 无过滤|删 DISTINCT|同上|1|
|C1 / C2|均换星并输出 !=|均无法证明基础列非空|各 2|
|C4 无过滤|换星|同上|2|
|控制 k > 0|未跑固定版|COUNT(*) AS n，保留过滤|2|

离线有限域交叉检查：k 取 NULL、-1、0、1，payload 取 NULL、7、8，对 12 种行按可重复组合枚举 0–5 行。6188 个多重集中 1181 个满足非 NULL k 不重复，过滤 NULL 后整行去重均不改变行数；6188 个集合中过滤 NULL 和 0 后按 k 与按行计数均相同。这只是整数模型，不含 MySQL 类型、告警、标签和执行计划。

- D：设计夹具无过滤盲删 4→5；普通键重复 (1,7) 或复合唯一键重复 (1,NULL) 时仅过滤 k 仍有重复。正例没有已证去重工作量下降，不增加列定义和可见性判断。
- C：无过滤盲改 3→5，C6 单独加入 (3,NULL) 后计数应为 (3,2) 而非 (3,3)。谓词仍读取 k，不为输出形式扩展 UNION 或多列证明。
- I05/I06 不跨实例和块拼键，I09 不提权，I21 不扩 DDL，sub2join 保留重复与 NULL，alwaystrue 保留三值逻辑。六项沿用历史证据，不宣称本轮真库复验。

两项均未达到收益准入。运行时改动、预览增量、自动实测增量均为 0；新包对比、workload 真库、计划、实际扫描、计时和警告均**未测**，不是零收益。外盘未挂载，未启动 Colima 或默认 Docker。重开需提供可复现原文和定义、调用成本或可验证的工作量问题，先按设计做 8.0.44 对照。

## T53 回归

仅修改测试：公开报告仍搜索 4711 及检查 resultGroups；只在已知测量路径忽略非整数浮点指标的数字碰撞，不修改原 JSON。定向 151 通过。首次全量 3 个 AdvisorServiceTest 被沙箱拒绝绑定回环地址；允许回环后完整重跑 Maven 2097 通过，0 失败、错误或跳过；Python business-sql 73、parity 97 通过。基于独立标签检出叠加两处测试文件。未触发三版本 IT、性能门槛或发布，原 +15% 限制不变。

**English.** No qualifying target was found in the screened inputs. The frozen SDK rejected both proposed patterns with mocked nullable metadata. Neither rewrite has demonstrated business savings. Keep all eight documented differences; only the privacy assertion and its regression tests changed. The offline suites passed. No live measurements, release qualification or new coverage claims.

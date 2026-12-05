# Workload 无库验收（2026-12-05）

在 Java 25、release 21 下串行运行 `./mvnw -o package`：BUILD SUCCESS；1,561 项测试，失败、错误、跳过均为 0。包括实际 workload CLI 的 103 对类型探针、对照样本及零 JDBC 断言。分母分别是 JUnit 测试数、探针数和[归并后的类型数](../../soar-type-matrix.csv)，不能混算。

该次本地可执行 JAR 的 SHA-256：`5f5a05b7f28cdc2dd87ca3d03676c100b4dae9fa4ef5d1fe875a184a4fae2176`。不提交 JAR，也不以此校验和代替源码版本。

构建未启用 IT profile；不能据此证明 MySQL 8.0.20 或 8.0.44 的权限、计数或性能。5 类固定词形已验证的是上游实际提供的指纹策略而非慢因诊断；不是发布验收通过记录。

同一 Percona 3.7.0 脱敏导出夹具的打包 CLI 输出：[JSON](offline-report.json)、[文本](offline-report.txt)。按入选 Top 为共同分母给出发现、候选、结果比对及完整实测数。本次是离线运行，没有访问数据库。

[其他指标截榜的 CLI 实录](limited-by-rows.json)：Percona 按检查行数只导出一类，真实累计耗时最高的一类未导入。工具准确报告已导入第一名占全报告 21.74%，不宣称全局第一。文本/JSON 离线快照、账号或库身份不符的独立原因和退出码，以及超出整批截止后保留入选项的行为都有自动测试。

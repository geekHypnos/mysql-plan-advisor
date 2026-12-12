# SOAR 无库适配器

直接使用固定提交 `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b` 的
`advisor.HeuristicRules`、默认忽略项和冲突合并函数。它不是 SOAR CLI 的完整报告：
不运行数据库/索引诊断，不生成改写，也不把语法错误伪装成正常的零发现。

在项目根目录，用固定版源码归档构建（不在线下载依赖，不覆盖已有输出）：

    sh adapters/soar-offline/build.sh /path/to/soar-c12ae96.tar.gz /path/to/new-soar-offline
    printf '%s' 'SELECT * FROM t' | /path/to/new-soar-offline

每次进程从 stdin 读取一条 UTF-8 SQL（最大 64 KiB）；stdout 返回单个 JSON。
报告仅含版本、状态、规则编号、危险等级和上游位置。位置 0 不能解释为
已定位到 SQL 第一个字符。引擎未接收数据库凭据、配置路径或 SQL 文件名。
本目录 LICENSE、NOTICE.txt 为固定版 SOAR 的声明；分发预构建二进制时
还需审查 vendored 依赖声明。尚未随 JAR 分发或默认启用。

接入同一份 workload 报告（必须显式指定自己构建、信任的程序，不从 PATH 查找）：

    java -jar advisor.jar workload --digest digest.json --format json --soar-offline-adapter /absolute/path/to/soar-offline

每个入选样本的 `upstreamStaticDiagnosis` 独立于 Java findings、coverage 与真库
验证结论；上游使用内置默认策略，不继承 Java 的规则配置。黑名单、缺样本和疑似
截断的样本不会启动子进程。适配器故障返回非零并保留本地报告；未设置参数时报告不变。
程序运行权限与宿主相同，清空环境不是操作系统沙箱；只使用可信构建。

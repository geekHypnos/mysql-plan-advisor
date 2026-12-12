# COUNT 列改写：外连接和 UNION 分支

本次构建 SHA-256：`d16b68586f85718242ff6ddd069a0d537edd8da7a8eaccffe40747ff074a81a4`。通过 1,884 项 Java 单测、95 项 Python 检查和 MetadataRewriteParityIT 的两个版本。本次是专项回归，不沿用其他构建的全量发布结论。新增 918–922 是本地语义对照，不增加固定 SOAR 的测试输入数。

[MySQL 8.0.20](8.0.20-metadata-rewrites.json) 与 [MySQL 8.0.44](8.0.44-metadata-rewrites.json) 均通过。每版在五条合成输入上核对应用账号的通用日志：7 次表定义读取、5 次零行探测（含一次输出标签确认），没有 EXPLAIN 或样本查询。应用只预览。测试程序另在隔离库的同一只读快照中比较列标签、JDBC 类型和含重复行的结果，不把这些结果当作应用自动验证或性能收益。

|编号|检查内容|结果|
|---|---|---|
|918|左表三行，两行匹配右表。两侧 id 在基础表中都非空。|只替换左侧 COUNT，保留右侧 COUNT(r.id)，结果 3、2。|
|919|WHERE r.id IS NOT NULL 排除外连接补出的 NULL。|可以替换右侧计数，结果 2；同时定位列和过滤条件。|
|920|UNION ALL 两边复用同一表名与别名，分别要求 k 非空、为空。|只改第一支。两支分别为 1 和 0。|
|921|RIGHT JOIN 的保留侧计数没有显式别名。|替换后显式保留原列名 COUNT(r.id)，结果 3。|
|922|在 ON 而不是 WHERE 中写 r.id IS NOT NULL。|拒绝改写并说明外连接原因。原结果 2，强行替换为 COUNT(*) 会变为 3。|

从 `benchmarks/business-sql/parity` 运行以下命令，SOAR_ARCHIVE 指向固定提交源码包：

~~~sh
python3 check_metadata_rewrites.py "$SOAR_ARCHIVE" --evidence ../acceptance/2026-12-12-count-blocks --require-local-routes-for-jar ../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar --require-write-projections
python3 -m unittest test_metadata_routes
~~~

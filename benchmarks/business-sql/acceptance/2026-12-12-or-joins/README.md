# or2in：JOIN 条件、WHERE 和查询块边界

固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b。新 JAR SHA-256 `3b227992c406574a853f24eeb695074bae0130ad36a4766fc0aac14fd086abf2`。Java 1,905 项、Python 109 项和双版 DmlPreviewParityIT、MetadataRewriteParityIT 共 4 项通过。这是专项复测，不是新构建全量集成结果。

[20 个合成输入](../../parity/direct/or-join-cases.txt)使用两个离线命令：固定版只开 or2in，Java workload 只开 or2in 并显式接受其语义。用固定版 standard 规范化本地输出，再比完整 SQL；另按原 SQL 规范化结果判断上游是否有实质变化。[修复前](before.json)仅 4 个不改写的反例一致，[修复后](after.json)16 个完整预览、4 个不改写全部一致，两次回放逐字节一致。既有 26 条写入和 UNION 对照也通过。

* 2、9：即使列同名也不合并不同别名。17：不跨 UNION 分支。
* 3、4：固定版不替换直接挂在 ON 下的 OR，但可替换括号内的 OR。两者的作用域不移动到 WHERE。
* 5–7、15：外连接、多个 ON 及 WHERE 分开处理，保留 NULL 补行和匹配重复数。未限定而有歧义的比较列、后续 JOIN 才能看见的别名、未绑定参数或混合类型会拒绝预览。

[MySQL 8.0.20](8.0.20-preview-dml.json) 和 [8.0.44](8.0.44-preview-dml.json) 的 orJoinEffects 均在独立夹具验证。测试先核对打包程序的私有候选与摘要锁定的合成 SQL 一致，不把运行时生成的 SQL 直接交给管理员连接。16 个正例比较原文、固定版和 Java 三方的列标签、JDBC 类型、结果多重集；4 个反例核对程序无候选，并比较原文与固定版。第 15 条结果是 1、2、2；第 5 条左连接包含 (1,NULL)、(4,NULL)。未测量耗时，不作为线上等价或提速保证。

从 benchmarks/business-sql/parity 复查：

    python3 check_or_writes.py "$MPA_SOAR_ORACLE" ../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar --joins
    python3 -m unittest test_oracle_rewrites -q

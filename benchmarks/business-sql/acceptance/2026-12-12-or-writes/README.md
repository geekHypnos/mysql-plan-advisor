# OR 合并：写语句和 UNION 分支

固定 SOAR `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`，受测 JAR SHA-256 `598c943ecd45dac9ec9a9573440e9833f6008554ba331f6b97448825d812b39c`。均为[合成输入](../../parity/direct/or-write-cases.txt)，没有连接业务数据库。

## 用户入口

`workload --digest digest.json --soar-rewrite or2in --accept-soar-semantics or2in --format json`。预览默认脱敏，需用 `--include-sql --private-report new.json` 取得完整候选。此入口不执行 SQL，不可与 analyze、compare 组合，不表示已经证明等价。

按固定 CLI 的 or2in 输出核对， [原构建](before.json)只有 4 个不应改写的输入一致；[本构建](after.json)得到 22 个候选、4 个不适用，26 个决定及规范化输出一致。17、19 两条的目标表名和列清单之间有空格差异，保留原始 comparison，使用同一固定版的 standard 复核。每个 UNION 分支独立绑定，不混合左右同名列。普通 OR_EQ_TO_IN 仍需列绑定与类型证明。参数未绑定、跨表写入、混合类型或不支持的来源不作为可执行候选。

## 独立写入效果对照

[8.0.20](8.0.20-preview-dml.json)、[8.0.44](8.0.44-preview-dml.json) 各使用一次性实例。打包 CLI 只做离线预览。测试管理员只执行预先固定 SHA-256 的合成夹具，先核对全部候选和拒绝，再分别运行原 SQL、固定 SOAR 文本和 Java 文本。每次执行后回滚，复核全部三张表。应用不持有管理员连接。

|输入行号|每版结果|
|---|---|
|1–7、9|8 条 UPDATE 的受影响行数和所有表最终内容三方一致。覆盖赋值、括号、重复值、排序与 LIMIT。|
|10–13|4 条 DELETE 三方一致。11、13 都删除 id=2，另一个匹配条件不同。|
|16–19、23–24|6 条 INSERT/REPLACE 三方一致。18、19 各影响 3 行，24 影响 5 行。|
|20–22、25|4 条 UNION 的列标签、JDBC 类型、结果多重集三方一致，分别返回 4、3、6、4 行。|
|8、14、15、26|4 条不改写，无候选执行。|

REPLACE 的初始夹具只有 id 一列，预置 1 后又写 1，两版都只报告整条语句影响 2 行，无法检验新旧行不同的替换。最终夹具按 id % 100 建唯一索引，预置 101 与输入 1 冲突，校验实际替换和最终主键集合。以上不外推到有触发器、并发写入或其他约束的表，不作为性能收益。

[回归](regression.json)：Java 1,897 项单测、Python 101 项、静态诊断 1,037 组输入和 116 对隔离控制。原 90 条默认改写回放逐项未变，另复核[16 条差异](rewrite-residuals.json)和[原有 7 条 OR 输入](or-select.json)。双版本本次只跑 DmlPreviewParityIT，含每版原有的 7 条访问预览，并非同构建全部集成测试。

在 benchmarks/business-sql/parity 目录复核：

~~~sh
python3 check_or_writes.py "$MPA_SOAR_ORACLE" "$JAR" | diff - ../acceptance/2026-12-12-or-writes/after.json
python3 -m unittest test_oracle_rewrites
~~~

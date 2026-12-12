# 2026-12-12 双版本验收：公开 YEAR 查询通过；递归索引未通过

同一 JAR（SHA-256：`55fb4692104f89069cc149f9180ceb712634ca64441c447b7111e0b8a13390c2`），同一合成 300,004 行 InnoDB 夹具；使用外盘原 mysqlqa 虚拟盘，Docker 和 containerd 的来宾挂载均已核实。不使用内盘默认 Docker。英文运行路径仅用于避免 macOS VZ 打开非 ASCII 磁盘路径时报错，系统盘和数据盘仍指向原外盘文件。

| MySQL | 计划（前 → 后） | 实际 ROWS_EXAMINED 中位数 | 服务端耗时中位数 |
|---|---|---:|---:|
| [8.0.20](8.0.20.json) | ALL → range / ix_trip_day | 300,078 → 5,551 | 37.249 → 3.917 ms |
| [8.0.44](8.0.44.json) | ALL → range / ix_trip_day | 300,004 → 5,477 | 28.824 → 2.844 ms |

程序生成半开日期范围，分组、计数投影不变；两个版本各比对 8 对、74 组结果，独立连接复核了结果和扫描计数。只说明该夹具，不横比两版本的绝对耗时。WorkloadReleaseIT 的两个版本均通过。

固定 SOAR 与 Java 的**在线索引建议**：[8.0.20](../../parity/dual-mysql/8.0.20-recursive-index.json)、[8.0.44](../../parity/dual-mysql/8.0.44-recursive-index.json) 各 6 条原始样本，另加一条不计入分母的阳性对照。两版都是 48、66、67 一致，47、69、73 不一致：47 Java 多列出 address(city_id)；69 Java 的组合索引比上游少 first_name 尾列；73 Java 少 customer_list(address)。这是建议内容差异，不证明任一索引更快；没有应用 DDL。两个 RecursiveCommonIndexIT 均报失败，未放宽断言。

[同一 JAR 各测试套件的最终结果](integration.json)：共 21 个集成用例，19 通过，2 失败，0 跳过。VerifyReleaseIT 按冻结语料校正固定输出的空格；SoarParityIT 单独断言离线字典特有的页大小提示，仍要求实际索引定义和前缀等所有其余字段相同。两套测试修正后均已在两个版本重跑通过。未改变生产 JAR。

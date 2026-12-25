# v0.7.0 · 第二批公开电商 SQL / Olist and mall

**仅公开数据复现**。新增单库显式 `--auto-shape yearCount`，不是通用 YEAR 支持。[设计](../../../../docs/superpowers/specs/2026-12-25-business-gain-v070.md) · [调用方法](../../../../REFERENCE.md) · [第一批 QAN](README.md)

## 来源与归因

1. [mall，dcaa93b，示例库](https://github.com/macrozheng/mall/blob/dcaa93b3150352e5044708d7211b5bed0af4509f/document/sql/mall.sql)。仅取 oms_order 与 pms_sku_stock 的建表和样例行，未执行整份脚本。按 [OmsOrderDao.getList](https://github.com/macrozheng/mall/blob/dcaa93b3150352e5044708d7211b5bed0af4509f/mall-admin/src/main/resources/dao/OmsOrderDao.xml) 关闭所有可选参数，并展开 [PmsSkuStockMapper.selectByPrimaryKey](https://github.com/macrozheng/mall/blob/dcaa93b3150352e5044708d7211b5bed0af4509f/mall-mbg/src/main/resources/com/macro/mall/mapper/PmsSkuStockMapper.xml) 的列清单，取首条示例键。不是生产慢日志。8.0.44 订单列表 ALL，65 行检查、48 行返回；库存 const，1 行检查、1 行返回。无充分证据裁列、增加过滤或给小表加键。库存更新和其他写操作不回放。
2. [电商分析项目，26c61b9，问题 2](https://github.com/ayush13-0/Ecommerce-Python-SQL-Project/blob/26c61b94ba4a10bbf7da33d2b232f675ba49a920/README.md) 和同版 notebook 均以 2017 年订单计数为目标。上游 [orders.csv](https://github.com/ayush13-0/Ecommerce-Python-SQL-Project/blob/26c61b94ba4a10bbf7da33d2b232f675ba49a920/orders.csv) 与 [Olist 官方订单数据](https://github.com/olist/work-at-olist-data/blob/d9e49802f3e92d09ee94ab9ccc5e457f207a8959/datasets/olist_orders_dataset.csv) 字节一致，SHA-256 为 8df58ef3d2d7e9944010f7beecd9b75367f5588ec6e3c91cec19ae3345ef9ecf。99,441 单，2016/2017/2018 分别 329/45,101/54,011。未筛掉取消单、未扩量、未用最稀疏年份。仓库不含 CSV、真实标识符或查询返回明细。
3. 上游 SQL 建库文件为空，notebook 默认 CSV 读取及类型推断对应 TEXT，不保证与作者服务器实际定义相同。故预先定义 raw（文本，拒绝）、plain（普通 DATETIME、订单主键）、indexed（同表额外普通日期键 ix_time）。空日期导入 NULL。**后两组是重建情景，不是原系统 DDL**。索引仅在一次性建表时预置，程序从未安装索引。不跨组计算加速，不把多库、多版本、重复测量算作新模板。
4. [8.0.44 预实验](orders-pilot.json)：v0.6.7 原有 group 入口两端均拒绝；无索引手工对照 21.049→21.635 ms，仅 2/8 胜。有索引 16.448→10.322 ms，8/8 胜。故限定于年度 COUNT 列投影。预实验不计入自动推荐。

## 自动执行证据

~~~sql
select count(order_id) from orders where year(order_purchase_timestamp) = 2017
-- 程序生成（私有结果与预期逐字符核对）
select count(order_id) from orders where (order_purchase_timestamp >= '2017-01-01' AND order_purchase_timestamp < '2018-01-01')
~~~

重建库每个版本、每个入口独立执行，驱动验证两侧均为 45,101；程序核对一行聚合输出的标签、类型与值。原 SQL 谓词偏移 [41,78)。raw 两入口均 SHAPE_PROOF_MISSING，不生成自动候选。plain 为 ALL → ALL，检查行 99,441 → 99,441，均 NO_GAIN。indexed 为 index → range，实际检查行 99,441 → 45,101，减少 54.65%，各次均 RECOMMENDED。单次正式 8 对，预热不计分；服务端计时不含日期预检、建连、建表或分析成本。日期预检可能扫描全表，不声称工具端到端耗时下降。

|MySQL / 证据|入口|无日期键 ms|有日期键 ms|有键下降|胜数|
|---|---|---:|---:|---:|---:|
|[8.0.44](orders-8.0.44.json)|workload|14.900 → 15.057|14.076 → 8.219|41.61%|7/8|
|[8.0.44](orders-8.0.44.json)|compare|19.043 → 23.420|9.476 → 6.042|36.23%|7/8|
|[8.0.44-repeat](orders-8.0.44-repeat.json)|workload|10.883 → 12.155|8.107 → 5.279|34.89%|8/8|
|[8.0.44-repeat](orders-8.0.44-repeat.json)|compare|11.038 → 12.423|8.083 → 5.262|34.89%|8/8|
|[8.0.20](orders-8.0.20.json)|workload|15.018 → 18.319|11.936 → 8.789|26.37%|8/8|
|[8.0.20](orders-8.0.20.json)|compare|14.071 → 17.166|12.217 → 8.963|26.63%|8/8|
|[8.4.4](orders-8.4.4.json)|workload|11.961 → 13.372|8.919 → 5.669|36.44%|8/8|
|[8.4.4](orders-8.4.4.json)|compare|11.347 → 12.582|8.691 → 5.471|37.04%|8/8|

按预先固定的 8.0.44 首轮 workload 为主，只统计 Olist 这一个公开重建模板。indexed 组 N/E/G/V/R = 1/1/1/1/1；plain 为 1/1/1/1/0。无索引保留原文，采用方案收益为 0，实际试跑退化仍在表内。raw 仅作类型控制。未取得业务频次及生产快照，H 与历史触达率未知，digest 的 1 次 / 0 秒仅供回放传输。旧版拒绝故没有同口径旧版自动执行时间；表中是同一候选包内的原文与改写对照，不是新旧工具测速。**不宣称真实业务成功率或生产节省。**

首次实现试验曾临时复用 group。因旧组对外输出策略不同，最终改用独立枚举值，不扩张旧组。上述四份正式回放均为同一最终候选包，在新容器及新快照执行，复测不替换首轮。仅比较时的数据库账号只授予测试 schema 与必要的 performance_schema SELECT 权限。

## 复算

在项目根目录使用已构建的本地 JAR，预先配置并确认专用外盘 mysqlqa 与三版镜像；下载上述固定 CSV 到私有目录。下列驱动仅操作自己启动的临时容器，数据库目录使用 tmpfs；要求核对固定数据 SHA，结束删除该容器。各版输出写入不同的新路径，不覆盖归档。

~~~sh
python3 benchmarks/business-sql/auto-optimize/replay_orders.py 8.0.44 "$ORDERS_CSV" "$NEW_REPORT"
~~~

**English.** This is a public-data reproduction, not a production benchmark. The original annual count and the emitted half-open interval returned 45,101. The indexed DATETIME fixture benefited across all three versions, the unindexed fixture did not, and the TEXT control was rejected. No production query weights were available.

## T57 回归记录

[机器摘要](regression.json)。在 v0.6.7 独立检出叠加本次改动，保留原历史证据，避免把工作目录的历史文件差异带进验收。JDK 25 单元测试 2,099 项、Python 业务 79 项、parity 97 项通过。候选包 SHA-256 为 `16b593da3bea664a04ecdde60407af17a2aadff1b6bf321487553066dcb8a639`。

- 全量真库 21 套 45 项，首轮 44 通过。AutomaticShapesIT 的 8.0.44 semi9 结果相同，但原文一轮检查 100,009 行而服务端毫秒缺失；判定 INCONCLUSIVE，未改用客户端时间。
- 相同包整套复核，8.0.44 通过，8.0.20 noInnerIndex 超时、8.4.4 groupBag 计时不完整。临时暂停专用来宾的校时服务再复核该套，三个版本全部通过。按套件最新结果合计 45/45，不是一次全绿。暂停前后各 400 次独立探针均无异常，无法确认原因，保留偶发失败风险。已恢复服务并停止本轮启动的专用虚拟机，无遗留容器。
- 这些失败均为历史夹具，不是年度订单样本。未修改超时、推荐门槛或测试断言，未从不同运行挑选单次 SQL 轮次。

## T58 结论

五轮交替离线对照 v0.6.7，空闲率合格（前后最低 67.84%），AST P95 +0.884%、审核 P95 +3.675%、批处理 +1.451%、峰值 RSS −0.114%，均未超过 +15%。环境未达标的尝试单列，不计入合格轮次。63 条诊断控制、22 条模拟测量保持，未检测到 JDBC 请求数增加。这里只衡量工具开销，不能与 SQL 加速相加。

结论为**公开复现通过**，并非正式发布。按单一公开模板，有日期键情景相对旧版新增 1 条实测推荐、流失 0；无键新增 0。样本是公开分析 SQL，不是生产慢日志；没有来源快照和业务权重，暂不推断生产成功率。第一批 QAN 仍仅作离线证据。

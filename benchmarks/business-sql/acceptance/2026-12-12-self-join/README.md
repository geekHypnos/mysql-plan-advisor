# 同表自连接索引与字典改写复测

固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b。JAR SHA-256 `baa5804cf1468a0cb902ae31332ad9b594dc6093ac69eca686a4036fcf5d744c`。1,901 项 Java 单测，106 项 Python 检查；双版本专项 10 项通过（RecursiveCommonIndexIT、IndexBudgetIT、UniqueSamplingParityIT、MetadataRewriteParityIT）。非新构建全量回归。

## 自连接

```sql
SELECT x.id FROM tickets x JOIN tickets y ON x.a=y.b WHERE x.c=1 AND y.a=2
```

固定策略按同一查询块的绑定和连接边识别两侧，在各自别名内先排固定过滤列，再排等值连接列。#148 生成 x(c,a)、y(a,b)，不会把不同别名的列拼成同一索引。已有键覆盖时不重复建议；单侧固定、跨表、范围过滤、多条边、采样阈值淘汰、列数或字节预算不能容纳完整键时保留原独立路径。展示用固定版引用不参与建键。

[前一构建](../2026-12-12-index-effects/README.md)与本次[8.0.20](8.0.20-catalog-boundaries.json)、[8.0.44](8.0.44-catalog-boundaries.json) 使用相同合成数据。#148 的三组均返回同样结果。表中数字为 Performance Schema 的 ROWS_EXAMINED，不是估算值或耗时。

|两版结果一致|仅原始索引|修复前|修复后|固定版|
|---|---:|---:|---:|---:|
|无匹配|2,000|20|4|4|
|匹配两行|2,006|24|7|7|

每版 64 条中物理建议 38 一致、24 不同、2 条固定版报错。以原 25 条差异为固定复测集，本项目 14 条检查更少、11 条持平。#148 已一致，不再计入 24 条差异。其余涉及外连接保留侧、跨别名及跨 UNION 分支归属。原始建议并不一定比不加键好；单次测量不能推断线上收益。

## 字典改写

[8.0.20](8.0.20-metadata-rewrites.json) 和 [8.0.44](8.0.44-metadata-rewrites.json) 的 metadataLifecycle 记录 904–907 的首次、禁用、再次输入候选和反例。四项禁用均无改写步骤，启用均产生候选，三条 SELECT 由独立夹具比较列标签、类型及结果，INSERT 只核对预览。COUNT 再次输入不满足规则条件；sub2join、star2columns、insertcolumns 的候选再次输入在在线准入阶段被拒。另对这些输入调用 SDK 的原规则预检，确认读取字典之前已经拒绝。不能将在线拒绝计为成功执行第二次改写。未扩大应用执行权限。

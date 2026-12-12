# 外连接的索引对照视图

构建 SHA-256：`0c0bf22f586b7efa13a2b80b91c90dc4ec54239f5c00572c8436ae743ad85f29`，固定 SOAR c12ae96。外盘 mysqlqa：[8.0.20](8.0.20.json)、[8.0.44](8.0.44.json)。

每版 45 条。#111、112、139–144 的物理建议不包含保留侧的 ON/USING 键，兼容视图额外提供这 8 条展示参考。对照新旧 JAR 的 45 条 SQL 哈希、源快照、上游 IDX 和物理建议均未变化。仅物理口径 33 一致、10 差异、2 不可比较；含展示参考 41 一致、2 差异（#114、115）、2 不可比较（#133、134）。两种口径不混计。无 DDL 执行。

前测在同一 45 条输入上用上一构建复现两版 #139 失败。当前构建运行 mvn -o package（1856 项），外盘预检后运行 mvn -o -Pit test-compile failsafe:integration-test failsafe:verify -Dit.test=RecursiveCommonIndexIT,SoarParityIT,TemporaryShadowIT（8 项）。本次为专项，不是整版回归。parity/test_live_indexes.py 同时校验旧版证据及本次展示参考未流入实际建议。

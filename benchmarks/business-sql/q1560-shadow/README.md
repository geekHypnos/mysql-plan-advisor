# Q1560 请求内负缓存影子采样

对象是 **WordPress 3.5.2 原生 wpdb**（Unix、PHP 5.6、每个 PHP 请求独立），不是 Java SDK 插件，也不是缓存实现。采样开关在 WordPress 构造默认数据库对象前决定一次。同请求中不再抽 SQL；数据库仍执行原 SQL，所有查询原样转发一次、原样返回。只观察 wpdb 实际执行的、过滤器处理后的 Q1560 形态：当前 users 表、ID 单列等号、纯数字或单引号数字。不同写法、原生 mysql 调用、其他连接和已被 WP 正缓存挡住的读取不算 N。此方案面向该调用形态，不用于复现历史站点或证明调用栈。

## 使用

1. 仅在没有其他 `wp-content/db.php` 的 3.5.2 测试站使用；不要覆盖已有路由/缓存 drop-in，也不要直接安装在其他 WP 版本。把本目录的 db.php 复制到 wp-content/db.php。
2. 在 Web 根目录外分别预建空的本地数据文件和请求侧计数文件，仅让 PHP 服务账户读写；按观测窗口单独存放。wp-config.php 中设置：
   ```php
   define('Q1560_ONE_IN', 100); // p=1/100；1 全采，0 关闭
   define('Q1560_LOG', '/private/logs/q1560-window.ndjson');
   define('Q1560_SELECTED_LOG', '/private/metrics/q1560-window.selected');
   ```
   未配置或未入样时按原样构造 wpdb。同一次抽样命中后、构造 wpdb 和执行 SQL **之前**，立即向独立计数文件追加一条固定标记（S 加换行，每请求一次，不含标识符）；请求结束时才写数据文件。两者只写现有普通文件：非阻塞排他锁、检查字节数与 flush/close；失败不重试、不改 SQL 返回。每个入样请求在独立 PHP 错误日志产生一个 `Q1560_WRITE` 回执（ok / short / failed、尝试写入耗时微秒、数据行摘要）。监控非 ok 与回执采集丢失；不要让 PHP 错误日志指向数据文件。
3. 默认 `python3 report.py window.ndjson --source observed` **只报告有效行的已观察计数**。需要全窗口估计时，等所有请求结束，使用专属、不轮转、不重复导入的数据文件；从 PHP 错误日志导出同一窗口的所有 `Q1560_WRITE` 和 `Q1560_COUNT_FAILED` 行，并提供该窗口预建的请求侧计数文件：
   ```sh
   python3 report.py window.ndjson --source observed --health receipts.log --selected-log /private/metrics/q1560-window.selected
   ```
   不能用请求量乘采样率或从数据/回执行数反算 selected；若入口无法独立计数就不传。核对记录数量、回执状态、有效行哈希及重数；文件缺失、短写、坏行、数量不符或缺少证据时 window_complete=false，比例及推算值均为 null。只对干净完整的记录计数；两路均漏且入口也漏计时，事后无法凭这两份日志发现。数据、回执与计数不得共用文件或跨窗口拼接；仅统计当前启用该 drop-in 的实例。此方案不提供断电落盘保证。删除专用 drop-in 或关闭采样即可停止。

## 统计契约

N 是实际匹配查询数（含错误）；Z 仅含成功返回零行；S 是连续缺失期间、同键再次查库仍为零的次数；C 是本会按缺失处理、实际却返回一行的次数。错误不会当作零行，并清除该键。不同请求不共享集合。在当前表名下规范化 ID（去前导零，不作机器整数转换）；切库、切站和非 SELECT 语句保守清空集合，包括不相关写入、事务边界，因此 S 对应此失效策略，不是最优缓存的理论收益。单请求最多保留 4096 个键，超出则清空重建。站外并发写、直接操作驱动、带副作用的 SELECT 不保证可见；C 用来发现冲突，C=0 不证明真实负缓存安全。其他查询形态及极长寿命的 PHP worker 不在适用范围。

样本输出 ΣS、ΣS/ΣN 和 ΣS/ΣZ；全窗口估计是 Σ(Sᵢ × one_inᵢ)，查询减少比例的加权估计为 Σ(Sᵢ × one_inᵢ)/Σ(Nᵢ × one_inᵢ)。比例是 0–1；零分母为 null，空日志不估算。每一行必须来自完整请求，整段窗口有已知且非零的入样概率。C>0 时不得直接推广该策略；S 是影子匹配数，不是已经避免的查询，也不包含错误返回或 Q1559。

## 合成验收

`PHP=/path/to/php python3 -m unittest -v test_shadow test_window`（已有 php 命令可省环境变量）。PHP 请求夹具模拟 wpdb 的执行返回和过滤后 SQL，检查参数、返回值、执行次数及输出字段；不是线上或真库测试。复算本目录示例报告：

```sh
log=$(mktemp); receipts=$(mktemp); export QA_SELECTED_LOG=$(mktemp)
for scenario in repeat write wrong errors empty; do
    php test_request.php "$log" 1 "$scenario" 2>>"$receipts" || exit 1
done
python3 report.py "$log" --source synthetic --health "$receipts" --selected-log "$QA_SELECTED_LOG"
```

[WordPress 3.5.2 数据库加载顺序](https://github.com/WordPress/WordPress/blob/3.5.2/wp-includes/load.php#L327-L337) · [wpdb 实际执行、计数与返回值](https://github.com/WordPress/WordPress/blob/3.5.2/wp-includes/wp-db.php#L1181-L1236)

受控真库验收：[WordPress 3.5.2 × MySQL 8.0.44 结果](live/acceptance.json) · [复跑说明](live/README.md)。

### 单实例 5% 灰度的额外门禁

业务入口用 **canary.py**，而非仅汇总日志的 report.py。每个关闭、已排尽在途请求的窗口一个目录：data、health、admissions 的语义同上；eligible.json 是由网关/调用方**抽样前**统计的该实例、相同路由、确实进入 WP 的合格请求数（一个非负整数）。不含静态资源、探活、缓存直出、同机其他实例、关闭采样时段；不能由入样数或日志回推。不要拼接不同实例/概率/不相邻窗口。三路日志窗口和入口分母须相同起止；无可信分母不估算。线上可用入口指标的窗口增量，不必给每个请求同步写文件。

同一实例按时间顺序执行 `python3 canary.py 窗口1 窗口2`。5% 下每窗至少 1000 个合格请求才核实际入样率；不足则 HOLD，不作外推。两侧各 0.5% 的二项尾检验，n=1000 时接受 33–69 个入样。异常一窗 HOLD、相邻两窗同类异常 STOP；足量但零入样、收到 Q1560_RNG_FAILED 或服务严重告警均立即 STOP。连续两窗不完整亦 STOP。健康日志导出必须同时保留 Q1560_RNG_FAILED（open/read/exception）、Q1560_COUNT_FAILED、Q1560_WRITE。对随机源故障应在实时告警通道直接通知值班，不必等封窗。门禁只给出动作，不变更任何业务实例。

可选 signals.json 示例：`{"critical":false,"on_p99_ms":250,"off_p99_ms":220,"on_n":1450,"off_n":1390}`。每侧同路由满 1000 次、开启比对照同时高于 5% 和 20ms，连续两窗 STOP；critical 表示已确认返回/连接异常、SLO、worker 或磁盘严重告警，一窗即 STOP。没有 signals 时不评价生产 P99/SLO，不能把 OBSERVE 当作业务无回归的证明。HOLD/STOP 不外推；STOP 后按部署流程改为 0，排尽在途请求，核对仍有流量而入口标记/数据/回执不再新增。始终不缓存查询结果。

隔离演练：沿用 live/README.md 中的专用实例，执行 `python3 live/run.py --drill`（从本目录）。演练仅在故障请求的 PHP 进程限制可读路径，不改设备、不改业务服务；正常段用实际派发计数作分母，关闭段另外计数，不混入 5% 窗口。

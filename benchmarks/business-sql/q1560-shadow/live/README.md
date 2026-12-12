# Q1560 真库对照（受控验收，不是生产抽样）

使用官方 WordPress 3.5.2 压缩包、PHP 5.6 CLI 的原生 ext/mysql 和独立 MySQL 8.0.44。每次请求从 wp-load.php 完整启动，通过 get_userdata() 读取；安装阶段仅关闭发信。没有模拟 SQL 结果、补 mysql_* 兼容层、开放网站或部署缓存。

- A/B 只切换 Q1560_ONE_IN=0/1；同一临时站点、插件、用户表、请求脚本和起始缺失 ID。每个场景、每个模式都是全新 PHP 进程。
- 重复零行：连续读三次。写入失效：读空 → 同连接插入 → 连读两次。并发创建：A 读空后保持连接，B 在另一条原生 MySQL 连接事务中插入并 COMMIT，A 再连读两次。用不同 CONNECTION_ID 和 COMMIT 成功作为同步条件，不靠 sleep。最后一次成功读取也检查 WP 的正缓存。
- 通过原始用户行全部字段、角色与权限数组比较返回结果；用 mysql.general_log 按 reader/writer 的 thread_id 分别比对**完整有序 Query 序列**（包括启动查询，不包括 Connect/Init DB/Quit）。用 SELECT CONNECTION_ID() 作界，再对照业务段的 wpdb 计数，以及服务端实际收到的 Q1560 数。两模式的读写会话 ID 不要求相等。
- 开关两侧都必须执行全部原 SQL；关闭侧不许有采样行，开启侧每次请求恰好一行。逐行核对 N/Z/S/C，再调用正式 report.py 汇总并独立断言所有字段。S 是“若启用本可省”，不是已省；C 是观察到的旧负结果错误。

## 复跑

仅用专用的、允许记录**全部**测试 SQL 的临时数据库。不要在业务库启用 general_log。需要 docker、Python 3、tar，以及含 ext/mysql、json、hash、ctype、filter 的 PHP 5.6 CLI。WordPress 官方归档由脚本校验 SHA-256。

```sh
# DOCKER_HOST 指向预期的测试引擎。仅绑定回环；数据和审计表在 tmpfs。
export QA_CONTAINER="q1560-qa-$(date +%s)"
export MYSQL_PWD="$(openssl rand -hex 18)"
docker run -d --rm --name "$QA_CONTAINER" --tmpfs /var/lib/mysql \
  -e MYSQL_ROOT_PASSWORD="$MYSQL_PWD" -e MYSQL_ROOT_HOST=% -p 127.0.0.1::3306 \
  mysql:8.0.44 --default-authentication-plugin=mysql_native_password \
  --collation-server=utf8mb4_general_ci --skip-log-bin --sql-mode= --general-log=ON --log-output=TABLE
# 等待数据库就绪（用 docker exec ... mysql -e 'SELECT 1' 检查）
export PHP=/path/to/php-5.6
export QA_WP_ARCHIVE=/path/to/wordpress-3.5.2.tar.gz
python3 run.py
docker stop "$QA_CONTAINER"
```

run.py 使用随机独占 schema，退出时删除；被测站点和逐请求日志均为临时文件。报告只保留计数、返回形态与比较摘要，不发布账号、密码或审计日志。

[本次实测报告](acceptance.json)：安装后先单独做一次关闭采样的常规启动，以持久化 WordPress 首次创建的 cron 计划；不删除或忽略启动 SQL。六次对照请求逐条相等。三个入样请求 N/Z/S/C=7/5/2/1；在这个固定工作负载内 S/N=28.57%，S/Z=40%，不是生产收益预测。

## 低比例时延试采

同一专用容器运行 `python3 run.py --pilot`：功能验收之后，仅在性能段关闭 general_log。4 个并发客户端，每组 1000 个独立 PHP CLI 请求；每块等量交错随机排列关闭和 1/20 抽样，请求都执行 3 次实际 Q1560。进程结束（含析构写日志）后用父进程单调时钟计时，不含线程池排队。从请求入口的独立计数文件获取入样数，不从数据或回执反推。客户端观察到的 selected 仅作额外交叉核对，不作为报告输入。用同一批真实数据和回执分别替换缺失、少一和多一的计数文件，验证估计均为 null。PHP 回执的 us 覆盖数据文件打开/锁/写/flush/close，不含回执自身的写入；回执开销包含在端到端时间内。P95/P99 用最近秩。这是单机受控测量，不是生产 HTTP 压测。

[最新受控 5% 试采和真库回归报告](pilot-acceptance.json)（不是生产环境的时延或收益承诺）。

[请求入口独立计数试采及异常对照](admission-pilot.json)：完整窗口 48 条；保持数据和回执不变，计数缺失、47、49 均未外推。

### 三轮 P99 复测

在上述专用容器中顺序以 QA_PILOT_SEED=1561、1562、1563 各运行一次 run.py --pilot。种子只控制每块开关排列，不控制真实入样抽签。各轮独立建站、预热、封窗；不合并各轮百分位。每轮按原 50 个时间块成对有放回重采样 2,000 次，两侧各取最近秩 P99，记录“开 − 关”的百分位区间；这是对本轮尾部不确定性的近似，不排除跨块系统抖动。原始轮报在 repeat-pilot/，用 python3 summarize_rounds.py 重算摘要。

[单实例 5% → 随机源故障 STOP → 0 回退验收](gray-rollback.json)。

# Q1559 / Q1560：WordPress 3.5.2 源码能解释什么？

**两种形态可以出现在同一次按 ID 取用户的调用中，但并非一一对应。** 下列核对只说明官方 3.5.2 标签具备相应代码路径，不证明 QAN 夹具运行了该版本、启用了某个插件或使用了特定缓存后端。查询形态见[本地指纹](template-shapes.csv)。

## 单用户读取：何时会连发两条查询？

1. `get_userdata(id)` 调用 `get_user_by('id', id)`。后者通过 `WP_User::get_data_by` 读用户：有效 ID 在 `users` 缓存中未命中时，才按 ID 等号查用户表整行（Q1560 形态）。若数据库也无此用户，函数直接返回失败，不会从这次初始化触发元数据查询。[pluggable.php 120–145](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/pluggable.php)；[capabilities.php 530–581](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/capabilities.php)
2. 取得用户后，`init → for_blog → _init_caps` 通过 `get_user_meta` 读权限键。后者委派给 `get_metadata('user', …)`；若过滤器没有提前返回且元数据未缓存，它以**单元素 ID 数组**调用 `update_meta_cache`。该函数复查 `user_meta` 缓存，只对缺失的 ID 用 `IN` 取用户 ID、元数据键和值，把该用户所有键的值分组写入缓存，之后才在 PHP 中选所需的键。这解释了为什么只读一个权限键也可能出现 Q1559，而不是按权限键过滤的 SQL。[capabilities.php 514–519、706–718、968–975](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/capabilities.php)；[user.php 836–838](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/user.php)；[meta.php 267–303、524–585](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/meta.php)

两层缓存独立：用户行已缓存而元数据未缓存时，这条路径可以只发 Q1559；反过来可以只发 Q1560。因此不能从两个指纹的次数推断缓存命中率。直接给 Q1559 加单键过滤也不是等价优化：缓存的契约是该用户的全部元数据。

## 批量预热：为何不能把 Q1560 归到 cache_users？

`cache_users($user_ids)` 剔除已有用户缓存的 ID；无剩余则返回。有剩余时它在用户表用 **ID IN (列表)** 而不是 **ID = 值**，即使列表只有一个元素，源码构造仍是 IN。随后仅对实际返回的用户写用户缓存，并把这些 ID 交给 `update_meta_cache('user', …)`。后半段可以产生 Q1559，前半段不是所观察的 Q1560 等号形态。归一化的 `?+` 不给出每次执行的列表长度，不能据此断言批量预热或逐用户循环。[pluggable.php 156–174](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/pluggable.php)；[meta.php 542–559](https://core.svn.wordpress.org/tags/3.5.2/wp-includes/meta.php)

## 怎样验证归因

Q1560 的 1,962 个桶均为 Rows_sent_min=0、Rows_sent_max=1；在调用数与行数同口径下，108,825,139 次调用共返回 48,774,731 行，即 **60,050,408 次返回零行**。上述单用户初始化路径不能用这批零行调用解释后续的权限元数据读取。[原始指标归档](https://github.com/percona/qan-api/tree/44dc676879a470120e39e39593083854e4248987/test/qan/003)；[汇总](q1559-q1560.json)

归档中有 1,955 个两类都有调用的五分钟桶，但七个可比样例时段中没有一对样例共享用户 ID；不同类各自抽样，既不能当作关联追踪，也不能据此排除同请求路径。[归档统计](q1559-q1560.json) 要验证同请求连发，应对一次请求记录调用点、先后顺序、请求内可关联的匿名用户标识、两层缓存命中状态及用户行是否存在；不要记录元数据值。只有确认同一请求内对一组用户反复单查，才值得对比批量预热前后的查询数与请求耗时。

请求内重复零行的后续观测工具见 [Q1560 最小影子采样](../../q1560-shadow/README.md)；该工具的合成验收报告不计入七天历史样本。

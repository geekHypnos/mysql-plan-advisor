package advisor.cli;

import advisor.core.StatementRewriteSequence.Rule;
import java.util.Set;

/** Public report boundary: only reviewed constants, never arbitrary SDK/driver text. */
final class RewriteExplanation {
    private RewriteExplanation(){}
    private static final Set<String> EXACT=Set.of(
            "MySQL 的 COUNT(DISTINCT *) 不接受通配符参数；它不是 SELECT DISTINCT *，读取唯一键也不能修复。",
            "当前投影没有需要展开的星号。","展开后的来源列数与显式目标列数不一致。",
            "已显式指定目标列清单。","无法确认当前会话的持久基础表。",
            "固定版 sub2join 不转换 EXISTS 或 NOT EXISTS，保留原文。","子查询对照需要完整样本，不能含未绑定参数。",
            "固定版对照只支持不同基础表之间的单列 IN 或 NOT IN。",
            "WHERE 的合取条件中没有可独立转换的 IN 或 EXISTS 子查询。",
            "WHERE 中存在多个成员子查询，不能作为单个连接改写。",
            "EXISTS 缺少明确限定的内外层等值关联键。","无法确认内外层关联键的比较类型相容。",
            "固定版 COUNT 预览需要直接列参数，不推断表达式或带注释的文本。",
            "OR 合并预览需要完整样本，不能含未绑定参数。","同列 OR 分支的常量类型不一致，不合并。",
            "同一查询块和括号层内没有可合并的同列 OR 常量比较。",
            "OR 合并预览只处理基础表上列来源明确的 WHERE 或 JOIN ON 条件。",
            "离线 HAVING 预览仅前移单表直接分组键条件，不前移聚合或聚合别名。",
            "仅支持单表直接投影 DISTINCT * 或同表限定星号的离线预览。",
            "计数投影已经使用 COUNT(*)，没有需要替换的列参数。",
            "仅接受无修饰、无条件的单条 DELETE FROM [schema.]table。",
            "没有可替换的 UNION 去重运算符。","没有缺少 ORDER BY 的可处理分组。",
            "未找到能证明投影无重复的非空唯一键，保留去重操作。",
            "COUNT 的列来自外连接可补 NULL 的一侧，基础列 NOT NULL 不足以改写。",
            "无法证明基础列非空，按列计数与按行计数可能不同。","无法保留原 COUNT 的输出列名，不生成候选。",
            "未能确认持久表分组列，或聚合别名与基础列同名。","没有可前移的分组键条件：聚合、混合 OR 或类型未证明。",
            "来源列数与当前会话可见的目标列数不一致。","UNION 各分支的投影列数不一致。",
            "拒绝移除写语句的整个 WHERE。","谓词中没有可安全消除的布尔常量项。","写语句没有可修改的 WHERE。",
            "没有可规范化的整数显示宽度。","没有需要修改的指定表选项。","没有可移除的谓词括号。",
            "格式化不丢弃注释或提示。","语句已符合当前规范格式。","语句已使用分号终止。","指定分隔符已存在，或与原文标记冲突。");
    static String reviewedOr(String reason,String fallback){return reason!=null && EXACT.contains(reason)?reason:fallback;}
    static String publicText(Rule rule,String reason,String code){
        if(EXACT.contains(reason))return reason;
        if(rule==Rule.COUNT_STAR && "AGGREGATE_GROUP_ORDINAL".equals(code))return "GROUP BY 的序号指向 COUNT 聚合投影，不能作为分组键。";
        if(rule==Rule.COUNT_STAR && "UNRESOLVED_COUNT_QUALIFIER".equals(code))return "计数列的限定名在本查询块找不到，且分组序号指向 COUNT 聚合投影。";
        if(rule==Rule.OR_TO_IN && "未找到可在当前基础表作用域内按列合并的 OR 常量比较。".equals(reason))
            return "当前查询块没有可合并的同列 OR 常量比较；无需查询列类型。";
        if("STATEMENT_TYPE_NOT_APPLICABLE".equals(code))return "这条规则不处理当前步骤的语句类型。";
        if("UPSTREAM_NO_OP".equals(code))return "固定版 SOAR 注册了此规则，但其函数不修改 SQL。";
        if("METADATA_REQUIRED".equals(code))return "缺少或无法读取此规则所需的持久表元数据。";
        return switch(rule){
            case DML_TO_SELECT -> "无法从当前写操作构造受支持的只读访问预览。";
            case STAR_TO_COLUMNS,INSERT_COLUMNS -> "无法确认投影列与当前可见列的绑定、顺序和数量。";
            case HAVING -> "不能证明前移该条件会保留分组和聚合的结果。";
            case ORDER_BY_NULL_ACCEPT_UNORDERED -> "需要缺少显式排序且支持无序输出的分组查询块。";
            case UNION_ALL_ACCEPT_DUPLICATES -> "没有可在当前集合运算结构中替换的去重 UNION。";
            case OR_TO_IN -> "不能证明可合并的 OR 分支比较同一列且常量类型相容。";
            case DML_ORDER_ACCEPT_ORDER_INDEPENDENT -> "需要可定位的单表 UPDATE 或 DELETE 排序，且不带 LIMIT。";
            case SUB_TO_JOIN -> "缺少可转换的成员子查询，或不能确认列类型、重复行和 NULL 语义。";
            case DISTINCT_STAR -> "不能确认去重投影含非空唯一键。";
            case STANDARD,DELIMITER -> "不能在保留原文标记及语句边界的前提下进行格式调整。";
            case ALWAYS_TRUE -> "没有可按当前规则消除的恒真条件，或无法保留过滤语义。";
            case COUNT_STAR -> "不能确认计数列非空且输出列名可保留。";
            case ENGINE_ACCEPT_INNODB,AUTO_INCREMENT_ACCEPT_RESET,INTEGER_WIDTH_ACCEPT_LEGACY -> "没有适用的列或表选项，或其定义无法完整确认。";
            case TRUNCATE_ACCEPT_DDL -> "仅支持无条件的单表 DELETE。";
            case RM_PARENTHESIS -> "不能在保留运算优先级及原文边界的前提下删除括号。";
            case IN_NULL,OR_TO_UNION,JOIN_TO_SUB -> "固定版注册函数不生成改写。";
        };
    }
}

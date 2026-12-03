package advisor.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import static advisor.core.ExplainPlan.Operator.*;
import static advisor.core.Finding.Severity.*;

final class StaticRules {
    private StaticRules() {}

    static List<Finding> run(ExplainPlan plan, AnalyzeOptions options) {
        return run(plan,options,null);
    }

    static List<Finding> run(ExplainPlan plan, AnalyzeOptions options, ParsedQuery singleBlock) {
        Objects.requireNonNull(options);
        var out = new ArrayList<Finding>();
        visit(plan.root(), options, out, singleBlock);
        return List.copyOf(out);
    }

    private static void visit(ExplainPlan.Node n, AnalyzeOptions options, List<Finding> out, ParsedQuery singleBlock) {
        if (n.operator() == TABLE) {
            boolean large = n.estimatedRows().filter(r -> r >= options.minScanRows()).isPresent();
            if (large && n.accessType().filter("ALL"::equalsIgnoreCase).isPresent())
                out.add(new Finding("FULL_TABLE_SCAN", WARNING, "预计逐行扫描整表，扫描行数达到筛查阈值。",
                    n.evidence(), "核对过滤条件和返回比例；需要读取大部分数据时，全表扫描可能合理。"));
            if (!n.possibleKeys().isEmpty() && n.chosenKey().isEmpty())
                out.add(new Finding("INDEX_NOT_CHOSEN", INFO, "存在候选索引，但计划未选择索引。",
                    n.evidence(), "检查候选索引的前导列、条件选择性及统计信息，不要直接强制使用索引。"));
            if (large && n.filteredPercent().filter(p -> p <= options.maxFilteredPercent()).isPresent())
                out.add(new Finding("LOW_FILTER_EFFICIENCY", WARNING, "预计扫描较多行，过滤后保留比例低。",
                    n.evidence(), "核对能否更早应用过滤条件，并用实际数据验证估算。"));
        }
        if (n.usingFilesort().orElse(false)) {
            var evidence=new ArrayList<>(n.evidence());
            if(singleBlock!=null && n.operator()==ORDERING && n.path().equals("root/ordering_operation"))
                singleBlock.orderByEvidence().ifPresent(evidence::add);
            out.add(new Finding("FILESORT", INFO, "计划需要额外排序。", evidence,
                "核对 ORDER BY 或分组的顺序及输入行数；filesort 本身不代表发生磁盘排序。"));
        }
        if (n.usingTemporaryTable().orElse(false) || n.operator() == MATERIALIZATION) {
            var evidence = new ArrayList<>(n.evidence());
            if (n.operator() == MATERIALIZATION)
                evidence.add(Evidence.plan(n.path(), "operator", "materialized_from_subquery", "enum"));
            out.add(new Finding("TEMPORARY_TABLE", INFO, "计划使用临时表或物化子查询。", evidence,
                "核对去重、分组或子查询的中间结果规模，不据此断言临时表已落盘。"));
        }
        for (var child : n.children()) visit(child, options, out, singleBlock);
    }
}

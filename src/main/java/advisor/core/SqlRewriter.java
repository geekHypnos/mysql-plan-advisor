package advisor.core;

import java.util.*;
import java.time.LocalDate;
import java.time.DateTimeException;
import net.sf.jsqlparser.schema.Table;

/** No connection or executor: candidate generation only consumes the original bound match. */
final class SqlRewriter {
    static List<RewriteCandidate> candidates(ParsedQuery q,int blocks,List<SqlRules.RangeMatch> matches,MetadataReader metadata,List<String> warnings){
        if(matches.isEmpty())return List.of();
        var m=matches.getFirst();
        String code=m.code();
        if(matches.size()>1){
            String codes=String.join(" / ",matches.stream().map(SqlRules.RangeMatch::code).distinct().toList());
            return skip(warnings,codes,"存在多个 YEAR/DATE 等值谓词，当前不组合改写。");
        }
        if(blocks!=1)return skip(warnings,code,"包含多个查询块，当前只改写单一查询块。");
        if(!(q.ast().getFromItem() instanceof Table) || !SelectGuard.list(q.ast().getJoins()).isEmpty())
            return skip(warnings,code,"当前只改写单一基础表，不处理 JOIN 或派生表。");
        return range(q,m,metadata,warnings);
    }
    static String interval(String col,LocalDate start,LocalDate end){
        return "("+col+" >= '"+start+"' AND "+col+" < '"+end+"')";
    }
    // Only for a caller that already proved the query shape and unique binding.
    static List<RewriteCandidate> range(ParsedQuery q,SqlRules.RangeMatch m,MetadataReader metadata,List<String> warnings){
        String code=m.code();
        boolean year=m.period()==SqlRules.Period.YEAR;
        LocalDate start,end;
        if(year){
            if(!m.literal().matches("[1-9][0-9]{3}") || "9999".equals(m.literal()))
                return skip(warnings,code,"年份超出 1000–9998 的支持范围。");
            start=LocalDate.of(Integer.parseInt(m.literal()),1,1);end=start.plusYears(1);
        }else{
            if(!m.literal().matches("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}"))
                return skip(warnings,code,"日期必须为 1000–9999 年间完整的 YYYY-MM-DD。");
            try{start=LocalDate.parse(m.literal());}
            catch(DateTimeException invalid){return skip(warnings,code,"日期不是有效公历日期。");}
            if(start.equals(LocalDate.of(9999,12,31)))return skip(warnings,code,"次日超出 MySQL 日期范围。");
            end=start.plusDays(1);
        }
        if(metadata.types().isEmpty())return skip(warnings,code,"缺少可确认列类型的元数据。");
        var ref=m.column();
        if(ref==null || ref.status()!=QueryFacts.Status.BOUND)return skip(warnings,code,"无法唯一绑定基础表列。");
        var column=metadata.boundColumn(ref);
        if(column==null)return skip(warnings,code,"缺少列类型元数据。");
        if(!"datetime".equals(column.type()) && !(year && "date".equals(column.type())))return skip(warnings,code,
                "列类型为 "+column.type().toUpperCase(Locale.ROOT)+"，仅支持 "+(year?"DATE 或 DATETIME":"DATETIME")+"。");
        String col=q.source(ref.node());
        String range=interval(col,start,end);
        var span=m.span();
        String candidate=q.sql().substring(0,span.start())+range+q.sql().substring(span.end());
        if(year && q.ast().getGroupBy()==null && q.ast().getSelectItems().size()==1
                && q.ast().getSelectItem(0).getExpression() instanceof net.sf.jsqlparser.expression.Function f
                && "COUNT".equalsIgnoreCase(f.getName()))
            SelectGuard.parseAutomaticSource(candidate);
        else SelectGuard.parseForAnalysis(candidate);
        return List.of(new RewriteCandidate(code,m.block(),span,candidate,"PENDING_VALIDATION",
            List.of("列为 "+(year?"DATE 或 DATETIME":"DATETIME")+"；所有非 NULL 值必须为完整合法日期，不含零月或零日。"),
            List.of("在同一快照比较结果，包括重复行和约定顺序。","分别运行普通 EXPLAIN 比较访问方式与预计扫描行数。")));
    }
    private static List<RewriteCandidate> skip(List<String> warnings,String code,String reason){
        warnings.add(code+" 未生成："+reason);return List.of();
    }
}

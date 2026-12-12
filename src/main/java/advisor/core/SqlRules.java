package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.schema.Column;

final class SqlRules {
    enum Period { YEAR, DAY }
    record RangeMatch(int block,BinaryExpression predicate,QueryFacts.Ref column,Period period,String literal,Evidence.Span span){
        String code(){return period==Period.YEAR?"YEAR_EQ_TO_RANGE":"DATE_EQ_TO_RANGE";}
        Finding finding(ParsedQuery q){
            return new Finding("NON_SARGABLE_PREDICATE",Finding.Severity.WARNING,"过滤列被函数包裹。",
                List.of(Evidence.sql(span,"predicate",q.sql().substring(span.start(),span.end()),"sql"),
                    Evidence.sql(span,"blockId",block,"block")),"确认列类型、日期范围与数据完整性后，评估等价范围条件。");
        }
    }
    record Matches(List<Finding> findings,List<RangeMatch> ranges,List<OrToIn> orToIn){
        List<RangeMatch> years(){return ranges.stream().filter(m->m.period()==Period.YEAR).toList();}
    }
    static Matches run(ParsedQuery q,QueryFacts facts,AnalyzeOptions options,MetadataReader metadata){
        var hits=new ArrayList<Finding>();
        var ranges=new ArrayList<RangeMatch>();
        var refs=facts.bindings();
        var definitions=metadata.boundColumns(facts);
        ComparisonReview.inspectUsing(facts,metadata,hits);
        OuterJoinFilter.inspect(q,facts.outerEdges(),refs,hits);
        var fixed=new HashMap<FixedColumn,Expression>();
        for(var fact:facts.predicates()){
            ComparisonReview.inspect(fact,definitions,hits,ComparisonReview.Mode.STANDARD);
            rememberFixed(fact,refs,definitions,fixed);
            if(!(fact.expression() instanceof BinaryExpression e))continue;
            RangeMatch match=null;
            if(e instanceof EqualsTo && e.getLeftExpression() instanceof Function f && f.getParameters()!=null &&
                    f.getParameters().size()==1 && f.getParameters().getFirst() instanceof Column c){
                if("YEAR".equalsIgnoreCase(f.getName()) && e.getRightExpression() instanceof LongValue y)
                    match=new RangeMatch(fact.block(),e,refs.get(c),Period.YEAR,y.getStringValue(),q.span(e));
                else if("DATE".equalsIgnoreCase(f.getName()) && fact.origin()==QueryFacts.Origin.WHERE &&
                        e.getRightExpression() instanceof StringValue day)
                    match=new RangeMatch(fact.block(),e,refs.get(c),Period.DAY,day.getValue(),q.span(e));
            }
            if(match!=null){
                ranges.add(match);
                hits.add(match.finding(q));
            }else if(columnFunction(e.getLeftExpression()) || columnFunction(e.getRightExpression()))
                hits.add(hit(q,e,fact.block(),"NON_SARGABLE_PREDICATE","过滤列被函数包裹。",e.getRightExpression() instanceof JdbcParameter
                        ?"年份或比较值是未绑定参数，不能生成具体日期范围。"
                        :"仅支持 YEAR(列) = 四位整数或 WHERE 中 DATE(列) = 完整日期字符串；当前比较形式不匹配。","predicate",q.source(e),"sql"));
            if(e instanceof LikeExpression l && l.getLeftExpression() instanceof Column &&
                l.getRightExpression() instanceof StringValue literal && LikePrefix.of(l)==LikePrefix.WILDCARD)
                hits.add(hit(q,e,fact.block(),"LEADING_WILDCARD_LIKE","LIKE 模式以通配符开头。","若业务只需要前缀匹配，可去掉前导通配符。","pattern",literal.getValue(),"text"));
        }
        emitFixedKeys(q,facts,refs,definitions,fixed,hits);
        for(var page:facts.pages())if(page.offset().getValue()>=options.minOffset())
            hits.add(hit(q,page.offset(),page.block(),"LARGE_OFFSET_PAGINATION","分页偏移量达到筛查阈值。","若业务允许，评估带稳定唯一排序键的游标分页。","offset",page.offset().getValue(),"rows"));
        var orToIn=OrToIn.match(q,facts,refs);
        orToIn.forEach(m->hits.add(m.finding()));
        return new Matches(List.copyOf(hits),List.copyOf(ranges),orToIn);
    }
    static List<Finding> fixedKeys(ParsedQuery q,QueryFacts facts,MetadataReader metadata){
        var refs=facts.bindings();var definitions=metadata.boundColumns(facts);
        var fixed=new HashMap<FixedColumn,Expression>();
        for(var p:facts.predicates())rememberFixed(p,refs,definitions,fixed);
        var hits=new ArrayList<Finding>();emitFixedKeys(q,facts,refs,definitions,fixed,hits);return hits;
    }
    private static void emitFixedKeys(ParsedQuery q,QueryFacts facts,Map<Column,QueryFacts.Ref> refs,
            Map<Column,MetadataReader.BoundColumn> definitions,Map<FixedColumn,Expression> fixed,List<Finding> hits){
        for(var key:facts.suffixes()){
            if(fixed.isEmpty())break;
            if(key.proofColumn()==null)continue;
            var c=key.column();var identity=fixedColumn(key.proofColumn(),refs,definitions);
            if(identity==null)continue;
            var predicate=fixed.get(identity);
            if(predicate!=null){
                var span=q.extent(predicate);
                var evidence=new ArrayList<Evidence>();
                evidence.add(Evidence.sql(q.span(c),"fixed_key",q.source(c),"sql"));
                evidence.add(Evidence.sql(span,predicate instanceof IsNullExpression?"is_null":"equality",q.sql().substring(span.start(),span.end()),"sql"));
                if(key.proofColumn()!=c)evidence.add(Evidence.sql(q.span(key.proofColumn()),"projection_source",q.source(key.proofColumn()),"sql"));
                hits.add(new Finding(key.clause()==QueryFacts.Clause.GROUP?"GRP.001":"CLA.005",Finding.Severity.INFO,
                    "WHERE 限制该键在本查询块内最多只有一个分组或排序取值。",
                    evidence,
                    "评估该键是否必要；不移除整个 GROUP BY，以免改变空输入时的结果。"));
            }
        }
    }
    private record FixedColumn(QueryFacts.Owner owner,String name){}
    private static FixedColumn fixedColumn(Column c,Map<Column,QueryFacts.Ref> refs,Map<Column,MetadataReader.BoundColumn> defs){
        var ref=refs.get(c);var col=defs.get(c);
        return col!=null && ref.block()==ref.owner().block()?new FixedColumn(ref.owner(),col.name()):null;
    }
    private static void rememberFixed(QueryFacts.Predicate fact,Map<Column,QueryFacts.Ref> refs,
                                      Map<Column,MetadataReader.BoundColumn> defs,Map<FixedColumn,Expression> fixed){
        if(!fact.conjunctive() || fact.origin()!=QueryFacts.Origin.WHERE)return;
        if(fact.expression() instanceof IsNullExpression n && !n.isNot() && n.getLeftExpression() instanceof Column col){
            var id=fixedColumn(col,refs,defs);
            if(id!=null)fixed.putIfAbsent(id,n);
            return;
        }
        Column c;Expression v;
        if(fact.expression() instanceof BinaryExpression eq && (eq instanceof EqualsTo || eq instanceof CosineSimilarity)){
            if(eq.getLeftExpression() instanceof Column left){c=left;v=eq.getRightExpression();}
            else if(eq.getRightExpression() instanceof Column right){c=right;v=eq.getLeftExpression();}
            else return;
        }else if(fact.expression() instanceof InExpression in && !in.isNot() &&
                in.getLeftExpression() instanceof Column left &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> values &&
                values.size()==1){c=left;v=values.getFirst();}
        else return;
        var id=fixedColumn(c,refs,defs);
        if(id==null)return;
        if(fact.expression() instanceof CosineSimilarity && v instanceof NullValue || fixesKey(defs.get(c),v))fixed.putIfAbsent(id,fact.expression());
    }
    static boolean fixesKey(MetadataReader.BoundColumn col,Expression value){
        String type=col.type();
        if(INTEGER_TYPES.contains(type)){
            if(value instanceof LongValue)return true;
            // For a string comparison even promotion to DOUBLE must not collapse adjacent integers.
            if(value instanceof StringValue s && s.getValue().matches("-?(0|[1-9][0-9]{0,15})"))
                return Math.abs(Long.parseLong(s.getValue()))<(1L<<53);
        }
        if(type.equals("year")){
            String year=value instanceof StringValue s?s.getValue():value instanceof LongValue n?n.getStringValue():"";
            if(!year.matches("[0-9]{4}"))return false;
            int y=Integer.parseInt(year);return y>=1901 && y<=2155;
        }
        // Equal sort/group keys under the column collation, not necessarily identical stored bytes.
        return (type.equals("char") || type.equals("varchar")) && value instanceof StringValue &&
                col.text().charset()!=null && !col.text().charset().isBlank() &&
                col.text().collation()!=null && !col.text().collation().isBlank();
    }
    private static final Set<String> INTEGER_TYPES=Set.of("tinyint","smallint","mediumint","int","bigint");
    private static boolean columnFunction(Expression e){
        return e instanceof Function f && f.getParameters()!=null && !f.getParameters().isEmpty() && f.getParameters().getFirst() instanceof Column;
    }
    private static Finding hit(ParsedQuery q,ASTNodeAccess node,int block,String code,String message,String advice,String metric,Object value,String unit){
        var span=node instanceof Expression e?q.extent(e):ParsedQuery.span(node);
        return new Finding(code,Finding.Severity.WARNING,message,
            List.of(Evidence.sql(span,metric,value,unit),Evidence.sql(span,"blockId",block,"block")),advice);
    }
}

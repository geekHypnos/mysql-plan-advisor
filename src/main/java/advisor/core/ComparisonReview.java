package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;

/** ARG.003. Report observed operand definitions, not an inferred CAST direction or access plan. */
final class ComparisonReview {
    private static final Set<String> STRINGS=Set.of("char","varchar","tinytext","text","mediumtext","longtext",
            "binary","varbinary","tinyblob","blob","mediumblob","longblob");
    private static final Set<String> NUMBER=Set.of("tinyint","smallint","mediumint","int","bigint","decimal","float","double");
    enum Mode { STANDARD, LITERAL_FAMILIES }
    static void inspect(QueryFacts.Predicate fact,Map<Column,MetadataReader.BoundColumn> cols,List<Finding> out,Mode mode){
        Expression p=fact.expression();
        if(p instanceof Between range && range.getLeftExpression() instanceof Column c){
            var col=cols.get(c);
            if(!literal(range,fact.block(),col,range.getBetweenExpressionStart(),out,mode))
                literal(range,fact.block(),col,range.getBetweenExpressionEnd(),out,mode);
        }else if(p instanceof InExpression in && in.getLeftExpression() instanceof Column c &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> values && !values.isEmpty()){
            // One finding per predicate. A mixed list is not classified by its first element.
            if(values.stream().allMatch(ComparisonLiteral::listMember))
                for(var v:values)if(literal(in,fact.block(),cols.get(c),v,out,mode))break;
        }else if(p instanceof BinaryExpression b && (p instanceof EqualsTo || p instanceof CosineSimilarity || p instanceof NotEqualsTo || p instanceof MinorThan ||
                p instanceof MinorThanEquals || p instanceof GreaterThan || p instanceof GreaterThanEquals)){
            Expression left=b.getLeftExpression(),right=b.getRightExpression();
            if(left instanceof Column l && right instanceof Column r){
                columns(l,r,cols.get(l),cols.get(r),ParsedQuery.span(b),fact.block(),out);
            }else if(left instanceof Column c)literal(b,fact.block(),cols.get(c),right,out,mode);
            else if(right instanceof Column c)literal(b,fact.block(),cols.get(c),left,out,mode);
        }
    }
    // USING has two input bindings but only one written identifier. Never resolve its merged output instead.
    static void inspectUsing(QueryFacts facts,MetadataReader meta,List<Finding> out){
        for(var key:facts.usingKeys()){
            var l=key.left();var r=key.right();
            if(l==null || r==null)continue;
            columns(l.node(),r.node(),meta.boundColumn(l),meta.boundColumn(r),ParsedQuery.span(l.node()),l.block(),out);
        }
    }
    private static void columns(Column l,Column r,MetadataReader.BoundColumn a,MetadataReader.BoundColumn z,
                                Evidence.Span predicate,int block,List<Finding> out){
        if(a==null || z==null || a.type().equals(z.type()) && !a.text().conflicts(z.text()))return;
        var evidence=new ArrayList<Evidence>();
        pair(evidence,l,r,"Type",a.type(),z.type());
        if(MetadataReader.TextDomain.different(a.text().charset(),z.text().charset()))
            pair(evidence,l,r,"Charset",a.text().charset(),z.text().charset());
        if(MetadataReader.TextDomain.different(a.text().collation(),z.text().collation()))
            pair(evidence,l,r,"Collation",a.text().collation(),z.text().collation());
        evidence.add(Evidence.sql(predicate,"blockId",block,"block"));
        out.add(new Finding("ARG.003",Finding.Severity.INFO,"比较两侧列的类型、字符集或排序规则不一致。",
                evidence,"核对业务比较语义和 EXPLAIN。定义不同不等于索引失效；不自动补 CAST 或 COLLATE。"));
    }
    private static void pair(List<Evidence> out,Column left,Column right,String key,String a,String b){
        out.add(Evidence.sql(ParsedQuery.span(left),"left"+key,a,"metadata"));
        out.add(Evidence.sql(ParsedQuery.span(right),"right"+key,b,"metadata"));
    }
    private static boolean literal(Expression predicate,int block,MetadataReader.BoundColumn column,Object literal,List<Finding> out,Mode mode){
        if(column==null)return false;
        var kind=ComparisonLiteral.of(literal);
        if(kind==null)return false;
        boolean numeric=STRINGS.contains(column.type()) && kind!=ComparisonLiteral.STRING;
        boolean bit=column.type().equals("bit") && kind==ComparisonLiteral.STRING;
        boolean numericString=NUMBER.contains(column.type()) && kind==ComparisonLiteral.STRING;
        boolean familyMismatch=mode==Mode.LITERAL_FAMILIES && !kind.typicalFor(column.type());
        if(!numeric && !bit && !familyMismatch && !numericString)return false;
        var span=ParsedQuery.span(predicate);
        var evidence=new ArrayList<>(List.of(Evidence.sql(span,"columnType",column.type(),"type"),Evidence.sql(span,"blockId",block,"block")));
        if(literal instanceof Expression operand && operand.getASTNode()!=null)
            evidence.add(Evidence.sql(ParsedQuery.span(operand),"literalFamily",kind.name().toLowerCase(Locale.ROOT),"type"));
        out.add(new Finding(numeric?"IMPLICIT_NUMERIC_COMPARISON":"ARG.003",numeric?Finding.Severity.WARNING:Finding.Severity.INFO,
                bit?"BIT 列与字符串字面量比较；字符值不等于位字面量。":numeric?"字符串列与数值字面量比较，可能涉及数值转换并影响索引查找。":
                        numericString?"数值列与字符串字面量比较，核对数值转换。":"列定义不在该字面量的 SOAR 常用类型列表中；这不代表比较会丢失精度或无法利用索引。",
                evidence,"确认业务比较语义和实际访问路径；不要机械更改引号或转换列类型。"));
        return true;
    }
}

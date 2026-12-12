package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;

/** One OR region. Matching, binding and source spans are shared by finding and candidate. */
record OrToIn(Evidence predicate,List<Term> terms){
    enum Family { INTEGER, TEXT, NULL_ONLY }
    record Term(QueryFacts.Ref ref,String original,List<String> values,Family family){
        Key key(){
            var c=ref.node();
            var owner=ref.status()==QueryFacts.Status.BOUND?ref.owner():null;
            return new Key(owner,c.getColumnName().toLowerCase(Locale.ROOT),
                    owner==null && c.getTable()!=null?c.getTable().getFullyQualifiedName():null);
        }
    }
    private record Key(QueryFacts.Owner owner,String name,String unboundQualifier){}
    private static final Set<String> INTEGER=Set.of("tinyint","smallint","mediumint","int","bigint");
    private static final Set<String> TEXT=Set.of("char","varchar");

    static List<OrToIn> match(ParsedQuery q,QueryFacts facts,Map<Column,QueryFacts.Ref> bindings){
        return match(q,facts,bindings,false);
    }
    // A structural miss is final; an unresolved owner might still bind to the
    // same column, so preflight keys by spelling only and never produces SQL.
    private static List<OrToIn> match(ParsedQuery q,QueryFacts facts,Map<Column,QueryFacts.Ref> bindings,boolean preflight){
        if(facts.blockCount()!=1 || !flat(q))return List.of();
        var matches=new ArrayList<OrToIn>();
        for(var region:regions(q)){
            var todo=new ArrayDeque<Expression>();
            var terms=new ArrayList<Term>();
            var names=new HashSet<Key>();boolean repeated=false;todo.push(region);
            while(!todo.isEmpty()){
                var e=unwrap(todo.pop());
                if(e instanceof OrExpression or){todo.push(or.getRightExpression());todo.push(or.getLeftExpression());continue;}
                var term=term(q,e,bindings);
                if(term==null){terms.clear();break;}
                terms.add(term);
                var key=term.key();
                if(!names.add(preflight?new Key(null,key.name(),null):key))repeated=true;
            }
            if(repeated && !terms.isEmpty()){
                var span=q.extent(region);
                matches.add(new OrToIn(Evidence.sql(span,"predicate",q.sql().substring(span.start(),span.end()),"sql"),List.copyOf(terms)));
            }
        }
        return List.copyOf(matches);
    }
    static boolean flat(ParsedQuery q){
        return q.ast().getFromItem() instanceof Table && SelectGuard.list(q.ast().getJoins()).stream()
                .allMatch(j->j.getRightItem() instanceof Table && j.getOnExpressions().size()<=1);
    }
    private static List<Expression> regions(ParsedQuery q){
        var roots=new ArrayList<Expression>();
        for(var j:SelectGuard.list(q.ast().getJoins()))
            for(var on:j.getOnExpressions())roots.addAll(regions(on));
        roots.addAll(regions(q.ast().getWhere()));
        return roots;
    }
    private static Expression unwrap(Expression e){
        while(e instanceof ParenthesedExpressionList<?> p && p.size()==1)e=p.getFirst();
        return e;
    }
    private static List<Expression> regions(Expression where){
        if(where==null)return List.of();
        var result=new ArrayList<Expression>();
        var todo=new ArrayDeque<Expression>();todo.push(where);
        while(!todo.isEmpty()){
            var node=todo.pop();var e=unwrap(node);
            if(e instanceof AndExpression a){todo.push(a.getRightExpression());todo.push(a.getLeftExpression());}
            else if(e instanceof OrExpression)result.add(node==where?node:e); // retain grouping below AND
        }
        return result;
    }
    static Term term(ParsedQuery q,Expression e,Map<Column,QueryFacts.Ref> bindings){
        Column col; List<? extends Expression> rhs;
        if(e instanceof EqualsTo eq && eq.getLeftExpression() instanceof Column c){
            col=c;rhs=List.of(eq.getRightExpression());
        }else if(e instanceof EqualsTo eq && eq.getRightExpression() instanceof Column c){
            col=c;rhs=List.of(eq.getLeftExpression());
        }else if(e instanceof InExpression in && !in.isNot() && in.getLeftExpression() instanceof Column c &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> list && !list.isEmpty()){
            col=c;rhs=list;
        }else return null;
        Family family=Family.NULL_ONLY;
        for(var value:rhs){
            if(value instanceof NullValue)continue;
            Family next=value instanceof StringValue?Family.TEXT:value instanceof LongValue?Family.INTEGER:null;
            if(next==null || family!=Family.NULL_ONLY && family!=next)return null;
            family=next;
        }
        var ref=bindings.get(col);
        return ref==null?null:new Term(ref,q.source(e),rhs.stream().map(q::source).toList(),family);
    }
    Finding finding(){
        return new Finding("ARG.008",Finding.Severity.INFO,"OR 分支中同一列被多次用于等值或 IN 比较。",
                List.of(predicate,Evidence.sql(predicate.span(),"blockId",0,"block")),"确认列归属与类型后，可按列合并常量；不同列不能合为一个 IN。");
    }
    private Optional<String> replacement(ParsedQuery q,MetadataReader metadata,List<String> reasons){
        var groups=new LinkedHashMap<Key,List<Term>>();
        for(var t:terms){
            var ref=t.ref;
            var column=metadata.boundColumn(ref);
            if(column==null){
                reasons.add("OR_EQ_TO_IN 未生成：缺少可确认的基础表列绑定。");return Optional.empty();
            }
            boolean typed=switch(t.family){
                case TEXT -> TEXT.contains(column.type());
                case INTEGER -> INTEGER.contains(column.type());
                case NULL_ONLY -> TEXT.contains(column.type()) || INTEGER.contains(column.type());
            };
            if(!typed){
                reasons.add("OR_EQ_TO_IN 未生成：仅接受整数列与整数常量或 CHAR/VARCHAR 与字符串常量，不混用比较类型。");return Optional.empty();
            }
            groups.computeIfAbsent(t.key(),k->new ArrayList<>()).add(t);
        }
        var out=new StringJoiner(" OR ");
        for(var group:groups.values()){
            var first=group.getFirst();
            if(group.size()==1)out.add(first.original);
            else out.add(q.source(first.ref.node())+" IN ("+String.join(", ",group.stream().flatMap(t->t.values.stream()).toList())+")");
        }
        String prefix=predicate.span().start()>0 && Character.isJavaIdentifierPart(q.sql().charAt(predicate.span().start()-1))?" ":"";
        String suffix=predicate.span().end()<q.sql().length() && Character.isJavaIdentifierPart(q.sql().charAt(predicate.span().end()))?" ":"";
        return Optional.of(prefix+out+suffix);
    }
    private static final List<String> CONDITIONS=List.of("仅在纯 OR 区域内按列合并同型常量；保留各列的原始字面量、重复值及 NULL 列值的三值逻辑。");
    Optional<RewriteCandidate> candidate(ParsedQuery q,MetadataReader metadata,List<String> warnings){
        return replacement(q,metadata,warnings).map(newText->{
            var span=predicate.span();
            String sql=q.sql().substring(0,span.start())+newText+q.sql().substring(span.end());
            // Report candidates must satisfy the same SELECT grammar as the original report.
            SelectGuard.parse(sql);
            return new RewriteCandidate("OR_EQ_TO_IN",0,span,sql,"PENDING_VALIDATION",CONDITIONS,
                List.of("同一快照核对原查询和候选结果；分别比较预计计划，不假定 IN 更快。"));
        });
    }
    static OfflineSqlCandidate rewrite(java.sql.Connection borrowed,String sql){
        record Pending(ParsedQuery query,List<OrToIn> regions){}
        var queries=new ArrayList<Pending>();
        var tables=new TreeSet<String>();
        for(var branch:SelectGuard.predicateBranches(sql,true)){
            var q=new ParsedQuery(sql,branch);
            if(regions(q).isEmpty())continue;
            var structural=ColumnResolver.inspectSources(q);
            if(!flat(q) || structural.blockCount()!=1)throw noMatch();
            var regions=match(q,structural,structural.bindings(),true);
            if(regions.isEmpty())continue;
            queries.add(new Pending(q,regions));
            tables.add(((Table)branch.getFromItem()).getFullyQualifiedName());
            for(var join:SelectGuard.list(branch.getJoins()))tables.add(((Table)join.getRightItem()).getFullyQualifiedName());
        }
        if(queries.isEmpty())throw noMatch();
        if(borrowed==null)throw new IllegalArgumentException("该规则需要当前会话的表元数据；离线不推断。");
        var meta=MetadataReader.rewriteColumns(borrowed,tables);
        if(!meta.warnings().isEmpty())throw new IllegalArgumentException(meta.warnings().getFirst());
        record Edit(Evidence proof,String text){}
        var edits=new ArrayList<Edit>();
        var reasons=new ArrayList<String>();
        for(var pending:queries){
            var q=pending.query();var bindings=ColumnResolver.resolve(q,meta.columns()).bindings();
            for(var region:pending.regions()){
                // Only resolve ownership again; keep the original AST nodes, lexemes and span.
                var bound=region.terms.stream().map(t->new Term(bindings.get(t.ref.node()),t.original,t.values,t.family)).toList();
                if(bound.stream().map(Term::key).distinct().count()==bound.size())continue;
                var m=new OrToIn(region.predicate,bound);
                var text=m.replacement(q,meta,reasons).orElseThrow(()->new IllegalArgumentException(reasons.getFirst()));
                edits.add(new Edit(m.predicate,text));
            }
        }
        if(edits.isEmpty())throw noMatch();
        edits.sort(Comparator.comparingInt(edit->edit.proof().span().start()));
        var out=new StringBuilder(sql);int boundary=sql.length();
        for(var edit:edits.reversed()){
            var span=edit.proof().span();
            if(span.end()>boundary)throw new IllegalArgumentException("OR 改写范围重叠。");
            out.replace(span.start(),span.end(),edit.text());boundary=span.start();
        }
        SelectGuard.predicateBranches(out.toString(),true);
        return new OfflineSqlCandidate("or2in",out.toString(),"PENDING_VALIDATION",edits.stream().map(Edit::proof).toList(),CONDITIONS);
    }
    private static IllegalArgumentException noMatch(){return new IllegalArgumentException("未找到可在当前基础表作用域内按列合并的 OR 常量比较。");}
}

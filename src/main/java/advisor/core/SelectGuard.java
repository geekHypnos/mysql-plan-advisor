package advisor.core;

import java.util.*;
import java.util.regex.*;
import static java.util.stream.Collectors.joining;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.Multiplication;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.select.*;

// Validate only fields we understand. Compare a whitelist rendering to the entire
// token stream so unvisited clauses/modifiers cannot slip through an AST visitor.
final class SelectGuard {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*|[0-9]+|'(?:''|[^'\\\\])*'|<=|>=|<>|!=|[.,()*=<>;?]|[ \\r\\n\\t]+");
    // Numeric exponent signs belong to the literal, not an arithmetic expression.
    private static final Pattern COMPARISON_TOKEN=Pattern.compile("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|[+-]|"+TOKEN.pattern());
    private static final Pattern NULL_SAFE_COMPARISON_TOKEN=Pattern.compile("<=>|"+COMPARISON_TOKEN.pattern());
    private static final Pattern GROUP_TOKEN=Pattern.compile("[-+/%]|"+TOKEN.pattern());
    private static final Pattern DOUBLE_QUOTED=Pattern.compile("\"(?:\"\"|[^\"\\\\])*\"");
    private static final Pattern INDEX_TOKEN=Pattern.compile("<=>|"+DOUBLE_QUOTED.pattern()+"|[-/%*]|"+COMPARISON_TOKEN.pattern());
    private static final String QUOTED_ID="`[A-Za-z_][A-Za-z_0-9]*`";
    private static final Pattern REWRITE_TOKEN=Pattern.compile(QUOTED_ID+"|"+TOKEN.pattern());
    private static final Pattern EXPANDED_COLUMN=Pattern.compile("(?:"+QUOTED_ID+"\\.){1,2}"+QUOTED_ID);
    private enum Mode { GROUP_PUSH, PAGE_SOURCE, AUTO_SOURCE, STANDARD, INSPECT, NAMED_PROJECTION, STAR, PREDICATE_REWRITE, COMPARISON, GROUP_ALIAS, GROUPED_HAVING, INDEX_HINTS, PARENS }
    static List<String> tokens(String s) {return tokens(s,TOKEN);}
    private static List<String> tokens(String s,Pattern tokenizer) {
        var out=new ArrayList<String>(); var m=tokenizer.matcher(s);
        for(int i=0;i<s.length();) {
            if(!m.region(i,s.length()).lookingAt()) throw unsupported();
            var t=m.group(); i=m.end();
            if(!t.isBlank()) out.add((t.startsWith("'") || t.startsWith("\""))?t:t.toUpperCase(Locale.ROOT));
        }
        return out;
    }
    static ParsedQuery parse(String sql) {
        return parse(sql,false,Mode.STANDARD);
    }
    // Never use these index-only branch shapes to execute SQL.
    static List<ParsedQuery> parseForIndexHints(String sql){return parseForIndexHints(sql,false);}
    static List<ParsedQuery> parseForIndexHints(String sql,boolean requireBound){
        if(sql==null)throw unsupported();
        if(!(OfflineInput.single(sql) instanceof Select select))throw unsupported();
        return indexBranches(sql,select,requireBound);
    }
    record CatalogRead(List<ParsedQuery> branches,boolean metadataOnly){}
    static CatalogRead catalogRead(String sql){
        if(!(OfflineInput.single(sql) instanceof Select source))throw unsupported();
        try{return new CatalogRead(indexBranches(sql,source,true),false);}
        catch(UnboundParameterException|MysqlAdvisor.DoubleQuoteModeRequired bad){throw bad;}
        catch(IllegalArgumentException bad){
            if(!(source instanceof PlainSelect p))throw bad;
            requireIndexText(sql,select(p,Mode.INDEX_HINTS,true),true);
            return new CatalogRead(List.of(new ParsedQuery(sql,p)),true);
        }
    }
    private static List<ParsedQuery> indexBranches(String sql,Select select,boolean requireBound){
        var branches=new ArrayList<PlainSelect>();
        var shape=readShape(select,Mode.INDEX_HINTS,branches);
        requireIndexText(sql,shape.text(),requireBound);
        return branches.stream().map(p->new ParsedQuery(sql,p)).toList();
    }
    // Only for a catalog-only AST when the independently attested source session
    // treated double quotes as literals. The returned text is never sent to JDBC.
    static String indexLiteralView(String sql){
        if(sql==null || sql.indexOf('"')<0)return sql;
        var m=INDEX_TOKEN.matcher(sql);
        var view=new StringBuilder(sql);
        boolean previousString=false;
        for(int pos=0;pos<sql.length();pos=m.end()){
            if(!m.region(pos,sql.length()).lookingAt())throw unsupported();
            String token=m.group();
            if(token.isBlank())continue;
            boolean string=token.charAt(0)=='"' || token.charAt(0)=='\'';
            if(string && previousString)throw unsupported(); // delimiters must not merge into an escape
            previousString=string;
            if(token.charAt(0)!='"')continue;
            var body=token.substring(1,token.length()-1);
            if(body.indexOf('\'')>=0 || body.indexOf('"')>=0)throw unsupported();
            view.setCharAt(pos,'\'');view.setCharAt(m.end()-1,'\'');
        }
        return view.toString();
    }
    static void requireIndexText(String input,String expected,boolean requireBound){
        var tokens=tokens(input,INDEX_TOKEN);
        if(requireBound){
            if(tokens.contains("?"))throw new UnboundParameterException();
            // No sql_mode lookup: double quotes might denote a literal or a column.
            if(tokens.stream().anyMatch(t->t.startsWith("\"")))throw new MysqlAdvisor.DoubleQuoteModeRequired();
        }
        if(!tokens.isEmpty() && tokens.getLast().equals(";"))tokens.removeLast();
        if(!tokens.equals(tokens(expected,INDEX_TOKEN)))throw unsupported();
    }
    static ReadShape indexReadShape(Select source,List<PlainSelect> branches){return readShape(source,Mode.INDEX_HINTS,branches);}
    static String indexTables(Table table,List<Join> joins){return from(table,Mode.INDEX_HINTS)+joins(joins,Mode.INDEX_HINTS);}
    static String indexConditions(PlainSelect view){
        return (view.getWhere()==null?"":" WHERE "+expr(view.getWhere(),Mode.INDEX_HINTS))+tail(view,Mode.INDEX_HINTS);
    }
    static ParsedQuery parseForInspect(String sql){return parse(sql,false,Mode.INSPECT);}
    // Ordinary EXPLAIN analysis only. Runtime verify still uses parseOnline.
    static ParsedQuery parseForAnalysis(String sql) {
        var q=parse(sql,true,Mode.INSPECT);
        if(q.ast().getGroupBy()==null && q.ast().getSelectItems().stream().anyMatch(i->i.getExpression() instanceof Function f && "COUNT".equalsIgnoreCase(f.getName())))
            throw unsupported();
        return q;
    }
    static ParsedQuery parseGroupPush(String sql){return parse(sql,true,Mode.GROUP_PUSH);}
    static ParsedQuery parsePageSource(String sql){return parse(sql,true,Mode.PAGE_SOURCE);}
    static ParsedQuery parseAutomaticSource(String sql){return parse(sql,true,Mode.AUTO_SOURCE);}
    static ParsedQuery parseOnline(String sql){return parse(sql,true,Mode.STANDARD);}
    // Mixed literal lists are admitted only for this metadata-only review, never execution.
    static List<ParsedQuery> parseForComparisons(String sql){
        return metadataBranches(sql,Mode.COMPARISON,NULL_SAFE_COMPARISON_TOKEN);
    }
    static ParsedQuery parseForGroupedHaving(String sql){return parse(sql,true,Mode.GROUPED_HAVING);}
    static List<ParsedQuery> parseForGroupAliases(String sql){return metadataBranches(sql,Mode.GROUP_ALIAS,GROUP_TOKEN);}
    private static List<ParsedQuery> metadataBranches(String sql,Mode mode,Pattern lexer){
        if(!(OfflineInput.single(sql) instanceof Select source))throw unsupported();
        return checkedBranches(sql,source,mode,lexer,true).stream().map(p->new ParsedQuery(sql,p)).toList();
    }
    // Only this metadata-only candidate builder accepts qualified stars; no execution path uses it.
    static ParsedQuery parseForStarExpansion(String sql){return parse(sql,true,Mode.STAR);}
    static ParsedQuery parseForPredicateRewrite(String sql,boolean rejectParameters){
        return parse(sql,rejectParameters,Mode.PREDICATE_REWRITE);
    }
    private static ParsedQuery parse(String sql,boolean online,Mode mode){
        var tokenizer=mode==Mode.COMPARISON?COMPARISON_TOKEN:mode==Mode.PREDICATE_REWRITE?REWRITE_TOKEN:(mode==Mode.GROUP_ALIAS || mode==Mode.INDEX_HINTS)?GROUP_TOKEN:TOKEN;
        var original=tokens(sql,tokenizer);
        if(online && original.contains("?"))throw new UnboundParameterException();
        if(!original.isEmpty() && original.getLast().equals(";")) original.removeLast();
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            if(!(CCJSqlParserUtil.parse(sql,worker,null) instanceof PlainSelect p) || !tokens(select(p,mode),tokenizer).equals(original)) throw unsupported();
            return new ParsedQuery(sql,p);
        } catch(net.sf.jsqlparser.JSQLParserException ex){throw new IllegalArgumentException("Unsupported SELECT",ex);}
        finally{worker.shutdownNow();}
    }
    static IllegalArgumentException unsupported(){return new IllegalArgumentException("Outside supported SELECT subset");}
    static String id(String s){if(s==null || !s.matches("[A-Za-z_][A-Za-z_0-9]*")) throw unsupported(); return s;}
    private static String alias(Alias a){return a==null?"":(a.isUseAs()?" AS ":" ")+id(a.getName());}
    static <T> List<T> list(List<T> v){return v==null?List.of():v;}
    private static String select(PlainSelect p){return select(p,Mode.STANDARD);}
    private static String select(PlainSelect p,Mode requested){return select(p,requested,false);}
    // Render only known arithmetic in an aggregate projection; never an index predicate.
    private static String reportAggregate(Function f){
        var args=f.getParameters();
        if(args==null || args.size()!=1 || !("SUM".equalsIgnoreCase(f.getName()) ||
                "AVG".equalsIgnoreCase(f.getName())))throw unsupported();
        var arg=args.getFirst();
        if(arg instanceof Column c)return f.getName()+"("+expr(c)+")";
        if(arg instanceof Multiplication m &&
                m.getLeftExpression() instanceof Column a && m.getRightExpression() instanceof Column b)
            return f.getName()+"("+expr(a)+"*"+expr(b)+")";
        throw unsupported();
    }
    private static String reportValue(Expression e){
        if(e instanceof Function f)return reportAggregate(f);
        // Only the outer ratio may contain a scalar SELECT, and its total must
        // itself be a direct rounded aggregate, not another ratio.
        if(e instanceof Multiplication m && m.getRightExpression() instanceof LongValue n &&
                "100".equals(n.getStringValue()) && m.getLeftExpression() instanceof Division d &&
                d.getLeftExpression() instanceof Function numerator &&
                d.getRightExpression() instanceof ParenthesedSelect sub && sub.getSelect() instanceof PlainSelect p &&
                p.getSelectItems().size()==1 && p.getSelectItem(0).getExpression() instanceof Function total &&
                "ROUND".equalsIgnoreCase(total.getName()) && total.getParameters()!=null &&
                total.getParameters().size()==2 && total.getParameters().getFirst() instanceof Function)
            return reportAggregate(numerator)+"/("+select(p,Mode.INDEX_HINTS,true)+")*100";
        throw unsupported();
    }
    private static String select(PlainSelect p,Mode requested,boolean report){
        var mode=requested==Mode.PARENS?Mode.PREDICATE_REWRITE:requested;
        boolean distinct=(requested==Mode.PARENS || mode==Mode.STAR || mode==Mode.NAMED_PROJECTION) && p.getDistinct()!=null;
        String s=(distinct?"SELECT DISTINCT ":"SELECT ")+p.getSelectItems().stream().map(i->{
            var e=i.getExpression();
            if(report && e instanceof Function f && f.getParameters()!=null){
                var args=f.getParameters();
                if("ROUND".equalsIgnoreCase(f.getName()) && args.size()==2 &&
                        args.get(1) instanceof LongValue scale && scale.getStringValue().matches("[0-9]{1,2}"))
                    return "ROUND("+reportValue(args.getFirst())+","+scale.getStringValue()+")"+alias(i.getAlias());
                if(args.size()==1 && args.getFirst() instanceof Multiplication)
                    return reportAggregate(f)+alias(i.getAlias());
            }
            // Final token comparison excludes DISTINCT, other arguments and modifiers.
            if(mode==Mode.AUTO_SOURCE && e instanceof Function fn && "COUNT".equalsIgnoreCase(fn.getName())){
                if(fn.getParameters()!=null && fn.getParameters().size()==1 && fn.getParameters().getFirst() instanceof Column c)
                    return "COUNT("+expr(c)+")"+alias(i.getAlias());
                return "COUNT(*)"+alias(i.getAlias());
            }
            if(mode==Mode.INSPECT && e instanceof Function f && "COUNT".equalsIgnoreCase(f.getName()))
                return "COUNT(*)"+alias(i.getAlias());
            if(mode==Mode.INDEX_HINTS && e instanceof Function f && f.getParameters()!=null && f.getParameters().size()==1 &&
                    Set.of("COUNT","SUM","AVG","MIN","MAX").contains(f.getName().toUpperCase(Locale.ROOT))){
                var arg=f.getParameters().getFirst();
                var leaf=arg;
                while(leaf instanceof ParenthesedExpressionList<?> list && list.size()==1 && list.getFirst() instanceof Expression child)leaf=child;
                if(!(leaf instanceof Column || "COUNT".equalsIgnoreCase(f.getName()) && !f.isDistinct() && arg instanceof AllColumns))throw unsupported();
                String operand=expr(arg,mode);
                // 5.2 keeps the extra parentheses of COUNT(DISTINCT (c)) on the parameter list.
                if(f.getParameters() instanceof ParenthesedExpressionList<?>)operand="("+operand+")";
                return f.getName()+"("+(f.isDistinct()?"DISTINCT ":"")+operand+")"+alias(i.getAlias());
            }
            if(mode==Mode.GROUP_PUSH || mode==Mode.GROUPED_HAVING || requested==Mode.PARENS && p.getHaving()!=null && !(e instanceof Function f && "COUNT".equalsIgnoreCase(f.getName()))){
                String aggregate=GroupedHaving.aggregateProjection(e);
                if(aggregate!=null)return aggregate+alias(i.getAlias());
            }
            if(mode==Mode.GROUP_ALIAS){
                if(e instanceof Function f && "COUNT".equalsIgnoreCase(f.getName()))return "COUNT(*)"+alias(i.getAlias());
                var scalar=GroupAliasReview.scalar(e,new ArrayList<>());
                if(scalar!=null)return scalar+alias(i.getAlias());
            }
            // A literal NULL occupies exactly one output slot. Only admit it in
            // the projection-width/expansion grammar, never the execution guard.
            if((mode==Mode.STAR || mode==Mode.NAMED_PROJECTION) && e instanceof NullValue)
                return "NULL"+alias(i.getAlias());
            // COUNT is one output slot, not a projection wildcard. Only accept
            // direct arguments here, without widening the execution grammar.
            if(mode==Mode.STAR && e instanceof Function f && "COUNT".equalsIgnoreCase(f.getName())
                    && f.getParameters()!=null && f.getParameters().size()==1){
                var arg=f.getParameters().getFirst();
                if(arg instanceof Column c && (c.getTable()==null || c.getTable().getSchemaName()==null))
                    return "COUNT("+expr(c)+")"+alias(i.getAlias());
                if(arg instanceof AllColumns)return "COUNT(*)"+alias(i.getAlias());
                throw unsupported();
            }
            if(mode==Mode.STAR && e instanceof AllTableColumns star){
                var t=star.getTable();
                return (t.getSchemaName()==null?"":id(t.getSchemaName())+".")+id(t.getName())+".*"+alias(i.getAlias());
            }
            if(mode==Mode.NAMED_PROJECTION && e instanceof Column c && EXPANDED_COLUMN.matcher(c.getFullyQualifiedName()).matches())
                return c.getFullyQualifiedName()+alias(i.getAlias());
            if(mode==Mode.PREDICATE_REWRITE){
                // Recognize only projection shapes that the star/count builders emit.
                // Full token comparison still rejects modifiers, different arguments and hidden clauses.
                if(e instanceof Column c && EXPANDED_COLUMN.matcher(c.getFullyQualifiedName()).matches())
                    return c.getFullyQualifiedName()+alias(i.getAlias());
                if(e instanceof Function f && "COUNT".equalsIgnoreCase(f.getName())){
                    // A partial rewrite may also leave a nullable column or an existing star in place.
                    var a=i.getAlias();
                    if(f.getParameters()!=null && f.getParameters().size()==1 && f.getParameters().getFirst() instanceof Column c)
                        return "COUNT("+(c.getTable()!=null && c.getTable().getSchemaName()!=null?id(c.getTable().getSchemaName())+".":"")+expr(c)+")"+alias(a);
                    if(a==null)return "COUNT(*)";
                    var label=a.getName();
                    if(a.isUseAs() && label.startsWith("'") && label.endsWith("'") && label.length()>2 &&
                            CountStar.safeLabel(label.substring(1,label.length()-1)))
                        return "COUNT(*) AS "+label;
                    return "COUNT(*)"+alias(a);
                }
            }
            if(requested==Mode.PARENS && e instanceof ParenthesedSelect && i.getAlias()!=null)
                return expr(e,requested)+alias(i.getAlias());
            return expr(e,mode==Mode.INDEX_HINTS?mode:Mode.STANDARD)+alias(i.getAlias());
        }).collect(joining(","));
        var nested=mode==Mode.COMPARISON || mode==Mode.INDEX_HINTS?mode:Mode.STANDARD;
        if(p.getFromItem()!=null){
            var sourceMode=requested==Mode.PARENS?requested:nested;
            s+=" FROM "+from(p.getFromItem(),sourceMode)+joins(p.getJoins(),sourceMode);
        }
        if(p.getWhere()!=null){
            var predicateMode=mode==Mode.INSPECT?Mode.STANDARD:mode;
            boolean guarded=mode==Mode.AUTO_SOURCE || mode==Mode.NAMED_PROJECTION || predicateMode==Mode.STANDARD || mode==Mode.INDEX_HINTS || mode==Mode.PREDICATE_REWRITE || mode==Mode.STAR;
            s+=" WHERE "+(mode==Mode.GROUP_PUSH?expr(p.getWhere(),mode):guarded?where(p.getWhere(),requested==Mode.PARENS?requested:predicateMode):expr(p.getWhere(),nested));
        }
        if(p.getGroupBy()!=null){
            var expressions=p.getGroupBy().getGroupByExpressionList();
            if(expressions==null)throw unsupported();
            var names=new ArrayList<String>();
            for(var e:expressions){
                if(e instanceof Column c)names.add(expr(c));
                else if(mode==Mode.INDEX_HINTS && e instanceof Expression k)names.add(expr(k,mode));
                else throw unsupported();
            }
            s+=" GROUP BY "+String.join(",",names);
        }
        if(report && p.getGroupBy()!=null && p.getHaving() instanceof GreaterThan gt &&
                gt.getLeftExpression() instanceof Function f && "COUNT".equalsIgnoreCase(f.getName()) &&
                f.getParameters()!=null && f.getParameters().size()==1 && f.getParameters().getFirst() instanceof Column col &&
                gt.getRightExpression() instanceof LongValue n && n.getStringValue().matches("[0-9]{1,9}"))
            s+=" HAVING COUNT("+expr(col)+")>"+n.getStringValue();
        else if((mode==Mode.GROUP_PUSH || mode==Mode.AUTO_SOURCE || mode==Mode.INDEX_HINTS) && p.getHaving()!=null)s+=" HAVING "+expr(p.getHaving(),mode);
        if(requested==Mode.PARENS && p.getHaving()!=null)s+=" HAVING "+expr(p.getHaving(),Mode.PARENS);
        return s+tail(p,mode,report);
    }
    private static String tail(Select p,Mode mode){return tail(p,mode,false);}
    private static String tail(Select p,Mode mode,boolean report){
        String s="";
        if(p.getOrderByElements()!=null)s+=" ORDER BY "+p.getOrderByElements().stream().map(o->{
            if(mode==Mode.PREDICATE_REWRITE && o.getExpression() instanceof NullValue && !o.isAscDescPresent())return "NULL";
            String key=report && o.getExpression() instanceof Function f && "SUM".equalsIgnoreCase(f.getName())
                    ?reportAggregate(f):expr(o.getExpression(),mode==Mode.INDEX_HINTS?mode:Mode.STANDARD);
            return key+(o.isAscDescPresent()?(o.isAsc()?" ASC":" DESC"):"");
        }).collect(joining(","));
        if(p.getLimit()!=null){
            var l=p.getLimit();
            s+=" LIMIT "+(l.getOffset()==null?"":integer(l.getOffset(),mode)+",")+integer(l.getRowCount(),mode);
            if(p.getOffset()!=null)s+=" OFFSET "+integer(p.getOffset().getOffset(),mode);
        }
        return s;
    }
    /** Offline source projection only (or a metadata-only target lookup), never an execution gate.
     * Compare the entire source suffix, not the parser's sometimes overlapping set-branch spans. */
    static int dmlSourceWidth(String original,Select source,boolean online){
        var lexer=online?REWRITE_TOKEN:TOKEN;
        var input=tokens(original,lexer);
        if(online && input.contains("?"))throw new UnboundParameterException();
        if(!input.isEmpty() && input.getLast().equals(";"))input.removeLast();
        var shape=readShape(source,online?Mode.NAMED_PROJECTION:Mode.STANDARD,null);
        if(!tokens(shape.text(),lexer).equals(input))throw unsupported();
        return shape.width();
    }
    // The entire SELECT suffix is checked before any metadata is requested, including
    // clauses outside a parenthesized operand. Leaf ASTs keep offsets in the original statement.
    static List<PlainSelect> starBranches(String sourceText,Select source,boolean requireBound){
        return checkedBranches(sourceText,source,Mode.STAR,TOKEN,requireBound);
    }
    /** Offline formatting rule only; not a guard for any JDBC path. */
    static List<PlainSelect> parenthesisBranches(String sql){
        if(!(OfflineInput.single(sql) instanceof Select source))throw unsupported();
        return checkedBranches(sql,source,Mode.PARENS,REWRITE_TOKEN,false);
    }
    static List<PlainSelect> predicateBranches(String sql){return predicateBranches(sql,false);}
    static List<PlainSelect> predicateBranches(String sql,boolean requireBound){
        if(!(OfflineInput.single(sql) instanceof Select source))throw unsupported();
        return predicateBranches(sql,source,requireBound);
    }
    static List<PlainSelect> predicateBranches(String sql,Select source,boolean requireBound){
        return checkedBranches(sql,source,Mode.PREDICATE_REWRITE,REWRITE_TOKEN,requireBound);
    }
    private static List<PlainSelect> checkedBranches(String text,Select source,Mode mode,Pattern lexer,boolean requireBound){
        var input=tokens(text,lexer);
        if(requireBound && input.contains("?"))throw new UnboundParameterException();
        if(!input.isEmpty() && input.getLast().equals(";"))input.removeLast();
        var branches=new ArrayList<PlainSelect>();
        if(!input.equals(tokens(readShape(source,mode,branches).text(),lexer)))throw unsupported();
        return List.copyOf(branches);
    }
    record ReadShape(String text,int width){}
    private static ReadShape readShape(Select source,Mode mode,List<PlainSelect> branches){
        if(source instanceof PlainSelect p){
            int width=p.getSelectItems().stream().anyMatch(i->i.getExpression() instanceof AllColumns)?-1:p.getSelectItems().size();
            if(branches!=null)branches.add(p);
            return new ReadShape(select(p,mode),width);
        }
        if(source instanceof ParenthesedSelect p){
            var child=readShape(p.getSelect(),mode,branches);return new ReadShape("("+child.text()+")"+tail(p,mode),child.width());
        }
        if(!(source instanceof SetOperationList set) || set.getSelects().size()<2 ||
                set.getOperations().size()!=set.getSelects().size()-1)throw unsupported();
        int known=-1;boolean wildcard=false;
        var text=new StringBuilder();
        for(int i=0;i<set.getSelects().size();i++){
            if(i>0){
                if(!(set.getOperations().get(i-1) instanceof UnionOp u))throw unsupported();
                text.append(u.isAll()?" UNION ALL ":u.isDistinct()?" UNION DISTINCT ":" UNION ");
            }
            var branch=readShape(set.getSelects().get(i),mode,branches);text.append(branch.text());
            if(branch.width()<0)wildcard=true;
            else if(known<0)known=branch.width();
            else if(known!=branch.width())throw unsupported();
        }
        return new ReadShape(text+tail(set,mode),wildcard?-1:known);
    }
    private static String integer(Expression e,Mode mode){
        if(!(e instanceof LongValue l))throw unsupported();
        if(mode==Mode.PAGE_SOURCE && l.toString().matches("[0-9]+"))return l.toString();
        if(l.getValue()>=0)return expr(e);
        throw unsupported();
    }
    private static String from(FromItem f,Mode nested){
        String s=switch(f){
            case Table t -> (t.getSchemaName()==null?"":id(t.getSchemaName())+".")+id(t.getName());
            case ParenthesedSelect q when nested==Mode.PARENS -> "("+readShape(q.getSelect(),nested,null).text()+")";
            case ParenthesedSelect q when q.getSelect() instanceof PlainSelect p -> "("+select(p,nested)+")";
            case ParenthesedFromItem q when q.getAlias()==null -> "("+from(q.getFromItem(),nested)+joins(q.getJoins(),nested)+")";
            default -> throw unsupported();
        }; return s+alias(f.getAlias());
    }
    private static String joins(List<Join> joins,Mode nested){
        var s=new StringBuilder();
        for(var j:list(joins)){
            s.append(nested==Mode.INDEX_HINTS && j.isStraight()?" STRAIGHT_JOIN ":j.isSimple()?",": " "+(j.isNatural()?"NATURAL ":"")+(j.isLeft()?"LEFT ":j.isRight()?"RIGHT ":j.isInner()?"INNER ":j.isCross()?"CROSS ":"")+(j.isOuter()?"OUTER ":"")+"JOIN ");
            s.append(from(j.getRightItem(),nested));
            for(var e:j.getOnExpressions())s.append(" ON ").append(expr(e,nested));
            if(!list(j.getUsingColumns()).isEmpty())s.append(" USING(").append(j.getUsingColumns().stream().map(c->id(c.getColumnName())).collect(joining(","))).append(")");
        }return s.toString();
    }
    private static boolean literalList(Collection<?> values){
        return !values.isEmpty() && (values.stream().allMatch(v->v instanceof LongValue || v instanceof JdbcParameter)
                || values.stream().allMatch(v->v instanceof StringValue || v instanceof JdbcParameter));
    }
    static boolean movableMembership(Collection<?> values){
        // Keep NULL in the SQL: in particular NOT IN (..., NULL) is not a list of inequalities.
        var nonNull=values.stream().filter(v->!(v instanceof NullValue)).toList();
        return !values.isEmpty() && (nonNull.isEmpty() || literalList(nonNull));
    }
    private static boolean indexNumberList(Collection<?> values){
        return !values.isEmpty() && values.stream().allMatch(v->v instanceof JdbcParameter ||
                ComparisonLiteral.of(v)!=null && ComparisonLiteral.of(v)!=ComparisonLiteral.STRING);
    }
    private static boolean indexInList(Collection<?> values){
        var nonNull=values.stream().filter(v->!(v instanceof NullValue)).toList();
        return !values.isEmpty() && (nonNull.isEmpty() || literalList(nonNull) || indexNumberList(nonNull));
    }
    // DATE admission is deliberately local to this WHERE form; do not admit DATE as a general scalar.
    static String checkedWhere(Expression e){return where(e,Mode.STANDARD);}
    private static String where(Expression e,Mode mode){
        if(e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;return where(b.getLeftExpression(),mode)+" "+b.getStringExpression()+" "+where(b.getRightExpression(),mode);
        }
        if(e instanceof ParenthesedExpressionList<?> l && l.size()==1)return "("+where(l.getFirst(),mode)+")";
        if(e instanceof EqualsTo eq && eq.getLeftExpression() instanceof Function f && "DATE".equalsIgnoreCase(f.getName())
                && f.getParameters()!=null && f.getParameters().size()==1 && f.getParameters().getFirst() instanceof Column c
                && (eq.getRightExpression() instanceof StringValue || eq.getRightExpression() instanceof JdbcParameter))
            return "DATE("+expr(c)+")="+expr(eq.getRightExpression());
        return expr(e,mode);
    }
    private static String nullSafeOperand(Expression e,Mode mode){
        if(e instanceof NullValue)return "NULL";
        if(e instanceof Column || e instanceof JdbcParameter || ComparisonLiteral.of(e)!=null)return expr(e,mode);
        throw unsupported();
    }
    static String predicateExpr(Expression e){return expr(e,Mode.PREDICATE_REWRITE);}
    static String expr(Expression e){return expr(e,Mode.STANDARD);}
    private static String expr(Expression e,Mode nested){
        boolean rewritePredicate=nested==Mode.PARENS || nested==Mode.PREDICATE_REWRITE;
        if(nested==Mode.AUTO_SOURCE && e instanceof InExpression in && !in.isNot() && in.getLeftExpression() instanceof Column c &&
                in.getRightExpression() instanceof ParenthesedSelect sub)return expr(c)+" IN "+expr(sub,Mode.STANDARD);
        if(nested==Mode.PARENS && e instanceof InExpression in && in.getLeftExpression() instanceof Column c &&
                in.getRightExpression() instanceof ParenthesedSelect q){
            var rhs=readShape(q,nested,null);
            if(rhs.width()!=1)throw unsupported();
            return expr(c)+(in.isNot()?" NOT IN ":" IN ")+rhs.text();
        }
        if(nested==Mode.PARENS && e instanceof NotExpression n && n.getExpression() instanceof ExistsExpression x)
            return "NOT "+expr(x,nested);
        if(nested==Mode.GROUP_PUSH && e instanceof LongValue n)return n.getStringValue();
        if((nested==Mode.GROUP_PUSH || nested==Mode.PARENS) && e instanceof Function){
            String agg=GroupedHaving.aggregateProjection(e);
            if(agg!=null)return agg;
        }
        if((nested==Mode.COMPARISON || nested==Mode.INDEX_HINTS) && (e instanceof SignedExpression || e instanceof DoubleValue || e instanceof LongValue)
                && ComparisonLiteral.of(e)!=null)return e.toString();
        // JSqlParser calls MySQL <=> CosineSimilarity. Admit only on metadata-only paths.
        if((nested==Mode.COMPARISON || nested==Mode.INDEX_HINTS) && e instanceof CosineSimilarity eq)
            return nullSafeOperand(eq.getLeftExpression(),nested)+" <=> "+nullSafeOperand(eq.getRightExpression(),nested);
        if(nested==Mode.INDEX_HINTS){
            if(e instanceof IsBooleanExpression b && b.getLeftExpression() instanceof Column c)
                return expr(c,nested)+(b.isNot()?" IS NOT ":" IS ")+(b.isTrue()?"TRUE":"FALSE");
            if(e instanceof Column c && c.getTable()==null && DOUBLE_QUOTED.matcher(c.getColumnName()).matches())return c.getColumnName();
            if(e instanceof Function f && "ABS".equalsIgnoreCase(f.getName()) && f.getParameters()!=null && f.getParameters().size()==1 &&
                    f.getParameters().getFirst() instanceof Column c)return "ABS("+expr(c)+")";
            if(e instanceof Function f && "DATE_FORMAT".equalsIgnoreCase(f.getName()) && f.getParameters()!=null &&
                    f.getParameters().size()==2 && f.getParameters().getFirst() instanceof Column c && f.getParameters().get(1) instanceof StringValue fmt)
                return "DATE_FORMAT("+expr(c)+","+expr(fmt)+")";
            if(e instanceof InExpression in && in.getLeftExpression() instanceof Column c && in.getRightExpression() instanceof ParenthesedSelect q &&
                    q.getSelect() instanceof PlainSelect sub && sub.getSelectItems().size()==1 && sub.getSelectItem(0).getExpression() instanceof Column &&
                    sub.getLimit()==null)return expr(c)+(in.isNot()?" NOT IN ":" IN ")+expr(q,nested);
            String scalar=GroupAliasReview.scalar(e,new ArrayList<>());
            if(scalar!=null)return scalar;
        }
        // The proof uses MySQL's unsigned 64-bit domain. Do not narrow an offline
        // predicate literal to Java long while round-tripping the AST token stream.
        if(rewritePredicate && e instanceof LongValue)
            return ConstantFilter.integer(e).orElseThrow(SelectGuard::unsupported).toString();
        if(rewritePredicate && (e instanceof NullValue || e instanceof BooleanValue))return e.toString();
        if(e instanceof Between b && b.getLeftExpression() instanceof Column col &&
                (literalList(List.of(b.getBetweenExpressionStart(),b.getBetweenExpressionEnd())) || nested==Mode.INDEX_HINTS &&
                        indexNumberList(List.of(b.getBetweenExpressionStart(),b.getBetweenExpressionEnd()))))
            return expr(col)+(b.isNot()?" NOT BETWEEN ":" BETWEEN ")+expr(b.getBetweenExpressionStart(),nested)+" AND "+expr(b.getBetweenExpressionEnd(),nested);
        if(e instanceof IsNullExpression n && n.getLeftExpression() instanceof Column col)
            return expr(col)+(n.isNot()?" IS NOT NULL":" IS NULL");
        if(e instanceof InExpression in && (!in.isNot() || nested==Mode.COMPARISON || rewritePredicate || nested==Mode.INDEX_HINTS) && in.getLeftExpression() instanceof Column col &&
            in.getRightExpression() instanceof ParenthesedExpressionList<?> values && (literalList(values) || rewritePredicate && movableMembership(values) || nested==Mode.INDEX_HINTS && !in.isNot() && indexInList(values) ||
                nested==Mode.COMPARISON && !values.isEmpty() && values.stream().allMatch(ComparisonLiteral::listMember)))
            return expr(col)+(in.isNot()?" NOT IN (":" IN (")+values.stream().map(v->v instanceof NullValue?"NULL":expr(v,nested)).collect(joining(","))+")";
        if(e instanceof LikeExpression l && l.getRightExpression() instanceof StringValue){
            if(l.getEscape()!=null && !(l.getEscape() instanceof StringValue))throw unsupported();
            return expr(l.getLeftExpression())+(nested==Mode.INDEX_HINTS && l.isNot()?" NOT LIKE ":" LIKE ")+expr(l.getRightExpression())+
                (l.getEscape()==null?"":" ESCAPE "+expr(l.getEscape()));
        }
        if(e instanceof EqualsTo || e instanceof GreaterThan || e instanceof GreaterThanEquals || e instanceof MinorThan || e instanceof MinorThanEquals || e instanceof NotEqualsTo || e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;return expr(b.getLeftExpression(),nested)+" "+b.getStringExpression()+" "+expr(b.getRightExpression(),nested);
        }
        return switch(e){
            case Column c -> (c.getTable()==null?"":id(c.getTable().getName())+".")+id(c.getColumnName());
            case AllColumns a when a.getClass()==AllColumns.class -> "*";
            case JdbcParameter param -> "?";
            case LongValue n -> Long.toString(n.getValue());
            case StringValue v -> "'"+v.getValue()+"'";
            case Function f when "YEAR".equalsIgnoreCase(f.getName()) && f.getParameters()!=null && f.getParameters().size()==1 -> "YEAR("+expr(f.getParameters().getFirst())+")";
            case ExistsExpression x -> "EXISTS "+expr(x.getRightExpression(),nested);
            case ParenthesedSelect q when nested==Mode.PARENS -> "("+readShape(q.getSelect(),nested,null).text()+")";
            case ParenthesedSelect q when q.getSelect() instanceof PlainSelect p -> "("+select(p,nested==Mode.PREDICATE_REWRITE?Mode.STANDARD:nested)+")";
            case ParenthesedExpressionList<?> l when l.size()==1 -> "("+expr(l.getFirst(),nested)+")";
            default -> throw unsupported();
        };
    }
}

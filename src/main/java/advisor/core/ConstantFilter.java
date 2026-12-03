package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;

final class ConstantFilter {
    static OfflineSqlCandidate remove(String sql){
        var edits=new ArrayList<Edit>();
        for(var p:SelectGuard.predicateBranches(sql)){
            for(var j:SelectGuard.list(p.getJoins())){
                if(j.getOnExpressions().size()>1)throw SelectGuard.unsupported();
                for(var on:j.getOnExpressions()){
                    var root=fold(sql,on,edits);
                    // An ON clause is not a WHERE clause: never remove it or move a
                    // condition to WHERE, especially on a null-extending join.
                    if(root.truth!=null && root.compound)edits.add(reduce(root));
                }
            }
            if(p.getWhere()!=null)collectWhere(sql,p.getWhere(),p.getASTNode().jjtGetFirstToken(),edits);
        }
        var candidate=apply(sql,edits);
        SelectGuard.predicateBranches(candidate.candidateSql());
        return candidate;
    }
    static OfflineSqlCandidate removeWhere(String sql,Expression where,net.sf.jsqlparser.parser.Token first){
        if(where==null)throw noChange();
        var edits=new ArrayList<Edit>();
        collectWhere(sql,where,first,edits);
        return apply(sql,edits);
    }
    private static void collectWhere(String sql,Expression where,net.sf.jsqlparser.parser.Token first,List<Edit> edits){
        var root=fold(sql,where,edits);
        var span=root.span;
        if(root.truth==Truth.YES){
            if(first==null)throw new IllegalArgumentException("拒绝移除写语句的整个 WHERE。");
            var t=first;
            while(t!=null && !("WHERE".equalsIgnoreCase(t.image) && t.next!=null && t.next.absoluteBegin-1==span.start()))t=t.next;
            if(t==null)throw new IllegalArgumentException("无法定位外层 WHERE。");
            int end=span.end();while(end<sql.length() && Character.isWhitespace(sql.charAt(end)))end++;
            edits.add(new Edit(t.absoluteBegin-1,end,"",root));
        }else if(root.truth!=null && root.compound){
            edits.add(reduce(root));
        }
    }
    private static OfflineSqlCandidate apply(String sql,List<Edit> edits){
        if(edits.isEmpty())throw noChange();
        edits.sort(Comparator.comparingInt(Edit::start));
        for(int i=1;i<edits.size();i++)
            if(edits.get(i-1).end()>edits.get(i).start())throw new IllegalArgumentException("常量谓词编辑范围重叠。");
        var out=new StringBuilder(sql);
        for(var edit:edits.reversed()){
            String replacement=edit.replacement;
            if(replacement.isEmpty() && edit.start>0 && edit.end<out.length() &&
               word(out.charAt(edit.start-1)) && word(out.charAt(edit.end)))replacement=" ";
            if(!replacement.isEmpty() && edit.start>0 && word(out.charAt(edit.start-1)) && word(replacement.charAt(0)))
                replacement=" "+replacement;
            if(!replacement.isEmpty() && edit.end<out.length() && word(out.charAt(edit.end)) && word(replacement.charAt(replacement.length()-1)))
                replacement+=" ";
            out.replace(edit.start,edit.end,replacement);
        }
        var hits=edits.stream().map(edit->{
            var f=edit.proof;return Evidence.sql(f.span,switch(f.truth){
                case YES -> "constant_true";case NO -> "constant_false";case UNKNOWN -> "constant_null";
            },sql.substring(f.span.start(),f.span.end()),"sql");
        }).toList();
        return new OfflineSqlCandidate("alwaystrue",out.toString(),"PENDING_VALIDATION",hits,
                List.of("按 SQL 三值逻辑在原 WHERE 或 ON 中化简；不丢弃列、参数、函数或子查询分支，不推断字符串排序规则。"));
    }
    private static boolean word(char c){return Character.isLetterOrDigit(c)||c=='_';}
    private static IllegalArgumentException noChange(){return new IllegalArgumentException("谓词中没有可安全消除的布尔常量项。");}
    // null proof = opaque SQL, DISTINCT from a proved SQL NULL.
    private enum Truth {YES,NO,UNKNOWN;
        static Truth of(boolean truth){return truth?YES:NO;}
    }
    private record Fold(Evidence.Span span,Truth truth,boolean compound){}
    private record Edit(int start,int end,String replacement,Fold proof){}
    private static Edit reduce(Fold f){
        return new Edit(f.span.start(),f.span.end(),switch(f.truth){case YES -> "1";case NO -> "0";case UNKNOWN -> "NULL";},f);
    }
    private static Fold fold(String sql,Expression e,List<Edit> edits){
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child){
            var f=fold(sql,child,edits);
            return new Fold(ParsedQuery.enclosing(sql,f.span),f.truth,f.compound);
        }
        if(e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;boolean and=e instanceof AndExpression;
            var l=fold(sql,b.getLeftExpression(),edits);var r=fold(sql,b.getRightExpression(),edits);
            if(!sql.substring(l.span.end(),r.span.start()).strip().equalsIgnoreCase(and?"AND":"OR"))
                throw new IllegalArgumentException("布尔运算符原文边界不一致。");
            var span=new Evidence.Span(l.span.start(),r.span.end());
            Truth neutral=and?Truth.YES:Truth.NO, absorbing=and?Truth.NO:Truth.YES;
            if(l.truth!=null && r.truth!=null){
                var truth=l.truth==absorbing || r.truth==absorbing?absorbing:
                        l.truth==Truth.UNKNOWN || r.truth==Truth.UNKNOWN?Truth.UNKNOWN:neutral;
                return new Fold(span,truth,true);
            }
            // Drop ONLY the known identity. Discarding an opaque operand of an
            // absorbing constant could hide parameters, binding errors or conversions.
            if(l.truth==neutral)edits.add(new Edit(l.span.start(),r.span.start(),"",l));
            else if(r.truth==neutral)edits.add(new Edit(l.span.end(),r.span.end(),"",r));
            else if(l.truth!=null && l.compound)edits.add(reduce(l));
            else if(r.truth!=null && r.compound)edits.add(reduce(r));
            return new Fold(span,null,false);
        }
        var span=ParsedQuery.extent(sql,e);
        Truth truth=integerTruth(e).map(Truth::of).orElse(null);
        if(e instanceof BooleanValue bool)truth=Truth.of(bool.getValue());
        if(e instanceof NullValue)truth=Truth.UNKNOWN;
        if((e instanceof EqualsTo || e instanceof NotEqualsTo) && e instanceof BinaryExpression b &&
                b.getLeftExpression() instanceof StringValue l && b.getRightExpression() instanceof StringValue r &&
                LiteralReview.identical(sql,l,r))truth=Truth.of(e instanceof EqualsTo);
        return new Fold(span,truth,false);
    }
    // Only decimal integer literals exactly representable in MySQL's integer range.
    static Optional<java.math.BigInteger> integer(Expression e){
        if(!(e instanceof LongValue v) || !v.getStringValue().matches("[0-9]{1,20}"))return Optional.empty();
        var n=v.getBigIntegerValue();return n.bitLength()<=64?Optional.of(n):Optional.empty();
    }
    static Optional<Boolean> integerTruth(Expression e){
        if(e instanceof LongValue)return integer(e).map(n->n.signum()!=0);
        if(!(e instanceof BinaryExpression b))return Optional.empty();
        var lhs=integer(b.getLeftExpression());var rhs=integer(b.getRightExpression());
        if(lhs.isEmpty() || rhs.isEmpty())return Optional.empty();
        int c=lhs.get().compareTo(rhs.get());
        if(b instanceof EqualsTo)return Optional.of(c==0);
        if(b instanceof NotEqualsTo)return Optional.of(c!=0);
        if(b instanceof GreaterThan)return Optional.of(c>0);
        if(b instanceof GreaterThanEquals)return Optional.of(c>=0);
        if(b instanceof MinorThan)return Optional.of(c<0);
        if(b instanceof MinorThanEquals)return Optional.of(c<=0);
        return Optional.empty();
    }
}

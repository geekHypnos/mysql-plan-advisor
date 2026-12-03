package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;

/** Remove grouping delimiters in a WHERE boolean tree; never enter function or IN arguments. */
final class PredicateParentheses {
    static OfflineSqlCandidate remove(String sql){
        var hits=new ArrayList<Evidence>();
        for(var p:SelectGuard.predicateBranches(sql)){
            for(var j:SelectGuard.list(p.getJoins())){
                if(j.getOnExpressions().size()>1)throw SelectGuard.unsupported();
                for(var on:j.getOnExpressions())visit(sql,on,0,hits);
            }
            visit(sql,p.getWhere(),0,hits);
        }
        var candidate=apply(sql,hits);
        SelectGuard.predicateBranches(candidate.candidateSql());
        return candidate;
    }
    static OfflineSqlCandidate removeWhere(String sql,Expression where){
        var hits=new ArrayList<Evidence>();
        visit(sql,where,0,hits);
        return apply(sql,hits);
    }
    private static OfflineSqlCandidate apply(String sql,List<Evidence> hits){
        if(hits.isEmpty())throw new IllegalArgumentException("没有可移除的谓词括号。");
        var remove=new BitSet(sql.length());
        for(var hit:hits){remove.set(hit.span().start());remove.set(hit.span().end()-1);}
        var out=new StringBuilder();
        for(int i=0;i<sql.length();){
            if(!remove.get(i)){out.append(sql.charAt(i++));continue;}
            i=remove.nextClearBit(i);
            if(!out.isEmpty() && i<sql.length() && word(out.charAt(out.length()-1)) && word(sql.charAt(i)))out.append(' ');
        }
        String candidate=out.toString();
        return new OfflineSqlCandidate("rmparenthesis",candidate,"PENDING_VALIDATION",hits,
                List.of("只删除布尔谓词边界的冗余括号；不调整操作数顺序或改写函数参数。"));
    }
    private static boolean word(char c){return Character.isLetterOrDigit(c) || c=='_' || c=='?' || c=='\'';}
    private static int precedence(Expression e){
        if(e instanceof OrExpression)return 1;
        if(e instanceof AndExpression)return 2;
        if(e instanceof BinaryExpression || e instanceof InExpression || e instanceof IsNullExpression || e instanceof Between)return 3;
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child && precedence(child)>0)return 4;
        return -1;
    }
    private static void visit(String sql,Expression e,int parent,List<Evidence> hits){
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child){
            boolean redundant=precedence(child)>=parent;
            if(redundant){
                var s=ParsedQuery.extent(sql,p);
                if(sql.charAt(s.start())!='(' || sql.charAt(s.end()-1)!=')')throw new IllegalArgumentException("括号原文定位不一致。");
                hits.add(Evidence.sql(s,"predicate_group",sql.substring(s.start(),s.end()),"sql"));
            }
            visit(sql,child,redundant?parent:0,hits);
        }else if(e instanceof AndExpression || e instanceof OrExpression){
            var binary=(BinaryExpression)e;
            visit(sql,binary.getLeftExpression(),precedence(e),hits);
            visit(sql,binary.getRightExpression(),precedence(e),hits);
        }
    }
}

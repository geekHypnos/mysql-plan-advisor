package advisor.core;

import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.statement.select.PlainSelect;

record ParsedQuery(String sql, PlainSelect ast) {
    // These admitted SELECT branches have no WITH clause. Only FROM/JOIN Table nodes
    // are physical reads; never subtract derived aliases globally across query blocks.
    java.util.Set<String> physicalTables(){
        var tables=new java.util.TreeSet<String>();
        var visitor=new net.sf.jsqlparser.util.TablesNamesFinder<Void>(){
            @Override public <S> Void visit(net.sf.jsqlparser.schema.Table table,S context){
                tables.add(table.getFullyQualifiedName());return null;
            }
        };
        // Statement traversal ignores column qualifiers (they may be aliases).
        visitor.getTables((net.sf.jsqlparser.statement.Statement)ast);
        return tables;
    }
    // Caller has established one query block. In the accepted SELECT subset
    // only LIMIT or the statement terminator may follow its ORDER BY list.
    java.util.Optional<Evidence> orderByEvidence() {
        if(ast.getOrderByElements()==null || ast.getOrderByElements().isEmpty())return java.util.Optional.empty();
        var node=ast.getASTNode();
        for(var t=node.jjtGetFirstToken();t!=null;t=t.next){
            if("ORDER".equalsIgnoreCase(t.image) && t.next!=null && "BY".equalsIgnoreCase(t.next.image)){
                var last=t.next;
                while(last.next!=null && last.next.kind!=0 && !";".equals(last.next.image)
                        && !"LIMIT".equalsIgnoreCase(last.next.image))last=last.next;
                var span=new Evidence.Span(t.absoluteBegin-1,last.absoluteEnd-1);
                return java.util.Optional.of(Evidence.sql(span,"order_by",sql.substring(span.start(),span.end()),"sql"));
            }
            if(t==node.jjtGetLastToken())break;
        }
        return java.util.Optional.empty();
    }
    // JSqlParser does not attach token nodes to parenthesized expression lists.
    Evidence.Span extent(Expression e){return extent(sql,e);}
    static Evidence.Span extent(String sql,Expression e){
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child){
            return enclosing(sql,extent(sql,child));
        }
        if(e instanceof AndExpression || e instanceof OrExpression){
            var binary=(BinaryExpression)e;
            return new Evidence.Span(extent(sql,binary.getLeftExpression()).start(),extent(sql,binary.getRightExpression()).end());
        }
        // Inside AND/OR, 5.2 may attach LIKE only to the operator suffix and omit
        // the BETWEEN node entirely. The operands retain their original token ranges.
        if(e instanceof LikeExpression l && e.getASTNode()!=null)
            return new Evidence.Span(extent(sql,l.getLeftExpression()).start(),span(e).end());
        if(e instanceof Between b)
            return new Evidence.Span(extent(sql,b.getLeftExpression()).start(),extent(sql,b.getBetweenExpressionEnd()).end());
        // EXISTS sometimes has no token node; its parenthesized query has both delimiters.
        if(e.getASTNode()==null && e instanceof ExistsExpression x &&
                x.getRightExpression() instanceof net.sf.jsqlparser.statement.select.ParenthesedSelect q && q.getASTNode()!=null){
            var query=span(q);int start=beforeKeyword(sql,query.start(),"EXISTS");
            if(x.isNot())start=beforeKeyword(sql,start,"NOT");
            return new Evidence.Span(start,query.end());
        }
        if(e.getASTNode()==null && e instanceof IsNullExpression)
            return OfflineInput.fragment(sql,e).span();
        if(e.getASTNode()==null)throw new IllegalArgumentException("缺少谓词原文位置。");
        return span(e);
    }
    static int beforeKeyword(String sql,int pos,String keyword){
        while(pos>0 && Character.isWhitespace(sql.charAt(pos-1)))pos--;
        int start=pos-keyword.length();
        if(start<0 || !sql.regionMatches(true,start,keyword,0,keyword.length()) ||
                start>0 && Character.isJavaIdentifierPart(sql.charAt(start-1)))throw new IllegalArgumentException("无法定位谓词关键字。");
        return start;
    }
    static Evidence.Span enclosing(String sql,Evidence.Span s){
        int a=s.start()-1,b=s.end();
        while(a>=0 && Character.isWhitespace(sql.charAt(a)))a--;
        while(b<sql.length() && Character.isWhitespace(sql.charAt(b)))b++;
        if(a<0 || b>=sql.length() || sql.charAt(a)!='(' || sql.charAt(b)!=')')
            throw new IllegalArgumentException("无法从子表达式定位其分组边界。");
        return new Evidence.Span(a,b+1);
    }
    String source(ASTNodeAccess node) {
        var span = span(node);
        return sql.substring(span.start(), span.end());
    }
    static Evidence.Span span(ASTNodeAccess node) {
        var n = node.getASTNode();
        return new Evidence.Span(n.jjtGetFirstToken().absoluteBegin - 1, n.jjtGetLastToken().absoluteEnd - 1);
    }
}

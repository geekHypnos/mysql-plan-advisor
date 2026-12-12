package advisor.core;

import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.parser.SimpleNode;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** Rendering only. Never an executable plan or evidence of a faster query. */
final class SurfaceRewrite {
    private SurfaceRewrite(){}
    private record Lex(String text,int start,int end){}
    private static List<Lex> tokens(String sql){
        var p=CCJSqlParserUtil.newParser(sql);var list=new ArrayList<Lex>();
        for(Token t=p.getNextToken();t.kind!=0;t=p.getNextToken()){
            int start=t.absoluteBegin-1,end=t.absoluteEnd-1;
            if(start<0||end>sql.length()||!t.image.equals(sql.substring(start,end)))throw refused();
            list.add(new Lex(t.image,start,end));
        }
        if(list.isEmpty())throw refused();
        return list;
    }
    // Only unquoted reserved syntax is allowed to change case. All names and literals must survive byte-for-byte.
    private static final Set<String> RESERVED=Set.of("SELECT","FROM","WHERE","AS","DISTINCT","AND","OR","GROUP","BY","ORDER","ASC","DESC",
            "HAVING","UNION","ALL","JOIN","ON","INNER","LEFT","RIGHT","OUTER","LIMIT","OFFSET","NOT","NULL","IS","IN","LIKE","BETWEEN",
            "UPDATE","SET","DELETE","INSERT","INTO","VALUES","CREATE","TABLE","ALTER","DROP","CASE","WHEN","THEN","ELSE","END");
    private static boolean cleanGaps(String s,List<Lex> seq){
        int last=0;
        for(var token:seq){if(!s.substring(last,token.start).isBlank())return false;last=token.end;}
        return s.substring(last).isBlank();
    }
    // MySQL exposes the original expression text as a column label. Changing
    // even whitespace can break an outer reference such as d.`a+b`.
    private static BitSet implicitLabels(Statement statement,String sql){
        var labels=new BitSet();
        ASTNodeAccess anchor=switch(statement){
            case net.sf.jsqlparser.statement.insert.Insert i -> i.getTable();
            case net.sf.jsqlparser.statement.upsert.Upsert u -> u.getTable();
            case net.sf.jsqlparser.statement.update.Update u -> u.getTable();
            case net.sf.jsqlparser.statement.delete.Delete d -> d.getTable();
            case net.sf.jsqlparser.statement.create.view.CreateView v -> v.getView();
            case net.sf.jsqlparser.statement.create.table.CreateTable t -> t.getTable();
            default -> statement instanceof ASTNodeAccess node?node:null;
        };
        if(anchor==null || anchor.getASTNode()==null)return labels;
        var root=anchor.getASTNode();
        while(root.jjtGetParent() instanceof SimpleNode parent)root=parent;
        var pending=new ArrayDeque<SimpleNode>();
        pending.push(root);
        while(!pending.isEmpty()){
            var node=pending.pop();
            if(node.jjtGetValue() instanceof PlainSelect block){
                for(var item:block.getSelectItems())if(item.getAlias()==null){
                    var span=OfflineInput.fragment(sql,item).span();
                    labels.set(span.start(),span.end());
                }
            }
            for(int i=0;i<node.jjtGetNumChildren();i++)pending.push((SimpleNode)node.jjtGetChild(i));
        }
        return labels;
    }
    private static final Set<String> GROUP_START=Set.of(",","SELECT","FROM","WHERE","IN","AND","OR","ON","HAVING","VALUES","NOT","AS");
    static OfflineSqlCandidate standard(String sql){return standard(sql,true);}
    static OfflineSqlCandidate standard(String sql,boolean keepTerminator){
        var ast=OfflineInput.single(sql);var original=tokens(sql);
        if(!cleanGaps(sql,original))throw new IllegalArgumentException("格式化不丢弃注释或提示。");
        boolean terminated=original.getLast().text.equals(";");
        String formatted=ast.toString()+(terminated?";":"");
        var rendered=tokens(formatted);
        if(rendered.size()!=original.size()||!cleanGaps(formatted,rendered))throw refused();
        var labels=implicitLabels(ast,sql);
        var out=new StringBuilder();
        for(int i=0;i<original.size();i++){
            var a=original.get(i);var b=rendered.get(i);
            if(!a.text.equals(b.text)&&!(a.text.equalsIgnoreCase(b.text)&&RESERVED.contains(b.text.toUpperCase(Locale.ROOT))))throw refused();
            if(i>0){
                var previous=original.get(i-1);
                // MySQL can distinguish f(x) from f (x). Keep that boundary
                // even if the AST printer changes it; GROUP_START is syntax.
                if((labels.get(a.start) && labels.get(previous.end-1)) ||
                        b.text.equals("(") && !GROUP_START.contains(previous.text.toUpperCase(Locale.ROOT)))
                    out.append(sql,previous.end,a.start);
                else out.append(formatted,rendered.get(i-1).end,b.start);
            }
            out.append(labels.get(a.start)?a.text:b.text);
        }
        if(terminated && !keepTerminator)out.setLength(out.length()-1);
        String candidate=out.toString();
        OfflineInput.single(candidate);
        if(candidate.equals(sql))throw new IllegalArgumentException("语句已符合当前规范格式。");
        return result("standard",sql,candidate,original.getFirst());
    }
    static final String CONFLICT="指定分隔符已存在，或与原文标记冲突。";
    static boolean clientBoundary(String sql,String delimiter){
        if((delimiter.equals(";") || !sql.contains(delimiter)) && !sql.contains("//"))return false;
        // Check gaps too: JSqlParser treats // and its suffix as trivia.
        // Only quoted tokens may contain a literal copy of the delimiter.
        int start=0;
        for(var token:tokens(sql)){
            char first=token.text.charAt(0);
            if(first==39 || first=='"' || first=='`'){
                if(boundaryIn(sql,start,token.start,delimiter))return true;
                start=token.end;
            }
        }
        return boundaryIn(sql,start,sql.length(),delimiter);
    }
    private static boolean boundaryIn(String sql,int from,int to,String delimiter){
        return sql.indexOf("//",from,to)>=0 || !delimiter.equals(";") && sql.indexOf(delimiter,from,to)>=0;
    }
    static OfflineSqlCandidate delimiter(String sql,String delimiter){
        StatementRewriteSequence.validateClientDelimiter(delimiter);
        if(sql==null||sql.isBlank())throw refused();
        if(clientBoundary(sql,delimiter))throw new IllegalArgumentException(CONFLICT);
        var sequence=tokens(sql);
        OfflineInput.single(sql);var last=sequence.getLast();
        if(sequence.subList(0,sequence.size()-1).stream().anyMatch(t->t.text.equals(";")))throw refused();
        if(last.text.equals(";") && delimiter.equals(";"))throw new IllegalArgumentException("语句已使用分号终止。");
        if(sql.contains("/*!")||sql.contains("/*+"))throw refused();
        return result("delimiter",sql,sql.substring(0,last.end)+delimiter+sql.substring(last.end),last);
    }
    private static OfflineSqlCandidate result(String code,String sql,String text,Lex anchor){
        return new OfflineSqlCandidate(code,text,"FORMAT_ONLY",List.of(Evidence.sql(new Evidence.Span(anchor.start,anchor.end),
                "token",sql.substring(anchor.start,anchor.end),"fragment")),List.of("仅文本规范化；不代表性能优化，不执行。"));
    }
    private static IllegalArgumentException refused(){return new IllegalArgumentException("无法保留原语句的标记、注释或边界。");}
}

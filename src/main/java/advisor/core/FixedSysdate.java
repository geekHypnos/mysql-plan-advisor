package advisor.core;

import java.util.ArrayList;
import java.util.List;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.SimpleNode;
import net.sf.jsqlparser.statement.select.*;

/** Fixed Vitess compares the case-sensitive final function identifier, not SQL text. */
final class FixedSysdate {
    private final List<SimpleNode> calls=new ArrayList<>();
    private final List<Evidence.Span> globalOrder=new ArrayList<>();
    private boolean windowSyntax;
    FixedSysdate(SimpleNode root){
        for(var t=root.jjtGetFirstToken();t!=null && t.kind!=0;t=t.next)
            if(t.image.equalsIgnoreCase("OVER") && t.next!=null && t.next.image.equals("(")){windowSyntax=true;break;}
    }
    static void inspectAssignments(net.sf.jsqlparser.statement.SetStatement set,String sql,List<Finding> out){
        for(int i=0;i<set.getCount();i++)for(var expr:set.getExpressions(i)){
            var root=expr.getASTNode();
            if(root==null)continue;
            while(root.jjtGetParent() instanceof SimpleNode parent)root=parent;
            var callback=new FixedSysdate(root);
            callback.walk(root,sql);
            callback.finish(sql,out);
            return;
        }
    }
    private void walk(SimpleNode node,String sql){
        visit(node.jjtGetValue(),sql);
        for(int i=0;i<node.jjtGetNumChildren();i++)if(node.jjtGetChild(i) instanceof SimpleNode child)walk(child,sql);
    }
    void visit(Object value,String sql){
        if(windowSyntax)return;
        if(value instanceof Function f && f.getASTNode()!=null && f.getMultipartName()!=null &&
                !f.getMultipartName().isEmpty() && "sysdate".equals(TableUniqueness.unquote(f.getMultipartName().getLast())))
            calls.add(f.getASTNode());
        if(value instanceof SetOperationList set){
            exclude(set.getOrderByElements(),sql);
            if(!set.getSelects().isEmpty() && set.getSelects().getLast() instanceof PlainSelect tail)
                exclude(tail.getOrderByElements(),sql);
        }
    }
    private void exclude(List<OrderByElement> terms,String sql){
        if(terms!=null)for(var t:terms)globalOrder.add(OfflineInput.fragment(sql,t.getExpression()).span());
    }
    void finish(String sql,List<Finding> out){
        for(var call:calls){
            var evidence=OfflineInput.fragment(sql,call);
            if(globalOrder.stream().anyMatch(s->s.start()<=evidence.span().start() && evidence.span().end()<=s.end()))continue;
            out.add(new Finding("FUN.004",Finding.Severity.INFO,"函数调用的名称命中固定版 sysdate 规则。",List.of(evidence),
                    "核对实际函数和取时语义；限定名称也可能指向自定义函数，不自动替换。"));
            return;
        }
    }
}

package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.util.TablesNamesFinder;

/** Explicit compatibility preview of an unregistered upstream function, never an execution entitlement. */
public final class DirectGroupByConst {
    private DirectGroupByConst(){}
    public static Optional<OfflineSqlCandidate> preview(String sql){
        if(!(OfflineInput.single(sql) instanceof Select query)||sql.contains("/*!")||sql.contains("/*+"))throw unsupported();
        List<Evidence> edits=new ArrayList<>();
        new TablesNamesFinder<Void>(){
            @Override public <S> Void visit(PlainSelect p,S context){
                var g=p.getGroupBy();
                if(g!=null){
                    var keys=g.getGroupByExpressionList();
                    if(keys!=null&&!keys.isEmpty()&&keys.stream().allMatch(DirectGroupByConst::literal)){
                        var block=p.getASTNode();if(block==null)throw unsupported();
                        int level=0;boolean found=false;
                        for(Token t=block.jjtGetFirstToken();t!=null;t=t.next){
                            if("(".equals(t.image))level++;
                            if(")".equals(t.image))level--;
                            if(level==0&&"GROUP".equalsIgnoreCase(t.image)&&t.next!=null&&"BY".equalsIgnoreCase(t.next.image)){
                                if(t.next.next!=null && "(".equals(t.next.next.image)){found=true;break;}
                                Token last=t.next;
                                for(int i=0;i<keys.size();i++){
                                    if(i>0){last=last.next;if(last==null||!",".equals(last.image))throw unsupported();}
                                    var key=keys.get(i);
                                    var lexer=CCJSqlParserUtil.newParser(key.toString());
                                    for(Token expected=lexer.getNextToken();expected.kind!=0;expected=lexer.getNextToken()){
                                        last=last.next;
                                        if(last==null||!last.image.equalsIgnoreCase(expected.image))throw unsupported();
                                    }
                                }
                                if(last.next!=null&&Set.of("WITH","ROLLUP","GROUPING",",").contains(last.next.image.toUpperCase(Locale.ROOT)))throw unsupported();
                                int a=t.absoluteBegin-1,b=last.absoluteEnd-1;
                                if(a<0||b>sql.length()||!sql.startsWith(t.image,a)||!sql.substring(a,b).endsWith(last.image))throw unsupported();
                                // A comment between tokens is not disposable whitespace; a marker inside a string is data.
                                for(Token cur=t;cur!=last;cur=cur.next){
                                    if(!sql.substring(cur.absoluteEnd-1,cur.next.absoluteBegin-1).isBlank())throw unsupported();
                                }
                                edits.add(Evidence.sql(new Evidence.Span(a,b),"literal_group_removed","GROUP BY","sql"));
                                found=true;break;
                            }
                            if(t==block.jjtGetLastToken())break;
                        }
                        if(!found)throw unsupported();
                    }
                }
                return super.visit(p,context);
            }
        }.getTables((Statement)query);
        if(edits.isEmpty())return Optional.empty();
        edits.sort(Comparator.comparingInt(e->e.span().start()));
        var out=new StringBuilder(sql);for(var e:edits.reversed())out.delete(e.span().start(),e.span().end());
        String result=out.toString().strip();OfflineInput.single(result);
        return Optional.of(new OfflineSqlCandidate("groupbyconst",result,"SEMANTICS_CHANGE_PREVIEW",edits,
                List.of("仅复现未注册上游函数：删除常量或投影序号分组可改变结果行数，尤其是空表聚合。不可自动应用。")));
    }
    private static boolean literal(Object o){return o instanceof SignedExpression s && s.getExpression() instanceof LongValue || o instanceof LongValue||o instanceof DoubleValue||o instanceof StringValue||o instanceof JdbcParameter||o instanceof JdbcNamedParameter||o instanceof HexValue
            || o instanceof Column c && c.getTable()==null && c.getColumnName().startsWith("\"");}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("无法证明该分组的原文边界；不生成预览。");}
}

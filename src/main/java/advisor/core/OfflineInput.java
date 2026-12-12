package advisor.core;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.parser.SimpleNode;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;

/** Parsing for static advice only. Never substitute this for SelectGuard. */
final class OfflineInput {
    static Statement single(String sql){
        if(sql==null || sql.isBlank())throw new IllegalArgumentException("Expected one SQL statement");
        // JSqlParser 5.2's convenience overload shuts its executor down only on success.
        // Keep its parser timeout and multi-statement checks, but own the worker on both paths.
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            var statements=CCJSqlParserUtil.parseStatements(sql,worker,null);
            if(statements==null || statements.size()!=1)
                throw new IllegalArgumentException("Expected one SQL statement");
            return statements.getFirst();
        }catch(JSQLParserException e){throw new IllegalArgumentException("Invalid SQL for offline review",e);}
        finally{worker.shutdownNow();}
    }
    /** Parser compatibility for DDL review only. Never pass this rendering to JDBC or return it as candidate SQL. */
    static Statement mutation(String sql){return mutation(sql,false);}
    static Statement fixedMutation(String sql){return mutation(sql,true);}
    private static Statement mutation(String sql,boolean fixed){
        try{return single(sql);}
        catch(IllegalArgumentException original){
            if(!(original.getCause() instanceof JSQLParserException) || sql.contains("/*!") || sql.contains("/*+"))throw original;
            var parser=CCJSqlParserUtil.newParser(sql);
            String verb=parser.getNextToken().image;
            if("ALTER".equalsIgnoreCase(verb))return AlterReviewSyntax.parseCompatible(sql,original);
            if(!"CREATE".equalsIgnoreCase(verb))throw original;
            var keyword=parser.getNextToken();
            if("TEMPORARY".equalsIgnoreCase(keyword.image))keyword=parser.getNextToken();
            if(!"TABLE".equalsIgnoreCase(keyword.image))throw original;
            int depth=0;
            boolean itemStart=false,afterUnique=false,changed=false,afterIndex=false;
            var anonymous=new java.util.ArrayList<Integer>();
            var uniqueNames=new java.util.HashSet<String>();
            var normalized=new StringBuilder(sql);
            for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken()){
                if(";".equals(t.image))break;
                if(fixed && itemStart && depth==1 && "CONSTRAINT".equalsIgnoreCase(t.image)){
                    var next=parser.getToken(1);
                    if("PRIMARY".equalsIgnoreCase(next.image) || "UNIQUE".equalsIgnoreCase(next.image)){
                        // Anonymous symbol: the following key declaration is already complete.
                        blank(normalized,t,sql,original);
                        changed=true;
                        continue;
                    }
                    // Keep the constraint symbol (the fixed prefix callback reads it),
                    // not the separate optional name of a UNIQUE KEY/INDEX.
                    if("UNIQUE".equalsIgnoreCase(parser.getToken(2).image)){
                        var kind=parser.getToken(3);
                        int name="KEY".equalsIgnoreCase(kind.image) || "INDEX".equalsIgnoreCase(kind.image)?4:3;
                        if("INDEX".equalsIgnoreCase(kind.image)){
                            blank(normalized,kind,sql,original);
                            normalized.replace(kind.absoluteBegin-1,kind.absoluteEnd-1,"KEY  ");
                            changed=true;
                        }
                        if(keyName(parser.getToken(name)) && "(".equals(parser.getToken(name+1).image)){
                            blank(normalized,parser.getToken(name),sql,original);
                            changed=true;
                        }
                    }
                }
                if(fixed && depth==1 && "PRIMARY".equalsIgnoreCase(t.image) && "KEY".equalsIgnoreCase(parser.getToken(1).image)){
                    var option=parser.getToken(2);
                    if("USING".equalsIgnoreCase(option.image) && "BTREE".equalsIgnoreCase(parser.getToken(3).image)
                            && "(".equals(parser.getToken(4).image)){
                        blank(normalized,option,sql,original);
                        blank(normalized,parser.getToken(3),sql,original);
                        changed=true;
                    }else if(itemStart && keyName(option) && "(".equals(parser.getToken(3).image)){
                        blank(normalized,option,sql,original);
                        changed=true;
                    }
                }
                // UNIQUE name(cols) without KEY: retain the original name and offsets,
                // then restore uniqueness on the parsed node before any review runs.
                if(fixed && depth==1 && itemStart && "UNIQUE".equalsIgnoreCase(t.image) &&
                        keyName(parser.getToken(1)) && "(".equals(parser.getToken(2).image)){
                    if(!uniqueNames.add(parser.getToken(1).image))throw original;
                    blank(normalized,t,sql,original);
                    normalized.replace(t.absoluteBegin-1,t.absoluteEnd-1,"KEY   ");
                    changed=true;
                }
                if(afterIndex && "(".equals(t.image))anonymous.add(t.absoluteBegin-1);
                afterIndex=depth==1 && (itemStart || afterUnique) &&
                        ("KEY".equalsIgnoreCase(t.image) || "INDEX".equalsIgnoreCase(t.image));
                if(afterUnique && "INDEX".equalsIgnoreCase(t.image)){
                    int a=t.absoluteBegin-1,b=t.absoluteEnd-1;
                    if(!sql.substring(a,b).equals(t.image))throw original;
                    normalized.replace(a,b,"KEY  "); // equal UTF-16 length preserves every later evidence span
                    changed=true;
                }
                afterUnique=depth==1 && itemStart && "UNIQUE".equalsIgnoreCase(t.image);
                if("(".equals(t.image))depth++;
                else if(")".equals(t.image) && --depth==0)break;
                itemStart=depth==1 && ("(".equals(t.image) || ",".equals(t.image));
            }
            if(!changed && anonymous.isEmpty())throw original;
            // JSqlParser requires names on these table-level keys, MySQL does not.
            // Parse with a collision-free marker, then remove the name and restore source offsets.
            String marker="_advisor_unnamed";
            if(!anonymous.isEmpty()){
                String lower=sql.toLowerCase(java.util.Locale.ROOT);
                while(lower.contains(marker))marker+="_";
                for(int pos:anonymous.reversed())normalized.insert(pos," "+marker);
            }
            var result=single(normalized.toString());
            if(!(result instanceof net.sf.jsqlparser.statement.create.table.CreateTable ddl) || ddl.getSelect()!=null
                    || SelectGuard.list(ddl.getColumnDefinitions()).isEmpty())throw original;
            for(var name:uniqueNames){
                var matching=SelectGuard.list(ddl.getIndexes()).stream().filter(idx->name.equals(idx.getName())).toList();
                if(matching.size()!=1 || !"KEY".equalsIgnoreCase(matching.getFirst().getType()))throw original;
                matching.getFirst().setType("UNIQUE KEY");
            }
            if(!anonymous.isEmpty()){
                int restored=0,shift=0;
                for(var idx:SelectGuard.list(ddl.getIndexes()))if(marker.equals(idx.getName())){
                    idx.setName((String)null);
                    restored++;
                }
                if(restored!=anonymous.size())throw original;
                var positions=anonymous.iterator();
                for(var t=ddl.getTable().getASTNode().jjtGetFirstToken();t!=null && t.kind!=0;t=t.next){
                    t.absoluteBegin-=shift;t.absoluteEnd-=shift;
                    if(marker.equals(t.image)){
                        if(!positions.hasNext())throw original;
                        t.absoluteEnd=t.absoluteBegin=positions.next()+1;
                        shift+=1+marker.length();
                    }
                }
                if(positions.hasNext())throw original;
            }
            return result;
        }
    }
    private static boolean keyName(net.sf.jsqlparser.parser.Token token){
        return token.kind==net.sf.jsqlparser.parser.CCJSqlParserConstants.S_IDENTIFIER ||
                (token.image.startsWith("`") && token.image.endsWith("`"));
    }
    private static void blank(StringBuilder text,net.sf.jsqlparser.parser.Token token,String sql,IllegalArgumentException original){
        int start=token.absoluteBegin-1,end=token.absoluteEnd-1;
        if(start<0 || end>sql.length() || !sql.substring(start,end).equals(token.image))throw original;
        text.replace(start,end," ".repeat(end-start));
    }
    static Evidence fragment(String sql,ASTNodeAccess node){
        if(node.getASTNode()!=null)return fragment(sql,node.getASTNode());
        // Some grouped AND branches have no token node on their parentheses.
        // Start at the child's proven span and verify both delimiters in the input.
        if(node instanceof ParenthesedExpressionList<?> group && group.size()==1){
            var span=ParsedQuery.enclosing(sql,fragment(sql,group.getFirst()).span());
            return Evidence.sql(span,"fragment",sql.substring(span.start(),span.end()),"sql");
        }
        // The parser may omit the binary operator's back-pointer in GROUP BY.
        // Both operands retain their spans, including a parenthesized operand's delimiters.
        if(node instanceof BinaryExpression binary){
            var left=fragment(sql,binary.getLeftExpression()).span();
            var right=fragment(sql,binary.getRightExpression()).span();
            var span=new Evidence.Span(left.start(),right.end());
            return Evidence.sql(span,"fragment",sql.substring(span.start(),span.end()),"sql");
        }
        if(node instanceof IsNullExpression predicate){
            var operand=predicate.getLeftExpression();
            var last=operand;
            while(last.getASTNode()==null && last instanceof BinaryExpression b)last=b.getRightExpression();
            if(last.getASTNode()!=null){
                var t=last.getASTNode().jjtGetLastToken().next;
                if(t!=null && "IS".equalsIgnoreCase(t.image)){
                    t=t.next;
                    if(predicate.isNot())t=t!=null && "NOT".equalsIgnoreCase(t.image)?t.next:null;
                    if(t!=null && "NULL".equalsIgnoreCase(t.image)){
                        var span=new Evidence.Span(fragment(sql,operand).span().start(),t.absoluteEnd-1);
                        return Evidence.sql(span,"fragment",sql.substring(span.start(),span.end()),"sql");
                    }
                }
            }
        }
        throw new IllegalArgumentException("无法定位表达式的原文，不生成推测证据。");
    }
    static Evidence fragment(String sql,SimpleNode ast){
        var span=new Evidence.Span(ast.jjtGetFirstToken().absoluteBegin-1,ast.jjtGetLastToken().absoluteEnd-1);
        return Evidence.sql(span,"fragment",sql.substring(span.start(),span.end()),"sql");
    }
}

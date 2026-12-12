package advisor.core;

import java.util.ArrayList;
import java.util.List;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.alter.AlterOperation;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** ColumnDefinition and Index have no ASTNodeAccess. Use only tokens inside the
 * owning AST clause, and fall back to the table if source alignment is lost. */
final class DdlLocations {
    private DdlLocations() {}

    record Part(Token first, Token last) {
        Evidence column(String sql,String name,Evidence fallback) {
            return first.image.equals(name) ? fragment(sql,first,first,fallback) : fallback;
        }
        Evidence definition(String sql,Evidence fallback) {
            return fragment(sql,first,last,fallback);
        }
    }

    private static Evidence fragment(String sql,Token first,Token last,Evidence fallback) {
        int start=first.absoluteBegin-1, end=last.absoluteEnd-1;
        if(start<0 || end<=start || end>sql.length() || !sql.startsWith(first.image,start)
                || !sql.startsWith(last.image,last.absoluteBegin-1))return fallback;
        return Evidence.sql(new Evidence.Span(start,end),"fragment",sql.substring(start,end),"sql");
    }

    static List<Part> create(CreateTable table) {
        Token open=table.getTable().getASTNode().jjtGetLastToken().next;
        if(!is(open,"("))return List.of();
        var parts=parts(open.next,null);
        var columns=SelectGuard.list(table.getColumnDefinitions());
        if(parts.size()!=columns.size()+SelectGuard.list(table.getIndexes()).size())return List.of();
        // The parser separates keys from columns. Do not guess their ordinals
        // when the two lists do not correspond to the original sequence.
        for(int i=0;i<columns.size();i++)
            if(!is(parts.get(i).first,columns.get(i).getColumnName()))return List.of();
        return parts;
    }

    static List<Part> alter(Token clause, Token next, AlterOperation op) {
        if(clause==null || !(op==AlterOperation.ADD || op==AlterOperation.CHANGE || op==AlterOperation.MODIFY
                || op==AlterOperation.DROP || op==AlterOperation.DROP_PRIMARY_KEY))
            return List.of();
        Token t=clause.next;
        if(is(t,"COLUMN"))t=t.next;
        if(op==AlterOperation.CHANGE && t!=null)t=t.next; // previous column name
        if(t==null || t==next)return List.of();
        return parts(is(t,"(")?t.next:t,next);
    }

    private static boolean is(Token t,String value) {
        return t!=null && t.image.equalsIgnoreCase(value);
    }

    private static List<Part> parts(Token first, Token stop) {
        var result=new ArrayList<Part>();
        int depth=0;
        Token last=null;
        for(Token t=first;t!=null && t!=stop && t.kind!=0;t=t.next){
            if(depth==0 && (is(t,",") || is(t,")") || is(t,";"))){
                if(last!=null)result.add(new Part(first,last));
                if(!is(t,","))return result;
                first=t.next;
                last=null;
                continue;
            }
            if(is(t,"("))depth++;
            if(is(t,")"))depth--;
            last=t;
        }
        if(last!=null)result.add(new Part(first,last));
        return result;
    }
}

package advisor.core;

import java.util.*;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Edit a single CREATE option, never text inside the column list or quoted option values. */
final class CreateOptionsRewrite {
    enum Option { ENGINE, AUTO_INCREMENT }
    record Options(Token last,Map<String,Token> values){}
    static OfflineSqlCandidate rewrite(String sql,Option key,boolean accepted){
        if(!accepted)throw new IllegalArgumentException("需要明确接受修改引擎或起始编号的业务影响。");
        var before=parse(sql);
        var original=before.values.get(key.name());
        String replacement=key==Option.ENGINE?"InnoDB":"1";
        if(original==null && key!=Option.ENGINE || original!=null && replacement.equalsIgnoreCase(original.image))
            throw new IllegalArgumentException("没有需要修改的指定表选项。");
        Token anchor=original==null?before.last:original;
        int start=anchor.absoluteBegin-1,end=anchor.absoluteEnd-1;
        if(!sql.substring(start,end).equals(anchor.image))throw unsupported();
        var evidence=Evidence.sql(new Evidence.Span(start,end),original==null?"insert_after":"option_value",anchor.image,"sql");
        String candidate=original==null?sql.substring(0,end)+" ENGINE=InnoDB"+sql.substring(end)
                :sql.substring(0,start)+replacement+sql.substring(end);
        var checked=parse(candidate).values.get(key.name());
        if(checked==null || !replacement.equals(checked.image))throw unsupported();
        return new OfflineSqlCandidate(key==Option.ENGINE?"innodb":"autoincrement",candidate,"PENDING_VALIDATION",
                List.of(evidence),List.of(key==Option.ENGINE?"已确认引擎变更兼容索引、事务及表选项。":"新建表允许从 1 开始分配编号，不依赖原预留区间。"));
    }
    private static Options parse(String sql){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+") || !(OfflineInput.single(sql) instanceof CreateTable t)
                || SelectGuard.list(t.getColumnDefinitions()).isEmpty() || !SelectGuard.list(t.getCreateOptionsStrings()).isEmpty())throw unsupported();
        return options(t,false);
    }
    static Options options(CreateTable t,boolean reviewPartition){
        Token token=t.getTable().getASTNode().jjtGetLastToken().next;
        if(token==null || !"(".equals(token.image))throw unsupported();
        int depth=0;
        do{
            if(token==null || token.kind==0)throw unsupported();
            if("(".equals(token.image))depth++;
            else if(")".equals(token.image))depth--;
            if(depth>0)token=token.next;
        }while(depth>0);
        var values=new HashMap<String,Token>();
        Token last=token;
        token=token.next;
        while(token!=null && token.kind!=0 && !";".equals(token.image)){
            // Review only: table options end before a parsed partition layout.
            // A rewrite must still consume and validate the entire suffix.
            if(reviewPartition && "PARTITION".equalsIgnoreCase(token.image) && token.next!=null
                    && "BY".equalsIgnoreCase(token.next.image) && PartitionDefinition.hasNativeOption(t))break;
            if("DEFAULT".equalsIgnoreCase(token.image)){
                token=token.next;
                if(token==null || !Set.of("CHARSET","CHARACTER","COLLATE").contains(token.image.toUpperCase(Locale.ROOT)))throw unsupported();
            }
            String key=token.image.toUpperCase(Locale.ROOT);
            token=token.next;
            if("CHARACTER".equals(key)){
                if(token==null || !"SET".equalsIgnoreCase(token.image))throw unsupported();
                key="CHARSET";token=token.next;
            }
            if(token!=null && "=".equals(token.image))token=token.next;
            if(token==null || token.kind==0)throw unsupported();
            boolean valid=switch(key){
                case "ENGINE","CHARSET","COLLATE" -> token.image.matches("[A-Za-z_][A-Za-z_0-9]*");
                case "AUTO_INCREMENT" -> token.image.matches("[0-9]+");
                case "COMMENT" -> token.image.startsWith("'") && token.image.endsWith("'");
                default -> false;
            };
            if(!valid || values.put(key,token)!=null)throw unsupported();
            last=token;token=token.next;
        }
        return new Options(last,values);
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持列定义明确且表选项可完整确认的单条 CREATE TABLE。");}
}

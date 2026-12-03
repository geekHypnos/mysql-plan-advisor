package advisor.core;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.alter.AlterOperation;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Static review adapter: the parser recognizes RANGE definitions in ALTER but not CREATE. */
final class PartitionDefinition {
    static boolean hasNativeOption(CreateTable t){
        var options=SelectGuard.list(t.getTableOptionsStrings());
        for(int i=0;i+2<options.size();i++){
            if(!"PARTITION".equalsIgnoreCase(options.get(i)) || !"BY".equalsIgnoreCase(options.get(i+1)))continue;
            int method=i+2;
            if("LINEAR".equalsIgnoreCase(options.get(method)))method++;
            if(method<options.size())return switch(options.get(method).toUpperCase(java.util.Locale.ROOT)){
                case "KEY","HASH","RANGE","LIST" -> true; default -> false;
            };
        }
        return false;
    }
    static CreateTable parseRangeCreate(String sql,IllegalArgumentException original){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw original;
        var parser=CCJSqlParserUtil.newParser(sql);
        if(!"CREATE".equalsIgnoreCase(parser.getNextToken().image))throw original;
        var table=parser.getNextToken();
        if("TEMPORARY".equalsIgnoreCase(table.image))table=parser.getNextToken();
        if(!"TABLE".equalsIgnoreCase(table.image))throw original;
        int depth=0;
        for(var t=parser.getNextToken();t.kind!=0 && !";".equals(t.image);t=parser.getNextToken()){
            if("(".equals(t.image))depth++;
            else if(")".equals(t.image)){if(--depth<0)throw original;}
            else if(depth==0 && "PARTITION".equalsIgnoreCase(t.image)){
                if(!"BY".equalsIgnoreCase(parser.getNextToken().image) || !"RANGE".equalsIgnoreCase(parser.getNextToken().image))
                    throw original;
                int start=t.absoluteBegin-1;
                if(!(OfflineInput.mutation(sql.substring(0,start)) instanceof CreateTable ddl) ||
                        ddl.getSelect()!=null || SelectGuard.list(ddl.getColumnDefinitions()).isEmpty())throw original;
                // No JDBC, no truncating unchecked suffixes. The entire remainder must be ONE range definition.
                if(!(OfflineInput.single("ALTER TABLE _p "+sql.substring(start)) instanceof Alter a) ||
                        a.getAlterExpressions().size()!=1)throw original;
                var e=a.getAlterExpressions().getFirst();
                if(e.getOperation()!=AlterOperation.PARTITION_BY || SelectGuard.list(e.getPartitionDefinitions()).isEmpty())throw original;
                return ddl;
            }
        }
        throw original;
    }
}

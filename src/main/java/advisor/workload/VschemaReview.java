package advisor.workload;

import advisor.core.*;
import java.util.List;
import java.util.regex.Pattern;

/** Offline Vitess DDL is not executable MySQL. Match only complete supported table operations. */
final class VschemaReview {
    private static final String ID="(?:[A-Za-z_][A-Za-z_0-9]*|`[A-Za-z_][A-Za-z_0-9]*`)";
    private static final String TABLE="(?:"+ID+"\\s*\\.\\s*)?("+ID+")";
    private static final Pattern DIRECT=Pattern.compile("(?i)\\s*ALTER\\s+VSCHEMA\\s+(?:ADD|DROP)\\s+TABLE\\s+"+TABLE+"\\s*;?\\s*");
    private static final Pattern VINDEX=Pattern.compile("(?i)\\s*ALTER\\s+VSCHEMA\\s+ON\\s+"+TABLE+"\\s+DROP\\s+VINDEX\\s+"+ID+"\\s*;?\\s*");
    static List<Finding> review(String sql){
        var m=DIRECT.matcher(sql);
        if(!m.matches()){m=VINDEX.matcher(sql);if(!m.matches())throw new IllegalArgumentException("Unsupported VSCHEMA form");}
        String name=m.group(1);
        if(!(name.startsWith("`")?name.equals("`dual`"):name.equalsIgnoreCase("dual")))return List.of();
        return List.of(new Finding("TBL.003",Finding.Severity.WARNING,"VSchema 操作的目标表名为 dual。",
                List.of(Evidence.sql(new Evidence.Span(m.start(1),m.end(1)),"fragment",name,"sql")),
                "检查是否误用 MySQL 特殊表名 DUAL；不要把 VSchema DDL 发送给 MySQL 执行。"));
    }
}

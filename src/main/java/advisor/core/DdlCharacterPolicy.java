package advisor.core;

import java.util.*;
import java.util.regex.*;

/** Audit explicit table/database settings, never infer the server's effective defaults. */
final class DdlCharacterPolicy {
    private static final String NAME="[A-Za-z_][A-Za-z_0-9]*";
    private static final Pattern DATABASE=Pattern.compile("(?i)\\s*CREATE\\s+(?:DATABASE|SCHEMA)\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(?:"+NAME+"|`(?:[^`\\r\\n]|``)+`)");
    private static final Pattern OPTION=Pattern.compile("(?i)(?:DEFAULT\\s+)?(CHARACTER\\s+SET|CHARSET|COLLATE)\\b(?:\\s*=\\s*|\\s+)(['\"]?)("+NAME+")\\2");
    private static final Pattern VERSION=Pattern.compile("/\\*!(\\d{5,6})\\s+");
    private final DdlReviewPolicy policy;
    DdlCharacterPolicy(DdlReviewPolicy policy){this.policy=policy;}
    void check(String kind,String name,Evidence evidence,String condition,List<Finding> out){
        if(name==null)return;
        if(name.startsWith("'") && name.endsWith("'") && name.length()>=2)name=name.substring(1,name.length()-1);
        if(!name.matches(NAME))return;
        var lower=name.toLowerCase(Locale.ROOT);
        if(kind.equals("COLLATE")){
            if(!policy.allowedCollations().contains(lower))out.add(new Finding("TBL.008",Finding.Severity.INFO,
                condition+"显式排序规则 "+name+" 未列在许可清单。",List.of(evidence),"核对应用的比较与唯一性约定；不据此断言排序规则不兼容。"));
        }else if(!policy.allowedCharsets().contains(lower))
            out.add(new Finding("TBL.005",Finding.Severity.INFO,condition+"显式字符集 "+name+" 未列在许可清单。",
                    List.of(evidence),"结合历史数据和排序规则评估兼容性；不自动转换字符集。"));
    }
    // CREATE DATABASE is not parsed by JSqlParser 5.2. Accept only full statements
    // consisting of the name + explicit options, including mysqldump option guards.
    boolean database(String sql,List<Finding> out){
        var head=DATABASE.matcher(sql);
        if(!head.lookingAt())return false;
        int i=head.end();var seen=new HashSet<String>();String guard=null;
        while(true){
            while(i<sql.length() && Character.isWhitespace(sql.charAt(i)))i++;
            if(i==sql.length() || sql.charAt(i)==';' && sql.substring(i+1).isBlank()){
                if(guard!=null)throw unsupported();
                return true;
            }
            if(sql.startsWith("*/",i) && guard!=null){guard=null;i+=2;continue;}
            var version=VERSION.matcher(sql).region(i,sql.length());
            if(guard==null && version.lookingAt()){
                guard=version.group(1);i=version.end();
                if(!OPTION.matcher(sql).region(i,sql.length()).lookingAt())throw unsupported();
            }
            var opt=OPTION.matcher(sql).region(i,sql.length());
            if(!opt.lookingAt())throw unsupported();
            String kind=opt.group(1).equalsIgnoreCase("COLLATE")?"COLLATE":"CHARSET";
            if(!seen.add(kind))throw unsupported();
            var span=new Evidence.Span(opt.start(3),opt.end(3));String value=opt.group(3);
            check(kind,value,Evidence.sql(span,"fragment",value,"sql"),guard==null?"":"版本条件 "+guard+" 生效时，",out);
            i=opt.end();
        }
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("未能完整确认 CREATE DATABASE 的字符选项。");}
}

package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.re2j.Pattern;

/** Registered callbacks are not identical to the identically numbered SDK checks. */
final class FixedDdlDispatch {
    private static final Pattern TABLE=Pattern.compile("(?i)^\\s*create\\s+table\\b");
    private static final Pattern INDEX=Pattern.compile("(?i)^\\s*create\\s+(?:(?:unique|fulltext|spatial)\\s+)?index\\b");
    private static final Pattern VIEW=Pattern.compile("(?i)^\\s*create\\s+(?:or\\s+replace\\s+)?view\\b");
    private static final Pattern OSC_KEY=Pattern.compile("(?i)primary\\s+key|unique\\s+(?:key|index)");
    static boolean hasKeyText(String clean){return OSC_KEY.matcher(clean).find();}
    static void apply(ObjectNode item,String clean){
        var rows=item.withArray("findings");
        boolean table=TABLE.matcher(clean).find(), index=INDEX.matcher(clean).find();
        if(table||index)for(int i=0;i<rows.size();){
            String code=rows.get(i).path("code").asText();
            if((table&&code.equals("COL.007"))||(index&&code.equals("STA.003")))
                item.withArray("suppressedFindings").addObject().put("reason",table?"DIRECT_LOB_CALLBACK_NOT_REGISTERED":"INDEX_PREFIX_CALLBACK_REQUIRES_TABLE_CONSTRAINT")
                        .set("finding",rows.remove(i));
            else i++;
        }
        if(table)for(int i=0;i<rows.size();i++){
            var row=rows.get(i);String code=row.path("code").asText();
            if(!code.equals("CHECK_INHERITED_ROW_KEY")&&!code.equals("CHECK_CTAS_ROW_KEY"))continue;
            item.withArray("suppressedFindings").addObject().put("reason","NATIVE_DERIVED_KEY_REVIEW").set("finding",rows.remove(i));
            if(!hasKeyText(clean)){
                var hit=rows.addObject().put("code","KEY.002").put("basis","FIXED_CREATE_TEXT_CALLBACK")
                        .put("advice","目标声明的文本未匹配主键或唯一键；这不证明新表实际缺键。");
                hit.set("locations",row.path("locations").deepCopy());
            }
            break;
        }
        if(!VIEW.matcher(clean).find()||hasKeyText(clean))return;
        // Reuse the validated CREATE VIEW target's original span, not the ranked fingerprint.
        for(var row:rows)if(row.path("code").asText().equals("TBL.006")){
            var hit=rows.addObject().put("code","KEY.002").put("basis","FIXED_CREATE_TEXT_CALLBACK").put("severity","L4")
                    .put("advice","固定版对 CREATE VIEW 也检查主键或唯一键的文本；不是给视图添加索引的建议。");
            hit.set("locations",row.path("locations").deepCopy());return;
        }
    }
}

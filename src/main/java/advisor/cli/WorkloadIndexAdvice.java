package advisor.cli;
import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;

final class WorkloadIndexAdvice {
    private static final ObjectMapper JSON=new ObjectMapper();
    static void offline(ObjectNode item,String sql,WorkloadSettings settings,boolean fixedNoEnv){
        var stage=item.putObject("indexAdvice").put("basis","OFFLINE_READ_SIDE");
        if(fixedNoEnv)stage.put("compatibilityBasis","FIXED_EMPTY_DEFAULT_DATABASE");
        var rows=stage.putArray("suggestions");
        if(sql==null||sql.codePointCount(0,sql.length())>=10000){
            stage.put("reasonCode",sql==null?"NO_SAMPLE":"POSSIBLY_TRUNCATED");return;
        }
        if(settings.index().maxIndexColumns()==0){stage.put("reasonCode","INDEX_COLUMN_BUDGET_ZERO");return;}
        try{
            var sdk=new MysqlAdvisor();var verb=CCJSqlParserUtil.newParser(sql).getNextToken().image.toUpperCase(Locale.ROOT);
            boolean mutation=Set.of("INSERT","REPLACE","UPDATE","DELETE").contains(verb);
            if(!mutation && !Set.of("SELECT","WITH","(").contains(verb)){stage.put("reasonCode","STATEMENT_TYPE_NOT_APPLICABLE");return;}
            var review=sdk.inspectIndexHintReport(sql,mutation,fixedNoEnv);
            if(!review.unattachedFixedReferences().isEmpty()){
                var extras=stage.putArray("unattachedFixedReferences");
                for(var reference:review.unattachedFixedReferences()){
                    var ref=extras.addObject().put("target",reference.target()).put("column",reference.column())
                            .put("comparisonOnly",true).put("executed",false);
                    ref.putObject("location").put("source","example.query").set("span",JSON.valueToTree(reference.span()));
                    try{ref.put("ddlPreview",reference.preview(settings.ddl().indexPrefix()));}
                    catch(IllegalArgumentException invalidName){ref.put("reasonCode","PREFERRED_NAME_NOT_REPRESENTABLE");}
                }
            }
            var hints=review.hints();
            if(!review.omissions().isEmpty())stage.set("suffixOmissions",JSON.valueToTree(review.omissions()));
            for(var h:hints){
                var row=rows.addObject().put("table",h.table()).put("status",h.status()).put("executed",false)
                    .put("validation",h.validation());
                row.set("sources",JSON.valueToTree(h.sources()));
                try{row.put("ddlPreview",h.previewWithPrefix(settings.ddl().indexPrefix())).put("nameStatus","NAME_NOT_CATALOG_CHECKED");}
                catch(IllegalArgumentException invalidName){
                    row.put("ddlPreview",h.ddlPreview()).put("nameStatus","PREFERRED_NAME_NOT_REPRESENTABLE");
                }
                if(fixedNoEnv){
                    var references=row.putArray("fixedReferenceTargets");
                    for(String name:h.fixedReferenceTargets()){
                        var ref=references.addObject().put("target",name).put("comparisonOnly",true).put("executed",false);
                        try{ref.put("ddlPreview",h.fixedReferencePreview(name,settings.ddl().indexPrefix()));}
                        catch(IllegalArgumentException invalidName){ref.put("reasonCode","PREFERRED_NAME_NOT_REPRESENTABLE");}
                    }
                }
                row.putArray("columns").add(h.column());var locations=row.putArray("locations");
                for(var e:h.evidence())locations.addObject().put("source","example.query").put("metric",e.metric()).set("span",JSON.valueToTree(e.span()));
            }
            stage.put("reasonCode",hints.isEmpty()?"NO_INDEX_HINT":"UNVERIFIED_HINTS");
        }catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException bad){stage.put("reasonCode","UNSUPPORTED_INDEX_READ_SHAPE");}
    }
    /** Generated DDL only; identifiers and prefix lengths come from a previously bound candidate. */
    static void catalog(ObjectNode item,Connection c,String db,AnalysisReport report,String indexPrefix)throws SQLException{
        catalog(item,c,db,report,indexPrefix,null);
    }
    static void catalog(ObjectNode item,Connection c,String db,AnalysisReport report,String indexPrefix,
                        WorkloadIndexSummary.Capture capture)throws SQLException{
        catalog(item,c,db,report.indexCandidates(),indexPrefix,capture);
        var view=report.comparisonOnlyIndexReferences();
        if(view==null || !report.warnings().isEmpty())return;
        var holder=JSON.createObjectNode();
        catalog(holder,c,db,view.keys(),indexPrefix);
        var reference=(ObjectNode)holder.get("catalogIndexAdvice");
        reference.put("comparisonOnly",true).put("basis",view.supplemental()?"FIXED_JOIN_NON_LOOKUP_SIDE":"FIXED_TABLE_GROUPING");
        reference.put("explanation",view.supplemental()
                ?"固定版也列出外连接保留侧的键；这里只补充展示，不把保留侧当作查找侧。"
                :"固定版按表合并不同别名或分支的列；此处为完整对照，实际建议按查询块和别名独立绑定。");
        if(!view.displayBindings().isEmpty()){
            reference.put("basis","FIXED_UNQUALIFIED_UNION_DISPLAY").put("orderGuaranteed",false)
                    .put("explanation","兼容展示按本次字典返回顺序取同名列，顺序不保证稳定。仅供对照，不是物理索引建议。");
            reference.set("displayBindings",JSON.valueToTree(view.displayBindings()));
        }
        for(var table:reference.path("tables"))for(var action:table.path("actions"))
            ((ObjectNode)action).put("comparisonOnly",true);
        ((ObjectNode)item.get("catalogIndexAdvice")).set(view.supplemental()?"additionalFixedReferences":"fixedReferenceView",reference);
    }
    static void catalog(ObjectNode item,Connection c,String db,List<IndexCandidate> candidates,String indexPrefix)throws SQLException{
        catalog(item,c,db,candidates,indexPrefix,null);
    }
    private static void catalog(ObjectNode item,Connection c,String db,List<IndexCandidate> candidates,String indexPrefix,
                                WorkloadIndexSummary.Capture capture)throws SQLException{
        var stage=item.putObject("catalogIndexAdvice").put("basis","CURRENT_PERSISTENT_TABLE");
        var tables=stage.putArray("tables");var byTable=new TreeMap<String,List<IndexCandidate>>();
        for(var k:candidates){
            String target=k.table().contains(".")?k.table():db+"."+k.table();
            byTable.computeIfAbsent(target,t->new ArrayList<>()).add(new IndexCandidate(target,k.columns(),k.reason(),k.validation(),k.prefixLengths(),k.sources()));
        }
        int n=0;boolean partial=false;
        for(var group:byTable.entrySet()){
            var table=tables.addObject().put("table",group.getKey()).put("upstreamDisplayCode",String.format(Locale.ROOT,"IDX.%03d",++n));
            var actions=table.putArray("actions");var sdk=new MysqlAdvisor();
            record Definition(List<String> columns,Map<String,Integer> prefixes){}
            var sources=new LinkedHashMap<Definition,Set<IndexCandidate.Source>>();
            for(var k:group.getValue())sources.computeIfAbsent(new Definition(k.columns(),k.prefixLengths()),d->new LinkedHashSet<>()).addAll(k.sources());
            var seen=new HashSet<Definition>();var list=group.getValue().stream()
                .filter(k->seen.add(new Definition(k.columns(),k.prefixLengths()))).toList();
            List<String> names;
            try{names=sdk.previewAddIndexNames(c,list,indexPrefix);}
            catch(IllegalArgumentException bad){partial=true;names=List.of();}
            catch(SQLException denied){
                TraditionalPlan.Capture.rethrowSessionFailure(denied);
                // Only a known per-object permission error is local to this table.
                if(denied.getErrorCode()!=1142 && denied.getErrorCode()!=1143)throw denied;
                partial=true;names=List.of();table.put("reasonCode","CATALOG_ACCESS_DENIED");
            }
            var combined=new StringBuilder();
            for(int i=0;i<list.size();i++){
                var k=list.get(i);var action=actions.addObject().put("type","ADD_INDEX").put("executed",false);
                action.set("columns",JSON.valueToTree(k.columns()));action.set("prefixLengths",JSON.valueToTree(k.prefixLengths()));
                action.set("sources",JSON.valueToTree(sources.get(new Definition(k.columns(),k.prefixLengths()))));
                if(names.isEmpty()){action.put("reasonCode","CATALOG_OR_NAME_NOT_CONFIRMED");continue;}
                String name=names.get(i),ddl=k.previewAddIndex(name);
                if(capture!=null)capture.action(k,n-1,i);
                action.put("ddlPreview",ddl).put("reasonCode","CATALOG_CHECKED");
                if(i==0)combined.append(ddl);else combined.append(", ").append(k.previewAddClause(name));
            }
            if(!combined.isEmpty())table.put("combinedDdlPreview",combined.toString());
        }
        stage.put("reasonCode",partial?"PARTIAL":candidates.isEmpty()?"NO_CATALOG_CANDIDATE":"CATALOG_CHECKED");
    }
}

package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.Arrays;

/** One explicit inventory page per batch, outside the latency ranking and coverage denominator. */
record WorkloadSchemaIndexes(int limit,String after,String reviewedDrop){
    WorkloadSchemaIndexes{
        if(limit<1||limit>32||after!=null&&(after.isEmpty()||after.length()>64||after.chars().anyMatch(ch->ch==0||Character.isSurrogate((char)ch))))
            throw new IllegalArgumentException("无效的索引审核页大小或游标");
        if(reviewedDrop!=null){
            String[] p=reviewedDrop.split(":",-1);
            if(p.length!=3||!Arrays.stream(p).allMatch(s->s.matches("[A-Za-z_][A-Za-z_0-9]{0,63}"))
                    ||p[1].equalsIgnoreCase("PRIMARY")||p[1].equalsIgnoreCase(p[2]))
                throw new IllegalArgumentException("依赖复核仅接受 表名:旧索引:已存在的保留索引");
        }
    }
    private ObjectNode pageScope(String schema){
        return WorkloadOnline.JSON.createObjectNode().put("schema",schema).put("executedDdl",false)
                .put("scope","VISIBLE_BASE_TABLES_PAGE").put("pageSize",limit).put("after",after);
    }
    int run(ObjectNode result,WorkloadTarget target,VerificationConnectionFactory factory,long end){
        ObjectNode initial=result.putObject("schemaIndexReview").put("executedDdl",false);
        boolean admitted=false;
        for(var i:result.withArray("items")){
            String code=i.at("/verification/reasonCode").asText();
            if(code.equals("ANALYZE_ONLY")||code.equals("METADATA_ONLY")){admitted=true;break;}
        }
        if(!admitted){initial.put("reasonCode","NO_ADMITTED_TARGET");return 0;}
        try{
            String schema=target.url().substring(target.url().lastIndexOf('/')+1);
            initial.setAll(pageScope(schema));
            var node=WorkloadDeadline.run(end,factory,c->{
                WorkloadOnline.target(c,target);
                var page=new MysqlAdvisor().reviewSchemaIndexes(c,schema,after,limit);
                var report=describe(page,c);
                attachProposals(report,page,result);
                return report;
            });
            result.set("schemaIndexReview",node);
            return node.path("hasReadErrors").asBoolean()?1:0;
        }catch(Exception ex){
            if(ex instanceof InterruptedException)Thread.currentThread().interrupt();
            initial.put("reasonCode",ex instanceof WorkloadOnline.TargetRejected r?r.code:
                    ex instanceof SQLTimeoutException?"TIMEOUT":"SCHEMA_INDEX_READ_FAILED");
            if("SCHEMA_INDEX_READ_FAILED".equals(initial.path("reasonCode").asText()))initial.put("upstreamCode","ERR.003");
            return 1;
        }
    }
    // Join only plans emitted by the catalog-checked ADD generator. Never join raw digest fields.
    static void attachProposals(ObjectNode report,SchemaIndexPage page,ObjectNode workload){
        var lookup=new java.util.HashMap<String,ExistingIndexReport>();
        page.tables().forEach(t->lookup.put(t.table(),t));
        var plans=report.putArray("proposedReplacements");int i=-1;
        for(var item:workload.withArray("items")){
            i++;int j=-1;
            for(var target:item.path("catalogIndexAdvice").path("tables")){
                j++;var table=lookup.get(target.path("table").asText());if(table==null)continue;
                int k=-1;
                for(var add:target.path("actions")){
                    k++;
                    if(!"ADD_INDEX".equals(add.path("type").asText())||!"CATALOG_CHECKED".equals(add.path("reasonCode").asText())
                            ||!add.hasNonNull("ddlPreview"))continue;
                    var columns=new java.util.ArrayList<String>();add.path("columns").forEach(n->columns.add(n.asText()));
                    var prefix=new java.util.HashMap<String,Integer>();add.path("prefixLengths").fields().forEachRemaining(e->prefix.put(e.getKey(),e.getValue().intValue()));
                    for(String old:table.coveredByProposed(new IndexCandidate(table.table(),columns,"","",prefix))){
                        var plan=plans.addObject().put("table",table.table()).put("oldIndex",old)
                                .put("reasonCode","REPLACEMENT_NOT_INSTALLED").put("executed",false)
                                .put("addEvidencePath","$.items["+i+"].catalogIndexAdvice.tables["+j+"].actions["+k+"]");
                        plan.putArray("steps").add("REVIEW_ADD_PREVIEW").add("CONFIRM_INSTALLED_DEFINITION")
                                .add("RECHECK_DEPENDENCIES_AND_WORKLOAD").add("REQUEST_SEPARATE_DROP_PREVIEW");
                    }
                }
            }
        }
    }
    ObjectNode describe(SchemaIndexPage page,Connection c){
        var json=WorkloadOnline.JSON;
        var stage=pageScope(page.schema()).put("nextAfter",page.nextAfter());
        var tables=stage.putArray("tables");boolean partial=!page.warnings().isEmpty(),error=false;
        String[] requested=reviewedDrop==null?null:reviewedDrop.split(":");
        var drop=requested==null?null:stage.putObject("dropPreview").put("executed",false).put("reasonCode","TABLE_NOT_IN_PAGE");
        int display=0,complete=0,incomplete=0,unconfirmed=0,failed=0;
        for(var table:page.tables()){
            switch(table.status()){
                case COMPLETE -> complete++;
                case PARTIAL -> incomplete++;
                case PERSISTENT_TABLE_UNCONFIRMED -> unconfirmed++;
                case INDEX_READ_FAILED -> failed++;
            }
            var row=tables.addObject().put("table",table.table()).put("reasonCode",table.status().name());
            row.set("overlaps",json.valueToTree(table.overlaps()));row.set("constraintOverlaps",json.valueToTree(table.constraintOverlaps()));
            if(!table.overlaps().isEmpty()||!table.constraintOverlaps().isEmpty())
                row.put("upstreamDisplayCode",String.format(java.util.Locale.ROOT,"IDX.%03d",++display)).put("upstreamLevel","L2");
            row.put("warningCount",table.warnings().size());
            if(table.status()==ExistingIndexReport.Status.INDEX_READ_FAILED){error=true;row.put("upstreamCode","ERR.003");}
            partial|=table.status()!=ExistingIndexReport.Status.COMPLETE;
            if(requested!=null&&table.table().equals(page.schema()+"."+requested[0])){
                drop.put("table",table.table()).put("oldIndex",requested[1]).put("retainedIndex",requested[2]);
                if(table.status()!=ExistingIndexReport.Status.COMPLETE){drop.put("reasonCode","INCOMPLETE_METADATA");continue;}
                if(table.overlaps().stream().noneMatch(o->o.kind()==ExistingIndexReport.Kind.LEFT_PREFIX&&o.shorter().equals(requested[1])&&o.other().equals(requested[2]))){
                    drop.put("reasonCode","NO_INSTALLED_STRICT_COVER");continue;
                }
                try{drop.put("ddlPreview",new MysqlAdvisor().previewDropCoveredIndex(c,table.table(),requested[1],requested[2],true))
                        .put("reasonCode","REVIEWED_INSTALLED_COVER");}
                catch(IllegalArgumentException changed){partial=true;error=true;drop.put("reasonCode","COVER_NOT_RECONFIRMED");}
            }
        }
        return stage.put("reasonCode",tables.isEmpty()?"NO_VISIBLE_TABLES":partial?"PARTIAL":"PAGE_INSPECTED")
                .put("inspectedTableCount",tables.size()).put("completeTableCount",complete).put("partialTableCount",incomplete)
                .put("unconfirmedTableCount",unconfirmed).put("failedTableCount",failed).put("hasReadErrors",error);
    }
}

package advisor.core;

import java.sql.*;
import java.util.List;
import java.util.Optional;
import advisor.core.StatementRewriteSequence.Step;
import static advisor.core.StatementRewriteSequence.Rule.*;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.statement.upsert.*;

final class InsertColumns {
    private record Target(String verb,Table table,Select source,int namedColumns){}
    private static Target target(Statement statement){
        return switch(statement){
            case Insert i -> new Target("INSERT",i.getTable(),i.getSelect(),SelectGuard.list(i.getColumns()).size());
            case Upsert u when u.getUpsertType()==UpsertType.REPLACE ->
                new Target("REPLACE",u.getTable(),u.getSelect(),SelectGuard.list(u.getColumns()).size());
            default -> throw unsupported();
        };
    }
    static OfflineSqlCandidate expand(Connection borrowed,String sql) throws SQLException {
        return build(borrowed,sql,null,false);
    }
    static OfflineSqlCandidate resolveSource(Connection borrowed,String sql) throws SQLException {
        return build(borrowed,sql,null,true);
    }
    static Select readSource(Statement write){return target(write).source();}
    static OfflineSqlCandidate expandSourceStars(Connection borrowed,String sql)throws SQLException{
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw unsupported();
        Statement stmt=OfflineInput.single(sql);
        var t=target(stmt);
        int start=sourceStart(sql,stmt,t);
        return StarExpansion.expandBody(borrowed,sql,start,t.source(),t.namedColumns());
    }
    private static int sourceStart(String sql,Statement stmt,Target t){
        if(t.source()==null || t.source() instanceof Values)throw unsupported();
        var name=t.table().getFullyQualifiedName();
        if(!name.matches("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)?"))throw unsupported();
        var tok=t.table().getASTNode().jjtGetLastToken().next;
        String head=t.verb()+" INTO "+name;
        if(t.namedColumns()>0){
            var columns=stmt instanceof Insert i?i.getColumns():((Upsert)stmt).getColumns();
            var seen=new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            var rendered=new java.util.StringJoiner(",","(",")");
            if(!is(tok,"("))throw unsupported();
            tok=tok.next;
            for(int n=0;n<columns.size();n++){
                var col=columns.get(n);
                String id=SelectGuard.id(col.getColumnName());
                if(col.getTable()!=null || !seen.add(id) || !is(tok,id))throw unsupported();
                rendered.add(id);tok=tok.next;
                if(n+1<columns.size()){
                    if(!is(tok,","))throw unsupported();
                    tok=tok.next;
                }
            }
            if(!is(tok,")"))throw unsupported();
            tok=tok.next;head+=rendered;
        }
        if(!is(tok,"SELECT") && !is(tok,"("))throw unsupported();
        int start=tok.absoluteBegin-1;
        if(!SelectGuard.tokens(sql.substring(0,start)).equals(SelectGuard.tokens(head)))throw unsupported();
        return start;
    }
    // One parsed INSERT/REPLACE and one request-local metadata cache. A source
    // edit is strictly after the target; its original target span stays valid.
    static MysqlAdvisor.PreparedLocalSteps prepareLocalProjection(String sql,boolean includeTarget){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw unsupported();
        var stmt=OfflineInput.single(sql);
        var target=target(stmt);
        var table=target.table();
        if(!MetadataReader.validName(table.getName()) || !table.getName().equals(table.getFullyQualifiedName()))throw unsupported();
        String noStar="当前投影没有需要展开的星号。";
        if(target.source() instanceof Values){
            if(!includeTarget)throw unsupported();
            var single=prepareTarget(sql,target,null,true,true);
            return c->List.of(new Step(STAR_TO_COLUMNS,sql,Optional.empty(),noStar),
                    new Step(INSERT_COLUMNS,sql,Optional.of(single.build(c)),""));
        }
        int start=sourceStart(sql,stmt,target);
        var location=OfflineInput.fragment(sql,table);
        var source=StarExpansion.prepareLocalBody(sql,start,target.source());
        return c->{
            var metadata=new StarExpansion.Metadata(c);
            metadata.confirm(table);
            var projection=source.resolve(metadata);
            int width=projection.width();
            if(target.namedColumns()>0){
                if(width!=target.namedColumns())throw new IllegalArgumentException("展开后的来源列数与显式目标列数不一致。");
            }else if(metadata.columns(table).size()!=width)
                throw new IllegalArgumentException("来源列数与当前会话可见的目标列数不一致。");
            var expanded=projection.expanded();
            var first=new Step(STAR_TO_COLUMNS,sql,expanded,expanded.isPresent()?"":noStar);
            if(!includeTarget)return List.of(first);
            var input=expanded.map(OfflineSqlCandidate::candidateSql).orElse(sql);
            var second=target.namedColumns()>0?
                    new Step(INSERT_COLUMNS,input,Optional.empty(),"已显式指定目标列清单。"):
                    new Step(INSERT_COLUMNS,input,Optional.of(nameTarget(input,target,location,null,width,metadata)),"");
            return List.of(first,second);
        };
    }
    static OfflineSqlCandidate previewPrefix(Connection borrowed,String sql,List<String> intended) throws SQLException {
        if(intended==null || intended.isEmpty())throw new IllegalArgumentException("须明确提供按来源位置排列的目标列。");
        var unique=new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var names=intended.stream().map(VisibleColumns::quote).toList();
        unique.addAll(names);
        if(unique.size()!=names.size())throw new IllegalArgumentException("目标列重复。");
        return build(borrowed,sql,names,false);
    }
    private static OfflineSqlCandidate build(Connection borrowed,String sql,List<String> prefix,boolean resolveSource) throws SQLException {
        return prepare(sql,prefix,resolveSource,false).build(borrowed);
    }
    static MysqlAdvisor.PreparedLocalRewrite prepareLocal(String sql){return prepare(sql,null,true,true);}
    private static MysqlAdvisor.PreparedLocalRewrite prepare(String sql,List<String> prefix,boolean resolveSource,boolean localOnly){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw unsupported();
        return prepareTarget(sql,target(OfflineInput.single(sql)),prefix,resolveSource,localOnly);
    }
    private static MysqlAdvisor.PreparedLocalRewrite prepareTarget(String sql,Target target,List<String> prefix,boolean resolveSource,boolean localOnly){
        if(target.namedColumns()!=0)throw unsupported();
        var table=target.table();
        if(localOnly && (!MetadataReader.validName(table.getName()) || !table.getName().equals(table.getFullyQualifiedName())))throw unsupported();
        var location=OfflineInput.fragment(sql,table);
        if(!location.value().equals(table.getFullyQualifiedName()) ||
                !table.getFullyQualifiedName().matches("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)?"))throw unsupported();
        if(!sql.substring(0,location.span().start()).matches("(?i)\\s*"+target.verb()+"\\s+INTO\\s+"))throw unsupported();
        var token=table.getASTNode().jjtGetLastToken().next;
        StarExpansion.PreparedWidth sourceWidth;
        if(target.source() instanceof Values && is(token,"VALUES")){
            int known=literalRowWidth(token.next,false);sourceWidth=m->known;
        }else if(target.source()!=null && (is(token,"SELECT") || is(token,"("))){
            String suffix=sql.substring(token.absoluteBegin-1);
            if(localOnly)sourceWidth=StarExpansion.prepareLocalWidth(sql,suffix,target.source());
            else if(resolveSource)sourceWidth=m->StarExpansion.sourceWidth(sql,suffix,target.source(),m);
            else{
                int known=SelectGuard.dmlSourceWidth(suffix,target.source(),true);
                if(known<1)throw unsupported();
                sourceWidth=m->known;
            }
        }else throw unsupported();
        return borrowed->{
            var metadata=new StarExpansion.Metadata(borrowed);
            if(localOnly)metadata.confirm(table);
            int width=sourceWidth.resolve(metadata);
            return nameTarget(sql,target,location,prefix,width,metadata);
        };
    }
    private static OfflineSqlCandidate nameTarget(String sql,Target target,Evidence location,List<String> prefix,
                                                   int width,StarExpansion.Metadata metadata)throws SQLException{
        if(width<1)throw unsupported();
        if(prefix!=null && width!=prefix.size())throw new IllegalArgumentException("来源列数与明确指定的目标列数不一致。");
        var visible=metadata.columns(target.table());
        var columns=visible;
        if(prefix==null){
            if(visible.size()!=width)throw new IllegalArgumentException("来源列数与当前会话可见的目标列数不一致。");
        }else{
            if(width>=visible.size())throw new IllegalArgumentException("只预览来源列数少于可见目标列数的语句。");
            columns=visible.subList(0,width);
            for(int i=0;i<width;i++)if(!columns.get(i).equalsIgnoreCase(prefix.get(i)))
                throw new IllegalArgumentException("调用方指定的目标列与当前会话的可见列前缀不符。");
        }
        int at=location.span().end();
        String candidate=sql.substring(0,at)+" ("+String.join(", ",columns)+")"+sql.substring(at);
        var after=target(OfflineInput.single(candidate));
        if(!after.verb().equals(target.verb()) || after.namedColumns()!=width)throw unsupported();
        if(prefix!=null)return new OfflineSqlCandidate("insertcolumns_prefix_repair",candidate,"WRITE_REPAIR_PREVIEW_ONLY",List.of(location),
                List.of("原语句列数不匹配；此候选改变写入行为，不是等价优化，不执行。",
                        "省略可见列："+String.join(", ",visible.subList(width,visible.size()))+"。须核对默认值、生成列、约束及触发器；REPLACE 还可能替换冲突的旧行。"));
        return new OfflineSqlCandidate("insertcolumns",candidate,"PENDING_VALIDATION",List.of(location),
                List.of("按当前会话的持久基础表可见列顺序展开；表定义变化后需重新生成。不执行来源查询、写语句或候选。"));
    }
    // Validate the entire VALUES suffix before borrowing metadata. This also distinguishes
    // a placeholder from a question mark inside a string and rejects unhandled clauses.
    static int literalRowWidth(Token t,boolean allowParameter){
        int width=-1;
        do{
            if(!is(t,"("))throw unsupported();
            int n=0;
            do{
                t=t.next;
                if(is(t,"-") || is(t,"+")){
                    t=t.next;if(t==null || !number(t.image))throw unsupported();
                }else if(t==null || !(number(t.image) || allowParameter && is(t,"?") || is(t,"NULL") || is(t,"DEFAULT") ||
                        t.image.startsWith("'") && t.image.endsWith("'")))throw unsupported();
                n++;t=t.next;
            }while(is(t,","));
            if(!is(t,")") || width!=-1 && n!=width)throw unsupported();
            width=n;t=t.next;
            if(!is(t,","))break;
            t=t.next;
        }while(true);
        if(is(t,";"))t=t.next;
        if(t!=null && t.kind!=0)throw unsupported();
        return width;
    }
    private static boolean number(String s){return s.matches("[0-9]+(\\.[0-9]+)?");}
    private static boolean is(Token t,String value){return t!=null && value.equalsIgnoreCase(t.image);}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持无目标列清单的 INSERT/REPLACE INTO：字面量 VALUES 行或显式投影的受支持 SELECT。");}
}

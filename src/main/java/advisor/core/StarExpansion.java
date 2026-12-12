package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.statement.select.*;

/** Bind projection wildcards before reading any metadata. Never execute the supplied query. */
final class StarExpansion {
    @FunctionalInterface interface Prepared extends MysqlAdvisor.PreparedLocalRewrite {
        OfflineSqlCandidate apply(Metadata metadata)throws SQLException;
        default OfflineSqlCandidate build(Connection c)throws SQLException{return apply(new Metadata(c));}
    }
    private record Projection(Evidence fragment,List<Table> sources,boolean mergedBare) {}
    private record Block(PlainSelect ast,List<Table> tables,List<Projection> stars) {}
    private record Replacement(Evidence fragment,List<String> columns) {}
    private record Layout(int width,List<Replacement> changes) {}
    // Request-local. SQL spelling is intentionally case-sensitive; do not conflate schemas.
    static final class Metadata {
        final Connection borrowed;
        private final Map<String,String> definitions=new HashMap<>();
        private final Map<String,List<String>> columns=new HashMap<>();
        Metadata(Connection borrowed){this.borrowed=borrowed;}
        String definition(Table t){
            return definitions.computeIfAbsent(t.getFullyQualifiedName(),name->
                    MetadataReader.persistentDefinition(borrowed,name.split("\\."))
                        .orElseThrow(()->new IllegalArgumentException("无法确认当前会话的持久基础表。")));
        }
        String confirm(Table t){
            definition(t);
            return VisibleColumns.quotedName(t.getFullyQualifiedName().split("\\."));
        }
        List<String> columns(Table table)throws SQLException{
            String name=table.getFullyQualifiedName();
            var names=columns.get(name);
            if(names==null){
                names=VisibleColumns.readResolved(borrowed,confirm(table));
                columns.put(name,names);
            }
            return names;
        }
    }
    static OfflineSqlCandidate expand(Connection borrowed,String sql) throws SQLException {
        return expandWith(new Metadata(borrowed),sql);
    }
    static OfflineSqlCandidate expandWith(Metadata metadata,String sql)throws SQLException{
        Connection borrowed=metadata.borrowed;
        var prepared=prepareSelect(sql,false,borrowed!=null);
        if(borrowed==null)throw new IllegalArgumentException("展开星号需要当前会话的可见列元数据。");
        return prepared.apply(metadata);
    }
    static MysqlAdvisor.PreparedLocalRewrite prepareLocal(String sql){return prepareSelect(sql,true,true);}
    private static Prepared prepareSelect(String sql,boolean localOnly,boolean requireBound){
        if(!(OfflineInput.single(sql) instanceof Select source))throw unsupported();
        return prepareProjection(sql,source,localOnly,requireBound).orElseThrow(()->new IllegalArgumentException("当前投影没有需要展开的星号。"));
    }
    static Optional<Prepared> prepareProjection(String sql,Select source,boolean localOnly,boolean requireBound){
        var blocks=prepare(sql,sql,source,requireBound);
        var tables=localOnly?localTables(blocks):List.<Table>of();
        if(blocks.stream().allMatch(b->b.stars().isEmpty()))return Optional.empty();
        return Optional.of(metadata->{
            confirmLocal(tables,metadata);
            return build(sql,0,0,blocks,metadata);
        });
    }
    @FunctionalInterface interface PreparedWidth{int resolve(Metadata metadata)throws SQLException;}
    static PreparedWidth prepareLocalWidth(String sql,String suffix,Select source){
        var blocks=prepare(sql,suffix,source,true);
        var tables=localTables(blocks);
        return m->{confirmLocal(tables,m);return resolve(blocks,m).width();};
    }
    record WriteSource(int width,Optional<OfflineSqlCandidate> expanded){}
    @FunctionalInterface interface PreparedWriteSource{WriteSource resolve(Metadata metadata)throws SQLException;}
    static PreparedWriteSource prepareLocalBody(String sql,int start,Select source){
        var blocks=prepare(sql,sql.substring(start),source,true);
        var tables=localTables(blocks);
        return metadata->{
            confirmLocal(tables,metadata);
            var layout=resolve(blocks,metadata);
            return new WriteSource(layout.width(),layout.changes().isEmpty()?Optional.empty():
                    Optional.of(render(sql,start,blocks,layout)));
        };
    }
    private static void confirmLocal(List<Table> tables,Metadata m){
        for(var t:tables)m.confirm(t);
    }
    static void requireLocal(Table t){
        if(!MetadataReader.validName(t.getName()) || !SelectGuard.id(t.getName()).equals(t.getFullyQualifiedName()))throw unsupported();
    }
    private static List<Table> localTables(List<Block> blocks){
        var tables=new LinkedHashMap<String,Table>();
        for(var block:blocks)for(var t:block.tables()){
            requireLocal(t);
            tables.putIfAbsent(t.getName(),t);
        }
        return List.copyOf(tables.values());
    }
    // The branch nodes came from the full statement. Keep all evidence and edits in
    // those coordinates, even when a write prefix contains another occurrence of a name.
    static OfflineSqlCandidate expandBody(Connection borrowed,String sql,int start,Select source,int targetColumns) throws SQLException {
        var blocks=prepare(sql,sql.substring(start),source,true);
        if(blocks.stream().allMatch(b->b.stars().isEmpty()))throw unsupported();
        return build(sql,start,targetColumns,blocks,new Metadata(borrowed));
    }
    private static OfflineSqlCandidate build(String sql,int start,int targetColumns,List<Block> blocks,Metadata metadata)throws SQLException{
        Layout layout=resolve(blocks,metadata);
        if(targetColumns>0 && layout.width()!=targetColumns)
            throw new IllegalArgumentException("展开后的来源列数与显式目标列数不一致。");
        return render(sql,start,blocks,layout);
    }
    private static OfflineSqlCandidate render(String sql,int start,List<Block> blocks,Layout layout){
        var candidate=new StringBuilder();int copied=0;
        for(var change:layout.changes()){
            var span=change.fragment().span();
            candidate.append(sql,copied,span.start()).append(String.join(", ",change.columns()));
            copied=span.end();
        }
        String result=candidate.append(sql,copied,sql.length()).toString();
        var parsed=OfflineInput.single(result);
        Select check=start>0?InsertColumns.readSource(parsed):parsed instanceof Select sel?sel:null;
        if(countLeaves(check,layout.width())!=blocks.size())throw unsupported();
        return new OfflineSqlCandidate("star2columns",result,"PENDING_VALIDATION",layout.changes().stream().map(Replacement::fragment).toList(),
                List.of("仅代表当前会话和当前表结构下的可见列及其顺序；结构或权限变化后须重新生成。"));
    }
    private static int countLeaves(Select node,int width){
        if(node instanceof ParenthesedSelect p)return countLeaves(p.getSelect(),width);
        if(node instanceof SetOperationList set)return set.getSelects().stream().mapToInt(s->countLeaves(s,width)).sum();
        if(node instanceof PlainSelect p && p.getSelectItems().size()==width &&
                p.getSelectItems().stream().noneMatch(i->i.getExpression() instanceof AllColumns))return 1;
        throw unsupported();
    }
    static int sourceWidth(String sql,String suffix,Select source,Metadata metadata)throws SQLException{
        return resolve(prepare(sql,suffix,source,true),metadata).width();
    }
    private static List<Block> prepare(String sql,String suffix,Select source,boolean requireBound){
        var blocks=new ArrayList<Block>();
        int end=sql.length()-suffix.length(),known=-1;
        for(var p:SelectGuard.starBranches(suffix,source,requireBound)){
            if(ColumnResolver.resolve(new ParsedQuery(sql,p),Map.of()).blockCount()!=1)throw unsupported();
            var tables=new ArrayList<Table>();
            if(p.getFromItem()!=null)tables.add(base(p.getFromItem()));
            boolean merged=false;
            for(var join:SelectGuard.list(p.getJoins())){
                tables.add(base(join.getRightItem()));
                merged|=join.isNatural() || !SelectGuard.list(join.getUsingColumns()).isEmpty();
            }
            checkNames(tables);
            var projections=new ArrayList<Projection>();
            for(var item:p.getSelectItems()){
                if(item.getExpression() instanceof Function f && f.getParameters()!=null &&
                        f.getParameters().getFirst() instanceof Column c){
                    if(c.getTable()==null){if(tables.size()!=1)throw unsupported();}
                    else bind(c.getTable(),tables);
                }
                if(!(item.getExpression() instanceof AllColumns star))continue;
                if(tables.isEmpty() || item.getAlias()!=null)throw unsupported();
                boolean bare=!(star instanceof AllTableColumns);
                if(bare && item!=p.getSelectItems().getFirst())throw unsupported();
                var sources=star instanceof AllTableColumns scoped?List.of(bind(scoped.getTable(),tables)):tables;
                var fragment=OfflineInput.fragment(sql,item);
                if(fragment.span().start()<end ||
                        !SelectGuard.tokens((String)fragment.value()).equals(SelectGuard.tokens(star.toString())))throw unsupported();
                end=fragment.span().end();
                projections.add(new Projection(fragment,sources,merged && bare));
            }
            if(projections.isEmpty()){
                int width=p.getSelectItems().size();
                if(known!=-1 && known!=width)throw widthMismatch();
                known=width;
            }
            if(merged)for(var join:p.getJoins())MergedStarProjection.validate(join);
            blocks.add(new Block(p,tables,projections));
        }
        return blocks;
    }
    private static Layout resolve(List<Block> blocks,Metadata metadata)throws SQLException{
        var changes=new ArrayList<Replacement>();int width=-1;
        for(var block:blocks){
            int count=block.ast().getSelectItems().size()-block.stars().size();
            for(var projection:block.stars()){
                var cols=new ArrayList<String>();
                if(projection.mergedBare()){
                    cols.addAll(MergedStarProjection.read(metadata,block.tables(),block.ast().getJoins()));
                }else for(var t:projection.sources()){
                    String qualifier=qualifier(t);
                    for(String name:metadata.columns(t))cols.add(qualifier+"."+name);
                }
                count+=cols.size();changes.add(new Replacement(projection.fragment(),cols));
            }
            if(width!=-1 && width!=count)throw widthMismatch();
            width=count;
        }
        return new Layout(width,changes);
    }
    private static IllegalArgumentException widthMismatch(){return new IllegalArgumentException("UNION 各分支的投影列数不一致。");}
    static String qualifier(Table t){return t.getAlias()==null?VisibleColumns.quotedName(t.getFullyQualifiedName().split("\\.")):VisibleColumns.quote(QueryScope.visibleName(t));}
    private static Table base(FromItem from){if(from instanceof Table t)return t;throw unsupported();}
    static void checkNames(List<Table> tables){
        // Do not guess lower_case_table_names. Distinct explicitly named schemas
        // can disambiguate unaliased homonyms; a bare name cannot.
        var seen=new TreeMap<String,Set<String>>(String.CASE_INSENSITIVE_ORDER);
        for(var t:tables){
            var schemas=seen.computeIfAbsent(QueryScope.visibleName(t),k->new TreeSet<>(String.CASE_INSENSITIVE_ORDER));
            String schema=t.getAlias()==null && t.getSchemaName()!=null?t.getSchemaName():"";
            if(schemas.contains("") || schema.isEmpty() && !schemas.isEmpty() || !schemas.add(schema))throw unsupported();
        }
    }
    static Table bind(Table qualifier,List<Table> tables){
        Table found=null;
        for(var t:tables){
            if(!QueryScope.visibleName(t).equalsIgnoreCase(qualifier.getName()))continue;
            String schema=qualifier.getSchemaName();
            if(schema!=null && (t.getAlias()!=null || !schema.equalsIgnoreCase(t.getSchemaName())))continue;
            if(found!=null)throw unsupported();
            found=t;
        }
        // If the binding depends on server-specific case folding, do not guess.
        if(found==null || !QueryScope.visibleName(found).equals(qualifier.getName()) ||
                qualifier.getSchemaName()!=null && !qualifier.getSchemaName().equals(found.getSchemaName()))throw unsupported();
        return found;
    }
    private static IllegalArgumentException unsupported(){
        return new IllegalArgumentException("无法在当前 SELECT 分支的基础表上唯一展开投影星号；不猜测未限定的公共列或跨块归属。");
    }
}

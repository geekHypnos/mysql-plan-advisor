package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.mysql.ExistingIndexReviewTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class StarExpansionTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final List<String> calls=new ArrayList<>();
    boolean temporary;
    Map<String,String[]> projections=Map.of();
    String shadowed,denyQuery;
    String[] origins={};
    ResultSetMetaData driverMetadata;
    Map<String,String> definitions=Map.of();
    String ddl="CREATE TABLE t (...)";
    int closed;
    Map<String,Integer> columnNullability=Map.of();
    int nullability=ResultSetMetaData.columnNullableUnknown;
    Connection connection(String... columns){
        return proxy(Connection.class,(c,m,a)->{
            assertEquals("createStatement",m.getName());
            return proxy(Statement.class,(s,sm,sa)->{
                if(sm.getName().equals("close")){closed++;return null;}
                assertEquals("executeQuery",sm.getName());
                String query=(String)sa[0];calls.add(query);
                if(query.equals(denyQuery))throw new SQLException("sensitive fixture driver text");
                String[] resultColumns=projections.getOrDefault(query,columns);
                return proxy(ResultSet.class,(r,rm,ra)->switch(rm.getName()){
                    case "close" -> {closed++;yield null;}
                    case "next" -> true;
                    case "getString" -> temporary || query.equals(shadowed)?"CREATE TEMPORARY TABLE t (...)":definitions.getOrDefault(query,ddl);
                    case "getMetaData" -> driverMetadata!=null?driverMetadata:proxy(ResultSetMetaData.class,(md,mm,ma)->switch(mm.getName()){
                        case "isNullable" -> columnNullability.getOrDefault(resultColumns[(Integer)ma[0]-1],nullability);
                        case "getColumnCount" -> resultColumns.length;
                        case "getTableName" -> origins[(Integer)ma[0]-1];
                        case "getColumnLabel" -> resultColumns[(Integer)ma[0]-1];
                        default -> throw new AssertionError(mm);
                    });
                    default -> throw new AssertionError(rm);
                });
            });
        });
    }
    @Test void preparedLocalWildcardConfirmsNonProjectedSourcesToo()throws Exception{
        String sql="SELECT DISTINCT x.* FROM t x JOIN u y ON x.id=y.id";
        var prepared=sdk.prepareLocalRewriteMetadata(sql,StatementRewriteSequence.Rule.STAR_TO_COLUMNS).orElseThrow();
        shadowed="SHOW CREATE TABLE `u`";
        assertThrows(IllegalArgumentException.class,()->prepared.build(connection("first","id")));
        assertEquals(List.of("SHOW CREATE TABLE `t`",shadowed),calls);
        calls.clear();shadowed=null;
        assertEquals(sql.replace("x.*","`x`.`first`, `x`.`id`"),prepared.build(connection("first","id")).candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SHOW CREATE TABLE `u`","SELECT * FROM `t` LIMIT 0"),calls);
    }
    @Test void usesServerProjectionOrderAndOnlyTouchesStar() throws SQLException {
        String sql="SELECT *, '*' FROM db.t AS x WHERE x.id=1;";
        var result=sdk.expandSelectStar(connection("z","select","id"),sql);
        assertEquals("SELECT `x`.`z`, `x`.`select`, `x`.`id`, '*' FROM db.t AS x WHERE x.id=1;",result.candidateSql());
        assertEquals(sql.indexOf('*'),result.evidence().getFirst().span().start());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SELECT * FROM `db`.`t` LIMIT 0"),calls);
        assertEquals(4,closed);
    }
    @ParameterizedTest @ValueSource(strings={"select count(*) from t","select * from t where id=?","select * from (select * from t) q","select * from t; delete from t","select * as x from t"})
    void rejectsBeforeJdbc(String sql){assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection(),sql));assertTrue(calls.isEmpty());}
    @Test void qualifiedJoinStarsBindByAliasAndReuseOneMetadataReadPerTable() throws Exception {
        String sql="SELECT r.*, 'l.*', l . *, r.* FROM db.t AS l LEFT JOIN db.t r USING(id)";
        var result=sdk.expandSelectStar(connection("id","v"),sql);
        assertEquals("SELECT `r`.`id`, `r`.`v`, 'l.*', `l`.`id`, `l`.`v`, `r`.`id`, `r`.`v` FROM db.t AS l LEFT JOIN db.t r USING(id)",result.candidateSql());
        assertEquals(List.of("r.*","l . *","r.*"),result.evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SELECT * FROM `db`.`t` LIMIT 0"),calls);
    }
    @Test void unaliasedSchemaQualifierBindsToThatExactTable() throws Exception {
        var r=sdk.expandSelectStar(connection("c"),"SELECT 'before', reporting.t.* FROM reporting.t");
        assertEquals("SELECT 'before', `reporting`.`t`.`c` FROM reporting.t",r.candidateSql());
    }
    @Test void bareStarOnJoinPreservesBothCopiesOfSharedLabels() throws Exception {
        var r=sdk.expandSelectStar(connection("id","z"),"SELECT *, r.* FROM lhs l JOIN rhs r ON l.id=r.id");
        assertEquals("SELECT `l`.`id`, `l`.`z`, `r`.`id`, `r`.`z`, `r`.`id`, `r`.`z` FROM lhs l JOIN rhs r ON l.id=r.id",r.candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `lhs`","SELECT * FROM `lhs` LIMIT 0","SHOW CREATE TABLE `rhs`","SELECT * FROM `rhs` LIMIT 0"),calls);
    }
    @Test void sameTableNameInDifferentSchemasDoesNotMixColumnLists() throws Exception {
        String star="SELECT db2.t.*, db1.t.* FROM db1.t JOIN db2.t USING(id)";
        projections=Map.of("SELECT * FROM `db1`.`t` LIMIT 0",new String[]{"other","id"},
                "SELECT * FROM `db2`.`t` LIMIT 0",new String[]{"id","v"});
        var r=sdk.expandSelectStar(connection(),star);
        assertEquals("SELECT `db2`.`t`.`id`, `db2`.`t`.`v`, `db1`.`t`.`other`, `db1`.`t`.`id` FROM db1.t JOIN db2.t USING(id)",r.candidateSql());
    }
    @Test void laterTemporaryTableStopsWithoutOfferingPartialProjection(){
        shadowed="SHOW CREATE TABLE `rhs`";
        assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection("id"),"SELECT l.*, r.* FROM lhs l JOIN rhs r USING(id)"));
        assertEquals(List.of("SHOW CREATE TABLE `lhs`","SELECT * FROM `lhs` LIMIT 0",shadowed),calls);
        assertEquals(6,closed);
    }
    @Test void targetedStarDoesNotReadMetadataForUnprojectedTable() throws Exception {
        var r=sdk.expandSelectStar(connection("v"),"SELECT rhs.* FROM lhs NATURAL JOIN rhs");
        assertEquals("SELECT `rhs`.`v` FROM lhs NATURAL JOIN rhs",r.candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `rhs`","SELECT * FROM `rhs` LIMIT 0"),calls);
    }
    @ParameterizedTest @ValueSource(strings={"select a.*, unknown.* from t a","select t.* from t a",
        "select db.t.* from db.t t","select other.t.* from db.t","select db.x.* from db.t x",
        "select x.* from t x join u x on x.id=1","select x.* from t x join u X on x.id=1",
        "select t.* from db1.t join db2.t using(id)","select t.* from db1.t join db2.T using(id)",
        "select a.* as n from t a","select a.*, * from t a",
        "select a.* from t a where id=?","select a.* from t a where exists(select id from u)",
        "select a.* from t a for update","select a.* from t a; select 1","select a.* from t a into outfile 'x'"})
    void refusesBeforeReadingAnyTable(String sql){assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection("c"),sql));assertTrue(calls.isEmpty());}

    @Test void mergedRightJoinUsesServerOrderAndOriginNotUsingOrder() throws Exception {
        String sql="SELECT *, r.* FROM lhs l RIGHT JOIN rhs r USING (id, tag) WHERE l.v='private' ORDER BY r.id";
        String probe="SELECT * FROM `lhs` AS `_s1` RIGHT JOIN `rhs` AS `_s2` USING (`id`, `tag`) LIMIT 0";
        projections=Map.of(probe,new String[]{"tag","id","v","v"},"SELECT * FROM `rhs` LIMIT 0",new String[]{"v","tag","id"});
        origins=new String[]{"_s2","_s2","_s2","_s1"};
        var r=sdk.expandSelectStar(connection(),sql);
        assertEquals(sql.replace("*, r.*","`r`.`tag`, `r`.`id`, `r`.`v`, `l`.`v`, `r`.`v`, `r`.`tag`, `r`.`id`"),r.candidateSql());
        assertEquals(List.of("*","r.*"),r.evidence().stream().map(Evidence::value).toList());
        assertEquals(List.of("SHOW CREATE TABLE `lhs`","SHOW CREATE TABLE `rhs`",probe,"SELECT * FROM `rhs` LIMIT 0"),calls);
    }
    @Test void mixedJoinsKeepGroupingButNeverCopyOnPredicatesAndDisambiguateSelfJoin() throws Exception {
        String sql="SELECT * FROM t a NATURAL LEFT JOIN t b JOIN u c ON c.id=a.id AND c.id>123";
        origins=new String[]{"_s1","_s3"};
        var r=sdk.expandSelectStar(connection("id","id"),sql);
        assertEquals(sql.replace("*","`a`.`id`, `c`.`id`"),r.candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SHOW CREATE TABLE `u`",
                "SELECT * FROM `t` AS `_s1` NATURAL LEFT JOIN `t` AS `_s2` JOIN `u` AS `_s3` ON 1=1 LIMIT 0"),calls);
    }
    @Test void unknownOrAmbiguousOriginIsNotAssignedByPosition(){
        for(String origin:List.of("","t","unexpected")){
            origins=new String[]{origin};assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection("id"),
                    "SELECT * FROM t a NATURAL JOIN t b"));
        }
    }
    @Test void physicalOriginsAcceptedOnlyWhenUniqueAndNotMistakenForSyntheticAliases() throws Exception {
        origins=new String[]{"_s1","b"};
        var r=sdk.expandSelectStar(connection("aa","bb"),"SELECT * FROM b x NATURAL JOIN _s1 y");
        assertTrue(r.candidateSql().startsWith("SELECT `y`.`aa`, `x`.`bb`"));
    }
    @Test void connectorJProtocolOriginSurvivesDefaultOriginalTableSettingOnSelfJoin() throws Exception {
        var label=new com.mysql.cj.util.LazyString("id");
        var field=new com.mysql.cj.result.Field(new com.mysql.cj.util.LazyString("db"),new com.mysql.cj.util.LazyString("_s2"),
                new com.mysql.cj.util.LazyString("t"),label,label,11,3,(short)0,0,63,"UTF-8",com.mysql.cj.MysqlType.INT);
        driverMetadata=new com.mysql.cj.jdbc.result.ResultSetMetaData(null,new com.mysql.cj.result.Field[]{field},false,false,null);
        assertEquals("t",driverMetadata.getTableName(1)); // JDBC name alone cannot distinguish these sources.
        var sql="SELECT * FROM t a NATURAL RIGHT JOIN t b";
        assertEquals(sql.replace("*","`b`.`id`"),sdk.expandSelectStar(connection(),sql).candidateSql());
    }
    @Test void failedProbeHasNoPartialCandidateAndSequenceDoesNotDiscloseDriverText(){
        denyQuery="SELECT * FROM `lhs` AS `_s1` NATURAL JOIN `rhs` AS `_s2` LIMIT 0";
        var result=sdk.rewriteSelect(connection("id"),"SELECT * FROM lhs NATURAL JOIN rhs",
                Set.of(SelectRewriteSequence.Rule.STAR_TO_COLUMNS));
        assertTrue(result.candidateSql().isEmpty());
        assertFalse(result.steps().getFirst().reason().contains("sensitive"));
        assertEquals(5,closed); // two successful identity result sets/statements and failed probe statement
    }
    @Test void shadowStopsBeforeJoinProbe(){
        shadowed="SHOW CREATE TABLE `other`";
        assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection("id"),"SELECT * FROM t NATURAL JOIN other"));
        assertEquals(List.of("SHOW CREATE TABLE `t`",shadowed),calls);
    }
    @Test void metadataOnlyGrammarNeverWidensOnlineExecution() {
        String sql="SELECT a.* FROM t a";
        assertThrows(IllegalArgumentException.class,()->sdk.analyzeOwned(()->{throw new AssertionError("JDBC");},sql,AnalyzeOptions.DEFAULT));
        assertThrows(IllegalArgumentException.class,()->sdk.explain(connection(),sql));
        assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("JDBC");},sql,VerifyOptions.DEFAULT));
        assertTrue(calls.isEmpty());
    }
    @Test void temporaryObjectNeverGetsPersistentProjection(){
        temporary=true;assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection("id"),"select * from t"));
        assertEquals(List.of("SHOW CREATE TABLE `t`"),calls);assertEquals(2,closed);
    }
    @Test void noPartialCandidate(){
        assertThrows(IllegalArgumentException.class,()->sdk.expandSelectStar(connection("id","ID"),"select * from t"));assertEquals(4,closed);
    }
}

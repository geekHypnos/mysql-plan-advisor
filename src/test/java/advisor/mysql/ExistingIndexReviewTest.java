package advisor.mysql;

import advisor.core.*;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExistingIndexReviewTest {
    static <T>T proxy(Class<T> type,InvocationHandler h){return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},h));}
    final List<String> calls=new ArrayList<>();
    String ddl="CREATE TABLE orders(id INT)";
    int closedResults,closedStatements;
    Connection connection(String... rows){
        return proxy(Connection.class,(c,m,a)->{
            if (!m.getName().equals("createStatement"))throw new AssertionError(m);
            return proxy(Statement.class,(s,sm,sa)->{
                if(sm.getName().equals("close")){closedStatements++;return null;}
                if(!sm.getName().equals("executeQuery"))throw new AssertionError(sm);
                String sql=(String)sa[0];calls.add(sql);boolean identity=sql.startsWith("SHOW CREATE TABLE ");
                if(!identity)assertTrue(List.of("SHOW INDEX FROM `db`.`orders`","SHOW INDEX FROM `orders`").contains(sql),sql);
                int[] i={-1};
                return proxy(ResultSet.class,(r,rm,ra)->{
                    switch(rm.getName()){
                        case "next": return ++i[0]<(identity?1:rows.length);
                        case "close": closedResults++;return null;
                        case "getString":{
                            if(identity)return ddl;
                            if("read-error".equals(rows[i[0]]))throw new SQLException("fixture");
                            String[] fields=rows[i[0]].split(":",-1);
                            String[] labels={"Key_name","Seq_in_index","Column_name","Collation","Sub_part","Non_unique","Index_type","Visible"};
                            String value=fields[Arrays.asList(labels).indexOf(ra[0])];
                            return value.isEmpty()?null:value;
                        }
                        default:throw new AssertionError(rm);
                    }
                });
            });
        });
    }
    @Test void dropPreviewRequiresAnInstalledStrictCoverAndExplicitReview(){
        var sdk=new MysqlAdvisor();
        var shortKey="ix:1:a:A::1:BTREE:YES";var first="ab:1:a:A::0:BTREE:YES";
        var second="ab:2:b:D::0:BTREE:YES";
        var c=connection(shortKey,first,second);
        assertThrows(IllegalArgumentException.class,()->sdk.previewDropCoveredIndex(c,"db.orders","ix","ab",false));
        assertThrows(IllegalArgumentException.class,()->sdk.previewDropCoveredIndex(c,"orders","ix","ab",true));
        assertTrue(calls.isEmpty());
        assertEquals("ALTER TABLE `db`.`orders` DROP INDEX `ix`",sdk.previewDropCoveredIndex(c,"db.orders","ix","ab",true));
        for(String[] rows:List.of(new String[]{shortKey},new String[]{shortKey,first},new String[]{shortKey,first,second,"read-error"},
                new String[]{shortKey,first,second,"unknown:1:a:A::1:BTREE:NO"},
                new String[]{shortKey.replace("::1:", "::0:"),first,second},
                new String[]{shortKey,first.replace(":YES",":NO"),second})){
            assertThrows(IllegalArgumentException.class,()->sdk.previewDropCoveredIndex(connection(rows),"db.orders","ix","ab",true));
        }
        ddl="CREATE TEMPORARY TABLE orders(id INT)";
        assertThrows(IllegalArgumentException.class,()->sdk.previewDropCoveredIndex(c,"db.orders","ix","ab",true));
    }
    @Test void nameConflictChecksAllIndexesAndNeverUsesTemporaryOrIncompleteRows(){
        var sdk=new MysqlAdvisor();var check=sdk.prepareIndexNameAudit("CREATE INDEX `IX` ON orders(b)");
        var hits=check.inspect(connection("ix:1:a:D::1:BTREE:NO"));
        assertEquals("IDX.001",hits.getFirst().code());assertEquals("`IX`",hits.getFirst().evidence().getFirst().value());
        assertTrue(check.inspect(connection("other:1:b:A::1:BTREE:YES")).isEmpty());
        assertThrows(IllegalArgumentException.class,()->check.inspect(connection("ix:1:a:A::1:BTREE:YES","read-error")));
        assertThrows(IllegalArgumentException.class,()->check.inspect(connection()));
        calls.clear();ddl="CREATE TEMPORARY TABLE orders(b int)";
        assertThrows(IllegalArgumentException.class,()->check.inspect(connection("ix:1:b:A::1:BTREE:YES")));
        assertEquals(List.of("SHOW CREATE TABLE `orders`"),calls);
        assertNull(sdk.prepareIndexNameAudit("CREATE INDEX ix ON app.orders(b)"));
        assertNull(sdk.prepareIndexNameAudit("ALTER TABLE orders ADD KEY ix(b); DROP TABLE orders"));
    }
    @Test void proposedCoverIsStrictlyOrderedAndOrdinaryAndIsNotADrop(){
        var c=connection("ix:1:a:A::1:BTREE:YES","uq:1:a:A::0:BTREE:YES","ip:1:a:A:4:1:BTREE:YES","rev:1:a:D::1:BTREE:YES");
        var report=new MysqlAdvisor().reviewExistingIndexes(c,"db.orders");
        var candidate=new IndexCandidate("db.orders",List.of("a","b"),"","");
        assertEquals(List.of("ix"),report.coveredByProposed(candidate));
        assertEquals(List.of("ip"),report.coveredByProposed(new IndexCandidate("db.orders",List.of("a","b"),"","",Map.of("a",4))));
        for(var other:List.of(new IndexCandidate("other.orders",List.of("a","b"),"",""),
                new IndexCandidate("db.orders",List.of("a"),"",""), new IndexCandidate("db.orders",List.of("b","a"),"","")))
            assertTrue(report.coveredByProposed(other).isEmpty());
    }
    @Test void exactOrOrderedPrefixOnly(){
        var c=connection("ab:2:b:D::1:BTREE:YES","z:1:a:A::1:BTREE:YES","ab:1:a:A::1:BTREE:YES","a:1:a:A::1:BTREE:YES",
            "pk:1:c:A::0:BTREE:YES","hidden:1:a:A::1:BTREE:NO","malformed:1:a:A:0:1:BTREE:YES","reverse:1:a:D::1:BTREE:YES",
            "expr:1::: :1:BTREE:YES","badTail:1:a:A::1:BTREE:YES","badTail:2::: :1:BTREE:YES");
        var report=new MysqlAdvisor().reviewExistingIndexes(c,"db.orders");
        assertEquals(List.of("a/ab/LEFT_PREFIX","a/z/EXACT","z/ab/LEFT_PREFIX"),report.overlaps().stream()
            .map(o->o.shorter()+"/"+o.other()+"/"+o.kind()).toList());
        assertFalse(report.warnings().isEmpty());
        assertEquals(2,closedResults);assertEquals(2,closedStatements);
    }
    @Test void namedPreviewAlsoAvoidsInvisibleAndExpressionKeyNames()throws SQLException{
        String name="idx_"+"a".repeat(60);
        String stem=name.substring(0,62);
        var candidate=new IndexCandidate("db.orders",List.of("id"),"","");
        var c=connection(name.toUpperCase(Locale.ROOT)+":1:id:A::1:BTREE:NO",stem+"_2:1::: :1:BTREE:YES");
        assertEquals(candidate.previewAddIndex(stem+"_3"),new MysqlAdvisor().previewAddIndex(c,candidate,name));
        assertEquals(List.of("SHOW CREATE TABLE `db`.`orders`","SHOW INDEX FROM `db`.`orders`"),calls);
        assertEquals(2,closedStatements);assertEquals(2,closedResults);
    }
    @Test void namingDoesNotGuessAfterAShadowOrIncompleteCatalog(){
        var sdk=new MysqlAdvisor();var c=connection("IDX:1:id:A::1:BTREE:YES","read-error");
        var candidate=new IndexCandidate("db.orders",List.of("id"),"","");
        assertThrows(IllegalArgumentException.class,()->sdk.previewAddIndex(c,candidate,"bad name "));
        assertThrows(IllegalArgumentException.class,()->sdk.previewAddIndex(c,new IndexCandidate("orders",List.of("id"),"",""),"idx"));
        assertTrue(calls.isEmpty());
        ddl="CREATE TEMPORARY TABLE orders(id INT)";
        assertThrows(IllegalArgumentException.class,()->sdk.previewAddIndex(c,candidate,"idx"));
        assertEquals(List.of("SHOW CREATE TABLE `db`.`orders`"),calls);
        ddl="CREATE TABLE orders(id INT)";
        assertThrows(SQLException.class,()->sdk.previewAddIndex(c,candidate,"idx"));
    }
    @Test void batchNameSuffixFits64AndInvalidLaterTargetNeverReadsCatalog()throws SQLException{
        var first=new IndexCandidate("db.orders",List.of("a_b"),"","");
        var next=new IndexCandidate("db.orders",List.of("a","b"),"","");
        var sdk=new MysqlAdvisor();String prefix="i".repeat(63);
        var c=connection((prefix+"a").toUpperCase()+":1:id:A::1:BTREE:NO");
        assertThrows(IllegalArgumentException.class,()->sdk.previewAddIndexNames(c,List.of(first,new IndexCandidate("other.orders",List.of("a"),"","")),prefix));
        assertTrue(calls.isEmpty());
        assertEquals(List.of("i".repeat(62)+"_2","i".repeat(62)+"_3"),sdk.previewAddIndexNames(c,List.of(first,next),prefix));
        assertEquals(2,calls.size());
        ddl="CREATE TEMPORARY TABLE orders(id INT)";
        assertThrows(IllegalArgumentException.class,()->sdk.previewAddIndexNames(c,List.of(first,next),prefix));
        assertEquals(3,calls.size());
    }
    @Test void existingLongerNameDoesNotForceRenaming()throws SQLException{
        var candidate=new IndexCandidate("db.orders",List.of("id"),"","");
        assertEquals(candidate.previewAddIndex("idx"),new MysqlAdvisor().previewAddIndex(
                connection("idx_2:1:id:A::1:BTREE:YES"),candidate,"idx"));
    }
    @Test void doesNotLabelUniqueConstraintRedundant(){
        var r=new MysqlAdvisor().reviewExistingIndexes(connection("unique_a:1:a:A::0:BTREE:YES","ab:1:a:A::1:BTREE:YES","ab:2:b:A::1:BTREE:YES"),"db.orders");
        assertTrue(r.overlaps().isEmpty());
    }
    @Test void prefixContainmentOnlyAtTerminalPartAndOnlyInTheSameDirection(){
        var r=new MysqlAdvisor().reviewExistingIndexes(connection("short_s:1:s:A:4:1:BTREE:YES",
                "long_s:1:s:A:10:1:BTREE:YES","full:1:s:A::1:BTREE:YES",
                "compound:1:s:A:4:1:BTREE:YES","compound:2:b:D::1:BTREE:YES",
                "wrong:1:s:A:10:1:BTREE:YES","wrong:2:b:D::1:BTREE:YES",
                "desc_s:1:s:D:4:1:BTREE:YES","same:1:s:A:4:1:BTREE:YES"),"db.orders");
        var pairs=r.overlaps().stream().map(o->o.shorter()+"/"+o.other()+"/"+o.kind()).toList();
        assertTrue(pairs.contains("short_s/full/PART_PREFIX"));assertTrue(pairs.contains("short_s/long_s/PART_PREFIX"));
        assertTrue(pairs.contains("short_s/compound/LEFT_PREFIX"));assertTrue(pairs.contains("same/short_s/EXACT"));
        assertTrue(pairs.stream().noneMatch(x->x.contains("desc_s") || x.contains("compound/wrong") || x.contains("wrong/compound")));
        var pair=r.overlaps().stream().filter(x->x.shorter().equals("short_s") && x.other().equals("full")).findFirst().orElseThrow();
        assertEquals(4,pair.shorterParts().getFirst().prefixLength());assertNull(pair.otherParts().getFirst().prefixLength());
    }
    @Test void constraintOnlyOverlapsAreReportedSeparatelyAndExactlyOnce(){
        var r=new MysqlAdvisor().reviewExistingIndexes(connection("PRIMARY:1:a:A::0:BTREE:YES","uk:1:a:A::0:BTREE:YES",
                "ab:1:a:A::1:BTREE:YES","ab:2:b:A::1:BTREE:YES"),"db.orders");
        assertTrue(r.overlaps().isEmpty());
        assertEquals(Set.of("PRIMARY/uk/EXACT","PRIMARY/ab/LEFT_PREFIX","uk/ab/LEFT_PREFIX"),
            new HashSet<>(r.constraintOverlaps().stream().map(o->o.shorter()+"/"+o.other()+"/"+o.kind()).toList()));
        assertEquals(3,r.constraintOverlaps().size());
    }
    @Test void lateReadFailureDoesNotReturnEarlierPairs(){
        var r=new MysqlAdvisor().reviewExistingIndexes(connection("a:1:a:A::1:BTREE:YES","b:1:a:A::1:BTREE:YES","read-error"),"db.orders");
        assertTrue(r.overlaps().isEmpty());assertFalse(r.warnings().isEmpty());
        assertEquals(2,closedResults);assertEquals(2,closedStatements);
    }
    @Test void invalidSequenceIsNotAnApparentPrefix(){
        var r=new MysqlAdvisor().reviewExistingIndexes(connection("a:1:a:A::1:BTREE:YES","b:1:a:A::1:BTREE:YES","b:3:z:A::1:BTREE:YES"),"db.orders");
        assertTrue(r.overlaps().isEmpty());assertFalse(r.warnings().isEmpty());
    }
    @Test void uniqueKeyCanCoverButNeverBeFlaggedAsDiscardable(){
        var r=new MysqlAdvisor().reviewExistingIndexes(connection("u:1:a:A::0:BTREE:YES","z:1:a:A::1:BTREE:YES"),"db.orders");
        assertEquals(1,r.overlaps().size());assertEquals("z",r.overlaps().getFirst().shorter());
        assertEquals("u",r.overlaps().getFirst().other());
    }
    @Test void tempUnknownAndInvalidNames(){
        var sdk=new MysqlAdvisor();var c=connection();
        assertThrows(IllegalArgumentException.class,()->sdk.reviewExistingIndexes(c,"db.orders;"));
        assertTrue(calls.isEmpty());
        ddl="CREATE TEMPORARY TABLE orders(id int)";
        var r=sdk.reviewExistingIndexes(c,"db.orders");assertTrue(r.overlaps().isEmpty());assertFalse(r.warnings().isEmpty());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`orders`"),calls);
    }
}

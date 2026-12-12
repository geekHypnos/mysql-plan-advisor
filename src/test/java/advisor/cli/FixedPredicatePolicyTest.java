package advisor.cli;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FixedPredicatePolicyTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir;
    private WorkloadRewriteTest cli(){var runner=new WorkloadRewriteTest();runner.dir=dir;return runner;}
    @Test void calcFoundRowsFixedTokenDoesNotProveModifierUse()throws Exception{
        var runner=cli();
        for(String token:List.of("SQL_CALC_FOUND_ROWS","'sql_calc_found_rows'","`sql_calc_found_rows`","'sql\\_calc_found_rows'")){
            String q="SELECT "+token+(token.startsWith("SQL")?" k FROM t":"");
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            var f=hits.findParents("code").stream().filter(x->x.path("code").asText().equals("KWR.001")).findFirst().orElseThrow();
            var span=f.at("/locations/0/span");
            assertEquals(token,q.substring(span.path("start").asInt(),span.path("end").asInt()));
            assertEquals("FIXED_TOKEN_VALUE",f.path("basis").asText());
        }
        for(String q:List.of("SELECT 'SQL_CALC_FOUND_ROWS'","SELECT `SQL_CALC_FOUND_ROWS` FROM t","SELECT /* sql_calc_found_rows */ 1",
                "SET @sql_calc_found_rows=1","SELECT ' sql_calc_found_rows'")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            assertFalse(hits.findValuesAsText("code").contains("KWR.001"),q);
        }
    }
    @Test void fixedPasswordCallbackRequiresAnEligibleTypeButMatchesTextAnywhere()throws Exception{
        var runner=cli();
        for(String q:List.of("CREATE TABLE t(password INT, note VARCHAR(20))","CREATE TABLE pwd_log(k TEXT)",
                "ALTER TABLE t ADD note TEXT COMMENT 'pwd'","ALTER TABLE t CHANGE pwd flag BINARY(16)")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            var f=hits.findParents("code").stream().filter(x->x.path("code").asText().equals("SEC.002")).findFirst().orElseThrow();
            var sp=f.at("/locations/0/span");
            assertTrue(Set.of("password","pwd").contains(q.substring(sp.path("start").asInt(),sp.path("end").asInt())),q);
        }
        for(String q:List.of("CREATE TABLE t(pwd LONGTEXT)","CREATE TABLE t(k TEXT) /* pwd */",
                "CREATE TABLE t(k ENUM('pwd'))","ALTER TABLE t RENAME COLUMN pwd TO note")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            assertFalse(hits.findValuesAsText("code").contains("SEC.002"),q);
        }
    }
    @Test void fixedDistinctSourcesCountTopLevelCommaItemsNotJoinTables()throws Exception{
        var runner=cli();
        for(var e:Map.of("SELECT DISTINCT a.k FROM a,b",true,"SELECT DISTINCT a.k FROM a JOIN b ON a.k=b.k,c",true,
                "SELECT DISTINCT a.k FROM a JOIN b ON a.k=b.k",false,"SELECT DISTINCT a.k FROM (a,b)",false,
                "SELECT k FROM (SELECT DISTINCT a.k FROM a,b) u",false,"SELECT DISTINCT a.k FROM a,b UNION ALL SELECT k FROM u",false).entrySet()){
            var hits=runner.json.readTree(runner.run(e.getKey(),"--soar-rule-policy").out()).at("/items/0/findings");
            assertEquals(e.getValue(),hits.findValuesAsText("code").contains("SUB.003"),e.getKey());
        }
    }
    @Test void fixedUnionChecksOnlyTheOutermostOperationAndLocatesItsKeyword()throws Exception{
        var runner=cli();
        for(String q:List.of("SELECT 1 UNION SELECT 2","SELECT 1 UNION ALL SELECT 2 UNION SELECT 3",
                "(SELECT 1) UNION (SELECT 2)","SELECT 1 UNION (SELECT 2 UNION ALL SELECT 3)")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            var f=hits.findParents("code").stream().filter(x->x.path("code").asText().equals("SUB.002")).findFirst().orElseThrow();
            var span=f.at("/locations/0/span");assertEquals("UNION",q.substring(span.path("start").asInt(),span.path("end").asInt()));
            assertEquals(q.contains("ALL SELECT 2 UNION")?q.lastIndexOf("UNION"):q.indexOf("UNION"),span.path("start").asInt());
        }
        for(String q:List.of("SELECT 1 UNION DISTINCT SELECT 2","SELECT 1 UNION SELECT 2 UNION ALL SELECT 3",
                "SELECT k FROM (SELECT 1 k UNION SELECT 2) v","(SELECT 1 UNION SELECT 2)")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            assertFalse(hits.findValuesAsText("code").contains("SUB.002"),q);
        }
    }
    @Test void fixedHintsMeanActualIndexListNotCacheOrJoinModifiers()throws Exception{
        var runner=cli();
        for(String q:List.of("SELECT k FROM t x FORCE INDEX (ix,iy)","UPDATE t USE INDEX(ix) SET k=1",
                "DELETE t FROM t USE INDEX(ix) WHERE k=1","INSERT INTO u SELECT k FROM t USE INDEX(ix)")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            var f=hits.findParents("code").stream().filter(x->x.path("code").asText().equals("ARG.010")).findFirst().orElseThrow(()->new AssertionError(q));
            var sp=f.at("/locations/0/span");
            assertTrue(List.of("FORCE INDEX (ix,iy)","USE INDEX(ix)").contains(q.substring(sp.path("start").asInt(),sp.path("end").asInt())),q);
        }
        for(String q:List.of("SELECT SQL_NO_CACHE k FROM t","SELECT a.k FROM a STRAIGHT_JOIN b ON a.k=b.k",
                "SELECT k FROM t FORCE KEY(ix)","SELECT k FROM t FORCE INDEX FOR JOIN(ix)","DELETE FROM t USE INDEX(ix) WHERE k=1")){
            var hits=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0/findings");
            assertFalse(hits.findValuesAsText("code").contains("ARG.010"),q);
        }
    }
    @Test void fixedQuoteSpaceUsesUpstreamTokenEdgesNotTrimmedMysqlValues()throws Exception{
        var runner=cli();
        for(String sql:List.of("SELECT 'a ''b'", "SELECT 'x'' b'", "SELECT 'a', ' b'","SET @v=' abc'")){
            var item=runner.json.readTree(runner.run(sql,"--soar-rule-policy").out()).at("/items/0");
            var hit=item.path("findings").findParents("code").stream().filter(f->f.path("code").asText().equals("ARG.009")).findFirst().orElseThrow();
            var span=hit.at("/locations/0/span");
            assertTrue(List.of("'a '","' b'","' abc'").contains(sql.substring(span.path("start").asInt(),span.path("end").asInt())),sql);
        }
        for(String sql:List.of("SELECT N' x'","SELECT _utf8mb4' x'","SELECT @' x'","SELECT ` x` FROM t",
                "SELECT 'x y'","SELECT '　x'","SELECT 1 /* ' x' */")){
            var item=runner.json.readTree(runner.run(sql,"--soar-rule-policy").out()).at("/items/0");
            assertFalse(item.path("findings").findValuesAsText("code").contains("ARG.009"),sql);
        }
    }
    @Test void fixedRegexpTextIsNotEvidenceOfRegexExecution()throws Exception{
        var runner=cli();
        for(String q:List.of("SELECT 'regexp'","SELECT 'similar to'","SELECT /* regexp */ '🐱 ReGeXp'",
                "SELECT 'regexp' FROM (SELECT 1 UNION SELECT 2) t","SELECT x FROM t WHERE x REGEXP 'a'")){
            var item=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
            var hit=item.path("findings").findParents("code").stream().filter(f->f.path("code").asText().equals("ARG.007")).findFirst().orElseThrow();
            assertEquals("FIXED_PATTERN_TEXT",hit.path("basis").asText());
            var span=hit.at("/locations/0/span");assertEquals(q.toLowerCase(Locale.ROOT).contains("similar to")?"similar to":"regexp",
                    q.substring(span.path("start").asInt(),span.path("end").asInt()).toLowerCase(Locale.ROOT));
            if(q.contains("🐱"))assertEquals(q.indexOf("ReGeXp"),span.path("start").asInt());
        }
        for(String q:List.of("SELECT /* regexp */ 1","SELECT regexp_like(x,'a') FROM t","SELECT x FROM t WHERE x RLIKE 'a'",
                "SELECT x FROM t WHERE x SIMILAR TO 'a'","SELECT 'regexp' UNION SELECT 'a'","UPDATE t SET x='regexp'")){
            var item=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
            assertFalse(item.path("findings").findValuesAsText("code").contains("ARG.007"),q);
        }
    }
    @Test void fixedLikeChecksEndpointsNotInnerWildcardOrNegatedLike()throws Exception{
        var runner=cli();
        for(var c:Map.of("LIKE 'a%b'","ARG.002","LIKE 'a_中'","ARG.002","LIKE '_z'","ARG.001",
                "LIKE 'ab%'","","NOT LIKE 'z'","","LIKE 2","ARG.002","LIKE ?","ARG.002").entrySet()){
            String sql="SELECT x FROM t WHERE x "+c.getKey();
            var item=runner.json.readTree(runner.run(sql,"--soar-rule-policy").out()).at("/items/0");
            var hits=new java.util.ArrayList<String>();
            for(var f:item.path("findings"))if(Set.of("ARG.001","ARG.002").contains(f.path("code").asText())){
                hits.add(f.path("code").asText());
                var sp=f.at("/locations/0/span");assertEquals("x "+c.getKey(),sql.substring(sp.path("start").asInt(),sp.path("end").asInt()));
            }
            assertEquals(c.getValue().isEmpty()?List.of():List.of(c.getValue()),hits,sql);
        }
    }
    @Test void fixedLikeUsesIntegerSignFoldingAndBindTypeNotBindSpelling()throws Exception{
        var runner=cli();
        for(String prefix:List.of("SELECT x FROM t WHERE ","DELETE FROM t WHERE ")){
            for(String key:List.of("+2","- -2","+ - +2",":id_","-1.5","+1e3","~2")){
                String pred="x LIKE "+key,q=prefix+pred;
                var row=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
                assertEquals("COMPLETED",row.at("/diagnosis/status").asText(),q);
                var hits=row.path("findings").findParents("code").stream().filter(f->f.path("code").asText().equals("ARG.002")).toList();
                if(Set.of("-1.5","+1e3","~2").contains(key))assertTrue(hits.isEmpty(),q);
                else{assertEquals(1,hits.size(),q);var span=hits.getFirst().at("/locations/0/span");
                    assertEquals(pred,q.substring(span.path("start").asInt(),span.path("end").asInt()));}
            }
        }
    }
    @Test void fixedLimitFoldsIntegerSignsWithoutLosingOriginalLocation()throws Exception{
        var runner=cli();
        for(String offset:List.of("- /* keep - */ -1001","+ +1000","- +1001","+ +9223372036854775808")){
            String q="SELECT k FROM t LIMIT 1 OFFSET "+offset;
            var item=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
            assertEquals("COMPLETED",item.at("/diagnosis/status").asText(),q);
            var hits=item.path("findings").findParents("code").stream().filter(f->"CLA.003".equals(f.path("code").asText())).toList();
            if(offset.startsWith("- /*")){
                assertEquals(1,hits.size());var span=hits.getFirst().at("/locations/0/span");
                assertEquals(offset,q.substring(span.path("start").asInt(),span.path("end").asInt()));
            }else assertTrue(hits.isEmpty(),q);
            assertTrue(item.path("candidates").isEmpty());
        }
    }
    @Test void ignoreConfigControlsOnlyFixedDisplayAndCliOverridesIt()throws Exception{
        var runner=cli();var cfg=dir.resolve("ignore.json");var sql="SELECT id FROM t WHERE id=1";
        java.nio.file.Files.writeString(cfg,"{\"ignore-rules\":[\"OK\"]}");
        assertEquals(2,runner.run(sql,"--soar-config",cfg.toString()).exit());
        var omitted=runner.json.readTree(runner.run(sql,"--soar-rule-policy","--soar-config",cfg.toString()).out());
        assertEquals("OMITTED",omitted.at("/items/0/fixedNoFindingDisplay").asText());
        assertEquals(0,omitted.at("/coverage/withFinding").asInt(-1));
        for(String pattern:List.of("*OK*","*","O","OK")){
            var row=runner.json.readTree(runner.run(sql,"--soar-rule-policy","--soar-config",cfg.toString(),
                    "--soar-ignore-rules",pattern).out()).at("/items/0");
            assertEquals(Set.of("O","OK").contains(pattern)?"OMITTED":"OK",row.path("fixedNoFindingDisplay").asText(),pattern);
            assertTrue(row.path("findings").isEmpty());
        }
        java.nio.file.Files.writeString(cfg,"{\"ignore-rules\":[2]}");
        assertEquals(2,runner.run(sql,"--soar-rule-policy","--soar-config",cfg.toString()).exit());
    }
    @Test void fixedBareLiteralIsNotMysqlTruthOrRewritePermission()throws Exception{
        var runner=cli();
        String q="SELECT a FROM t WHERE 'word'";
        var nativeItem=runner.json.readTree(runner.run(q).out()).at("/items/0");
        assertTrue(nativeItem.path("findings").findValuesAsText("code").contains("RES.006"));
        var fixed=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
        assertFalse(fixed.path("findings").findValuesAsText("code").contains("RES.006"));
        var hit=fixed.path("findings").findParents("basis").stream().filter(n->n.path("code").asText().equals("RES.007")).findFirst().orElseThrow();
        assertEquals("FIXED_LITERAL_CALLBACK",hit.path("basis").asText());
        var span=hit.at("/locations/0/span");assertEquals("'word'",q.substring(span.path("start").asInt(),span.path("end").asInt()));
        assertTrue(fixed.path("candidates").isEmpty());
    }
    @Test void distinctLiteralBytesCanDifferFromMysqlCollation()throws Exception{
        var runner=cli();
        for(String where:List.of("'b'='a'","'A'='a'","1=01","x=1 AND 'b'='a'")){
            var i=runner.json.readTree(runner.run("SELECT a FROM t WHERE "+where,"--soar-rule-policy").out()).at("/items/0");
            assertTrue(i.path("findings").findValuesAsText("code").contains("RES.006"),where);
        }
        for(String where:List.of("'a\\qb'='aqb'","'a''b'=\"a'b\"","1<=>'1'")){
            var i=runner.json.readTree(runner.run("SELECT a FROM t WHERE "+where,"--soar-rule-policy").out()).at("/items/0");
            assertTrue(i.path("findings").findValuesAsText("code").contains("RES.007"),where);
        }
        for(String where:List.of("x='a'","x IS NULL","(x=1)")){
            var i=runner.json.readTree(runner.run("SELECT a FROM t WHERE "+where,"--soar-rule-policy").out()).at("/items/0");
            assertFalse(i.path("findings").findValuesAsText("code").contains("RES.006"),where);
        }
    }
    @Test void fixedDuplicateTableWalkSpansSubqueriesButSkipsTopLevelUnion()throws Exception{
        var runner=cli();
        for(String q:List.of("SELECT a FROM t WHERE a IN (SELECT a FROM `t`)","SELECT a.a FROM db1.t a JOIN db2.t b ON a.a=b.a")){
            var i=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
            assertTrue(i.path("findings").findValuesAsText("code").contains("JOI.002"),q);
        }
        for(String q:List.of("SELECT a FROM T WHERE a IN (SELECT a FROM t)","SELECT a FROM t UNION SELECT a FROM t")){
            var i=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
            assertFalse(i.path("findings").findValuesAsText("code").contains("JOI.002"),q);
        }
    }
    @Test void primaryKeyCallbackReturnsOneCodeUsingTableLevelKeyAndCaseSensitiveName()throws Exception{
        var runner=cli();
        for(var spec:Map.of("id INT PRIMARY KEY","KEY.007","id INT, PRIMARY KEY(id)","KEY.001",
                "id INT AUTO_INCREMENT, PRIMARY KEY(id)","KEY.007","id INT, PRIMARY KEY(ID)","",
                "id INT UNSIGNED AUTO_INCREMENT, PRIMARY KEY(id)","").entrySet()){
            var result=runner.run("CREATE TABLE t("+spec.getKey()+")","--soar-rule-policy");
            var keys=runner.json.readTree(result.out()).at("/items/0/findings").findValuesAsText("code").stream()
                    .filter(s->s.equals("KEY.007")||s.equals("KEY.001")).toList();
            assertEquals(spec.getValue().isEmpty()?List.of():List.of(spec.getValue()),keys,spec.getKey());
        }
        var ignored=runner.run("CREATE TABLE t(id INT, PRIMARY KEY(id))","--soar-rule-policy","--soar-ignore-rules","KEY.001");
        assertFalse(runner.json.readTree(ignored.out()).at("/items/0/findings").findValuesAsText("code").contains("KEY.007"));
    }
    @Test void fixedGroupAliasIsEvidenceOfTextNotColumnOwnership()throws Exception{
        var runner=cli();String q="SELECT f(a) k FROM t GROUP BY k";
        assertFalse(runner.json.readTree(runner.run(q).out()).at("/items/0/findings").findValuesAsText("code").contains("CLA.010"));
        var item=runner.json.readTree(runner.run(q,"--soar-rule-policy").out()).at("/items/0");
        var found=item.path("findings").findParents("basis").stream().filter(n->n.path("code").asText().equals("CLA.010")).findFirst().orElseThrow();
        assertEquals("FIXED_ALIAS_TEXT_NOT_COLUMN_BINDING",found.path("basis").asText());
        assertEquals(2,found.path("locations").size());assertTrue(item.path("candidates").isEmpty());
        for(String negative:List.of("SELECT a k FROM t GROUP BY k","SELECT f(a) k FROM t GROUP BY t.k","SELECT f(a) K FROM t GROUP BY k"))
            assertFalse(runner.json.readTree(runner.run(negative,"--soar-rule-policy").out()).at("/items/0/findings").findValuesAsText("code").contains("CLA.010"));
    }
    @Test void collateOnlyCallbackDoesNotBecomeRegisteredCharsetFinding(){
        var i=new SoarRulePolicyTest().item("TBL.008","TBL.005");
        SoarLiteralPolicy.prepare(i,"CREATE TABLE t(a INT) DEFAULT COLLATE=latin1_bin");SoarRulePolicy.apply(i,List.of());
        assertEquals(List.of("TBL.005"),i.path("findings").findValuesAsText("code"));
        assertEquals("TBL.008",i.at("/suppressedFindings/0/finding/code").asText());
    }
}

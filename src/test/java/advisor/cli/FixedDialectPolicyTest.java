package advisor.cli;

import java.nio.file.Path;
import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FixedDialectPolicyTest {
    @TempDir Path dir;
    private JsonNode item(String sql,String... extra)throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        var result=cli.run(sql,extra);
        assertEquals(0,result.exit(),result.err());return cli.json.readTree(result.out()).at("/items/0");
    }
    @Test void ddlFindingsRetainSeparateSpansWithoutExposingNames()throws Exception{
        String sql="CREATE TABLE t (first_private INT, second_private DECIMAL(8,2), KEY ix(first_private,second_private))";
        for(var args:List.of(new String[0],new String[]{"--soar-rule-policy"})){
            var row=item(sql,args);
            assertFalse(row.toString().contains("first_private"));
            var columns=row.path("findings").findParents("code").stream()
                    .filter(f->"COL.005".equals(f.path("code").asText())).map(f->{
                        var location=f.at("/locations/0");
                        assertEquals("example.query",location.path("source").asText());
                        return sql.substring(location.at("/span/start").asInt(),location.at("/span/end").asInt());
                    }).toList();
            assertEquals(List.of("first_private","second_private"),columns);
        }
    }
    @Test void sameAliasUsesDecodedCaseSensitiveNamesAcrossReadAndWriteBlocks()throws Exception{
        for(var sql:List.of("SELECT t.col AS `col` FROM tbl t","SELECT col AS 'col' FROM tbl",
                "SELECT `col` AS col FROM tbl","SELECT `列` AS `列` FROM tbl",
                "SELECT `a``b` AS `a``b` FROM tbl","SELECT col FROM tbl AS `tbl`",
                "UPDATE tbl AS tbl SET col=1 WHERE id=1","INSERT INTO tbl SELECT col AS col FROM src")){
            var row=item(sql,"--soar-rule-policy");
            var matches=row.path("findings").findParents("code").stream().filter(f->f.path("code").asText().equals("ALI.003")).toList();
            assertEquals(1,matches.size(),sql);
            var finding=matches.getFirst();
            assertEquals("L1",finding.path("severity").asText());
            var span=finding.at("/locations/0/span");
            var text=sql.substring(span.path("start").asInt(),span.path("end").asInt());
            assertTrue(text.contains(" AS "),text);
            if(sql.contains("``")){
                assertEquals("`a``b` AS `a``b`",text);
                assertFalse(row.path("findings").findValuesAsText("code").contains("ALI.001"));
            }
        }
        for(var sql:List.of("SELECT col AS COL FROM tbl","SELECT col AS `col ` FROM tbl",
                "SELECT col + 1 AS col FROM tbl","SELECT col FROM (SELECT col FROM tbl) AS tbl",
                "SELECT `a``b` AS `a__b` FROM tbl","SELECT 'col AS col' AS note FROM tbl"))
            assertFalse(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ALI.003"),sql);
        assertFalse(item("SELECT col AS `col` FROM tbl").path("findings").findValuesAsText("code").contains("ALI.003"));
    }
    private void grammarOnly(String sql,String anchor,String... additional)throws Exception{
        var row=item(sql,"--soar-rule-policy");
        var codes=new java.util.HashSet<>(List.of(additional));codes.add("ERR.000");
        assertEquals(codes,new java.util.HashSet<>(row.path("findings").findValuesAsText("code")),sql);
        var error=row.path("findings").findParents("code").stream().filter(f->f.path("code").asText().equals("ERR.000")).findFirst().orElseThrow();
        assertFalse(error.path("observedServerError").asBoolean(true));
        var span=error.at("/locations/0/span");
        assertEquals(anchor,sql.substring(span.path("start").asInt(),span.path("end").asInt()),sql);
    }
    @Test void derivedTablesNeedAliasesOnlyInTablePositions()throws Exception{
        grammarOnly("SELECT * FROM (SELECT id FROM t)",")");
        grammarOnly("SELECT * FROM t WHERE id IN (SELECT id FROM (SELECT id FROM t))",")");
        grammarOnly("SELECT a FROM t JOIN (SELECT a FROM u) ON u.a=t.a",")");
        grammarOnly("SELECT * FROM (SELECT 1 UNION ALL SELECT 2) WHERE id IS NULL",")");
        for(var q:List.of("SELECT * FROM (SELECT id FROM t) s","SELECT * FROM (SELECT 1) AS `where`",
                "SELECT * FROM t WHERE id IN (SELECT id FROM t)","SELECT (SELECT 1) FROM t",
                "SELECT * FROM t WHERE EXISTS (SELECT 1 FROM t)","SELECT 'FROM (SELECT id FROM t)'"))
            assertFalse(item(q,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"),q);
    }
    @Test void malformedTableReferencesAreNotActionablePredicates()throws Exception{
        grammarOnly("select a from t,u join v on t.a=u.a,t.c=v,c where id>1000","=");
        grammarOnly("DELETE FROM /* hint */ table WHERE id=1","table");
        grammarOnly("SELECT a FROM t WHERE a=1, b=2",",");
        grammarOnly("UPDATE table SET a=1","table");
        grammarOnly("SELECT * FROM table","table");
        for(var q:List.of("DELETE FROM db.table WHERE id=1","DELETE FROM `table` WHERE id=1",
                "SELECT t.a,u.b=1 FROM t,u","SELECT a FROM t JOIN u ON t.a=u.a AND t.c=u.c",
                "SELECT * FROM t JOIN u ON IF(t.id=1,u.c=2,u.c=3)","SELECT a FROM t ORDER BY a,t.b=1"))
            assertFalse(item(q,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"),q);
        assertFalse(item("DELETE FROM table WHERE id=1").path("findings").findValuesAsText("code").contains("ERR.000"));
    }
    @Test void ddlColumnConstraintAndIncompleteDefinitionHaveSeparateEvidence()throws Exception{
        grammarOnly("CREATE TABLE t (id INT PRIMARY KEY (id))","(");
        grammarOnly("CREATE TABLE t (cols ....);","...","KEY.002");
        grammarOnly("CREATE TABLE t (id int PRIMARY KEY, ...)","...");
        for(var q:List.of("CREATE TABLE t (id INT, PRIMARY KEY(id))","CREATE TABLE t (id INT PRIMARY KEY)",
                "CREATE TABLE t (id INT, CONSTRAINT pk PRIMARY KEY(id))","CREATE TABLE t (s varchar(5) DEFAULT '...')"))
            assertFalse(item(q,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"),q);
    }
    @Test void partialCreateRetainsColumnAndTableOptionCallbacks()throws Exception{
        for(String def:List.of("CONSTRAINT pk PRIMARY KEY(id)","CONSTRAINT PRIMARY KEY(id)",
                "PRIMARY KEY pk(id)","PRIMARY KEY USING BTREE(id)","CONSTRAINT pk PRIMARY KEY USING BTREE(id)")){
            var sql="CREATE TABLE t(id INT, "+def+") ENGINE=InnoDB";
            var row=item(sql,"--soar-rule-policy");
            assertEquals(java.util.Set.of("COL.004","COL.005"),new java.util.HashSet<>(row.path("findings").findValuesAsText("code")),sql);
        }
        for(String def:List.of("CONSTRAINT uq UNIQUE(id)","CONSTRAINT UNIQUE (id)","CONSTRAINT UNIQUE uq(id)","CONSTRAINT uk_id UNIQUE ix(id)","CONSTRAINT uq UNIQUE KEY(id)",
                "CONSTRAINT UNIQUE KEY ix(id)","CONSTRAINT uk_id UNIQUE INDEX ix(id)")){
            var sql="CREATE TABLE t(id INT, "+def+")";
            var codes=new java.util.HashSet<>(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code"));
            var expected=new java.util.HashSet<>(List.of("COL.004","COL.005","TBL.002"));
            if(!def.contains("uk_id"))expected.add("STA.003");
            if(!def.contains("KEY")&&!def.contains("INDEX"))expected.add("KEY.002");
            assertEquals(expected,codes,sql);
        }
        for(String def:List.of("id INT CHECK(id>0)","id INT, CHECK (id>0)")){
            var sql="CREATE TABLE t("+def+")";
            assertEquals(java.util.Set.of("COL.004","COL.005","TBL.002","KEY.002"),
                    new java.util.HashSet<>(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code")),sql);
        }
        grammarOnly("CREATE TABLE t(id INT, CONSTRAINT ck CHECK(id>0))","CHECK","KEY.002");
        var fk=item("CREATE TABLE t(id INT, CONSTRAINT fk FOREIGN KEY(id) REFERENCES u(id))","--soar-rule-policy");
        assertTrue(fk.path("findings").findValuesAsText("code").containsAll(List.of("KEY.003","KEY.007","CLA.011")));
        var standard=item("CREATE TABLE t(id INT, CONSTRAINT pk PRIMARY KEY(id))");
        assertTrue(standard.path("findings").findValuesAsText("code").contains("CLA.011"));
    }
    @Test void uniqueNamesWithoutKeywordKeepTheirKeyTypeAndPrefix()throws Exception{
        var expected=java.util.Set.of("CLA.011","KEY.007","COL.004","COL.005","TBL.002");
        for(String name:List.of("uk_id","`uk_id`")){
            var q="CREATE TABLE t(id INT, UNIQUE "+name+"(id), KEY idx_a(id))";
            assertEquals(expected,new java.util.HashSet<>(item(q,"--soar-rule-policy").path("findings").findValuesAsText("code")),q);
        }
        var mixed=item("CREATE TABLE t(id INT, UNIQUE `other`(id), UNIQUE uk_id(id))","--soar-rule-policy");
        assertEquals(1,mixed.path("findings").findValuesAsText("code").stream().filter("STA.003"::equals).count());
    }
    @Test void invalidDerivedTableDoesNotDiscardOtherTextRules()throws Exception{
        grammarOnly("SELECT a b FROM (SELECT a FROM t)",")","ALI.001");
        grammarOnly("SELECT * FROM (SELECT ' a ') WHERE id=1",")","ARG.009");
        grammarOnly("SELECT * FROM (SELECT id FROM t) WHERE a=2020-01-01",")","LIT.002");
        var row=item("SELECT SQL_CALC_FOUND_ROWS * FROM (SELECT a FROM t) LIMIT 1","--soar-rule-policy");
        assertEquals(List.of("KWR.001"),row.path("findings").findValuesAsText("code"));
        assertTrue(row.path("suppressedFindings").findValuesAsText("code").contains("ERR.000"));
        var hidden=item("SELECT * FROM (SELECT id FROM t)","--soar-rule-policy","--soar-ignore-rules","ERR.000");
        assertTrue(hidden.path("findings").isEmpty());
        assertTrue(hidden.path("suppressedFindings").findValuesAsText("code").containsAll(List.of("ERR.000","COL.001")));
    }
    @Test void proseIsNotAStatementOrAQuotedLiteral()throws Exception{
        grammarOnly("这是一条很长很长的 SQL，案例略。","这是一条很长很长的","KWR.004");
        assertFalse(item("SELECT '示例。'","--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"));
    }
    @Test void nativePartitionDoesNotMaskTableOptions()throws Exception{
        String suffix=" PARTITION BY HASH(a) PARTITIONS 2";
        String ddl="CREATE TABLE t(a INT)";
        for(String options:List.of("", " ENGINE=InnoDB", " COMMENT='partition by'", " ENGINE=InnoDB COMMENT='ok'")){
            var codes=item(ddl+options+suffix,"--soar-rule-policy").path("findings").findValuesAsText("code");
            assertTrue(codes.containsAll(List.of("TBL.001","COL.004","KEY.007")),options);
            assertEquals(!options.contains("ENGINE"),codes.contains("TBL.002"),options);
            assertEquals(!options.contains("COMMENT"),codes.contains("CLA.011"),options);
        }
    }
    @Test void fixedCreateTargetGrammarDistinguishesBareDualAndTemporaryDefinitions()throws Exception{
        for(String name:List.of("dual","IF NOT EXISTS DUAL","db.dual","`dual`","dual_test")){
            var sql="CREATE TABLE "+name+"(id INT)";
            var codes=item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code");
            boolean reserved=name.equals("dual")||name.startsWith("IF");
            assertEquals(reserved,codes.contains("ERR.000"),name);
            assertTrue(codes.containsAll(List.of("CLA.011","KEY.007")),name);
            for(String code:List.of("COL.004","COL.005","TBL.002"))assertEquals(!reserved,codes.contains(code),name+code);
            assertFalse(item(sql).path("findings").findValuesAsText("code").contains("ERR.000"));
        }
        var temp=item("CREATE TEMPORARY TABLE dual(id INT)","--soar-rule-policy");
        assertEquals(java.util.Set.of("TBL.007","ERR.000"),new java.util.HashSet<>(temp.path("findings").findValuesAsText("code")));
    }
    @Test void outerJoinComparisonDoesNotRecommendAnIndexOnThePreservedTable()throws Exception{
        var sql="SELECT * FROM city a LEFT JOIN country b ON a.id=b.id";
        var stage=item(sql,"--soar-index-advice","--soar-rule-policy").path("indexAdvice");
        assertEquals(List.of("country"),stage.path("suggestions").findValuesAsText("table"));
        var ref=stage.at("/unattachedFixedReferences/0");
        assertEquals("a",ref.path("target").asText());assertTrue(ref.path("comparisonOnly").asBoolean());assertFalse(ref.path("executed").asBoolean(true));
        assertEquals("a.id",sql.substring(ref.at("/location/span/start").asInt(),ref.at("/location/span/end").asInt()));
        assertFalse(item(sql,"--soar-index-advice").path("indexAdvice").has("unattachedFixedReferences"));
    }
    @Test void rewriteInputsAlsoGetTheFixedDiagnosticCallbacks()throws Exception{
        for(var sql:List.of("ALTER TABLE t RENAME COLUMN a TO b","ALTER TABLE db.t DROP INDEX ix(a)",
                "ALTER TABLE t ADD COLUMN b INT, DROP KEY ix(a)")){
            var row=item(sql,"--soar-rule-policy");assertTrue(row.path("findings").findValuesAsText("code").contains("ERR.000"),sql);
        }
        for(var sql:List.of("ALTER TABLE t RENAME INDEX ix TO iy","ALTER TABLE t DROP INDEX ix","SELECT 'rename column'")){
            assertFalse(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"),sql);
        }
        for(var sql:List.of("SELECT COUNT(DISTINCT *) FROM t","SELECT COUNT(DISTINCT t.*) FROM t")){
            var row=item(sql,"--soar-rule-policy");assertTrue(row.path("findings").findValuesAsText("code").containsAll(List.of("COL.001","ERR.000")),sql);
        }
        for(var sql:List.of("SELECT COUNT(*) FROM t","SELECT COUNT(DISTINCT a) FROM t","SELECT 'COUNT(DISTINCT *)' FROM t"))
            assertTrue(java.util.Collections.disjoint(List.of("COL.001","ERR.000"),item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code")),sql);
        for(var sql:List.of("SELECT COUNT(ALL *) FROM t","SELECT COUNT(ALL t.*) FROM t")){
            var codes=item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code");
            assertTrue(codes.contains("ERR.000"),sql);assertFalse(codes.contains("COL.001"),sql);assertFalse(codes.contains("CLA.001"),sql);
        }
        var spaced=item("SELECT COUNT ( * ) FROM t","--soar-rule-policy").path("findings").findValuesAsText("code");
        assertTrue(spaced.containsAll(List.of("ERR.000","CLA.001")));assertFalse(spaced.contains("COL.001"));
        assertFalse(item("SELECT `count` (a) FROM t","--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"));
        var q="DELETE FROM a,b USING city AS a JOIN country AS b ON a.id=b.id WHERE a.id>0";
        var row=item(q,"--soar-rule-policy");assertTrue(row.path("findings").findValuesAsText("code").containsAll(List.of("SEC.003","JOI.007")),q);
        assertTrue(row.path("candidates").isEmpty());assertFalse(row.has("measurement"));
    }
    @Test void derivedTableCallbacksDescribeTheDeclarationNotTheInheritedSchema()throws Exception{
        for(var c:List.of(List.of("CREATE TABLE dst LIKE src",true,true),
                List.of("CREATE TABLE dst ENGINE=InnoDB AS SELECT 1",true,false),
                List.of("CREATE TABLE dst ENGINE=MyISAM AS SELECT 1",true,true),
                List.of("CREATE TABLE dst ENGINE='InnoDB' AS SELECT 1",true,false),
                List.of("CREATE TABLE dst ENGINE=`InnoDB` AS SELECT 1",true,false),
                List.of("CREATE TABLE dst AS SELECT 'ENGINE=InnoDB' /* primary key */",true,true),
                List.of("CREATE TABLE dst AS SELECT 'primary key'",false,true))){
            String sql=c.getFirst().toString();
            var row=item(sql,"--soar-rule-policy");
            var codes=row.path("findings").findValuesAsText("code");
            assertEquals(c.get(1),codes.contains("KEY.002"),sql);
            assertEquals(c.get(2),codes.contains("TBL.002"),sql);
            assertFalse(codes.stream().anyMatch(v->v.startsWith("CHECK_")),sql);
            assertTrue(row.path("candidates").isEmpty(),sql);
        }
        assertTrue(item("CREATE TABLE dst LIKE src").path("findings").findValuesAsText("code").contains("CHECK_INHERITED_ROW_KEY"));
    }
    @Test void fixedGrammarSeparatesUnsupportedFormsFromReservedUnqualifiedTargets()throws Exception{
        for(var sql:List.of("ALTER VIEW v AS SELECT 1","ANALYZE TABLE dual","ANALYZE TABLE t,dual",
                "DROP INDEX idx ON dual","CREATE FULLTEXT INDEX ix ON t(c)","CREATE SPATIAL INDEX ix ON t(g)",
                "CALL proc(1)","CREATE EVENT ev ON SCHEDULE EVERY 1 DAY DO SELECT 1","ALTER EVENT ev DO SELECT 1",
                "SIGNAL SQLSTATE '45000'","HANDLER t OPEN","XA START 'x'","STREAM * FROM t",
                "REPAIR TABLE t","OPTIMIZE TABLE t","ALTER VSCHEMA ADD TABLE t")){
            var row=item(sql,"--soar-rule-policy");
            var hit=row.path("findings").findParents("code").stream().filter(n->"ERR.000".equals(n.path("code").asText())).findFirst().orElseThrow(()->new AssertionError(sql));
            assertEquals("FIXED_PARSER_GRAMMAR",hit.path("basis").asText());
            assertFalse(hit.path("observedServerError").asBoolean(true));assertTrue(hit.at("/locations/0/span").has("start"));
        }
        for(var sql:List.of("DROP INDEX ix ON t","DROP INDEX ix ON db.dual","DROP INDEX ix ON dual.t","DROP STATS t",
                "ANALYZE TABLE t","ANALYZE TABLE `dual`","CREATE UNIQUE INDEX ix ON t(c)","SELECT 'ALTER EVENT ev'")){
            var codes=item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code");
            assertFalse(codes.contains("ERR.000"),sql);assertFalse(codes.contains("SEC.003"),sql);
        }
        assertTrue(item("DROP TABLE t","--soar-rule-policy").path("findings").findValuesAsText("code").contains("SEC.003"));
        assertTrue(item("DROP INDEX ix ON t").path("findings").findValuesAsText("code").contains("SEC.003"));
    }
    @Test void ddlWordsInsideDataAreOnlyTextEvidenceAndDoNotChangeDispatch()throws Exception{
        var sql="SELECT 'replace view earlier', 'create view fixture_private_name'";
        var row=item(sql,"--soar-rule-policy");
        var f=row.path("findings").findParents("code").stream().filter(n->"TBL.006".equals(n.path("code").asText())).findFirst().orElseThrow();
        assertEquals("FIXED_TEXT_CALLBACK",f.path("basis").asText());
        assertEquals(sql.indexOf("create view"),f.at("/locations/0/span/start").asInt());
        assertFalse(row.path("findings").findValuesAsText("code").contains("KEY.002"));
        assertTrue(row.path("candidates").isEmpty());
        assertFalse(row.toString().contains("fixture_private_name"));
        assertFalse(item(sql).path("findings").findValuesAsText("code").contains("TBL.006"));
        assertTrue(item("CREATE VIEW v AS SELECT 1").path("findings").findValuesAsText("code").contains("TBL.006"));
    }
    @Test void fixedTextOnlyCallbacksDoNotAuthorizeNativeDiagnosticsOrRewrites()throws Exception{
        String sql="SELECT ' null || * as is null '";
        var textCodes=List.of("COL.011","FUN.003","ALI.002","ARG.006");
        assertTrue(java.util.Collections.disjoint(textCodes,item(sql).path("findings").findValuesAsText("code")));
        var row=item(sql,"--soar-rule-policy");
        assertTrue(row.path("findings").findValuesAsText("code").containsAll(List.of("FUN.003","ALI.002","ARG.006")));
        assertFalse(row.path("findings").findValuesAsText("code").contains("COL.011"));
        assertTrue(row.path("suppressedFindings").findValuesAsText("code").contains("COL.011"));
        assertTrue(row.path("candidates").isEmpty());
        var unmasked=item(sql,"--soar-rule-policy","--soar-ignore-rules","SUB.001");
        assertTrue(unmasked.path("findings").findValuesAsText("code").containsAll(textCodes));
        var noMatch=item("SELECT (NULL)","--soar-rule-policy","--soar-ignore-rules","SUB.001");
        assertFalse(noMatch.path("findings").findValuesAsText("code").contains("COL.011"));
        assertTrue(noMatch.path("suppressedFindings").findValuesAsText("reason").contains("FIXED_TEXT_CALLBACK_NOT_MATCHED"));
    }
    @Test void inequalityIsTextOnlyInFixedMode()throws Exception{
        for(var sql:List.of("SELECT 'a!=b'","SELECT `a!=b` FROM t","CREATE TABLE t(c TEXT COMMENT '!=')","SELECT a != b FROM t")){
            var hits=item(sql,"--soar-rule-policy").path("findings").findParents("code").stream()
                    .filter(n->"STA.001".equals(n.path("code").asText())).toList();
            assertEquals(1,hits.size(),sql);assertEquals("L0",hits.get(0).path("severity").asText());
            var anchor=hits.get(0).path("locations").findParents("metric").stream()
                    .filter(n->"fixed_callback_text_anchor".equals(n.path("metric").asText())).findFirst().orElseThrow();
            assertEquals(sql.indexOf("!="),anchor.at("/span/start").asInt());
        }
        for(var sql:List.of("SELECT 1 /* != */","SELECT a <> b FROM t"))
            assertFalse(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("STA.001"));
        assertFalse(item("SELECT 'a!=b'").path("findings").findValuesAsText("code").contains("STA.001"));
    }
    @Test void dateCallbackMatchesTheFixedPrefixAndDoesNotInferArithmeticInsideText()throws Exception{
        for(var sql:List.of("SELECT 'log:2024-1-2'","SELECT 'id=24 - 1 - 2'","SELECT 2024-1-2")){
            var hits=item(sql,"--soar-rule-policy").path("findings").findParents("code").stream()
                    .filter(n->"LIT.002".equals(n.path("code").asText())).toList();
            assertEquals(1,hits.size(),sql);assertEquals("L4",hits.get(0).path("severity").asText());
            if(sql.contains("'")){
                var span=hits.get(0).at("/locations/0/span");assertTrue(span.has("start"));
                assertEquals(sql.contains("log")?":2024-1-2":"=24 - 1 - 2",sql.substring(span.get("start").asInt(),span.get("end").asInt()));
            }
        }
        for(var sql:List.of("SELECT '2024-1-2'","SELECT -2024-1-2","SELECT\n2024-1-2","SELECT 'x24-1-2'"))
            assertFalse(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("LIT.002"),sql);
        assertFalse(item("SELECT 'log:2024-1-2'").path("findings").findValuesAsText("code").contains("LIT.002"));
    }
    @Test void ipRuleUsesFixedTextNotColumnTypeOrAddressValidation()throws Exception{
        for(var sql:List.of("CREATE TABLE t(c INT COMMENT '1.2.3.4')","SELECT /* 中文 */ 'label ''1.2.3.4'''","SELECT '999.012.0.12345'")){
            var row=item(sql,"--soar-rule-policy");
            var hits=row.path("findings").findParents("code").stream().filter(n->"LIT.001".equals(n.path("code").asText())).toList();
            assertEquals(1,hits.size(),sql);assertEquals("L2",hits.get(0).path("severity").asText());
            var anchor=hits.get(0).path("locations").findParents("metric").stream()
                    .filter(n->"fixed_callback_text_anchor".equals(n.path("metric").asText())).findFirst().orElseThrow();
            var span=anchor.path("span");assertEquals(sql.contains("999")?"'999.012.0.123":"'1.2.3.4",sql.substring(span.get("start").asInt(),span.get("end").asInt()));
        }
        for(var sql:List.of("SELECT /* '1.2.3.4' */ 1","SELECT 'x1.2.3.4'"))
            assertFalse(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("LIT.001"));
        assertFalse(item("CREATE TABLE t(c INT COMMENT '1.2.3.4')").path("findings").findValuesAsText("code").contains("LIT.001"));
    }
    @Test void knownDialectRejectionsAreLocatedButNeverServerErrors()throws Exception{
        for(String sql:List.of("CREATE TEMPORARY TABLE scratch(id INT)","CREATE FUNCTION f(x INT) RETURNS INT RETURN x",
                "CREATE PROCEDURE p() SELECT 1","CREATE TRIGGER tr AFTER INSERT ON t FOR EACH ROW SET @n=1",
                "SELECT a INTO @v FROM t","SELECT a INTO OUTFILE 'private_file' FROM t",
                "SELECT t.* AS nope FROM t","USE db\nSELECT a FROM t")){
            var i=item(sql,"--soar-rule-policy");
            var error=i.path("findings").findParents("code").stream().filter(n->"ERR.000".equals(n.path("code").asText())).findFirst().orElseThrow(()->new AssertionError(sql));
            assertEquals("L8",error.path("severity").asText());assertEquals("FIXED_PARSER_GRAMMAR",error.path("basis").asText());
            assertFalse(error.path("observedServerError").asBoolean(true));assertFalse(error.has("mysqlErrno"));
            var loc=error.at("/locations/0/span");assertTrue(loc.path("end").asInt()>loc.path("start").asInt());
            assertFalse(i.toString().contains("private_file"));assertEquals("OFFLINE_MODE",i.at("/verification/reasonCode").asText());
        }
    }
    @Test void versionCommentMarkerInsideLiteralDoesNotHideAnIndependentGrammarFinding()throws Exception{
        var sql="SELECT '/*!not executable*/' INTO @v FROM t";
        var row=item(sql,"--soar-rule-policy");
        var err=row.path("findings").findParents("code").stream().filter(n->"ERR.000".equals(n.path("code").asText())).findFirst().orElseThrow();
        int start=err.at("/locations/0/span/start").asInt(),end=err.at("/locations/0/span/end").asInt();
        assertEquals("INTO",sql.substring(start,end));
        for(String q:List.of("SELECT /*!50000 a */ INTO @v FROM t","SELECT a INTO @v FROM t /*!50000 LIMIT 1 */"))
            assertFalse(item(q,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"));
    }
    @Test void parserDependentRulesRequireTheirOwnTreeAndRetainNativeEvidence()throws Exception{
        for(String sql:List.of("SELECT * FROM t WHERE a=b=c","SELECT t.* AS nope FROM t","SELECT * INTO @v FROM t LIMIT 1")){
            var i=item(sql,"--soar-rule-policy");assertFalse(i.path("findings").findValuesAsText("code").contains("COL.001"),sql);
            assertTrue(i.path("suppressedFindings").findValuesAsText("code").contains("COL.001"),sql);
        }
        assertTrue(item("SELECT * FROM t WHERE (a=b)=c","--soar-rule-policy").path("findings").findValuesAsText("code").contains("COL.001"));
        var insert=item("INSERT INTO dst(a) SELECT * FROM src","--soar-rule-policy");
        assertTrue(insert.path("findings").findValuesAsText("code").contains("COL.001"));
        assertFalse(item("INSERT INTO dst(a) SELECT count(*) FROM src","--soar-rule-policy").path("findings").findValuesAsText("code").contains("COL.001"));
    }
    @Test void ddlUsesRegisteredCallbackOnlyAndViewWarningIsNotAnIndexSuggestion()throws Exception{
        for(var q:List.of("CREATE VIEW v AS SELECT 1","CREATE OR REPLACE VIEW v AS SELECT 1")){
            var i=item(q,"--soar-rule-policy");assertTrue(i.path("findings").findValuesAsText("code").contains("KEY.002"));
            assertTrue(i.path("candidates").isEmpty());
        }
        for(var q:List.of("CREATE VIEW v AS SELECT 'primary key'","CREATE VIEW v AS SELECT 'unique index'"))
            assertFalse(item(q,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("KEY.002"));
        for(var c:List.of(List.of("CREATE UNIQUE INDEX wrong ON t(a)","STA.003"),List.of("CREATE TABLE t(a TEXT,b BLOB,c TEXT)","COL.007"))){
            var i=item(c.get(0),"--soar-rule-policy");
            assertFalse(i.path("findings").findValuesAsText("code").contains(c.get(1)));
            assertTrue(i.path("suppressedFindings").findValuesAsText("code").contains(c.get(1)));
        }
        assertTrue(item("ALTER TABLE t ADD UNIQUE INDEX wrong(a)","--soar-rule-policy").path("findings").findValuesAsText("code").contains("STA.003"));
    }
    @Test void identifiersLiteralsCommentsAndUnknownGrammarAreNotRejections()throws Exception{
        for(String sql:List.of("SELECT 'CREATE TEMPORARY TABLE t' AS msg FROM t","SELECT t.* FROM t","SELECT a*b AS c FROM t",
                "SELECT `into` FROM t","SELECT a /* INTO OUTFILE 'x' */ FROM t","USE `temporary`","CREATE TABLE t(id INT)","SHOW TABLES","NOT_A_MYSQL_FEATURE t"))
            assertFalse(item(sql,"--soar-rule-policy").path("findings").findValuesAsText("code").contains("ERR.000"),sql);
        assertFalse(item("SELECT a INTO @v FROM t").path("findings").findValuesAsText("code").contains("ERR.000"));
        var ignored=item("SELECT a INTO @v FROM t","--soar-rule-policy","--soar-ignore-rules","ERR.*");
        assertFalse(ignored.path("findings").findValuesAsText("code").contains("ERR.000"));
        assertTrue(ignored.path("suppressedFindings").findValuesAsText("code").contains("ERR.000"));
    }
}

package advisor.mysql;

import com.fasterxml.jackson.databind.*;
import advisor.core.MysqlAdvisor;
import advisor.core.TraditionalPlan;
import advisor.core.SelectRewriteSequence;
import advisor.core.StatementRewriteSequence;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class VerifyReleaseIT {
    static final ObjectMapper JSON=new ObjectMapper();
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void packagedCommands(String version)throws Exception {
        var dir=Files.createDirectories(Path.of("target","release-evidence",version));
        var jar=Path.of("target","mysql-plan-advisor-0.1-SNAPSHOT.jar").toAbsolutePath();
        boolean old=version.equals("8.0.20");
        try(var db=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("local-fixture")){
            if(old)db.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
            db.start();
            String sql="SELECT * FROM items WHERE YEAR(created)=1900";
            var file=Files.writeString(dir.resolve("query.sql"),sql);
            var plan=dir.resolve("plan.json");
            try(var admin=DriverManager.getConnection(db.getJdbcUrl(),"root",db.getPassword());var s=admin.createStatement()){
                DateRangeRewriteIT.prepare(admin);
                compareSeparateAndMergedAlter(s);
                verifyPrefixRepair(admin,s);
                verifyOfflineIndexPreview(admin,s);
                verifyIndexDirections(admin,s);
                s.execute("CREATE TABLE items(id INT PRIMARY KEY, created DATE)");
                for(int i=0;i<100;i++)s.executeUpdate("INSERT INTO items VALUES ("+i+",'2024-01-01')");
                s.execute("CREATE TABLE Drivers(state VARCHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin, col INT, col1 INT)");
                s.execute("INSERT INTO Drivers VALUES ('GA',1,0),('GA',0,2),('TX',0,2),('ga',1,2),('GA ',1,2),(NULL,1,2)");
                s.execute("CREATE TABLE or_terms(id INT PRIMARY KEY, v INT, label VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci)");
                s.execute("CREATE TABLE byte_keys(id INT PRIMARY KEY, bytes_key VARBINARY(16)) ENGINE=InnoDB");
                s.execute("INSERT INTO byte_keys VALUES (1,X'41'),(2,X'61'),(3,X'4100'),(4,X'41'),(5,NULL),(6,X'4120')");
                for(String table:List.of("typed_uq","nullable_uq")){
                    boolean nullable=table.equals("nullable_uq");
                    s.execute("CREATE TABLE "+table+"(day_key DATE NOT NULL, price DECIMAL(8,2) "+
                            (nullable?"NULL":"NOT NULL")+", UNIQUE KEY uq(day_key,price)) ENGINE=InnoDB");
                    s.executeUpdate("INSERT INTO "+table+" VALUES ('2024-02-29',1.25),('2024-02-29',1.26),('2024-03-01',1.25)");
                    if(nullable)s.executeUpdate("INSERT INTO "+table+" VALUES ('2024-03-01',NULL),('2024-03-01',NULL)");
                }
                s.executeUpdate("INSERT INTO or_terms VALUES (1,NULL,NULL),(2,2,'A'),(3,2,'a'),(4,3,'aa'),(5,5,'b'),(6,NULL,'A'),(7,2,NULL)");
                s.execute("CREATE TABLE `zz_audit``keys`(id INT PRIMARY KEY, label VARCHAR(32), KEY short_label(label(4)), KEY longer_label(label(12)), KEY covering(id,label)) ENGINE=InnoDB");
                s.execute("CREATE VIEW zz_audit_view AS SELECT id FROM `zz_audit``keys`");
                s.execute("CREATE TABLE wide_labels(k BIGINT, label VARCHAR(255), body TEXT, note TEXT, INDEX ix_body(body(191))) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                s.execute("CREATE TABLE star_l(lv INT, id INT, tag VARCHAR(8), dup VARCHAR(8)) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
                s.execute("CREATE TABLE star_r(dup VARCHAR(8), tag VARCHAR(8), id INT, rv INT) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
                s.execute("INSERT INTO star_l VALUES (11,1,'A','left'),(22,2,'B','other')");
                s.execute("INSERT INTO star_r VALUES ('right','a',1,31),('last','C',3,33)");
                if(!old)for(String table:List.of("star_l","star_r"))s.execute("ALTER TABLE "+table+" ADD hidden INT INVISIBLE DEFAULT 1");
                s.execute("CREATE TABLE t1 (id int, title text)");
                s.execute("CREATE TABLE t2 (id int, title text)");
                s.execute("INSERT INTO t1(id) VALUES(1),(2),(NULL)");
                s.execute("INSERT INTO t2(id) VALUES(1),(1),(NULL)");
                s.execute("CREATE TABLE lob_group LIKE t1");
                s.execute("ALTER TABLE lob_group ADD COLUMN (body LONGTEXT, payload BLOB, price DECIMAL(12,2)), ADD note VARCHAR(40)");
                s.execute("CREATE TABLE lob_control LIKE t1");
                s.execute("ALTER TABLE lob_control CHANGE COLUMN id body MEDIUMTEXT");
                s.execute("CREATE TABLE film(release_year YEAR)");
                s.execute("INSERT INTO film VALUES (2006),(2006),(2007),(NULL)");
                s.execute("CREATE TABLE compare_a(code VARCHAR(12) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci)");
                s.execute("INSERT INTO compare_a VALUES ('2.50'),('02.5'),('2.6'),(NULL)");
                s.execute("CREATE TABLE compare_b(code VARCHAR(12) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci, legacy VARCHAR(12) CHARACTER SET latin1)");
                s.execute("CREATE TABLE packed_keys(phase ENUM('z','a,b'), flags SET('r','w'), bits BIT(9), INDEX ix_phase(phase)) ENGINE=InnoDB");
                s.execute("INSERT INTO packed_keys VALUES ('a,b','r,w',257)");
                s.execute("ANALYZE TABLE items");
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'reader-fixture'");
                s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                SoarRewriteFixtureIT.prepare(s);
                if(!old)s.execute("SET GLOBAL explain_format='JSON'");
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));Files.writeString(dir.resolve("server.txt"),r.getString(1));}
                try(var r=s.executeQuery("EXPLAIN FORMAT=JSON "+sql)){assertTrue(r.next());Files.writeString(plan,r.getString(1));}
            }
            if(!old)try(var c=db.createConnection("");var s=c.createStatement();var r=s.executeQuery("SELECT @@SESSION.explain_format")){
                assertTrue(r.next());assertEquals("JSON",r.getString(1));
            }
            String url="jdbc:mysql://"+db.getHost()+":"+db.getMappedPort(3306)+"/fixture";
            // NULL does not add an NDV; A and a compare equal under the fixture collation.
            var sampler=new MysqlAdvisor();
            advisor.core.VerificationConnectionFactory isolated=()->DriverManager.getConnection(url,"reader","reader-fixture");
            DateRangeRewriteIT.compare(isolated,dir);
            SoarRewriteFixtureIT.verify(isolated,dir);
            var sampled=sampler.sampleIndexCandidates(isolated,
                    "SELECT * FROM or_terms WHERE label='a' AND v=2 AND id=7",advisor.core.AnalyzeOptions.DEFAULT,7,0);
            assertEquals(List.of(new advisor.core.SampledIndexes.UniqueColumn("or_terms","id")),sampled.uniqueColumns());
            assertEquals(List.of(new advisor.core.SampledIndexes.Count("or_terms","label",3,7),
                    new advisor.core.SampledIndexes.Count("or_terms","v",3,7)),sampled.samples());
            assertEquals(List.of("id","label","v"),sampled.indexCandidates().getFirst().columns());
            var truncated=sampler.sampleIndexCandidates(isolated,"SELECT * FROM or_terms WHERE v=2",advisor.core.AnalyzeOptions.DEFAULT,6,99);
            assertTrue(truncated.samples().isEmpty());assertFalse(truncated.warnings().isEmpty());
            assertEquals(List.of("v"),truncated.indexCandidates().getFirst().columns());
            // Reuse the same versioned container and SELECT-only grant (no extra image/sandbox).
            try(var reader=DriverManager.getConnection(url,"reader","reader-fixture")){
                verifyWritePreviews(reader);
                boolean autocommit=reader.getAutoCommit(),readOnly=reader.isReadOnly();
                int isolation=reader.getTransactionIsolation();
                try(var st=reader.createStatement()){
                    try(var rs=st.executeQuery("SELECT COUNT(*) FROM items WHERE 'a'")){
                        assertTrue(rs.next());assertEquals(0,rs.getInt(1));
                    }
                    try(var rs=st.executeQuery("SELECT 'a'!=1, 'a'='a', 'a'!='a'")){
                        assertTrue(rs.next());assertEquals(1,rs.getInt(1));assertEquals(1,rs.getInt(2));assertEquals(0,rs.getInt(3));
                    }
                    // GROUP BY resolves an input column before a same-named projection alias.
                    for(String alias:List.of("id","parity")){
                        String grouped="SELECT MOD(id,2) AS "+alias+", COUNT(*) FROM items GROUP BY "+alias;
                        var findings=new MysqlAdvisor().reviewGroupByAliases(reader,grouped);
                        assertEquals(alias.equals("parity")?1:0,findings.size());
                        if(!findings.isEmpty()){
                            assertEquals("CLA.010",findings.getFirst().code());
                            assertEquals("parity",findings.getFirst().evidence().getFirst().value());
                        }
                        try(var rs=st.executeQuery(grouped)){
                            int groups=0;
                            while(rs.next()){groups++;assertEquals(alias.equals("id")?1:50,rs.getInt(2));}
                            assertEquals(alias.equals("id")?100:2,groups);
                        }
                    }
                }
                var sdk=new MysqlAdvisor();
                verifyOuterJoinFilter(reader,sdk);
                verifyGroupedHaving(reader,sdk);
                for(boolean includeNull:List.of(false,true)){
                    String sqlHaving="SELECT id,v FROM or_terms HAVING v NOT IN (3"+(includeNull?",NULL":"")+") ORDER BY id";
                    for(String q:List.of(sqlHaving,sdk.pushHaving(sqlHaving).candidateSql())){
                        var ids=new ArrayList<Integer>();
                        try(var st=reader.createStatement();var rs=st.executeQuery(q)){while(rs.next())ids.add(rs.getInt(1));}
                        assertEquals(includeNull?List.of():List.of(2,3,5,7),ids);
                    }
                }
                verifyMembershipMultiplicity(reader,sdk);
                verifyFixedMembership(reader,sdk);
                MembershipReferenceEffects.verify(jar,dir,version,url,reader,sdk);
                verifyBooleanFilters(reader,sdk);
                verifyUnionParentheses(reader,sdk);
                verifyMergedStar(reader,sdk,old);
                verifyCountLabels(reader,sdk);
                verifyOuterUnionCounts(reader,sdk);
                verifyTypedUniqueDistinct(reader,sdk);
                var schemaPage=sdk.reviewSchemaIndexes(reader,null,"zz_audit",1);
                assertEquals("fixture",schemaPage.schema());assertNull(schemaPage.nextAfter(),"views must not be paged as base tables");
                var auditKeys=schemaPage.tables().getFirst();assertEquals("fixture.zz_audit`keys",auditKeys.table());
                assertTrue(auditKeys.overlaps().stream().anyMatch(o->o.shorter().equals("short_label") &&
                        o.other().equals("longer_label") && o.kind()==advisor.core.ExistingIndexReport.Kind.PART_PREFIX &&
                        Integer.valueOf(4).equals(o.shorterParts().getFirst().prefixLength())));
                assertTrue(auditKeys.constraintOverlaps().stream().anyMatch(o->o.shorter().equals("PRIMARY") && o.other().equals("covering")));

                for(String clause:List.of("GROUP BY","ORDER BY")){
                    String code=clause.equals("GROUP BY")?"GRP.001":"CLA.005";
                    var expectedDistinct=Map.of("release_year='2006'",1,"release_year IN ('2006')",1,
                            "release_year IN ('2006','2007')",2,"release_year IS NULL",1,"release_year IS NOT NULL",2);
                    for(var entry:expectedDistinct.entrySet()){
                        String pred=entry.getKey();int distinct=entry.getValue();
                        String grouped="SELECT release_year FROM film WHERE "+pred+" "+clause+" release_year";
                        var rr=sdk.analyze(reader,grouped,advisor.core.AnalyzeOptions.DEFAULT);
                        assertEquals(distinct==1,rr.findings().stream().anyMatch(h->code.equals(h.code())));
                        try(var st=reader.createStatement();var rows=st.executeQuery(grouped)){
                            var keys=new HashSet<String>();while(rows.next())keys.add(rows.getString(1));
                            assertEquals(distinct,keys.size());
                            if(pred.equals("release_year IS NULL"))assertTrue(keys.contains(null));
                        }
                    }
                }
                for(String clause:List.of("GROUP BY","ORDER BY")){
                    String grouped="SELECT release_year AS selected_year FROM film WHERE release_year=2006 "+clause+" selected_year";
                    var rr=sdk.analyze(reader,grouped,advisor.core.AnalyzeOptions.DEFAULT);
                    assertTrue(rr.findings().stream().anyMatch(f->f.code().equals(clause.equals("GROUP BY")?"GRP.001":"CLA.005") &&
                            f.evidence().stream().anyMatch(e->e.metric().equals("projection_source"))));
                    try(var st=reader.createStatement();var rows=st.executeQuery(grouped)){
                        int count=0;while(rows.next()){assertEquals("2006",rows.getString(1).substring(0,4));count++;}
                        assertEquals(clause.equals("GROUP BY")?1:2,count);
                    }
                }
                verifyFractionalComparisons(reader,sdk);
                String incompatible="SELECT * FROM compare_a a JOIN compare_b b ON a.code=b.code";
                var mismatch=sdk.reviewComparisons(reader,incompatible);
                assertEquals(1,mismatch.findings().size());var hit=mismatch.findings().getFirst();
                assertEquals("ARG.003",hit.code());
                assertTrue(hit.evidence().stream().anyMatch(e->e.metric().equals("rightCollation") && e.value().equals("utf8mb4_unicode_ci")));
                assertEquals(1267,assertThrows(java.sql.SQLException.class,()->sdk.explain(reader,incompatible)).getErrorCode());
                var compatible=sdk.analyze(reader,"SELECT * FROM compare_a a JOIN compare_b b ON a.code=b.legacy",advisor.core.AnalyzeOptions.DEFAULT);
                assertTrue(compatible.findings().stream().anyMatch(h->h.code().equals("ARG.003") && h.evidence().stream()
                        .anyMatch(e->e.metric().equals("rightCharset") && e.value().equals("latin1"))));
                assertTrue(compatible.indexCandidates().isEmpty());
                var lobLimits=new advisor.core.ReviewLimits(Map.of(advisor.core.ReviewLimits.Limit.LOB_COLUMNS,1));
                assertEquals("COL.007",sdk.reviewAlterLobCount(reader,"alter table t1 add column other text;",lobLimits).getFirst().code());
                assertTrue(sdk.reviewAlterLobCount(reader,"alter table t2 add column col varchar(10);",lobLimits).isEmpty());
                var grouped=sdk.reviewAlterLobCount(reader,"ALTER TABLE t1 ADD COLUMN (body LONGTEXT, payload BLOB, price DECIMAL(12,2)), ADD note VARCHAR(40)",lobLimits).getFirst();
                try(var st=reader.createStatement();var rs=st.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='lob_group' AND data_type IN ('text','longtext','blob')")){
                    assertTrue(rs.next());assertEquals(3,rs.getInt(1));assertEquals(rs.getInt(1),grouped.evidence().getFirst().value());
                }
                var projected=sdk.reviewAlterLobCount(reader,"ALTER TABLE t1 CHANGE COLUMN id body MEDIUMTEXT",lobLimits).getFirst();
                try(var st=reader.createStatement();var rs=st.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='lob_control' AND data_type IN ('text','mediumtext')")){
                    assertTrue(rs.next());assertEquals(2,rs.getInt(1));assertEquals(rs.getInt(1),projected.evidence().getFirst().value());
                }
                try(var st=reader.createStatement();var rs=st.executeQuery("SELECT id FROM t1 LIMIT 0")){
                    assertEquals("id",rs.getMetaData().getColumnName(1)); // the reviewed source stayed unchanged
                }
                var tight=new advisor.core.AnalyzeOptions(1,10,99,2,3);
                var packed=sdk.analyze(reader,"SELECT * FROM packed_keys WHERE flags='r,w' AND bits=257",tight).indexCandidates().getFirst();
                assertEquals(List.of("flags","bits"),packed.columns());assertTrue(packed.prefixLengths().isEmpty());
                assertFalse(packed.validation().contains("键宽未评估"));
                for(String condition:List.of("phase='a,b'","phase>'a'"))
                    assertTrue(sdk.analyze(reader,"SELECT * FROM packed_keys WHERE "+condition,tight).indexCandidates().isEmpty());
                var candidate=sdk.analyze(reader,"SELECT * FROM wide_labels WHERE k=1 AND label='x'",advisor.core.AnalyzeOptions.DEFAULT)
                        .indexCandidates().getFirst();
                assertEquals(List.of("k","label"),candidate.columns());
                assertEquals(Map.of("label",191),candidate.prefixLengths());
                assertEquals(Map.of("note",191),sdk.analyze(reader,"SELECT * FROM wide_labels WHERE note='x'",advisor.core.AnalyzeOptions.DEFAULT)
                        .indexCandidates().getFirst().prefixLengths());
                assertTrue(sdk.analyze(reader,"SELECT * FROM wide_labels WHERE body='x'",advisor.core.AnalyzeOptions.DEFAULT)
                        .indexCandidates().isEmpty(),"existing TEXT prefix should suppress a matching candidate");
                var tabular=new MysqlAdvisor().explainTraditional(reader,sql,TraditionalPlan.Options.DEFAULT,
                        new TraditionalPlan.Capture(true,true,9999));
                assertTrue(tabular.rows().stream().anyMatch(row->"items".equals(row.get("table"))));
                assertTrue(tabular.session().unavailable().isEmpty());
                assertTrue(tabular.session().warnings().stream().anyMatch(w->w.code()==1003));
                assertTrue(tabular.session().lastQueryCost()>=0);
                assertEquals(autocommit,reader.getAutoCommit());assertEquals(readOnly,reader.isReadOnly());
                assertEquals(isolation,reader.getTransactionIsolation());assertFalse(reader.isClosed());
            }
            try(var reader=DriverManager.getConnection(url,"reader","reader-fixture")){
                reader.setReadOnly(true);reader.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);reader.setAutoCommit(false);
                String before="SELECT id FROM or_terms WHERE (v=2 OR id=4 OR v IN (2,5)) AND (label='a' OR label IN ('aa','A')) ORDER BY id";
                var seq=new MysqlAdvisor().rewriteSelect(reader,before,Set.of(SelectRewriteSequence.Rule.OR_TO_IN));
                var step=seq.steps().getFirst().candidate().orElseThrow();
                assertEquals(2,step.evidence().size());
                for(String query:List.of(before,step.candidateSql())){
                    var rows=new ArrayList<Integer>();
                    try(var st=reader.createStatement();var rs=st.executeQuery(query)){while(rs.next())rows.add(rs.getInt(1));}
                    assertEquals(List.of(2,3,4),rows);
                }
                String nullList="SELECT id FROM or_terms WHERE v IN (NULL,2) OR v=3 ORDER BY id";
                var merged=new MysqlAdvisor().rewriteSelect(reader,nullList,Set.of(SelectRewriteSequence.Rule.OR_TO_IN));
                for(String query:List.of(nullList,merged.candidateSql().orElseThrow())){
                    var ids=new ArrayList<Integer>();
                    try(var st=reader.createStatement();var rs=st.executeQuery(query)){while(rs.next())ids.add(rs.getInt(1));}
                    assertEquals(List.of(2,3,4,7),ids);
                }
                reader.rollback();
            }
            for(String cmd:List.of("inspect","analyze","verify")){
                var args=new ArrayList<>(List.of(cmd,"--sql-file",file.toString(),"--format","json"));
                if(cmd.equals("inspect"))args.addAll(List.of("--explain-file",plan.toString()));
                else args.addAll(List.of("--url",url,"--user","reader","--password-stdin"));
                var report=run(jar,dir,cmd,args,true);
                checkCliEvidence(cmd,sql,report);
            }
            var heavy=Files.writeString(dir.resolve("timeout.sql"),"SELECT a.id FROM items a,items b,items c,items d WHERE a.id<d.id");
            run(jar,dir,"timeout",List.of("verify","--url",url,"--user","reader","--password-stdin","--sql-file",heavy.toString(),"--format","json","--timeout","1ms"),false);
        }
    }
    /** Assert locations against the input SQL or the serialized plan, not just the presence of a path. */
    private static void checkCliEvidence(String cmd,String original,JsonNode report){
        String expectedCode=cmd.equals("verify")?"ESTIMATE_ACTUAL_DIVERGENCE":"NON_SARGABLE_PREDICATE";
        var matching=new ArrayList<JsonNode>();
        for(var finding:report.required("findings"))if(expectedCode.equals(finding.path("code").asText()))matching.add(finding);
        assertEquals(1,matching.size(),expectedCode);
        var metrics=new HashMap<String,JsonNode>();
        for(var ev:matching.getFirst().required("evidence"))
            assertNull(metrics.put(ev.required("metric").textValue(),ev),"duplicate evidence metric");
        if(cmd.equals("verify")){
            var root=report.required("plan").required("root");
            assertEquals("root",root.required("path").textValue());
            assertEquals(0d,root.required("actualRowsPerLoop").doubleValue());
            var fields=Map.of("estimated_rows_per_loop","estimatedRowsPerLoop","actual_rows_per_loop","actualRowsPerLoop","loops","loops");
            for(var f:fields.entrySet()){
                var ev=metrics.get(f.getKey());assertNotNull(ev,f.getKey());
                assertEquals(root.get("path"),ev.required("path"));
                assertEquals(f.getKey().equals("loops")?"loops":"rows/loop",ev.required("unit").textValue());
                assertTrue(root.required(f.getValue()).isNumber());assertTrue(ev.required("value").isNumber());
                assertEquals(root.get(f.getValue()).doubleValue(),ev.get("value").doubleValue());
            }
            return;
        }
        var predicate=metrics.get("predicate");assertNotNull(predicate);
        var span=predicate.required("span");
        String fragment="YEAR(created)=1900";
        assertEquals(original.indexOf(fragment),span.required("start").intValue());
        assertEquals(original.indexOf(fragment)+fragment.length(),span.required("end").intValue());
        assertEquals(fragment,predicate.required("value").textValue());assertEquals("sql",predicate.required("unit").textValue());
        var block=metrics.get("blockId");assertNotNull(block);assertEquals(span,block.required("span"));
        assertEquals("block",block.required("unit").textValue());assertEquals(0,block.required("value").intValue());
        var candidates=report.required("rewriteCandidates");assertTrue(candidates.isArray());
        if(cmd.equals("inspect")){assertTrue(candidates.isEmpty());return;}
        assertEquals(1,candidates.size());var candidate=candidates.get(0);
        assertEquals(span,candidate.required("sourceSpan"));
        assertEquals("YEAR_EQ_TO_RANGE",candidate.required("ruleCode").textValue());
        assertEquals("PENDING_VALIDATION",candidate.required("status").textValue());
        assertEquals(original.replace(fragment,"(created >= '1900-01-01' AND created < '1901-01-01')"),
                candidate.required("candidateSql").textValue());
    }
    private static void verifyMergedStar(Connection reader,MysqlAdvisor sdk,boolean old)throws SQLException{
        var tails=new ArrayList<>(List.of("star_l l LEFT JOIN star_r r USING(tag,id) ORDER BY l.id",
                "star_l l RIGHT JOIN star_r r USING(tag,id) ORDER BY r.id",
                "star_l l NATURAL RIGHT JOIN star_r r ORDER BY r.id",
                "star_l l JOIN star_l r USING(id) JOIN star_r z ON r.id=z.id ORDER BY r.id"));
        if(!old)tails.add("star_l l JOIN star_r r USING(hidden) ORDER BY l.id,r.id");
        for(var tail:tails){
            String sql="SELECT * FROM "+tail;
            var snapshots=new ArrayList<List<List<String>>>();
            for(var query:List.of(sql,sdk.expandSelectStar(reader,sql).candidateSql())){
                var snapshot=new ArrayList<List<String>>();
                try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                    var md=rs.getMetaData();
                    var labels=new ArrayList<String>();var types=new ArrayList<String>();
                    for(int i=1;i<=md.getColumnCount();i++){labels.add(md.getColumnLabel(i));types.add(md.getColumnTypeName(i));}
                    snapshot.add(labels);snapshot.add(types);
                    while(rs.next()){
                        var row=new ArrayList<String>();for(int i=1;i<=md.getColumnCount();i++)row.add(rs.getString(i));
                        snapshot.add(row);
                    }
                }
                assertTrue(snapshot.size()>2);snapshots.add(snapshot);
            }
            assertEquals(snapshots.getFirst(),snapshots.getLast(),tail);
        }
    }
    private static void verifyCountLabels(Connection reader,MysqlAdvisor sdk)throws SQLException{
        for(boolean empty:List.of(false,true)){
            String sql="SELECT cOuNt( x.id ), COUNT(x.id) AS named, COUNT(x.v), cOuNt( x.id ) FROM or_terms x"+
                    (empty?" WHERE x.id>999":"");
            var result=sdk.rewriteCountStar(reader,sql);
            assertEquals(3,result.evidence().size());
            List<String> originalLabels=null;
            for(String query:List.of(sql,result.candidateSql())){
                try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                    var labels=new ArrayList<String>();var md=rs.getMetaData();
                    for(int i=1;i<=md.getColumnCount();i++)labels.add(md.getColumnLabel(i));
                    if(originalLabels==null)originalLabels=labels;else assertEquals(originalLabels,labels);
                    assertEquals(4,labels.size());assertEquals(labels.getFirst(),labels.getLast());
                    assertTrue(rs.next());
                    assertEquals(empty?List.of(0L,0L,0L,0L):List.of(7L,7L,5L,7L),
                            List.of(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4)));
                    assertFalse(rs.next());
                }
            }
        }
    }
    private static void verifyOuterUnionCounts(Connection reader,MysqlAdvisor sdk)throws SQLException{
        for(boolean empty:List.of(false,true)){
            String filtered="SELECT COUNT(r.v) AS n FROM items l LEFT JOIN or_terms r ON l.id=r.id WHERE r.v IS NOT NULL"+
                    (empty?" AND l.id>999":"");
            var rewrite=sdk.rewriteCountStar(reader,filtered);
            assertEquals(filtered.replace("COUNT(r.v)","COUNT(*)"),rewrite.candidateSql());
            for(var q:List.of(filtered,rewrite.candidateSql())){
                try(var st=reader.createStatement();var r=st.executeQuery(q)){
                    assertEquals("n",r.getMetaData().getColumnLabel(1));
                    assertTrue(r.next());assertEquals(empty?0:5,r.getLong(1));assertFalse(r.next());
                }
            }
        }
        String projection="SELECT COUNT(l.id) AS n_l, COUNT(r.id) AS n_r FROM items l ";
        String right=" JOIN or_terms r ON l.id=r.id AND l.id=1";
        String sql=projection+"LEFT"+right+" UNION ALL "+projection+"RIGHT"+right;
        var candidate=sdk.rewriteCountStar(reader,sql);
        assertEquals(List.of("l.id","r.id"),candidate.evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        for(String query:List.of(sql,candidate.candidateSql())){
            var counts=new HashMap<List<Long>,Integer>();
            try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                assertEquals("n_l",rs.getMetaData().getColumnLabel(1));
                assertEquals("n_r",rs.getMetaData().getColumnLabel(2));
                while(rs.next())counts.merge(List.of(rs.getLong(1),rs.getLong(2)),1,Integer::sum);
            }
            assertEquals(Map.of(List.of(100L,1L),1,List.of(1L,7L),1),counts);
        }
    }
    private static void verifyTypedUniqueDistinct(Connection reader,MysqlAdvisor sdk)throws SQLException{
        String sql="SELECT DISTINCT * FROM typed_uq ORDER BY day_key,price";
        String candidate=sdk.removeDistinctStar(reader,sql).candidateSql();
        for(String query:List.of(sql,candidate)){
            var rows=new ArrayList<String>();
            try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                while(rs.next())rows.add(rs.getString(1)+":"+rs.getBigDecimal(2).toPlainString());
            }
            assertEquals(List.of("2024-02-29:1.25","2024-02-29:1.26","2024-03-01:1.25"),rows);
        }
        String nullable=sql.replace("typed_uq","nullable_uq");
        assertThrows(IllegalArgumentException.class,()->sdk.removeDistinctStar(reader,nullable));
        // Two actual rows share (same day, NULL); removing DISTINCT would add a row.
        try(var st=reader.createStatement();var rs=st.executeQuery("SELECT (SELECT COUNT(*) FROM nullable_uq),"+
                "(SELECT COUNT(*) FROM (SELECT DISTINCT * FROM nullable_uq) AS d)")){
            assertTrue(rs.next());assertEquals(5,rs.getInt(1));assertEquals(4,rs.getInt(2));
        }
    }
    private static void verifyUnionParentheses(Connection reader,MysqlAdvisor sdk)throws Exception{
        try(var stream=VerifyReleaseIT.class.getResourceAsStream("/fixtures/parens-union-semantics.json");
            var st=reader.createStatement()){
            for(var c:JSON.readTree(Objects.requireNonNull(stream))){
                String sql=c.required("sql").asText();
                String candidate=sdk.removePredicateParentheses(sql).candidateSql();
                assertNotEquals(sql,candidate);
                for(String q:List.of(sql,candidate)){
                    if(c.has("mysqlError")){
                        var err=assertThrows(SQLException.class,()->{try(var rs=st.executeQuery(q)){rs.next();}});
                        assertEquals(c.required("mysqlError").intValue(),err.getErrorCode(),q);
                        continue;
                    }
                    var rows=JSON.createArrayNode();
                    try(var rs=st.executeQuery(q)){
                        assertEquals("k",rs.getMetaData().getColumnLabel(1));
                        while(rs.next()){
                            int v=rs.getInt(1);
                            if(rs.wasNull())rows.addNull();else rows.add(v);
                        }
                    }
                    assertEquals(c.required("rows"),rows,q);
                }
            }
        }
    }
    private static void verifyBooleanFilters(Connection reader,MysqlAdvisor sdk)throws SQLException{
        var all=List.of(1,2,3,4,5,6,7);
        var expected=Map.of("1=1 OR 2=3",all,"1=1 AND 3=3 OR 2=3",all,"NULL AND TRUE",List.<Integer>of(),
                "'a'='a' OR ('b'='b' AND label='b')",all,
                "18446744073709551615>18446744073709551614 AND v=2",List.of(2,3,7),
                "(0 OR v=2) AND (TRUE AND label IS NULL)",List.of(7),
                "('a'='a' OR 'b'='b') AND v=2",List.of(2,3,7));
        for(var entry:expected.entrySet()){
            String sql="SELECT id FROM or_terms WHERE "+entry.getKey()+" ORDER BY id";
            for(String q:List.of(sql,sdk.removeTrueFilters(sql).candidateSql())){
                var ids=new ArrayList<Integer>();
                try(var st=reader.createStatement();var rs=st.executeQuery(q)){while(rs.next())ids.add(rs.getInt(1));}
                assertEquals(entry.getValue(),ids,q);
            }
        }
        String sql="SELECT id FROM or_terms WHERE (1=0 OR v=?) AND (TRUE AND id>=?) ORDER BY id";
        for(String q:List.of(sql,sdk.removeTrueFilters(sql).candidateSql())){
            try(var st=reader.prepareStatement(q)){
                st.setInt(1,2);st.setInt(2,3);var ids=new ArrayList<Integer>();
                try(var rs=st.executeQuery()){while(rs.next())ids.add(rs.getInt(1));}
                assertEquals(List.of(3,7),ids);
            }
        }
    }
    // NoEnv is deliberately independent of reality; the metadata-backed SDK must not
    // repeat the same suggestion after the harness creates the visible index.
    private static void verifyFractionalComparisons(Connection reader,MysqlAdvisor sdk)throws SQLException{
        // Separate harness queries illustrate why the advisor does not silently add quotes.
        for(String value:List.of("2.50","25E-1","'2.50'")){
            String sql="SELECT code FROM compare_a WHERE code="+value;
            var hits=sdk.reviewComparisons(reader,sql).findings();
            boolean numeric=!value.startsWith("'");
            if(numeric){
                assertEquals(1,hits.size());assertEquals("IMPLICIT_NUMERIC_COMPARISON",hits.getFirst().code());
                assertTrue(hits.getFirst().evidence().stream().anyMatch(e->e.metric().equals("literalFamily") &&
                        sql.substring(e.span().start(),e.span().end()).equals(value)));
            }else assertTrue(hits.isEmpty());
            try(var st=reader.createStatement();var rows=st.executeQuery(sql)){
                var codes=new HashSet<String>();while(rows.next())codes.add(rows.getString(1));
                assertEquals(numeric?Set.of("2.50","02.5"):Set.of("2.50"),codes);
            }
        }
    }
    private static void verifyIndexDirections(Connection admin,Statement st)throws SQLException{
        st.execute("CREATE TABLE dir_fixture (tenant INT, day_id INT, seq INT, INDEX ix_mix(tenant,day_id DESC,seq ASC)) ENGINE=InnoDB");
        var sdk=new MysqlAdvisor();
        var options=advisor.core.AnalyzeOptions.DEFAULT;
        String sql="SELECT * FROM dir_fixture WHERE tenant=1 ORDER BY day_id DESC,seq DESC";
        assertEquals(List.of("tenant","day_id","seq"),sdk.analyze(admin,sql,options).indexCandidates().getFirst().columns());
        // Fixed tenant may use either direction; both variable parts can be traversed in reverse.
        st.execute("ALTER TABLE dir_fixture ADD INDEX ix_uniform(tenant DESC,day_id,seq)");
        assertTrue(sdk.analyze(admin,sql,options).indexCandidates().isEmpty());
    }
    private static void verifyOfflineIndexPreview(Connection admin,Statement st)throws SQLException{
        st.execute("CREATE TABLE noenv_fixture(id INT PRIMARY KEY, length INT)");
        st.executeUpdate("INSERT INTO noenv_fixture VALUES(1,86),(2,80),(3,NULL)");
        String sql="SELECT id FROM noenv_fixture WHERE length=86";
        var sdk=new MysqlAdvisor();
        var hint=sdk.inspectIndexHints(sql).getFirst();
        assertEquals("SCHEMA_UNVERIFIED",hint.status());
        assertEquals(List.of("length"),sdk.analyze(admin,sql,advisor.core.AnalyzeOptions.DEFAULT).indexCandidates().getFirst().columns());
        String update="UPDATE noenv_fixture SET length=99 WHERE length=86";
        var opts=advisor.core.AnalyzeOptions.DEFAULT;
        assertEquals(List.of("length"),sdk.reviewMutationIndexes(admin,update,opts).indexCandidates().getFirst().columns());
        st.execute("CREATE TEMPORARY TABLE noenv_fixture(length VARCHAR(20))");
        try{
            var hidden=sdk.reviewMutationIndexes(admin,update,opts);
            assertTrue(hidden.indexCandidates().isEmpty());assertFalse(hidden.warnings().isEmpty());
        }finally{st.execute("DROP TEMPORARY TABLE noenv_fixture");}
        var writeHints=sdk.inspectMutationIndexHints(update);
        assertEquals(1,writeHints.size());assertEquals(hint.ddlPreview(),writeHints.getFirst().ddlPreview());
        assertEquals(update.lastIndexOf("length"),writeHints.getFirst().evidence().getFirst().span().start());
        try(var rows=st.executeQuery(sql)){
            assertTrue(rows.next());assertEquals(1,rows.getInt(1));assertFalse(rows.next());
        }
        st.execute(hint.ddlPreview()); // disposable test fixture only
        try(var rs=st.executeQuery("SHOW INDEX FROM noenv_fixture WHERE Key_name='length'")){
            assertTrue(rs.next());assertEquals("length",rs.getString("Column_name"));assertFalse(rs.next());
        }
        assertTrue(sdk.reviewMutationIndexes(admin,update,opts).indexCandidates().isEmpty());
        assertEquals(List.of(hint),sdk.inspectIndexHints(sql));
        assertTrue(sdk.analyze(admin,sql,advisor.core.AnalyzeOptions.DEFAULT).indexCandidates().isEmpty());
    }
    // This release harness explicitly applies a non-equivalent repair in a disposable database.
    private static void verifyPrefixRepair(Connection admin,Statement setup)throws SQLException{
        setup.execute("CREATE TABLE write_prefix(id INT PRIMARY KEY, qty INT NOT NULL DEFAULT 7)");
        var sdk=new MysqlAdvisor();
        for(String verb:List.of("INSERT","REPLACE")){
            if(verb.equals("REPLACE"))setup.executeUpdate("UPDATE write_prefix SET qty=99 WHERE id=1");
            String sql=verb+" INTO write_prefix VALUES(1)";
            assertEquals(1136,assertThrows(SQLException.class,()->setup.executeUpdate(sql)).getErrorCode());
            assertThrows(IllegalArgumentException.class,()->sdk.nameInsertColumns(admin,sql));
            var preview=sdk.previewInsertPrefix(admin,sql,List.of("id"));
            assertEquals("WRITE_REPAIR_PREVIEW_ONLY",preview.status());
            try(var r=setup.executeQuery("SELECT COUNT(*),MAX(qty) FROM write_prefix")){
                assertTrue(r.next());assertEquals(verb.equals("INSERT")?0:1,r.getInt(1));
                if(verb.equals("REPLACE"))assertEquals(99,r.getInt(2));
            }
            setup.executeUpdate(preview.candidateSql());
            try(var r=setup.executeQuery("SELECT id,qty FROM write_prefix")){
                assertTrue(r.next());assertEquals(1,r.getInt(1));assertEquals(7,r.getInt(2));assertFalse(r.next());
            }
        }
    }
    // The fixture contains only public SELECTs, but the file itself is never execution authority.
    private static void verifyFixedMembership(Connection reader,MysqlAdvisor sdk)throws Exception{
        var lines=Files.readAllLines(Path.of("benchmarks/business-sql/parity/direct/subquery-join.jsonl"));
        var expected=List.of(List.of("1"),List.<String>of(),List.of("2","NULL"));
        var fixed=List.of("select t1.* from t1, t2 where t1.id = t2.id",
                "select t1.* from t1 where t1.id = t2.id",
                "select * from t1 where not exists (select id from t2 where t1.id = t2.id)");
        var inputs=List.of("SELECT * FROM t1 WHERE id IN (SELECT id FROM t2);",
                "SELECT * FROM t1 WHERE id NOT IN (SELECT id FROM t2);",
                "SELECT * FROM t1 WHERE NOT EXISTS (SELECT id FROM t2 WHERE t1.id=t2.id);");
        assertEquals(inputs.size(),lines.size());
        for(int i=0;i<inputs.size();i++){
            var row=JSON.readTree(lines.get(i));assertEquals(inputs.get(i),row.path("input").asText());
            assertEquals(fixed.get(i),row.path("fixed").asText());
            for(String q:List.of(inputs.get(i),sdk.joinMembership(reader,inputs.get(i)).candidateSql()))
                assertEquals(expected.get(i),fixedMembershipIds(reader,q));
            if(i==1){
                String invalid=fixed.get(i);
                assertEquals(1054,assertThrows(SQLException.class,()->fixedMembershipIds(reader,invalid)).getErrorCode());
            }else assertEquals(i==0?List.of("1","1"):expected.get(i),fixedMembershipIds(reader,fixed.get(i)));
        }
    }
    private static List<String> fixedMembershipIds(Connection reader,String sql)throws SQLException{
        var rows=new ArrayList<String>();
        try(var st=reader.createStatement();var r=st.executeQuery(sql)){
            assertEquals(2,r.getMetaData().getColumnCount());assertEquals("id",r.getMetaData().getColumnLabel(1));
            assertEquals("title",r.getMetaData().getColumnLabel(2));
            while(r.next()){rows.add(Objects.toString(r.getObject(1),"NULL"));assertNull(r.getObject(2));}
        }
        Collections.sort(rows);return rows;
    }
    private static void verifyMembershipMultiplicity(Connection reader,MysqlAdvisor sdk)throws SQLException{
        for(boolean negative:List.of(false,true)){
            String original="SELECT o.id FROM byte_keys o WHERE o.bytes_key "+(negative?"NOT ":"")+
                    "IN (SELECT i.bytes_key FROM byte_keys i WHERE i.id IN (1,4)) ORDER BY o.id";
            for(var query:List.of(original,sdk.joinMembership(reader,original).candidateSql())){
                var ids=new ArrayList<Integer>();
                try(var st=reader.createStatement();var r=st.executeQuery(query)){while(r.next())ids.add(r.getInt(1));}
                assertEquals(negative?List.of(2,3,6):List.of(1,4),ids);
            }
        }
        for(boolean empty:List.of(false,true))for(boolean negated:List.of(false,true)){
            String sql="SELECT o.id FROM or_terms o WHERE (o.id,o.v) "+(negated?"NOT ":"")+
                    "IN (SELECT i.id,i.v FROM or_terms i WHERE "+(empty?"i.id=99":"i.id IN (1,3,7)")+") ORDER BY o.id";
            for(String q:List.of(sql,sdk.joinMembership(reader,sql).candidateSql())){
                var ids=new ArrayList<Integer>();
                try(var st=reader.createStatement();var rs=st.executeQuery(q)){while(rs.next())ids.add(rs.getInt(1));}
                // (1,NULL) blocks id 1 only: every different id is definitely unequal on the first component.
                assertEquals(empty?(negated?List.of(1,2,3,4,5,6,7):List.of()):
                        (negated?List.of(2,4,5,6):List.of(3,7)),ids);
            }
        }
        for(boolean composite:List.of(false,true))for(boolean negated:List.of(false,true)){
            String original="SELECT o.id FROM or_terms o WHERE "+(negated?"NOT ":"")+
                    "EXISTS (SELECT 1 FROM or_terms i WHERE o.v=i.v"+(composite?" AND i.id=o.id":"")+
                    " AND (i.id=3 OR i.id>=6)) ORDER BY o.id";
            for(String q:List.of(original,sdk.joinMembership(reader,original).candidateSql())){
                var ids=new ArrayList<Integer>();
                try(var st=reader.createStatement();var rs=st.executeQuery(q)){while(rs.next())ids.add(rs.getInt(1));}
                var matches=composite?List.of(3,7):List.of(2,3,7);
                var misses=composite?List.of(1,2,4,5,6):List.of(1,4,5,6);
                assertEquals(negated?misses:matches,ids);
            }
        }
        // Inner rows 3 and 7 both match v=2; other selected keys include NULL.
        String filter=" FROM or_terms o WHERE o.v IN (SELECT i.v FROM or_terms i WHERE i.id=3 OR i.id>=6) ORDER BY o.id";
        for(String projection:List.of("o.v","*","DISTINCT o.v")){
            String original="SELECT "+projection+(projection.startsWith("DISTINCT")?filter.replace("ORDER BY o.id","ORDER BY o.v"):filter);
            var expected=projection.equals("*")?List.of("2:2:A","3:2:a","7:2:null"):projection.startsWith("DISTINCT")?List.of("2"):List.of("2","2","2");
            for(String q:List.of(original,sdk.joinMembership(reader,original).candidateSql())){
                var rows=new ArrayList<String>();
                try(var st=reader.createStatement();var rs=st.executeQuery(q)){
                    var md=rs.getMetaData();var labels=new ArrayList<String>();
                    for(int i=1;i<=md.getColumnCount();i++)labels.add(md.getColumnLabel(i));
                    assertEquals(projection.equals("*")?List.of("id","v","label"):List.of("v"),labels);
                    while(rs.next()){
                        var row=new StringJoiner(":");
                        for(int i=1;i<=md.getColumnCount();i++)row.add(String.valueOf(rs.getString(i)));
                        rows.add(row.toString());
                    }
                }
                assertEquals(expected,rows,q);
            }
        }
        var all=List.of(1,2,3,4,5,6,7);
        // Empty set, NULL-only, duplicate non-NULL, and mixed NULL/non-NULL RHS.
        var excluded=Map.of("i.id>7",all,"i.id=1",List.<Integer>of(),"i.v=2",List.of(4,5),"i.id>=6",List.<Integer>of());
        for(var entry:excluded.entrySet()){
            String q="SELECT o.id FROM or_terms o WHERE o.v NOT IN (SELECT i.v FROM or_terms i WHERE "+entry.getKey()+") ORDER BY o.id";
            for(var query:List.of(q,sdk.joinMembership(reader,q).candidateSql())){
                var rows=new ArrayList<Integer>();
                try(var st=reader.createStatement();var rs=st.executeQuery(query)){while(rs.next())rows.add(rs.getInt(1));}
                assertEquals(entry.getValue(),rows,query);
            }
        }
    }
    private static void verifyGroupedHaving(Connection reader,MysqlAdvisor sdk)throws SQLException{
        String sql="SELECT x.v,COUNT(*) AS n FROM or_terms x GROUP BY x.v HAVING (x.v IS NULL OR x.v>=2) AND n>1 ORDER BY x.v";
        for(String query:List.of(sql,sdk.pushHaving(reader,sql).candidateSql())){
            var rows=new ArrayList<String>();
            try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                while(rs.next())rows.add(rs.getString(1)+":"+rs.getInt(2));
            }
            assertEquals(List.of("null:2","2:3"),rows);
        }
        String range="SELECT state,COUNT(*) AS n FROM Drivers GROUP BY state HAVING state BETWEEN 'GA' AND 'TX' AND n>=1 ORDER BY state";
        for(String query:List.of(range,sdk.pushHaving(reader,range).candidateSql())){
            var rows=new ArrayList<String>();
            try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                while(rs.next())rows.add(rs.getString(1)+":"+rs.getLong(2));
            }
            assertEquals(List.of("GA:2","GA :1","TX:1"),rows);
        }
        var samples=Map.of("",List.of("GA:2","TX:1"),"WHERE col =1 ",List.of("GA:1"),
                "WHERE col =1 or col1 =2 ",List.of("GA:2","TX:1"));
        for(var entry:samples.entrySet()){
            String original="SELECT state, COUNT(*) FROM Drivers "+entry.getKey()+
                    "GROUP BY state HAVING state IN ('GA', 'TX') ORDER BY state";
            for(String query:List.of(original,sdk.pushHaving(reader,original).candidateSql())){
                var rows=new ArrayList<String>();
                try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                    assertEquals("COUNT(*)",rs.getMetaData().getColumnLabel(2));
                    while(rs.next())rows.add(rs.getString(1)+":"+rs.getInt(2));
                }
                assertEquals(entry.getValue(),rows,query);
            }
        }
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(reader,
                "SELECT label,COUNT(*) AS n FROM or_terms GROUP BY label HAVING label=2 AND n>1"));
    }
    // The release harness, not the SDK, applies DDL to two tiny disposable fixture tables.
    private static void verifyOuterJoinFilter(Connection reader,MysqlAdvisor sdk)throws Exception{
        for(var p:List.of("r.id>0","r.id IS NULL","l.v IS NULL")){
            String sql="SELECT l.id,r.id FROM or_terms l LEFT JOIN or_terms r ON l.v=r.v WHERE "+p+" ORDER BY l.id,r.id";
            var report=sdk.analyze(reader,sql,advisor.core.AnalyzeOptions.DEFAULT);
            boolean rejects=p.equals("r.id>0");
            assertEquals(rejects,report.findings().stream().anyMatch(f->f.code().equals("JOI.003")));
            var variants=new ArrayList<List<String>>();
            for(var query:List.of(sql,sql.replace(" LEFT JOIN "," INNER JOIN "))){
                var rows=new ArrayList<String>();
                try(var st=reader.createStatement();var rs=st.executeQuery(query)){
                    while(rs.next())rows.add(rs.getString(1)+":"+rs.getString(2));
                }
                variants.add(rows);
            }
            assertEquals(rejects,variants.getFirst().equals(variants.getLast()));
            assertFalse(variants.getFirst().isEmpty());
        }
    }
    private static void compareSeparateAndMergedAlter(Statement st)throws SQLException{
        var snapshots=new ArrayList<List<List<String>>>();
        for(String t:List.of("merge_separate","merge_combined")){
            st.execute("CREATE TABLE "+t+"(id INT PRIMARY KEY, label VARCHAR(30), old_n INT, gone INT) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("INSERT INTO "+t+" VALUES(1,'sample',4,9),(2,'sample',5,8)");
            var statements=List.of("ALTER TABLE "+t+" CHANGE old_n rank_n BIGINT UNSIGNED DEFAULT 1 COMMENT 'rank;v2', DROP COLUMN gone",
                    "ALTER TABLE "+t+" ADD COLUMN extra INT DEFAULT 7 AFTER id",
                    "CREATE UNIQUE INDEX ix_label ON "+t+" (label(6) DESC,id ASC)");
            if(t.equals("merge_separate"))for(String step:statements)st.execute(step);
            else st.execute(new MysqlAdvisor().mergeAlter(String.join("; ",statements)).candidateSql());
            var rows=new ArrayList<List<String>>();
            for(String query:List.of(
                "SELECT column_name,column_type,is_nullable,column_default,column_comment FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='"+t+"' ORDER BY ordinal_position",
                "SELECT index_name,non_unique,column_name,sub_part,collation FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='"+t+"' ORDER BY index_name,seq_in_index",
                "SELECT id,extra,label,rank_n FROM "+t+" ORDER BY id")){
                try(var rs=st.executeQuery(query)){
                    while(rs.next()){
                        var row=new ArrayList<String>();
                        for(int i=1;i<=rs.getMetaData().getColumnCount();i++)row.add(rs.getString(i));
                        rows.add(row);
                    }
                }
            }
            assertTrue(rows.contains(List.of("ix_label","0","label","6","D"))); // unique and descending prefix survived
            assertTrue(rows.contains(List.of("1","7","sample","4")));
            snapshots.add(rows);
        }
        assertEquals(snapshots.getFirst(),snapshots.getLast());
    }
    private static void verifyWritePreviews(Connection reader)throws Exception{
        var sdk=new MysqlAdvisor();
        var filter=sdk.rewriteStatement("UPDATE or_terms SET label='not executed' WHERE 1=1 AND ((v=2)) ORDER BY id",
                Set.of(StatementRewriteSequence.Rule.DML_TO_SELECT,StatementRewriteSequence.Rule.ALWAYS_TRUE,
                        StatementRewriteSequence.Rule.RM_PARENTHESIS)).outcome().orElseThrow();
        var union=sdk.rewriteStatement("INSERT INTO items(id) SELECT id FROM or_terms WHERE v=2 UNION SELECT id FROM or_terms WHERE id=2 ORDER BY id",
                Set.of(StatementRewriteSequence.Rule.DML_TO_SELECT,StatementRewriteSequence.Rule.UNION_ALL_ACCEPT_DUPLICATES)).outcome().orElseThrow();
        // Joined DML is never executed. The SELECT-only reader verifies duplicate join
        // matches survive the preview, even though they are not distinct physical writes.
        for(String write:List.of(
                "UPDATE or_terms a JOIN or_terms b ON a.v=b.v SET a.label='unused',b.label='also unused' WHERE a.id=2",
                "DELETE a,b FROM or_terms a JOIN or_terms b ON a.v=b.v WHERE a.id=2",
                "DELETE FROM a,b USING or_terms a JOIN or_terms b ON a.v=b.v WHERE a.id=2")){
            var joined=sdk.previewDml(write);assertEquals("ACCESS_PREVIEW_ONLY",joined.status());
            var matches=new ArrayList<Integer>();
            try(var st=reader.createStatement();var rs=st.executeQuery(joined.candidateSql())){
                while(rs.next()){assertEquals(2,rs.getInt(1));matches.add(rs.getInt(4));}
            }
            Collections.sort(matches);assertEquals(List.of(2,3,7),matches);
        }
        for(var preview:List.of(filter,union)){
            assertEquals("ACCESS_PREVIEW_ONLY",preview.status());
            var ids=new ArrayList<Integer>();
            try(var st=reader.createStatement();var rs=st.executeQuery(preview.sql())){
                while(rs.next())ids.add(rs.getInt(1));
            }
            assertEquals(preview.equals(filter)?List.of(2,3,7):List.of(2,2,3,7),ids);
        }
    }
    static JsonNode run(Path jar,Path dir,String label,List<String> args,boolean success)throws Exception{
        var command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",jar.toString()));
        command.addAll(args);
        var stdout=dir.resolve(label+".json");var stderr=dir.resolve(label+".stderr");
        var p=new ProcessBuilder(command).redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try{
            try(var input=p.getOutputStream()){if(args.contains("--password-stdin"))input.write("reader-fixture\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            assertTrue(p.waitFor(30,TimeUnit.SECONDS));
            Files.writeString(dir.resolve(label+".exit"),Integer.toString(p.exitValue()));
            String err=Files.readString(stderr),out=Files.readString(stdout);assertFalse((out+err).contains("reader-fixture"));
            if(!success){assertEquals(1,p.exitValue());assertTrue(out.isEmpty());assertTrue(err.contains("超时"),err);return null;}
            assertEquals(0,p.exitValue(),err);return JSON.readTree(out);
        }finally{if(p.isAlive())p.destroyForcibly();}
    }
}

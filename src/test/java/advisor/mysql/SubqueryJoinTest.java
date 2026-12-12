package advisor.mysql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class SubqueryJoinTest {
    final StarExpansionTest f=new StarExpansionTest();
    final String sql="SELECT o.id FROM orders o WHERE o.id IN (SELECT k.id FROM keys_t k) ORDER BY o.id";
    @Test void innerKeyPreventsRowMultiplication(){
        f.ddl="CREATE TABLE t (id int NOT NULL, PRIMARY KEY (id)) ENGINE=InnoDB";
        var r=f.sdk.joinMembership(f.connection(),sql);
        assertEquals("SELECT o.id FROM orders o INNER JOIN keys_t k ON o.id = k.id ORDER BY o.id",r.candidateSql());
        assertEquals(java.util.List.of("SHOW CREATE TABLE `orders`","SHOW CREATE TABLE `keys_t`"),f.calls);
        assertEquals("o.id IN (SELECT k.id FROM keys_t k)",r.evidence().getFirst().value());
    }
    @Test void keepsOuterDistinctAfterMembershipDeduplication(){
        metadata("CREATE TABLE regions(code INT)");
        String query="SELECT DISTINCT o.active AS a FROM orders o WHERE o.region IN (SELECT code FROM regions r) ORDER BY a";
        assertEquals("SELECT DISTINCT o.active AS a FROM orders o INNER JOIN (SELECT r.code FROM regions r GROUP BY r.code) AS r"+
                " ON o.region = r.code ORDER BY o.active",f.sdk.joinMembership(f.connection(),query).candidateSql());
    }
    @Test void distinctWithNonProjectedOrderKeyIsNotRepaired(){
        String query="SELECT DISTINCT o.active FROM orders o WHERE o.region IN (SELECT code FROM regions r) ORDER BY o.priority";
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),query));
        assertTrue(f.calls.isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"BINARY(16)","VARBINARY(32)"})
    void identicalBinaryKeysCanGroupDuplicates(String type){
        f.ddl="CREATE TABLE t (id "+type+") ENGINE=InnoDB";
        assertEquals("SELECT o.id FROM orders o INNER JOIN (SELECT k.id FROM keys_t k GROUP BY k.id) AS k ON o.id = k.id ORDER BY o.id",
                f.sdk.joinMembership(f.connection(),sql).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"BINARY(16)","VARBINARY(8)","VARCHAR(16) BINARY","BLOB","FLOAT"})
    void doNotConvertBinaryKeysAcrossDomains(String type){
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `orders`","CREATE TABLE orders (id VARBINARY(16)) ENGINE=InnoDB",
                "SHOW CREATE TABLE `keys_t`","CREATE TABLE keys_t (id "+type+") ENGINE=InnoDB");
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),sql));
    }
    @Test void pinnedSubqueryExamplesWithDuplicateNullableKeys(){
        f.ddl="CREATE TABLE t (id int, title text) ENGINE=InnoDB";
        for(var entry:java.util.Map.of(
                "SELECT * FROM t1 WHERE id IN (SELECT id FROM t2);",
                "SELECT t1.* FROM t1 INNER JOIN (SELECT t2.id FROM t2 GROUP BY t2.id) AS t2 ON t1.id = t2.id;",
                "SELECT * FROM t1 WHERE id NOT IN (SELECT id FROM t2);",
                "SELECT t1.* FROM t1 LEFT JOIN (SELECT t2.id, 1 AS advisor_present FROM t2 GROUP BY t2.id) AS t2 ON (t1.id = t2.id OR t1.id IS NULL OR t2.id IS NULL) WHERE t2.advisor_present IS NULL;",
                "SELECT * FROM t1 WHERE NOT EXISTS (SELECT id FROM t2 WHERE t1.id=t2.id);",
                "SELECT t1.* FROM t1 LEFT JOIN t2 ON t1.id = t2.id WHERE t2.id IS NULL;").entrySet()){
            assertEquals(entry.getValue(),f.sdk.joinMembership(f.connection(),entry.getKey()).candidateSql());
        }
    }
    private void metadata(String inner) {
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `orders`","CREATE TABLE orders (id BIGINT, region INT, active INT, priority INT)",
                "SHOW CREATE TABLE `regions`",inner.contains("ENGINE=")?inner:inner+" ENGINE=InnoDB");
    }
    @Test void correlatedAntiJoinKeepsLocalFilterOnNullableSide(){
        metadata("CREATE TABLE regions(code INT, enabled INT)");
        String term="NOT EXISTS (SELECT code FROM regions r WHERE r.code=o.region AND r.enabled=1)";
        String sql="SELECT o.id FROM orders o WHERE "+term+" ORDER BY o.id";
        var c=f.sdk.joinMembership(f.connection(),sql);
        assertEquals("SELECT o.id FROM orders o LEFT JOIN regions r ON o.region = r.code AND (r.enabled = 1) WHERE r.code IS NULL ORDER BY o.id",c.candidateSql());
        assertEquals(term,c.evidence().getFirst().value());
    }
    @ParameterizedTest @ValueSource(strings={"code=o.region","r.code=region","r.code=o.region OR r.enabled=1",
            "r.code=o.region AND r.code=o.active","r.code=o.region AND r.enabled>o.active","r.code>o.region"})
    void unsupportedCorrelationsFailBeforeReadingDefinitions(String where){
        String sql="SELECT id FROM orders o WHERE EXISTS (SELECT 1 FROM regions r WHERE "+where+")";
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),sql));
        assertTrue(f.calls.isEmpty());
    }
    @Test void compositeMembershipGroupsByAllMatchingKeysUnlessTheyCoverAUniqueKey(){
        String sql="SELECT o.id FROM orders o WHERE EXISTS (SELECT 1 FROM regions r WHERE r.code=o.region AND o.active=r.enabled)";
        String prefix="SELECT o.id FROM orders o INNER JOIN ";
        String on=" ON o.region = r.code AND o.active = r.enabled";
        for(String ddl:java.util.List.of(""," , UNIQUE KEY uq(enabled,code)"," , UNIQUE KEY uq(enabled,code,other_col)")){
            metadata("CREATE TABLE regions(code INT,enabled INT,other_col INT"+ddl+")");
            boolean unique=ddl.endsWith("(enabled,code)");
            assertEquals(prefix+(unique?"regions r":"(SELECT r.code, r.enabled FROM regions r GROUP BY r.code, r.enabled) AS r")+on,
                    f.sdk.joinMembership(f.connection(),sql).candidateSql());
        }
        metadata("CREATE TABLE regions(code INT,enabled VARCHAR(12))");
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),sql));
    }
    @Test void nullableTupleNotInRequiresNoDefinitelyUnequalComponent(){
        metadata("CREATE TABLE regions(code INT,enabled INT)");
        String term="(o.region,o.active) NOT IN (SELECT r.code,r.enabled FROM regions r)";
        var result=f.sdk.joinMembership(f.connection(),"SELECT o.id FROM orders o WHERE "+term);
        assertEquals("SELECT o.id FROM orders o LEFT JOIN (SELECT r.code, r.enabled, 1 AS advisor_present FROM regions r GROUP BY r.code, r.enabled) AS r"+
                " ON (o.region = r.code OR o.region IS NULL OR r.code IS NULL) AND (o.active = r.enabled OR o.active IS NULL OR r.enabled IS NULL) WHERE r.advisor_present IS NULL",
                result.candidateSql());
        assertEquals(term,result.evidence().getFirst().value());
    }
    @ParameterizedTest @ValueSource(strings={"SELECT code FROM regions","SELECT code,code FROM regions","SELECT code,enabled+1 FROM regions"})
    void tupleArityBindingAndExpressionsCheckedBeforeMetadata(String sub){
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),"SELECT id FROM orders WHERE (region,active) IN ("+sub+")"));
        assertTrue(f.calls.isEmpty());
    }
    @Test void guardedFiltersAndNullableUniqueKeyPreserveOuterMultiplicity(){
        metadata("CREATE TABLE regions (rid int NOT NULL, code int NULL, enabled int, tier int, PRIMARY KEY(rid), UNIQUE KEY uq (code))");
        String query="SELECT id AS item FROM orders o WHERE (active=1 OR priority>2) AND region IN "
                +"(SELECT code FROM regions r WHERE enabled=1 OR tier=2) ORDER BY item DESC";
        var hit=f.sdk.joinMembership(f.connection(),query);
        assertEquals("SELECT o.id AS item FROM orders o INNER JOIN regions r ON o.region = r.code WHERE (o.active = 1 OR o.priority > 2) AND (r.enabled = 1 OR r.tier = 2) ORDER BY o.id DESC",hit.candidateSql());
        assertEquals("region IN (SELECT code FROM regions r WHERE enabled=1 OR tier=2)",hit.evidence().getFirst().value());
        assertEquals(java.util.List.of("SHOW CREATE TABLE `orders`","SHOW CREATE TABLE `regions`"),f.calls);
    }
    @Test void membershipBetweenOtherConjunctsAndUnqualifiedOrderTerm(){
        metadata("CREATE TABLE regions (code int, UNIQUE INDEX uk (code))");
        var hit=f.sdk.joinMembership(f.connection(),"SELECT id FROM orders WHERE active=1 AND region IN (SELECT code FROM regions) AND priority>2 ORDER BY id;");
        assertEquals("SELECT orders.id FROM orders INNER JOIN regions ON orders.region = regions.code WHERE (orders.active = 1) AND (orders.priority > 2) ORDER BY orders.id;",hit.candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"KEY k (code)","UNIQUE KEY uq (code,enabled)","UNIQUE KEY uq (enabled)"})
    void deduplicatesNonUniqueKeysAfterInnerFiltering(String index){
        metadata("CREATE TABLE regions (code int, enabled int, "+index+")");
        String query="SELECT id FROM orders o WHERE region IN (SELECT code FROM regions r WHERE enabled=1) AND active=1 ORDER BY id";
        var hit=f.sdk.joinMembership(f.connection(),query);
        assertEquals("SELECT o.id FROM orders o INNER JOIN (SELECT r.code FROM regions r WHERE r.enabled = 1 GROUP BY r.code) AS r ON o.region = r.code WHERE o.active = 1 ORDER BY o.id",hit.candidateSql());
        assertEquals("region IN (SELECT code FROM regions r WHERE enabled=1)",hit.evidence().getFirst().value());
    }
    @Test void outerWildcardNeverProjectsJoinedColumnsAndDistinctInnerIsAllowed(){
        metadata("CREATE TABLE regions (code int)");
        for(String projection:java.util.List.of("*","orders.*")){
            String sql="SELECT "+projection+" FROM orders WHERE region IN (SELECT DISTINCT code FROM regions) ORDER BY id";
            assertEquals("SELECT orders.* FROM orders INNER JOIN (SELECT regions.code FROM regions GROUP BY regions.code) AS regions ON orders.region = regions.code ORDER BY orders.id",
                    f.sdk.joinMembership(f.connection(),sql).candidateSql());
        }
    }
    @ParameterizedTest @ValueSource(strings={
        "CREATE TABLE regions (code int, UNIQUE KEY uq (code)) ENGINE=MRG_MYISAM",
        "CREATE TABLE regions (code int, PRIMARY KEY (code)) ENGINE=FEDERATED",
        "CREATE TABLE regions (code varchar(30), UNIQUE KEY uq (code))",
        "CREATE TEMPORARY TABLE regions (code int, UNIQUE KEY uq (code))"})
    void refusesWrongOrUnprovedInnerKey(String ddl){
        metadata(ddl);
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),"SELECT id FROM orders WHERE region IN (SELECT code FROM regions)"));
    }
    @Test void samePhysicalTableReusesDefinitionButChecksBothScopes(){
        f.ddl="CREATE TABLE t (id int, a int, UNIQUE KEY k(id)) ENGINE=InnoDB";
        String self="SELECT a FROM t o WHERE a IN (SELECT id FROM t i WHERE a=1)";
        assertEquals("SELECT o.a FROM t o INNER JOIN t i ON o.a = i.id WHERE i.a = 1",f.sdk.joinMembership(f.connection(),self).candidateSql());
        assertEquals(java.util.List.of("SHOW CREATE TABLE `t`"),f.calls);
        f.calls.clear();
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),self.replace("WHERE a=1","WHERE missing_local_column=1")));
        assertEquals(java.util.List.of("SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void outputLabelTakesPrecedenceOverHomonymousBaseColumn(){
        metadata("CREATE TABLE regions (code int, UNIQUE KEY uq(code))");
        var hit=f.sdk.joinMembership(f.connection(),"SELECT region AS id FROM orders WHERE region IN (SELECT code FROM regions) ORDER BY id");
        assertTrue(hit.candidateSql().endsWith("ORDER BY orders.region"));
    }
    @Test void notInNonNullKeysUsesLeftJoinAndKeepsInnerFiltersOnTheJoin(){
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `orders`","CREATE TABLE orders (id int NOT NULL, active int) ENGINE=InnoDB",
                "SHOW CREATE TABLE `regions`","CREATE TABLE regions (id int NOT NULL, enabled int) ENGINE=InnoDB");
        String sql="SELECT o.* FROM orders o WHERE active=1 AND id NOT IN (SELECT id FROM regions r WHERE enabled=1 OR enabled=2)";
        var hit=f.sdk.joinMembership(f.connection(),sql);
        assertEquals("SELECT o.* FROM orders o LEFT JOIN regions r ON o.id = r.id AND (r.enabled = 1 OR r.enabled = 2) WHERE (o.active = 1) AND (r.id IS NULL)",hit.candidateSql());
        assertEquals("id NOT IN (SELECT id FROM regions r WHERE enabled=1 OR enabled=2)",hit.evidence().getFirst().value());
    }
    @ParameterizedTest @ValueSource(strings={"both","inner","outer"})
    void notInNullableKeysUseGuaranteedMatchMarker(String nullable){
        boolean left=!nullable.equals("inner"),right=!nullable.equals("outer");
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `orders`","CREATE TABLE orders (id int "+(left?"NULL":"NOT NULL")+") ENGINE=InnoDB",
                "SHOW CREATE TABLE `regions`","CREATE TABLE regions (advisor_present int "+(right?"NULL":"NOT NULL")+",enabled int) ENGINE=InnoDB");
        String sql="SELECT id FROM orders o WHERE id NOT IN (SELECT advisor_present FROM regions r WHERE enabled=1)";
        var hit=f.sdk.joinMembership(f.connection(),sql);
        String match="o.id = r.advisor_present"+(left?" OR o.id IS NULL":"")+(right?" OR r.advisor_present IS NULL":"");
        assertEquals("SELECT o.id FROM orders o LEFT JOIN (SELECT r.advisor_present, 1 AS advisor_present_1 FROM regions r WHERE r.enabled = 1 GROUP BY r.advisor_present) AS r ON ("+
                match+") WHERE r.advisor_present_1 IS NULL",hit.candidateSql());
    }
    @Test void unqualifiedInnerFilterMustBindLocallyNotToOuter(){
        metadata("CREATE TABLE regions (code int, UNIQUE KEY uq(code))");
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),"SELECT id FROM orders WHERE region IN (SELECT code FROM regions WHERE active=1)"));
        assertEquals(java.util.List.of("SHOW CREATE TABLE `orders`","SHOW CREATE TABLE `regions`"),f.calls);
    }
    @ParameterizedTest @ValueSource(strings={
        "select id from orders o where active=1 or region in (select code from regions r)",
        "select id from orders o where region in (select code from regions r) and region in (select code from regions r)",
        "select id from orders o where region in (select code from regions r where o.active=1)",
        "select id from orders o where region in (select code from regions r where enabled=?)",
        "select id from orders o where region in (select code from regions r where rand()>0)",
        "select id from orders o where region in (select distinct code as renamed from regions r)",
        "select id from orders o where region in (select code from regions r where enabled=1 limit 1)",
        "select id from orders o where region in (select code from regions r) for update"})
    void unsafeShapesStillRejectBeforeMetadata(String input){
        assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),input));assertTrue(f.calls.isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE TABLE t (id int)","CREATE TABLE t (id int, x int, PRIMARY KEY(id,x))",
        "CREATE TABLE t (id varchar(30), PRIMARY KEY(id))","CREATE TEMPORARY TABLE t (id int, PRIMARY KEY(id))"})
    void noUniquenessOrTypeProof(String ddl){f.ddl=ddl;assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),sql));}
    @ParameterizedTest @ValueSource(strings={"select u.* from t where t.id in (select u.id from u)",
        "select t.id from t where not (t.id in (select u.id from u))","select t.id from t where t.id in (select t.id from u t)",
        "select t.id from t where t.id in (select u.id from u limit 1)","select t.id from t where t.id in (select u.id from u where u.id=?)",
        "select t.id from t where t.id in (select u.id from u) limit 1","select t.id as k, t.id as k from t where t.id in (select u.id from u) order by k"})
    void rejectsBeforeJdbc(String input){assertThrows(IllegalArgumentException.class,()->f.sdk.joinMembership(f.connection(),input));assertTrue(f.calls.isEmpty());}
}

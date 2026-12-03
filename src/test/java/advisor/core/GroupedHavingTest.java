package advisor.core;

import advisor.mysql.BorrowedConnectionTest.Fake;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class GroupedHavingTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final Fake f=new Fake();
    final String base="SELECT x.id, COUNT(*) AS n FROM t x ";
    @Test void splitsConjunctionPreservingWhereAndMixedOr(){
        String sql=base+"WHERE x.id=1 OR x.id=2 GROUP BY x.id HAVING x.id>0 AND (COUNT(*)>2 OR x.id=3) ORDER BY n DESC;";
        var r=sdk.pushHaving(f.connection(),sql);
        assertEquals(base+"WHERE (x.id=1 OR x.id=2) AND (x.id>0) GROUP BY x.id HAVING (COUNT(*)>2 OR x.id=3) ORDER BY n DESC;",r.candidateSql());
        var e=r.evidence().getFirst();
        assertEquals("x.id>0",sql.substring(e.span().start(),e.span().end()));
        assertEquals(2,f.queries.size());assertEquals(0,f.closed);
    }
    @Test void sequenceMovesNullTestAndLeavesCountAlias(){
        String sql=base+"GROUP BY x.id HAVING x.id IS NULL AND n>=2";
        var r=sdk.rewriteStatement(f.connection(),sql,Set.of(StatementRewriteSequence.Rule.HAVING));
        assertEquals(base+"WHERE (x.id IS NULL) GROUP BY x.id HAVING n>=2",r.outcome().orElseThrow().sql());
    }
    @Test void entireGroupKeyOrCanMoveAndRemoveHaving(){
        assertEquals(base+"WHERE (x.id IS NULL OR x.id>=9) GROUP BY x.id ORDER BY x.id;",
                sdk.pushHaving(f.connection(),base+"GROUP BY x.id HAVING x.id IS NULL OR x.id>=9 ORDER BY x.id;").candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"GROUP BY x.id HAVING x.id>?","GROUP BY x.id WITH ROLLUP HAVING x.id>0",
            "GROUP BY x.id HAVING x.id>0 LIMIT 2","GROUP BY x.id HAVING x.id>0 FOR UPDATE",
            "GROUP BY x.id HAVING RAND()>0 AND x.id>0","GROUP BY x.id HAVING x.id>0 /*+ hint */"})
    void rejectsBeforeJdbc(String tail){
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),base+tail));assertEquals(0,f.calls);
    }
    @Test void noPushAcrossAggregateOrOrAmbiguousAlias(){
        for(String sql:List.of(base+"GROUP BY x.id HAVING x.id>0 OR COUNT(*)>2",
                base+"GROUP BY x.id HAVING n>=2", "SELECT id,COUNT(*) AS id FROM t GROUP BY id HAVING id>2"))
            assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),sql));
    }
    @Test void evidenceUsesOriginalUtf16OffsetsAndAliasCannotShadowAStoredColumn(){
        String sql=base+"WHERE x.id='🐱' GROUP BY x.id HAVING (x.id>0 AND x.id<8) AND n>=2";
        var r=sdk.pushHaving(f.connection(),sql);
        assertEquals(List.of("x.id>0","x.id<8"),r.evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        f.columnRows=List.of(new String[]{"id","int","YES"},new String[]{"N","int","YES"});
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),sql));
    }
    private String[] state(String type,String cs,String co){
        var row=new String[12];row[0]="state";row[1]=type;row[2]="YES";row[10]=cs;row[11]=co;return row;
    }
    @Test void movesSourceMembershipWithExactTextAndKeepsOriginalEvidence(){
        f.columnRows=List.of(state("varchar","utf8mb4","utf8mb4_0900_bin"),new String[]{"col","int","YES"},new String[]{"col1","int","YES"});
        String head="SELECT state, COUNT(*) FROM Drivers ";
        for(String where:List.of("","WHERE col =1 ","WHERE col =1 or col1 =2 ")){
            String term="state IN ('GA', 'TX')";
            String sql=head+where+"GROUP BY state HAVING "+term+" ORDER BY state";
            var r=sdk.pushHaving(f.connection(),sql);
            String prefix=where.isEmpty()?"":("("+where.substring(6).strip()+") AND ");
            assertEquals(head+"WHERE "+prefix+"("+term+") GROUP BY state ORDER BY state",r.candidateSql());
            var span=r.evidence().getFirst().span();
            assertEquals(term,sql.substring(span.start(),span.end()));
        }
        assertEquals(6,f.queries.size());assertEquals(0,f.closed);
    }
    @Test void movesIntegerNotInWithNullWithoutMovingCount(){
        var term="x.id NOT IN (2, 2, NULL)";
        var r=sdk.pushHaving(f.connection(),base+"GROUP BY x.id HAVING "+term+" AND n>=2");
        assertEquals(base+"WHERE ("+term+") GROUP BY x.id HAVING n>=2",r.candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"('2', 3)","(SELECT id FROM t)","(?)","(id)","()","(_utf8mb4'GA')"})
    void refusesUnsupportedMembershipBeforeJdbc(String rhs){
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),base+"GROUP BY x.id HAVING x.id IN "+rhs));
        assertEquals(0,f.calls);
    }
    @Test void rejectsMembershipWithoutAnExactGroupDomain(){
        String sql="SELECT state,COUNT(*) FROM Drivers GROUP BY state HAVING state IN ('GA','TX')";
        for(var row:List.of(state("varchar","utf8mb4","utf8mb4_bin"),state("varchar","utf8mb4","utf8mb4_0900_ai_ci"),
                state("varchar",null,null),state("text","utf8mb4","utf8mb4_0900_bin"),state("int",null,null))){
            f.columnRows=Collections.singletonList(row);
            assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),sql));
        }
        f.columnRows=List.of(state("varchar","utf8mb4","utf8mb4_general_ci"),new String[]{"id","int","YES"});
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),
                "SELECT state,id,COUNT(*) FROM Drivers GROUP BY state,id HAVING id IN (1,2)"));
    }
    @Test void binaryOrAndAggregateMembershipStayInTheirClauses(){
        f.columnRows=Collections.singletonList(state("varbinary",null,null));
        String head="SELECT state,COUNT(*) AS n FROM Drivers ";
        String key="(state IN ('GA') OR state NOT IN ('TX', NULL))";
        String rest="(state IS NULL OR n IN (1,2))";
        assertEquals(head+"WHERE ("+key+") GROUP BY state HAVING "+rest,
                sdk.pushHaving(f.connection(),head+"GROUP BY state HAVING "+key+" AND "+rest).candidateSql());
        f.tableDefinition="CREATE TEMPORARY TABLE Drivers(state varbinary(12))";
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),head+"GROUP BY state HAVING "+key));
    }
    @Test void typedComparisonsNeverGuess(){
        String sql=base+"GROUP BY x.id HAVING x.id>0 AND COUNT(*)>2";
        f.columnRows=Collections.singletonList(new String[]{"id","varchar","YES"});
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),sql));
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(sql));
        f.tableDefinition="CREATE TEMPORARY TABLE t(id int)";
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),sql));
    }
    @Test void rangeUsesBothBoundsAndDoesNotSplitBetweenAtItsInternalAnd(){
        String term="x.id BETWEEN 2 AND 8";
        var r=sdk.pushHaving(f.connection(),base+"GROUP BY x.id HAVING "+term+" AND n NOT BETWEEN 2 AND 4");
        assertEquals(base+"WHERE ("+term+") GROUP BY x.id HAVING n NOT BETWEEN 2 AND 4",r.candidateSql());
        assertEquals(List.of(term),r.evidence().stream().map(Evidence::value).toList());
    }
    @ParameterizedTest @ValueSource(strings={"state NOT BETWEEN 'GA' AND 'TX'","state >= 'GA'"})
    void textComparisonsRequireExactGroupingDomain(String term){
        String head="SELECT state,COUNT(*) FROM Drivers ";
        String sql=head+"GROUP BY state HAVING "+term;
        f.columnRows=Collections.singletonList(state("varchar","utf8mb4","utf8mb4_0900_bin"));
        assertEquals(head+"WHERE ("+term+") GROUP BY state",sdk.pushHaving(f.connection(),sql).candidateSql());
        f.columnRows=Collections.singletonList(state("varchar","utf8mb4","utf8mb4_0900_ai_ci"));
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),sql));
    }
    @Test void mixedOrParameterizedBoundsDoNotReadMetadata(){
        for(String bounds:List.of("1 AND '3'","1 AND ?","1 AND x.id"))
            assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(f.connection(),base+"GROUP BY x.id HAVING x.id BETWEEN "+bounds));
        assertTrue(f.queries.isEmpty());
    }
}

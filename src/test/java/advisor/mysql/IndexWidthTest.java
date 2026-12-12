package advisor.mysql;

import advisor.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexWidthTest {
    private final BorrowedConnectionTest.Fake f=new BorrowedConnectionTest.Fake();
    List<IndexCandidate> analyze(String clause,AnalyzeOptions options)throws Exception{
        f.expectedSql="SELECT * FROM t "+clause;
        return new MysqlAdvisor().analyze(f.connection(),f.expectedSql,options).indexCandidates();
    }
    void columns(String[]... rows){f.columnRows=Arrays.asList(rows);}
    String[] col(String name,String type,String chars,String octets){
        return new String[]{name,type,"YES",chars,octets,null,null,null,null};
    }
    @Test void fourByteCharactersUseCharacterPrefixesNotBytes()throws Exception{
        columns(col("s","varchar","255","1020"));
        var c=analyze("WHERE s='a'",AnalyzeOptions.DEFAULT).getFirst();
        assertEquals(List.of("s"),c.columns());assertEquals(Map.of("s",191),c.prefixLengths());
        assertTrue(c.validation().contains("选择性"));assertEquals(4,f.queries.size());assertEquals(0,f.closed);
    }
    @Test void engineLimitsClampButNeverEnlargeTheConfiguredBudget()throws Exception{
        columns(col("s","varchar","400","1600"));
        var generous=new AnalyzeOptions(1,10,99,9999,9999);
        for(var fmt:List.of("Compact","Redundant","Dynamic","Compressed")){
            f.rowFormat=fmt;f.pageBytes="16384";
            assertEquals(Set.of("Compact","Redundant").contains(fmt)?Map.of("s",191):Map.of(),
                    analyze("WHERE s='abc'",generous).getFirst().prefixLengths(),fmt);
        }
        f.rowFormat="Dynamic";
        for(var page:List.of("4096","8192","16384","32768","65536")){
            f.pageBytes=page;assertEquals(switch(page){case "4096"->Map.of("s",191);case "8192"->Map.of("s",383);default->Map.of();},
                    analyze("WHERE s='abc'",generous).getFirst().prefixLengths(),page);
        }
        assertEquals(Map.of("s",24),analyze("WHERE s='x'",new AnalyzeOptions(1,10,99,100,9999)).getFirst().prefixLengths());
    }
    @Test void smallPageLimitsCompositeAsWellAsIndividualParts()throws Exception{
        columns(col("a","varbinary","700","700"),col("b","varbinary","700","700"));
        f.rowFormat="Dynamic";f.pageBytes="4096";
        var c=analyze("WHERE a='x' AND b='y'",new AnalyzeOptions(1,10,99,3072,3072)).getFirst();
        assertEquals(List.of("a","b"),c.columns());assertEquals(Map.of("b",66),c.prefixLengths());
    }
    @Test void binaryBoundaryAndSourceIndexSuppression()throws Exception{
        columns(col("s","varbinary","767","767"));
        assertTrue(analyze("WHERE s='a'",AnalyzeOptions.DEFAULT).getFirst().prefixLengths().isEmpty());
        columns(col("s","varbinary","768","768"));
        assertEquals(Map.of("s",765),analyze("WHERE s='a'",AnalyzeOptions.DEFAULT).getFirst().prefixLengths());
        for(String existing:Arrays.asList("765","766",null)){
            f.indexRows=Collections.singletonList(new String[]{"idx","s",existing,"A"});
            assertTrue(analyze("WHERE s='a'",AnalyzeOptions.DEFAULT).isEmpty());
        }
        f.indexRows=Collections.singletonList(new String[]{"idx","s","764","A"});
        assertFalse(analyze("WHERE s='a'",AnalyzeOptions.DEFAULT).isEmpty());
    }
    @Test void suppressionChecksRelativeSortDirectionButNotFixedPrefixDirection()throws Exception{
        columns(col("a","int",null,null),col("b","int",null,null),col("c","int",null,null));
        for(String[] dirs:List.of(new String[]{"A","A","D"},new String[]{"D","D","A"},
                new String[]{"A","D","D"},new String[]{"D","A","A"})){
            f.indexRows=List.of(new String[]{"ix","a",null,dirs[0]},new String[]{"ix","b",null,dirs[1]},new String[]{"ix","c",null,dirs[2]});
            var r=analyze("WHERE a=1 ORDER BY b DESC,c DESC",AnalyzeOptions.DEFAULT);
            assertEquals(dirs[1].equals(dirs[2]),r.isEmpty(),Arrays.toString(dirs));
            assertTrue(analyze("WHERE a=1 AND b=2 AND c=3",AnalyzeOptions.DEFAULT).isEmpty());
        }
        f.indexRows=List.of(new String[]{"ix","a",null,"A"},new String[]{"ix","b",null,null},new String[]{"ix","c",null,"X"});
        assertFalse(analyze("WHERE a=1 ORDER BY b,c",AnalyzeOptions.DEFAULT).isEmpty());
        f.indexRows=List.of(new String[]{"ix","a",null,"A"},new String[]{"ix","b",null,"D"},new String[]{"ix","c",null,"A"});
        // A varying leading range prevents either index from ordering by b,c alone.
        assertTrue(analyze("WHERE a>1 ORDER BY b,c",AnalyzeOptions.DEFAULT).isEmpty());
        f.indexRows=List.of(new String[]{"ix","a",null,"A"},new String[]{"ix","b",null,null});
        assertFalse(analyze("WHERE a=1 ORDER BY b",AnalyzeOptions.DEFAULT).isEmpty());
        f.indexRows=List.of(new String[]{"ix","a",null,"D"},new String[]{"ix","b",null,"A"});
        assertFalse(analyze("WHERE a>1 ORDER BY a,b",AnalyzeOptions.DEFAULT).isEmpty());
        assertTrue(analyze("WHERE a=1 ORDER BY a,b",AnalyzeOptions.DEFAULT).isEmpty());
    }
    @Test void totalBudgetCountsPrecedingKeyPartsAndDoesNotSuggestZeroLength()throws Exception{
        columns(col("i","bigint",null,null),col("s","varchar","255","1020"));
        var c=analyze("WHERE i=1 AND s='x'",new AnalyzeOptions(1,10,99,100,30)).getFirst();
        assertEquals(List.of("i","s"),c.columns());assertEquals(Map.of("s",5),c.prefixLengths());
        assertEquals(List.of("i"),analyze("WHERE i=1 AND s='x'",new AnalyzeOptions(1,10,99,100,10)).getFirst().columns());
    }
    @Test void noPrefixOnlySortAndUnknownWidthIsExplicit()throws Exception{
        columns(col("s","varchar","255","1020"));
        assertTrue(analyze("ORDER BY s",AnalyzeOptions.DEFAULT).isEmpty());
        columns(col("s","varchar",null,null));
        var c=analyze("WHERE s='a'",AnalyzeOptions.DEFAULT).getFirst();
        assertTrue(c.prefixLengths().isEmpty());assertTrue(c.validation().contains("键宽未评估"));
    }
    @Test void lobNeedsExplicitBoundedPrefixAndKnownCharsetWidth()throws Exception{
        var text=col("s","text","65535","65535");text[8]="4";
        columns(text);
        assertEquals(Map.of("s",191),analyze("WHERE s LIKE 'abc%'",AnalyzeOptions.DEFAULT).getFirst().prefixLengths());
        assertTrue(analyze("WHERE s=123",AnalyzeOptions.DEFAULT).isEmpty());
        assertTrue(analyze("ORDER BY s",AnalyzeOptions.DEFAULT).isEmpty());
        text[8]=null;
        assertTrue(analyze("WHERE s='abc'",AnalyzeOptions.DEFAULT).isEmpty());
        columns(col("s","tinyblob","255","255"));
        assertEquals(Map.of("s",255),analyze("WHERE s='abc'",AnalyzeOptions.DEFAULT).getFirst().prefixLengths());
    }
    @Test void fractionalSecondsAndDecimalConsumeTheirShareOfCompositeBudget()throws Exception{
        var t=col("d","datetime",null,null);t[7]="6";
        var n=col("n","decimal",null,null);n[5]="12";n[6]="3";
        columns(t,n,col("s","varchar","100","400"));
        var c=analyze("WHERE d='2025-01-01' AND n=1 AND s='abc'",new AnalyzeOptions(1,10,99,100,29)).getFirst();
        // DATETIME(6) = 8, DECIMAL(12,3) = 4 + 2, leaving 15 bytes.
        assertEquals(Map.of("s",3),c.prefixLengths());
    }
    String[] packed(String name,String type,String declaration){
        var row=Arrays.copyOf(col(name,type,"50","200"),10);row[9]=declaration;return row;
    }
    @Test void packedPredicatesUseNativeComparisonAndNoCharacterPrefixes()throws Exception{
        columns(packed("e","enum","enum('z','a,b')"),packed("s","set","set('r','w')"),packed("b","bit","bit(9)"));
        for(String where:List.of("'a,b'=e","s IN ('w','r,w')","e IS NULL","s IS NOT NULL","b>=257","b BETWEEN 1 AND 512","b IN (2,3)"))
            assertFalse(analyze("WHERE "+where,AnalyzeOptions.DEFAULT).isEmpty(),where);
        for(String where:List.of("e>='a'","e!='b'","s BETWEEN 'r' AND 'w'","s LIKE 'r%'","e=1","b='1'","b LIKE '1%'"))
            assertTrue(analyze("WHERE "+where,AnalyzeOptions.DEFAULT).isEmpty(),where);
        int calls=f.queries.size();
        for(String where:List.of("b=-1","s IN ('r',2)"))
            assertThrows(IllegalArgumentException.class,()->analyze("WHERE "+where,AnalyzeOptions.DEFAULT));
        assertEquals(calls,f.queries.size());
        assertEquals(List.of("e"),analyze("ORDER BY e",AnalyzeOptions.DEFAULT).getFirst().columns());
        var c=analyze("WHERE s='w' AND b=257",new AnalyzeOptions(1,10,99,2,3)).getFirst();
        assertEquals(List.of("s","b"),c.columns());assertTrue(c.prefixLengths().isEmpty());assertFalse(c.validation().contains("未评估"));
        assertEquals(List.of("s"),analyze("WHERE s='w' AND b=257",new AnalyzeOptions(1,10,99,2,2)).getFirst().columns());
        f.indexRows=Collections.singletonList(new String[]{"idx","e",null,"A"});
        assertTrue(analyze("WHERE e='z'",AnalyzeOptions.DEFAULT).isEmpty());
    }
    @Test void packedDefinitionBoundaries()throws Exception{
        for(String type:List.of("enum","set","bit")){
            int[] sizes=switch(type){case "enum"->new int[]{1,255,256,65535};case "set"->new int[]{1,8,9,16,17,24,25,32,33,64};default->new int[]{1,8,9,63,64};};
            for(int n:sizes){
                int bytes=switch(type){case "enum"->n<=255?1:2;case "set"->n>32?8:(n+7)/8;default->(n+7)/8;};
                String def=type+"("+(type.equals("bit")?Integer.toString(n):java.util.stream.IntStream.range(0,n).mapToObj(i->"'v"+i+"'").collect(java.util.stream.Collectors.joining(",")))+")";
                columns(packed("v",type,def));
                String clause="WHERE v="+(type.equals("bit")?"1":"'v0'");
                var c=analyze(clause,new AnalyzeOptions(1,10,99,bytes,bytes)).getFirst();
                assertFalse(c.validation().contains("未评估"));assertTrue(c.prefixLengths().isEmpty());
                if(bytes>1)assertTrue(analyze(clause,new AnalyzeOptions(1,10,99,bytes-1,bytes)).isEmpty());
            }
        }
    }
    @Test void quotedMemberBoundariesAndMalformedDeclarations()throws Exception{
        // Eight members including an embedded comma, closing paren, quotes, and the empty label.
        columns(packed("v","set","set('a,b','a)b','a''b','a\\'b','','f','g','h')"));
        assertFalse(analyze("WHERE v='f'",new AnalyzeOptions(1,10,99,1,1)).getFirst().validation().contains("未评估"));
        for(String def:Arrays.asList(null,"set()","set('a',)","set('a)","enum('a')","set('a')extra","set("+"'a',".repeat(64)+"'b')")){
            columns(packed("v","set",def));assertTrue(analyze("WHERE v='f'",AnalyzeOptions.DEFAULT).getFirst().validation().contains("键宽未评估"));
        }
        for(String def:List.of("bit(0)","bit(65)","bit(8x)","bit()")){
            columns(packed("v","bit",def));assertTrue(analyze("WHERE v=1",AnalyzeOptions.DEFAULT).getFirst().validation().contains("键宽未评估"));
        }
    }
    @Test void differentPackedDefinitionsDoNotSeedEitherSideOfAJoin()throws Exception{
        columns(packed("e","enum","enum('z','a')"),col("i","int",null,null));
        for(String on:List.of("a.e=b.i","a.i=b.e","a.e>b.e"))
            assertTrue(analyze("a JOIN t b ON "+on,AnalyzeOptions.DEFAULT).isEmpty(),on);
    }
}

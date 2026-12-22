package advisor.cli;

import advisor.core.ExistingIndexReport.Part;
import java.util.*;
import java.sql.*;
import java.lang.reflect.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CloneChecksTest {
    private static final String DDL="""
            CREATE TABLE `orders` (
              `id` int NOT NULL AUTO_INCREMENT,
              `t` datetime(6) DEFAULT NULL COMMENT 'KEY `newkey` (`id`)',
              `meta` json DEFAULT NULL,
              `note` text,
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB AUTO_INCREMENT=7 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='AUTO_INCREMENT=7'""";
    private static final String ADDED=",\n  KEY `newkey` (`t`)";
    private static final String INDEXED=DDL.replace("\n)",ADDED+"\n)").replace("=7 DEFAULT","=99 DEFAULT");
    private static final CloneChecks.Key PRIMARY=key("PRIMARY","id"), NEW=key("newkey","t");
    private static CloneChecks.Key key(String name,String... columns){
        return new CloneChecks.Key(name,!name.equals("PRIMARY"),Arrays.stream(columns).map(c->new Part(c,"A")).toList());
    }
    private static CloneChecks.Definition definition(String ddl,CloneChecks.Key... keys)throws Exception{
        return CloneChecks.definition("orders",ddl,List.of("id","t","meta","note"),List.of(keys));
    }
    private static String compare(String indexed,CloneChecks.Key... keys)throws Exception{
        return CloneChecks.delta(definition(DDL,PRIMARY),definition(indexed,keys),"newkey");
    }
    @Test void ignoreOnlyNextValue()throws Exception{
        assertEquals("t",compare(INDEXED,PRIMARY,NEW));
        for(String drift:List.of(INDEXED.replace("=7'","=6'"),INDEXED.replace("(6)","(3)"),
                INDEXED.replace("_bin","_general_ci"),INDEXED.replace("(`id`)'","(`t`)'"),
                INDEXED.replace("`meta` json DEFAULT NULL,\n  `note` text","`note` text,\n  `meta` json DEFAULT NULL")))
            assertThrows(CloneChecks.Rejected.class,()->compare(drift,PRIMARY,NEW));
    }
    @Test void exactSingleDelta(){
        assertThrows(CloneChecks.Rejected.class,()->compare(DDL,PRIMARY));
        assertThrows(CloneChecks.Rejected.class,()->compare(INDEXED,PRIMARY));
        assertThrows(CloneChecks.Rejected.class,()->compare(INDEXED.replace("newkey","other"),PRIMARY,key("other","t")));
        assertThrows(CloneChecks.Rejected.class,()->compare(INDEXED.replace("\n)",",\n  KEY `other` (`id`)\n)"),PRIMARY,NEW,key("other","id")));
        assertThrows(CloneChecks.Rejected.class,()->compare(INDEXED.replace("PRIMARY KEY (`id`)","KEY `other` (`id`)"),key("other","id"),NEW));
        for(String invalid:List.of("UNIQUE KEY `newkey` (`t`)","KEY `newkey` (`t` DESC)","KEY `newkey` (`t`(2))",
                "KEY `newkey` ((year(`t`)))","KEY `newkey` (`t`) /*!80000 INVISIBLE */"))
            assertThrows(CloneChecks.Rejected.class,()->compare(INDEXED.replace(ADDED,",\n  "+invalid),PRIMARY,NEW));
    }
    @Test void disallowNonOrdinaryDeltaEvenWhenCatalogAgrees(){
        for(var key:List.of(new CloneChecks.Key("newkey",false,List.of(new Part("t","A"))),
                new CloneChecks.Key("newkey",true,List.of(new Part("t","D"))),
                new CloneChecks.Key("newkey",true,List.of(new Part("note","A",4))))){
            var ddl=INDEXED.replace(ADDED,",\n  "+key.clause());
            assertEquals("INDEX_DELTA_MISMATCH",assertThrows(CloneChecks.Rejected.class,()->compare(ddl,PRIMARY,key)).getMessage());
        }
    }
    @Test void existingPrimaryPrefix(){
        var err=assertThrows(CloneChecks.Rejected.class,()->compare(INDEXED.replace("(`t`)","(`id`)"),PRIMARY,key("newkey","id")));
        assertEquals("EXISTING_PREFIX_COVERS",err.getMessage());
    }
    @Test void incompleteOrUnsupported(){
        for(String invalid:List.of(DDL.replace("orders","other"),DDL.replace("CREATE TABLE","CREATE TEMPORARY TABLE"),
                DDL.replace("json","json GENERATED ALWAYS AS (1) VIRTUAL"),DDL+" /*!50100 PARTITION BY HASH (id) */",
                DDL.replace("text","text /*!80023 INVISIBLE */"),DDL.replace("InnoDB","MyISAM")))
            assertThrows(CloneChecks.Rejected.class,()->definition(invalid,PRIMARY));
    }
    @Test void noPrimaryOrColumnCap()throws Exception{
        var columns=new ArrayList<String>();
        var lines=new StringJoiner(",\n","CREATE TABLE `orders` (\n","\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        for(int i=0;i<40;i++){columns.add("x"+i);lines.add("  `x"+i+"` int DEFAULT NULL");}
        var left=CloneChecks.definition("orders",lines.toString(),columns,List.of());
        lines.add("  KEY `newkey` (`x7`,`x0`)");
        var right=CloneChecks.definition("orders",lines.toString(),columns,List.of(key("newkey","x7","x0")));
        assertEquals("x7",CloneChecks.delta(left,right,"newkey"));
    }
    private static <T>T proxy(Class<T> type,InvocationHandler handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
    private static Connection session(String schema,long id,int change,String replacement){
        String[] values={schema,"reader@%","NONE","server","8.4.4",String.valueOf(id),"1","REPEATABLE-READ"};
        int[] cursor={0};
        var row=proxy(ResultSet.class,(o,m,a)->{
            if(m.getName().equals("close"))return null;
            if(m.getName().equals("next"))return ++cursor[0]==1;
            int column=(int)a[0];
            String value=column==change?replacement:column<=values.length?values[column-1]:"1";
            return switch(m.getName()){
                case "getLong" -> Long.valueOf(value);
                case "getInt" -> Integer.valueOf(value);
                case "getString" -> value;
                default -> throw new AssertionError(m);
            };
        });
        var statement=proxy(Statement.class,(o,m,a)->{
            if(m.getName().equals("close"))return null;
            assertTrue(((String)a[0]).startsWith("SELECT DATABASE()"),"sample table accessed before admission");
            return row;
        });
        return proxy(Connection.class,(o,m,a)->statement);
    }
    @Test void rejectBeforeTouchingTables(){
        for(int field=1;field<=11;field++){
            String value=switch(field){case 6 -> "1";case 7 -> "0";default -> "private drift";};
            Connection a=session("a",1,0,null),b=session("b",2,field,value);
            var err=assertThrows(CloneChecks.Rejected.class,()->CloneChecks.check(a,b,"a","b","orders","newkey"));
            assertEquals(field==3||field==7?"TARGET_NOT_READ_ONLY":field>=8?"SESSION_MISMATCH":"TARGET_IDENTITY_MISMATCH",err.getMessage());
        }
    }
}

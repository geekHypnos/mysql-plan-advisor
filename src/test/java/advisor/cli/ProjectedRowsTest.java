package advisor.cli;

import java.sql.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.WorkloadCompareTest.proxy;

class ProjectedRowsTest {
    static ResultSet rows(int count,int columns,String label,int type,byte[]... cells){
        var md=proxy(ResultSetMetaData.class,(o,m,a)->switch(m.getName()){
            case "getColumnCount" -> columns;
            case "getColumnLabel","getColumnTypeName" -> label;
            case "getColumnType" -> type;
            case "getScale","getPrecision" -> 0;
            case "isSigned" -> false;
            default -> throw new AssertionError(m);
        });
        int[] n={-1};
        return proxy(ResultSet.class,(o,m,a)->switch(m.getName()){
            case "getMetaData" -> md;
            case "next" -> ++n[0]<count;
            case "getBytes" -> cells[n[0]%cells.length];
            default -> throw new AssertionError(m);
        });
    }
    @Test void fullMultisetIncludesShapeAndNulls() throws Exception{
        var a=GroupedYearComparison.projectedRows(rows(3,1,"x",Types.VARCHAR,null,null,new byte[0]));
        var b=GroupedYearComparison.projectedRows(rows(3,1,"x",Types.VARCHAR,new byte[0],null,null));
        assertEquals(a,b);
        assertNotEquals(a,GroupedYearComparison.projectedRows(rows(3,1,"x",Types.VARCHAR,null,new byte[0],new byte[0])));
        var empty=GroupedYearComparison.projectedRows(rows(0,1,"x",Types.VARCHAR));
        assertNotEquals(empty,GroupedYearComparison.projectedRows(rows(0,1,"y",Types.VARCHAR)));
        assertNotEquals(empty,GroupedYearComparison.projectedRows(rows(0,1,"x",Types.CHAR)));
    }
    @Test void rejectRatherThanComparePartialResults() throws Exception{
        var max=GroupedYearComparison.projectedRows(rows(1024,8,"x",Types.VARCHAR,new byte[256]));
        assertEquals(1024,max.count());
        for(var r: new ResultSet[]{rows(1025,8,"x",1,new byte[256]),rows(1,1,"x",1,new byte[257]),
                rows(10001,1,"x",1,new byte[0]),rows(0,9,"x",1)})
            assertThrows(GroupedYearComparison.BudgetExceeded.class,()->GroupedYearComparison.projectedRows(r));
    }
}

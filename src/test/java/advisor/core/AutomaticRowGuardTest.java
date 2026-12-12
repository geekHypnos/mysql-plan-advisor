package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticRowGuardTest {
    private static final String D="DATE(d)='2024-02-29'";
    private static final String SQL="SELECT id FROM t WHERE ";
    @Test void autoOnlyAdmitsSimpleTypedDateAndKeepsExplicitModeClosed(){
        var q=CheckedRowQuery.parseAutomatic(SQL+"("+D+") AND (a=1 OR a=2)");
        assertEquals("d",q.dateColumn());
        assertTrue(q.definition("CREATE TABLE t(id INT,d DATETIME(6),a INT) ENGINE=InnoDB"));
        for(String wrong:List.of("TIMESTAMP","VARCHAR(10)","DATE"))
            assertFalse(q.definition("CREATE TABLE t(id INT,d "+wrong+",a INT) ENGINE=InnoDB"));
        assertThrows(IllegalArgumentException.class,()->CheckedRowQuery.parse(SQL+D));
        assertNull(CheckedRowQuery.parseAutomatic(SQL+"a=1 OR a=2").dateColumn());
    }
    @Test void noBroadeningOfReadGate(){
        for(String condition:List.of(D+" OR a=2",D+" AND "+D,"DATE(d)=?","DATE(d)='2023-02-29'",
                "DATE(d)='0000-00-00'","DATE(d)='9999-12-31'","DATE(other.d)='2024-02-29'",
                "DATE(NOW())='2024-02-29'","SLEEP(1)=1",D+" INTO OUTFILE 'x'",D+" FOR UPDATE",
                D+"; SELECT id FROM t",D+" /*! AND a=1 */",D+" LIMIT 1",D+" ORDER BY id",
                "a IN (SELECT a FROM t)",D+" AND @x=1")){
            assertThrows(IllegalArgumentException.class,()->CheckedRowQuery.parseAutomatic(SQL+condition),condition);
        }
    }
}

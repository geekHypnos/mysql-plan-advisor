package advisor.cli;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class GroupedYearComparisonTest {
    static final String SQL="SELECT route, COUNT(*) FROM trips WHERE YEAR(d)=2021 GROUP BY route";
    @Test void whitelistBeforeAnyExecution(){
        assertEquals("trips",GroupedYearComparison.table(SQL));
        for(String other:new String[]{SQL+"; SELECT 1",SQL+" LIMIT 1",SQL.replace("COUNT(*)","SUM(n)"),SQL.replace("BY route","BY d"),SQL.replace("2021","?")})
            assertThrows(IllegalArgumentException.class,()->GroupedYearComparison.table(other));
    }
    @Test void evenSampleMedian(){assertEquals(2.5,GroupedYearComparison.median(new double[]{4,1,3,2}));}
}

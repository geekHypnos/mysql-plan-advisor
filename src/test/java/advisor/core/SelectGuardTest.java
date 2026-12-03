package advisor.core;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
class SelectGuardTest {
    @ParameterizedTest @ValueSource(strings={"delete from a","select 1; select 2","select * from a for update","select @x:=1","select 1 into outfile 'x'","select /*+ x */ 1","select /*! 1 */ 1","select 1 where exists(select unknown_fn(id) from a)","select id from a order by unknown_fn(id)"})
    void rejectsUnsupported(String sql){ assertThrows(IllegalArgumentException.class,()->SelectGuard.parse(sql)); }
    @Test void retainsSource(){var q=SelectGuard.parse("select 'a;b' from a where id=1;"); assertEquals("id=1",q.source(q.ast().getWhere()));}
}

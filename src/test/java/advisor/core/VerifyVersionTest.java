package advisor.core;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
class VerifyVersionTest {
    @ParameterizedTest @ValueSource(strings={"8.0.18","8.0.20","8.0.21","8.0.32","8.0.44"})
    void supported(String v)throws Exception{
        String prefix=RuntimeVerifier.prefix(v,"MySQL Community Server - GPL");
        assertEquals(Integer.parseInt(v.substring(4))<21?"EXPLAIN ANALYZE ":"EXPLAIN ANALYZE FORMAT=TREE ",prefix);
    }
    @org.junit.jupiter.api.Test void allowOnlyTestedCommunityPatchFor84()throws Exception{
        assertEquals("EXPLAIN ANALYZE FORMAT=TREE ",
                RuntimeVerifier.prefix("8.4.4","MySQL Community Server - GPL"));
        for(String vendor:new String[]{"Percona Server","MySQL Enterprise Server - Commercial","",null}){
            assertThrows(java.sql.SQLFeatureNotSupportedException.class,()->RuntimeVerifier.prefix("8.4.4",vendor));
        }
    }
    @ParameterizedTest @ValueSource(strings={"8.0.17","8.4.0","8.4.3","8.4.5","8.4.4-commercial","8.4.4-TiDB","8.0.32-TiDB","unknown","8.0.21.5"})
    void unsupported(String v){
        assertThrows(java.sql.SQLException.class,()->RuntimeVerifier.prefix(v,"MySQL Community Server - GPL"));
        assertThrows(java.sql.SQLException.class,()->RuntimeVerifier.prefix("8.0.32","Percona Server"));
    }
}

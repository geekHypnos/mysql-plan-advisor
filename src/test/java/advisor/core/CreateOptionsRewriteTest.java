package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CreateOptionsRewriteTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final String base="CREATE TABLE t (id bigint AUTO_INCREMENT PRIMARY KEY, s varchar(50) DEFAULT 'ENGINE=MEMORY')";
    @Test void changesOnlySeed(){
        String sql=base+" COMMENT='AUTO_INCREMENT=42 🐱' ENGINE=MyISAM AUTO_INCREMENT /* start */ = 500;";
        var c=sdk.resetCreateAutoIncrement(sql,true);
        assertEquals(sql.replace("500","1"),c.candidateSql());
        assertEquals("500",c.evidence().getFirst().value());
    }
    @Test void replaceOrAddEngine(){
        String sql=base+" ENGINE /* keep */ = MyISAM DEFAULT CHARSET=utf8mb4;";
        assertEquals(sql.replace("MyISAM","InnoDB"),sdk.rewriteCreateEngine(sql,true).candidateSql());
        assertEquals(base+" ENGINE=InnoDB; -- tail",sdk.rewriteCreateEngine(base+"; -- tail",true).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={""," AUTO_INCREMENT=1"," COMMENT='AUTO_INCREMENT=30'"," AUTO_INCREMENT=3 AUTO_INCREMENT=5"," AS SELECT 1"," /*!80000 AUTO_INCREMENT=4 */","; DELETE FROM t"})
    void noSeedCandidate(String suffix){assertThrows(IllegalArgumentException.class,()->sdk.resetCreateAutoIncrement(base+suffix,true));}
    @Test void engineAndSeedAreExplicitContracts(){
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCreateEngine(base,false));
        assertThrows(IllegalArgumentException.class,()->sdk.resetCreateAutoIncrement(base+" AUTO_INCREMENT=2",false));
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCreateEngine(base+" ENGINE=innodb",true));
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCreateEngine("CREATE TABLE t LIKE u",true));
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCreateEngine(base+" PARTITION BY HASH(id) PARTITIONS 2",true));
    }
}

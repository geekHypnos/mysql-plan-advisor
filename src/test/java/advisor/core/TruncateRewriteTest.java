package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class TruncateRewriteTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void keepsExactQualifiedTarget(){
        String sql="  dEleTe  FROM `Archive`.`order` ;";
        var r=sdk.previewTruncate(sql,true);
        assertEquals("  TRUNCATE TABLE `Archive`.`order` ;",r.candidateSql());
        assertEquals("`Archive`.`order`",r.evidence().getFirst().value());
        assertEquals("PENDING_VALIDATION",r.status());
    }
    @Test void requiresDdlContract(){
        assertThrows(IllegalArgumentException.class,()->sdk.previewTruncate("delete from t",false));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sdk.previewTruncate("delete from t",true).candidateSql()));
    }
    @ParameterizedTest @ValueSource(strings={"delete from t where 1=1","delete from t limit 1","delete from t order by id",
        "delete t from t join u using(id)","delete from t partition(p0)","delete quick from t","delete from t as x",
        "delete from t; delete from u","delete /*!80000 quick */ from t","delete from t /* checked */ where id=1",
        "truncate table t","delete from t returning id"})
    void onlyUnconditionalWholeTable(String sql){assertThrows(IllegalArgumentException.class,()->sdk.previewTruncate(sql,true));}
}

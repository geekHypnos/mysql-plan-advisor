package advisor.core;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class DdlLocationTest {
    private static void fragments(String sql,String code,String... expected) {
        var hits=new MysqlAdvisor().reviewMutationSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(List.of(expected),hits.stream().map(f->{
            var e=f.evidence().getFirst();
            var text=sql.substring(e.span().start(),e.span().end());
            assertEquals(text,e.value());
            return text;
        }).toList(),code);
        for(int i=1;i<hits.size();i++)
            assertTrue(hits.get(i-1).evidence().getFirst().span().end()<=hits.get(i).evidence().getFirst().span().start());
    }
    @Test void nestedAndQuotedCommasAndRepeatedNames(){
        var sql="CREATE TABLE db.t (t VARCHAR(10) DEFAULT 'a,b😀', /* t */ `a,b` DECIMAL(10,2),\n"+
                " c TIMESTAMP(3),d DATETIME(6), KEY ix (c,d), UNIQUE KEY u (d,c))";
        fragments(sql,"COL.005","t","`a,b`","c","d");
        fragments(sql,"COL.004","`a,b`","c","d");
        fragments(sql,"COL.019","c","d");
        fragments(sql,"KEY.004","KEY ix (c,d)","UNIQUE KEY u (d,c)");
    }
    @Test void subjectOfPrimaryPolicyAndDropClauses(){
        var create="CREATE TABLE t(a INT, pk INT, PRIMARY KEY(pk))";
        fragments(create,"KEY.001","pk");
        fragments(create,"KEY.007","pk");
        var alter="ALTER TABLE t DROP COLUMN a, DROP b, DROP INDEX ix, DROP PRIMARY KEY";
        fragments(alter,"ALT.003","a","b");
        fragments(alter,"ALT.004","INDEX ix","PRIMARY KEY");
    }
    @Test void foreignKeysUseTheirOwnDefinition(){
        fragments("CREATE TABLE t(a int,b int, FOREIGN KEY (a) REFERENCES u(a), CONSTRAINT fk FOREIGN KEY (b) REFERENCES v(b))",
                "KEY.003","FOREIGN KEY (a) REFERENCES u(a)","CONSTRAINT fk FOREIGN KEY (b) REFERENCES v(b)");
    }
    @Test void alterPointsToNewNameNotOldOrAfterColumn(){
        var sql="ALTER TABLE t ADD COLUMN a DECIMAL(8,2), CHANGE COLUMN b c INT, MODIFY d INT AFTER a, ADD KEY idx(a,c)";
        fragments(sql,"COL.005","a","c","d");
        fragments(sql,"KEY.004","KEY idx(a,c)");
        fragments("ALTER TABLE t ADD (a INT, b DECIMAL(5,2))","COL.004","a","b");
    }
}

package advisor.mysql;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexLabTest {
    @Test void onlyExactFrozenDefinitions()throws Exception{
        var cases=IndexLabFixture.cases();
        assertEquals(15,cases.size());
        var b=cases.get(201);
        assertNull(b.reject(List.of("tickets.b")));
        assertEquals("MISSING_PROPOSAL",b.reject(List.of()));
        assertEquals("UNEXPECTED_PROPOSAL",b.reject(List.of("tickets.b","tickets.a")));
        assertEquals("KEY_PART_MISMATCH",cases.get(209).reject(List.of("tickets.a_b")));
        assertEquals("UNEXPECTED_PROPOSAL",cases.get(213).reject(List.of("covered.a")));
        for(String raw:List.of("tickets.a,b","tickets.b;","tickets.b DESC","app.tickets.a","tickets.a_b"))
            assertThrows(IllegalArgumentException.class,()->IndexLabFixture.install(raw));
        assertThrows(IllegalArgumentException.class,()->IndexLabFixture.version("latest"));
        assertThrows(IllegalArgumentException.class,()->IndexLabFixture.version("8.0.45"));
    }
    @Test void attributionNeedsPhysicalObjectAndBoundRole()throws Exception{
        var fixture=IndexLabFixture.cases().get(212);
        assertEquals("peers.c",fixture.selected("p","idx_c"));
        assertEquals("tickets.c",fixture.selected("x","idx_c"));
        assertEquals("tickets.b",fixture.selected("x","idx_b"));
        assertNull(fixture.selected("p","idx_b"));
        assertEquals("tickets.a",IndexLabFixture.cases().get(205).selected("x","idx_a"));
        assertNull(fixture.selected("<derived2>","idx_c"));
        assertNull(fixture.selected("p",null));
        assertNull(IndexLabFixture.cases().get(213).selected("covered","idx_ab"));
    }
    @Test void duplicateOrInjectedFixtureIsRejected()throws Exception{
        var rows=java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/auto-optimize/index-v06.tsv"));
        rows.add(rows.getFirst().replace("id","0"));
        assertThrows(AssertionError.class,()->IndexLabFixture.parse(rows));
        rows.set(rows.size()-1,rows.get(1));
        assertThrows(AssertionError.class,()->IndexLabFixture.parse(rows));
        rows.removeLast();
        rows.set(1,rows.get(1).replace("orders","untrusted"));
        assertThrows(AssertionError.class,()->IndexLabFixture.parse(rows));
    }
    @Test void preflightTimeoutAndRefusalDoNotStartDocker()throws Exception{
        var seconds=java.util.concurrent.TimeUnit.SECONDS;
        var child=new ProcessBuilder("python3","-I","-c","import time;time.sleep(30)").start();
        assertThrows(AssertionError.class,()->IndexLabFixture.preflight(child,0,seconds));
        assertTrue(child.waitFor(3,seconds));
        var refused=new ProcessBuilder("python3","-I","-c","raise SystemExit(1)").start();
        assertThrows(AssertionError.class,()->IndexLabFixture.preflight(refused,3,seconds));
        assertFalse(refused.isAlive());
    }
    @Test void spaceIsSignedAndMissingIsNotZero(){
        var k0=WorkloadReleaseIT.M.createObjectNode().put("state","K0").put("secondaryAllocatedBytes",16384L);
        var k1=k0.deepCopy().put("state","K1");
        assertEquals(0,IndexLabFixture.space(k0,k1).required("deltaBytes").longValue());
        k1.put("secondaryAllocatedBytes",0L);
        assertEquals(-16384,IndexLabFixture.space(k1,k0).required("deltaBytes").longValue());
        k1.remove("secondaryAllocatedBytes");
        var unknown=IndexLabFixture.space(k0,k1);
        assertEquals("UNKNOWN",unknown.required("status").asText());
        assertFalse(unknown.has("deltaBytes"));
        assertThrows(IllegalArgumentException.class,()->IndexLabFixture.space(k0,k0));
    }
    @Test void missingSpacePrivilegeDoesNotHideOtherErrors()throws Exception{
        for(int code:List.of(1142,2013)){
            var statement=(java.sql.Statement)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{java.sql.Statement.class},(o,m,a)->{throw new java.sql.SQLException("test","HY000",code);});
            var side=WorkloadReleaseIT.M.createObjectNode();
            if(code==2013)assertThrows(java.sql.SQLException.class,()->IndexLabFixture.storage(statement,side));
            else{
                IndexLabFixture.storage(statement,side);
                assertEquals("ACCESS_DENIED",side.required("spaceReason").asText());
                assertFalse(side.has("secondaryAllocatedBytes"));
            }
        }
    }
}

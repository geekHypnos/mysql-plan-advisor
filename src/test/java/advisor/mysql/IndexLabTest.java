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
        assertNull(fixture.selected("x","idx_b"));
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
}

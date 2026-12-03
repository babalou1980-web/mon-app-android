package com.example.monapp;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgendaScopeTest {
    @Test public void localIsoDateChangesAtLocalMidnightNotUtc() {
        ZoneId zone = ZoneId.of("America/Toronto");
        assertEquals("2026-12-03", AgendaScope.day(Instant.parse("2026-12-04T04:59:59Z").toEpochMilli(), zone));
        assertEquals("2026-12-04", AgendaScope.day(Instant.parse("2026-12-04T05:00:00Z").toEpochMilli(), zone));
    }
    @Test public void validationRejectsInvalidAndInjectionIds() {
        assertEquals(Set.of("12", "3"), AgendaScope.sanitize(Arrays.asList("12", "12", "3", null, " 12", "-1", "+13", "001", "1) OR 1=1", "", "9223372036854775808")));
        assertEquals("calendar_id IN (?,?,?)", AgendaScope.filterForCalendars(3));
    }
    @Test public void excessiveScopeFailsClosed() {
        List<String> tooMany = IntStream.rangeClosed(0, AgendaScope.LIMIT).mapToObj(Integer::toString).toList();
        assertTrue(AgendaScope.sanitize(tooMany).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> AgendaScope.filterForCalendars(0));
        assertThrows(IllegalArgumentException.class, () -> AgendaScope.filterForCalendars(AgendaScope.LIMIT + 1));
    }
}

package com.example.monapp;

import org.junit.Test;

import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;

public class AgendaCentreCountTest {
    private final TimeZone montreal = TimeZone.getTimeZone("America/Toronto");
    private final TimeZone utc = TimeZone.getTimeZone("UTC");

    private Calendar day(TimeZone zone, int month, int date, int hour) {
        Calendar out = new GregorianCalendar(zone);
        out.clear();
        out.set(2026, month - 1, date, hour, 0);
        return out;
    }
    private long millis(TimeZone zone, int month, int date, int hour) {
        return day(zone, month, date, hour).getTimeInMillis();
    }

    @Test public void sameOccurrenceOnlyCountsOnce() {
        AgendaCentreCount count = new AgendaCentreCount(day(montreal, 12, 3, 12));
        long start = millis(montreal, 12, 3, 14);
        count.consider(7L, start, start + 3600000, false);
        count.consider(7L, start, start + 3600000, false);
        count.consider(7L, start + 3600000, start + 7200000, false);
        assertEquals(2, count.count());
    }

    @Test public void appointmentsUseLocalDayAndAllDayUsesUtcDate() {
        AgendaCentreCount count = new AgendaCentreCount(day(montreal, 12, 3, 12));
        long utcStart = millis(utc, 12, 3, 0);
        long utcEnd = millis(utc, 12, 4, 0);
        count.consider(1L, utcStart - 60000, utcStart, true);
        count.consider(2L, utcStart, utcEnd, true);
        count.consider(3L, utcEnd, utcEnd + 60000, true);
        count.consider(4L, utcStart, utcStart + 60000, false);
        count.consider(5L, utcEnd, utcEnd + 60000, false);
        assertEquals(2, count.count());
        assertEquals(utcStart, count.queryStart());
        assertEquals(millis(montreal, 12, 4, 0), count.queryEnd());
    }

    @Test public void instantaneousEventsAreCountedAtStartButNotAfterDay() {
        AgendaCentreCount count = new AgendaCentreCount(day(montreal, 12, 3, 12));
        long start = millis(montreal, 12, 3, 0);
        long end = millis(montreal, 12, 4, 0);
        count.consider(1L, start - 1, start - 1, false);
        count.consider(2L, start, start, false);
        count.consider(3L, end, end, false);
        count.consider(4L, start, start - 1, false);
        assertEquals(1, count.count());
    }

    @Test public void handlesDstAndExactMidnightWithoutDoubleCounting() {
        AgendaCentreCount count = new AgendaCentreCount(day(montreal, 3, 8, 12));
        long start = millis(montreal, 3, 8, 0);
        long end = millis(montreal, 3, 9, 0);
        assertEquals(23 * 3600000L, end - start);
        count.consider(1L, start - 60000, start, false);
        count.consider(2L, start - 60000, start + 60000, false);
        count.consider(3L, end - 60000, end + 60000, false);
        count.consider(4L, end, end + 60000, false);
        count.consider(5L, start + 60000, start, false);
        assertEquals(2, count.count());
    }
}

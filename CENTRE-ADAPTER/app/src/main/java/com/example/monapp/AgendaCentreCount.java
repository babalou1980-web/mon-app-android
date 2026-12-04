package com.example.monapp;

import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;

/** Local-day intersection and only the minimum fields needed to count event occurrences. */
final class AgendaCentreCount {
    private final long localStart, localEnd, utcStart, utcEnd;
    private final Set<String> unique = new HashSet<>();

    AgendaCentreCount(Calendar now) {
        Calendar day = (Calendar) now.clone();
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        localStart = day.getTimeInMillis();
        day.add(Calendar.DATE, 1);
        localEnd = day.getTimeInMillis();

        Calendar utc = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        utc.clear();
        utc.set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH));
        utcStart = utc.getTimeInMillis();
        utc.add(Calendar.DATE, 1);
        utcEnd = utc.getTimeInMillis();
    }

    long queryStart() { return Math.min(localStart, utcStart); }
    long queryEnd() { return Math.max(localEnd, utcEnd); }

    long localStart() { return localStart; }

    boolean includes(long begin, long end, boolean allDay) {
        long from = allDay ? utcStart : localStart;
        long until = allDay ? utcEnd : localEnd;
        return end >= begin && begin < until && (begin == end ? begin >= from : end > from);
    }

    void consider(long id, long begin, long end, boolean allDay) {
        if (!includes(begin, end, allDay)) return;
        unique.add(id + ":" + begin + ":" + end);
    }

    int count() { return unique.size(); }
}

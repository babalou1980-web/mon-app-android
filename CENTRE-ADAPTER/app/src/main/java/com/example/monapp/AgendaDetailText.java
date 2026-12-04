package com.example.monapp;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class AgendaDetailText {
    static final int LIMIT = 32;
    private static final int TITLE_LIMIT = 140;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.CANADA_FRENCH);

    private AgendaDetailText() {}

    static String time(long begin, boolean allDay, long localStart, ZoneId zone) {
        if (allDay) return "Toute la journée";
        if (begin < localStart) return "Commencé avant aujourd’hui";
        return TIME_FORMAT.format(Instant.ofEpochMilli(begin).atZone(zone));
    }

    static String title(String raw) {
        if (raw == null) return "Sans titre";
        var clean = new StringBuilder();
        boolean space = false;
        int remaining = TITLE_LIMIT;
        for (int i = 0; i < raw.length() && remaining > 0; ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = clean.length() > 0;
            } else if (!Character.isISOControl(cp) &&
                    (Character.getType(cp) != Character.FORMAT || cp == 0x200c || cp == 0x200d)) {
                if (space && remaining > 1) {
                    clean.append(' ');
                    remaining--;
                }
                clean.appendCodePoint(cp);
                space = false;
                remaining--;
            }
        }
        return clean.length() == 0 ? "Sans titre" : clean.toString();
    }
}

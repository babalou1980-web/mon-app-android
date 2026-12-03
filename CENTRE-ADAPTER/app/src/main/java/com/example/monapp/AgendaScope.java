package com.example.monapp;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

final class AgendaScope {
    static final int LIMIT = 50;
    private AgendaScope() {}

    static Set<String> sanitize(Collection<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        for (String candidate : ids) {
            if (candidate == null || candidate.isEmpty()) continue;
            try {
                long parsed = Long.parseLong(candidate);
                if (parsed >= 0 && Long.toString(parsed).equals(candidate)) out.add(candidate);
            } catch (NumberFormatException ignored) {}
            if (out.size() > LIMIT) return Collections.emptySet();
        }
        return out;
    }

    static String filterForCalendars(int count) {
        if (count < 1 || count > LIMIT) throw new IllegalArgumentException("scope");
        return "calendar_id IN (" + String.join(",", Collections.nCopies(count, "?")) + ")";
    }

    static String day(long millis, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString();
    }
}

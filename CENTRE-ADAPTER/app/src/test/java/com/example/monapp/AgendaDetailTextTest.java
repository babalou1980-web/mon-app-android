package com.example.monapp;

import org.junit.Test;
import java.time.Instant;
import java.time.ZoneId;
import static org.junit.Assert.assertEquals;

public class AgendaDetailTextTest {
    private final ZoneId montreal = ZoneId.of("America/Toronto");
    private final long midnight = Instant.parse("2026-12-04T05:00:00Z").toEpochMilli();

    @Test public void showsLocalTimeAndDistinguishesMidnightFromEarlierStart() {
        assertEquals("09:30", AgendaDetailText.time(Instant.parse("2026-12-04T14:30:00Z").toEpochMilli(),
                false, midnight, montreal));
        assertEquals("00:00", AgendaDetailText.time(midnight, false, midnight, montreal));
        assertEquals("Commencé avant aujourd’hui", AgendaDetailText.time(midnight - 1, false, midnight, montreal));
        assertEquals("Toute la journée", AgendaDetailText.time(midnight - 3600000, true, midnight, montreal));
    }

    @Test public void stripsControlCharactersButKeepsVisibleUnicode() {
        assertEquals("Réunion avec Léa", AgendaDetailText.title("  Réunion\tavec\r\n Léa \u202e"));
        assertEquals("Sans titre", AgendaDetailText.title(" \u0000 \u202e"));
        assertEquals("Sans titre", AgendaDetailText.title(null));
        String title = AgendaDetailText.title("📅".repeat(160));
        assertEquals("📅".repeat(140), title);
    }
}

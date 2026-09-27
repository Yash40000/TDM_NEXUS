package io.forgetdm.provision;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DATE_AFTER keeps the shape of its base and accepts days, hours and minutes. */
class DateAfterUnitsTest {
    @Test
    void datesTimestampsAndUnits() {
        Random r = new Random(3);
        for (int k = 0; k < 200; k++) {
            String d = SyntheticGenService.dateAfter("2024-05-01", "10", r);
            long days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse("2024-05-01"), LocalDate.parse(d));
            assertTrue(days >= 0 && days <= 10, d);
            String t = SyntheticGenService.dateAfter("2024-05-01T09:00:00", "90m", r);
            long minutes = Duration.between(LocalDateTime.parse("2024-05-01T09:00:00"), LocalDateTime.parse(t)).toMinutes();
            assertTrue(minutes >= 0 && minutes <= 90, t);
            String z = SyntheticGenService.dateAfter("2024-05-01T09:00:00Z", "8h", r);
            assertTrue(z.endsWith("Z") && Duration.between(LocalDateTime.parse("2024-05-01T09:00:00"), LocalDateTime.parse(z.substring(0, 19))).toHours() <= 8, z);
            String spaced = SyntheticGenService.dateAfter("2024-05-01 09:00:00", "2h", r);
            assertTrue(spaced.matches("2024-05-01 \\d{2}:\\d{2}:\\d{2}"), spaced);
        }
        assertTrue(SyntheticGenService.dateAfter("2024-05-01", "3h", new Random(1)).startsWith("2024-05-01T0"));
        assertEquals("not a date", SyntheticGenService.dateAfter("not a date", "3", new Random(1)));
        assertThrows(IllegalArgumentException.class, () -> io.forgetdm.core.synth.Generators.validateConfiguration("DATE_AFTER", "open_date", "3 weeks"));
    }
}

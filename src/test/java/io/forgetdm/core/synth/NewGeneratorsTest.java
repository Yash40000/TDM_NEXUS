package io.forgetdm.core.synth;

import io.forgetdm.core.expr.FieldTemplate;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Person, contact, calendar, finance and network generators added to fill catalogue gaps. */
class NewGeneratorsTest {

    private static List<String> sample(String generator, String p1, String p2, int rows) {
        Generators.validateConfiguration(generator, p1, p2);
        var g = Generators.of(generator, p1, p2, 11L, "t." + generator.toLowerCase());
        Random r = new Random(5);
        List<String> out = new java.util.ArrayList<>();
        for (long i = 1; i <= rows; i++) out.add(g.apply(i, r));
        return out;
    }

    private static void all(List<String> values, Predicate<String> rule, String what) {
        for (String v : values) assertTrue(rule.test(v), what + ": " + v);
    }

    @Test
    void ssnFormatsAndNeverIssuedRange() {
        all(sample("SSN", null, null, 200), v -> v.matches("\\d{3}-\\d{2}-\\d{4}") && !v.startsWith("666") && !v.startsWith("000")
                && Integer.parseInt(v.substring(0, 3)) < 900, "valid dashed");
        all(sample("SSN", "DIGITS", "NEVER_ISSUED", 200), v -> v.matches("9\\d{8}"), "never issued digits");
        all(sample("SSN", "SPACES", null, 20), v -> v.matches("\\d{3} \\d{2} \\d{4}"), "spaced");
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("SSN", "DOTS", null));
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("SSN", null, "FAKE"));
    }

    @Test
    void dateOfBirthMatchesTheAgeRange() {
        all(sample("DATE_OF_BIRTH", "0", "17", 400), v -> {
            int age = Period.between(LocalDate.parse(v), LocalDate.now()).getYears();
            return age >= 0 && age <= 17;
        }, "minor");
        all(sample("DATE_OF_BIRTH", "65", "90", 400), v -> {
            int age = Period.between(LocalDate.parse(v), LocalDate.now()).getYears();
            return age >= 65 && age <= 90;
        }, "senior");
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("DATE_OF_BIRTH", "40", "20"));
    }

    @Test
    void cardExpiryCvvAndBankCodes() {
        YearMonth now = YearMonth.now();
        all(sample("CARD_EXPIRY", "1", "36", 200), v -> {
            YearMonth ym = YearMonth.parse(v, DateTimeFormatter.ofPattern("MM/yy"));
            return !ym.isBefore(now.plusMonths(1)) && !ym.isAfter(now.plusMonths(36));
        }, "expiry");
        all(sample("CVV", null, null, 50), v -> v.matches("\\d{3}"), "cvv");
        all(sample("CVV", "4", null, 50), v -> v.matches("\\d{4}"), "amex cvv");
        all(sample("IFSC", null, null, 50), v -> v.matches("[A-Z]{4}0\\d{6}"), "ifsc");
        all(sample("IFSC", "HDFC", null, 10), v -> v.startsWith("HDFC0"), "ifsc bank");
        all(sample("SORT_CODE", null, null, 20), v -> v.matches("\\d{2}-\\d{2}-\\d{2}"), "sort code");
        all(sample("EIN", null, null, 50), v -> v.matches("\\d{2}-\\d{7}") && !v.startsWith("00") && !v.startsWith("07"), "ein");
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("IFSC", "HD1", null));
    }

    @Test
    void passwordsFollowTheirStyle() {
        all(sample("PASSWORD", "16", "STRONG", 300), v -> v.length() == 16 && v.matches(".*[A-Z].*") && v.matches(".*[a-z].*")
                && v.matches(".*\\d.*") && v.matches(".*[!#$%&*+\\-=?@_].*"), "strong");
        all(sample("PASSWORD", "6", "PIN", 50), v -> v.matches("\\d{6}"), "pin");
        all(sample("PASSWORD", null, "LETTERS", 50), v -> v.matches("[A-Za-z]{12}"), "letters");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                FieldTemplate.compile("${p | sha256}").render(f -> "abc"));
    }

    @Test
    void nationalIdsAreFormatValid() {
        all(sample("NATIONAL_ID", "CA_SIN", null, 300), v -> v.matches("[1-7]\\d{8}") && luhn(v), "sin");
        all(sample("NATIONAL_ID", "IN_PAN", null, 100), v -> v.matches("[A-Z]{3}P[A-Z]\\d{4}[A-Z]"), "pan");
        all(sample("NATIONAL_ID", "IN_AADHAAR", "SPACED", 300), v -> v.matches("[2-9]\\d{3} \\d{4} \\d{4}") && verhoeff(v.replace(" ", "")), "aadhaar");
        all(sample("NATIONAL_ID", "UK_NINO", null, 300), v -> v.matches("[A-Z]{2}\\d{6}[A-D]")
                && !Set.of("BG", "GB", "KN", "NK", "NT", "TN", "ZZ").contains(v.substring(0, 2))
                && "DFIQUV".indexOf(v.charAt(0)) < 0 && "DFIQUVO".indexOf(v.charAt(1)) < 0, "nino");
    }

    @Test
    void phonesUseFictionalRangesWhereTheyExist() {
        all(sample("PHONE_BY_COUNTRY", "US", null, 100), v -> v.matches("\\(\\d{3}\\) 555-01\\d{2}"), "us");
        all(sample("PHONE_BY_COUNTRY", "UK", "E164", 100), v -> v.matches("\\+447700900\\d{3}"), "uk");
        all(sample("PHONE_BY_COUNTRY", "IN", "E164", 100), v -> v.matches("\\+91[6-9]\\d{9}"), "in");
    }

    @Test
    void addressLine2FillsTheRequestedShare() {
        List<String> values = sample("ADDRESS_LINE2", "30", null, 2000);
        long filled = values.stream().filter(v -> !v.isEmpty()).count();
        assertTrue(filled > 480 && filled < 720, "filled " + filled);
        all(values, v -> v.isEmpty() || v.matches("(Apt \\d+[A-F]?|Suite \\d{3}|Unit \\d+|Floor \\d+)"), "line2");
    }

    @Test
    void calendarSequencesAndBusinessHours() {
        assertEquals(List.of("2024-03-01T09:00:00Z", "2024-03-01T09:15:00Z", "2024-03-01T09:30:00Z"),
                sample("TIMESTAMP_SEQUENCE", "2024-03-01T09:00:00Z", "15m", 3));
        assertEquals("2024-03-15T09:00:00Z", sample("TIMESTAMP_SEQUENCE", "2024-03-01T09:00:00Z", "1w", 3).get(2));
        assertThrows(IllegalArgumentException.class, () -> Generators.validateConfiguration("TIMESTAMP_SEQUENCE", null, "5 fortnights"));
        all(sample("BUSINESS_HOURS_TIMESTAMP", "2024-01-01", "2024-01-31", 500), v -> {
            LocalDateTime t = LocalDateTime.parse(v);
            return t.getDayOfWeek() != DayOfWeek.SATURDAY && t.getDayOfWeek() != DayOfWeek.SUNDAY
                    && t.getHour() >= 9 && t.getHour() < 17 && t.getMonthValue() == 1;
        }, "business hours");
    }

    @Test
    void userAgentsAndPresets() {
        all(sample("USER_AGENT", null, null, 30), v -> v.startsWith("Mozilla/5.0 ("), "ua");
        all(sample("NAME_TITLE", null, null, 30), v -> Set.of("Mr", "Ms", "Mrs", "Miss", "Dr", "Mx").contains(v), "title");
        Set<String> currencies = new HashSet<>(sample("CURRENCY_CODE", null, null, 300));
        assertTrue(currencies.contains("INR") && currencies.contains("USD"), currencies.toString());
    }

    private static boolean luhn(String digits) {
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(digits.length() - 1 - i) - '0';
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
        }
        return sum % 10 == 0;
    }

    private static boolean verhoeff(String digits) {
        int[][] d = {{0,1,2,3,4,5,6,7,8,9},{1,2,3,4,0,6,7,8,9,5},{2,3,4,0,1,7,8,9,5,6},{3,4,0,1,2,8,9,5,6,7},{4,0,1,2,3,9,5,6,7,8},{5,9,8,7,6,0,4,3,2,1},{6,5,9,8,7,1,0,4,3,2},{7,6,5,9,8,2,1,0,4,3},{8,7,6,5,9,3,2,1,0,4},{9,8,7,6,5,4,3,2,1,0}};
        int[][] p = {{0,1,2,3,4,5,6,7,8,9},{1,5,7,6,2,8,3,0,9,4},{5,8,0,3,7,9,6,1,4,2},{8,9,1,6,0,4,3,5,2,7},{9,4,5,3,1,2,6,8,7,0},{4,2,8,6,5,7,3,9,0,1},{2,7,9,3,8,0,6,4,1,5},{7,0,4,6,9,1,3,2,5,8}};
        int c = 0;
        for (int i = 0; i < digits.length(); i++) c = d[c][p[i % 8][digits.charAt(digits.length() - 1 - i) - '0']];
        return c == 0;
    }
}

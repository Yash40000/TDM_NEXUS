package io.forgetdm.core.synth;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Pure configuration checks shared by design, preview and runtime factory. No data access. */
public final class GeneratorConfiguration {
    private static final Set<String> NAMES = Set.copyOf(Generators.catalog());
    private GeneratorConfiguration() {}

    public static void validate(String name, String param1, String param2) {
        String fn = name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
        if (!NAMES.contains(fn)) throw bad("Unknown generator: " + fn);
        if (GeneratorPacks.contains(fn)) { GeneratorPacks.compile(fn, param1, param2); return; }
        String p1 = blank(param1), p2 = blank(param2);
        switch (fn) {
            case "INT_RANGE" -> integerRange(fn, p1, p2, 0, 100);
            case "AGE" -> integerRange(fn, p1, p2, 18, 79);
            case "DATE_OF_BIRTH" -> {
                integerRange(fn, p1, p2, 18, 80);
                if (integer(p1, 18, fn + " minimum") < 0 || integer(p2, 80, fn + " maximum") > 130)
                    throw bad("DATE_OF_BIRTH ages must be between 0 and 130");
            }
            case "CARD_EXPIRY" -> {
                integerRange(fn, p1, p2, 1, 60);
                if (integer(p1, 1, fn + " minimum") < -120 || integer(p2, 60, fn + " maximum") > 240)
                    throw bad("CARD_EXPIRY months must be between -120 and 240");
            }
            case "DECIMAL_RANGE" -> decimalRange(fn, p1, p2, 0, 1000);
            case "LATITUDE" -> {
                decimalRange(fn, p1, p2, 24.5, 49.5);
                if (number(p1, 24.5, fn) < -90 || number(p2, 49.5, fn) > 90)
                    throw bad("LATITUDE bounds must be between -90 and 90");
            }
            case "LONGITUDE" -> {
                decimalRange(fn, p1, p2, -124.8, -66.9);
                if (number(p1, -124.8, fn) < -180 || number(p2, -66.9, fn) > 180)
                    throw bad("LONGITUDE bounds must be between -180 and 180");
            }
            case "CURRENCY_USD" -> decimalRange(fn, "1", p1, 1, 10000);
            case "NORMAL_INT", "NORMAL_DECIMAL" -> {
                double mean = number(p1, 0, fn + " mean");
                if (fn.equals("NORMAL_INT") && (mean < Integer.MIN_VALUE || mean > Integer.MAX_VALUE))
                    throw bad("NORMAL_INT mean must fit a signed 32-bit integer");
                if (number(p2, 1, fn + " standard deviation") < 0)
                    throw bad(fn + " standard deviation must be non-negative");
            }
            case "SSN" -> {
                choice(p1, "SSN format", Set.of("DASHED", "DIGITS", "SPACES"));
                choice(p2, "SSN range", Set.of("VALID", "NEVER_ISSUED"));
            }
            case "CREDIT_CARD" -> {
                String mix = p1 == null ? Generators.CARD_MIX_DEFAULT : p1;
                validateWeights(mix);
                for (String part : mix.split("\\|", -1)) {
                    String brand = part.substring(0, part.indexOf(':')).trim().toUpperCase(Locale.ROOT);
                    if (!Generators.CARD_BRANDS.containsKey(brand))
                        throw bad("CREDIT_CARD brand '" + brand + "' is not supported; use " + String.join(", ", new java.util.TreeSet<>(Generators.CARD_BRANDS.keySet())));
                }
                if (p2 != null) choice(p2.trim().toUpperCase(Locale.ROOT), "CREDIT_CARD format", Set.of("DIGITS", "SPACES", "DASHES"));
            }
            case "WEIGHTED", "GENDER_WEIGHTED" -> validateWeights(p1 == null
                    ? (fn.equals("WEIGHTED") ? "A:1" : "F:50|M:50|X:0") : p1);
            case "BOOLEAN_WEIGHTED" -> boundedInteger(p1, 50, 0, 100, fn + " true percentage");
            case "ALPHA", "ALPHANUMERIC" -> boundedInteger(p1, 12, 1, 4096, fn + " length");
            case "NUMERIC_STRING" -> boundedInteger(p1, 10, 1, 4096, fn + " length");
            case "ACCOUNT_NUMBER" -> boundedInteger(p1, 12, 1, 4096, fn + " length");
            case "PADDED_SEQUENCE" -> boundedInteger(p1, 8, 1, 4096, fn + " width");
            case "LOREM_SENTENCE" -> boundedInteger(p1, 8, 1, 4096, fn + " words");
            case "DATE_RECENT", "DATE_FUTURE" -> boundedInteger(p1, 365, 1, Integer.MAX_VALUE, fn + " days");
            case "TIMESTAMP_RECENT" -> boundedInteger(p1, 1440, 1, Integer.MAX_VALUE, fn + " minutes");
            case "DATE_BETWEEN" -> {
                LocalDate start = date(p1, LocalDate.now().minusDays(30), "DATE_BETWEEN start");
                LocalDate end = date(p2, LocalDate.now().plusDays(30), "DATE_BETWEEN end");
                if (start.isAfter(end)) throw bad("DATE_BETWEEN start must not be after end");
            }
            case "SEQUENCE" -> {
                if (p2 != null) {
                    try { if (Long.parseLong(p2.trim()) < 0) throw bad("SEQUENCE offset must be non-negative"); }
                    catch (NumberFormatException ex) { throw bad("SEQUENCE offset must be a whole number"); }
                }
            }
            case "ENUM", "STATUS" -> {
                if (p1 != null) for (String choice : p1.split("\\|", -1))
                    if (choice.isBlank()) throw bad(fn + " must not contain empty choices");
            }
            case "COPY", "LOOKUP" -> required(p1, fn + " requires a referenced column");
            case "REFERENCE_TABLE" -> ReferenceTableSpec.parse(p1, p2);
            case "DATE_AFTER" -> {
                required(p1, "DATE_AFTER requires a referenced date column");
                if (p2 != null && !p2.trim().matches("(?i)\\d{1,9}\\s*[mhd]?"))
                    throw bad("DATE_AFTER amount must be a whole number, optionally followed by m (minutes), h (hours) or d (days), e.g. 30, 8h or 90m");
            }
            case "TEMPLATE" -> {
                required(p1, "TEMPLATE requires an expression");
                io.forgetdm.core.expr.FieldTemplate.compile(p1);   // syntax and function names, with a clear message
            }
            case "CASE" -> {
                required(p1, "CASE requires a referenced column");
                required(p2, "CASE requires a value=replacement mapping");
                Set<String> labels = new HashSet<>();
                for (String entry : p2.split("\\|", -1)) {
                    int split = entry.indexOf('=');
                    if (split <= 0 || entry.substring(0, split).isBlank()
                            || !labels.add(entry.substring(0, split).trim()))
                        throw bad("CASE requires distinct value=replacement mappings");
                }
            }
            case "PATTERN" -> PatternGenerator.compile(p1);
            case "IBAN" -> {
                choice(p1, "IBAN country", Set.of("DE", "GB", "NL"));
                choice(p2, "IBAN format", Set.of("COMPACT", "SPACED"));
            }
            default -> { /* Specialized factories and dependency preflight validate their own context. */ }
        }
    }

    private static void validateWeights(String spec) {
        long total = 0;
        Set<String> labels = new HashSet<>();
        for (String part : spec.split("\\|", -1)) {
            int split = part.indexOf(':');
            if (split <= 0 || split != part.lastIndexOf(':') || split == part.length() - 1)
                throw bad("Weights must use label:non-negative-integer separated by |");
            String label = part.substring(0, split).trim();
            if (label.isBlank() || !labels.add(label)) throw bad("Weighted labels must be nonempty and distinct");
            int weight = boundedInteger(part.substring(split + 1), 0, 0, Integer.MAX_VALUE, "Weight for " + label);
            total += weight;
            if (total > Integer.MAX_VALUE) throw bad("Total weight must not exceed " + Integer.MAX_VALUE);
        }
        if (total == 0) throw bad("At least one weight must be positive");
    }

    private static void integerRange(String fn, String p1, String p2, int low, int high) {
        int min = integer(p1, low, fn + " minimum"), max = integer(p2, high, fn + " maximum");
        if (min > max) throw bad(fn + " minimum must not exceed maximum");
    }

    private static void decimalRange(String fn, String p1, String p2, double low, double high) {
        double min = number(p1, low, fn + " minimum"), max = number(p2, high, fn + " maximum");
        if (min > max || !Double.isFinite(max - min)) throw bad(fn + " requires finite, ordered bounds");
    }

    private static int boundedInteger(String value, int fallback, int min, int max, String label) {
        int parsed = integer(value, fallback, label);
        if (parsed < min || parsed > max) throw bad(label + " must be between " + min + " and " + max);
        return parsed;
    }

    private static int integer(String value, int fallback, String label) {
        if (value == null) return fallback;
        try { return Integer.parseInt(value.trim()); }
        catch (NumberFormatException ex) { throw bad(label + " must be a whole number"); }
    }

    private static double number(String value, double fallback, String label) {
        if (value == null) return fallback;
        try {
            double parsed = Double.parseDouble(value.trim());
            if (!Double.isFinite(parsed)) throw bad(label + " must be finite");
            return parsed;
        } catch (NumberFormatException ex) { throw bad(label + " must be numeric"); }
    }

    private static LocalDate date(String value, LocalDate fallback, String label) {
        if (value == null) return fallback;
        try { return LocalDate.parse(value.trim()); }
        catch (RuntimeException ex) { throw bad(label + " must be a real ISO date (yyyy-MM-dd)"); }
    }

    private static void choice(String value, String label, Set<String> options) {
        if (value != null && !options.contains(value.trim().toUpperCase(Locale.ROOT)))
            throw bad(label + " must be one of " + String.join(", ", options));
    }
    private static String blank(String value) { return value == null || value.isBlank() ? null : value; }
    private static void required(String value, String message) { if (value == null) throw bad(message); }
    private static IllegalArgumentException bad(String message) { return new IllegalArgumentException(message); }
}

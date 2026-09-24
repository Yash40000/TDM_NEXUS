package io.forgetdm.core.temenos;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Typed driver criteria; never interpolated as SQL or XPath. */
public final class TemenosFilter {
    public static final Set<String> OPERATORS = Set.of("ALL", "EQUALS", "NOT_EQUALS", "IN", "NOT_IN", "IS_EMPTY", "NOT_EMPTY", "NUM_GT", "NUM_GE", "NUM_LT", "NUM_LE", "NUM_BETWEEN", "DATE_BEFORE", "DATE_AFTER", "DATE_BETWEEN");
    private TemenosFilter() {}
    public static void validate(String operator, String value) {
        if (!OPERATORS.contains(operator == null ? "" : operator)) throw new IllegalArgumentException("Choose a supported driver filter");
        if (Set.of("ALL", "IS_EMPTY", "NOT_EMPTY").contains(operator)) return;
        if (value == null || value.length() > 2000) throw new IllegalArgumentException("Driver filter value is required (at most 2,000 characters)");
        if (operator.equals("IN") || operator.equals("NOT_IN")) {
            String[] items = entries(value); if (items.length < 1 || items.length > 100 || Arrays.stream(items).anyMatch(String::isEmpty)) throw new IllegalArgumentException("Enter 1–100 nonempty exact values, one per line");
        }
        if (operator.startsWith("NUM_")) {
            if (operator.endsWith("BETWEEN")) { var v = pair(value); if (number(v[0]).compareTo(number(v[1])) > 0) throw new IllegalArgumentException("Numeric range lower bound exceeds upper bound"); }
            else number(value);
        }
        if (operator.startsWith("DATE_")) {
            if (operator.endsWith("BETWEEN")) { var v = pair(value); if (date(v[0]).isAfter(date(v[1]))) throw new IllegalArgumentException("Date range lower bound exceeds upper bound"); }
            else date(value);
        }
    }
    private static String[] entries(String value) { return value.split("\\r?\\n", -1); }
    private static String[] pair(String value) { String[] v = entries(value); if (v.length != 2) throw new IllegalArgumentException("Enter lower and upper bounds on separate lines"); return v; }
    private static BigDecimal number(String value) {
        // Exclude exponents and enormous input before parsing. Identifiers remain strings.
        if (value == null || !value.matches("[+-]?[0-9]{1,80}(?:\\.[0-9]{1,30})?")) throw new IllegalArgumentException("Numeric filter requires plain decimal values in the criterion and selected field");
        return new BigDecimal(value);
    }
    private static LocalDate date(String value) {
        try { if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException(); return LocalDate.parse(value); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Date filter requires valid ISO dates (YYYY-MM-DD) in the criterion and selected field"); }
    }
    public static boolean matches(String operator, String expected, String actual) {
        if (operator.equals("ALL")) return true;
        if (operator.equals("IS_EMPTY")) return actual == null || actual.isEmpty();
        if (operator.equals("NOT_EMPTY")) return actual != null && !actual.isEmpty();
        if (actual == null) return false; // Missing fields are not matches for NOT_EQUALS/NOT_IN.
        return switch (operator) {
            case "EQUALS" -> actual.equals(expected);
            case "NOT_EQUALS" -> !actual.equals(expected);
            case "IN" -> Arrays.asList(entries(expected)).contains(actual);
            case "NOT_IN" -> !Arrays.asList(entries(expected)).contains(actual);
            case "NUM_GT" -> number(actual).compareTo(number(expected)) > 0;
            case "NUM_GE" -> number(actual).compareTo(number(expected)) >= 0;
            case "NUM_LT" -> number(actual).compareTo(number(expected)) < 0;
            case "NUM_LE" -> number(actual).compareTo(number(expected)) <= 0;
            case "NUM_BETWEEN" -> { var bounds = pair(expected); yield number(actual).compareTo(number(bounds[0])) >= 0 && number(actual).compareTo(number(bounds[1])) <= 0; }
            case "DATE_BEFORE" -> date(actual).isBefore(date(expected));
            case "DATE_AFTER" -> date(actual).isAfter(date(expected));
            case "DATE_BETWEEN" -> { var bounds = pair(expected); yield !date(actual).isBefore(date(bounds[0])) && !date(actual).isAfter(date(bounds[1])); }
            default -> throw new IllegalArgumentException("Unsupported driver operator");
        };
    }
}

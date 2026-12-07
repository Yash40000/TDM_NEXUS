package io.forgetdm.core.mask;

import io.forgetdm.common.ApiException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.chrono.IsoEra;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure masking-parameter validation shared by policy, architecture, and catalogue callers.
 * Tenant-scoped lookups and saved-script authorization remain with the owning service.
 */
public final class MaskingRuleValidator {
    private MaskingRuleValidator() { }

    public static void validate(MaskFunction fn, String param1, String param2) {
        switch (fn) {
            case FIRST_NAME, MIDDLE_NAME, LAST_NAME -> {
                optionalCase(param1, fn.name() + " param1");
                if (IndianPersonNameMask.configured(param2)) IndianPersonNameMask.options(param2);
                else if (!"LOCALE_IN".equalsIgnoreCase(param2) && !"LOCALE_IN_V2".equalsIgnoreCase(param2)) optionalCase(param2, fn.name() + " param2");
            }
            case COMPANY -> {
                var options = CompanyNameNormalization.options(param1);
                if (!"CATALOG_V2".equalsIgnoreCase(options.catalogue())) optionalCase(options.catalogue(), "COMPANY param1");
                optionalCase(param2, "COMPANY param2");
            }
            case ADDRESS_STREET, FORMAT_PRESERVE -> {
                optionalCase(param1, fn.name() + " param1");
                optionalCase(param2, fn.name() + " param2");
            }
            case FULL_NAME -> {
                optionalChoice(param1, "FULL_NAME param1", Set.of(
                        "FIRST LAST", "FIRST MIDDLE LAST", "FIRST MID LAST", "LAST FIRST",
                        "LAST MIDDLE FIRST", "LAST MID FIRST", "LAST, FIRST",
                        "LAST, FIRST MIDDLE", "FIRST, LAST"));
                if (IndianPersonNameMask.configured(param2)) IndianPersonNameMask.options(param2);
                else if (!"LOCALE_IN".equalsIgnoreCase(param2) && !"LOCALE_IN_V2".equalsIgnoreCase(param2)) optionalCase(param2, "FULL_NAME param2");
            }
            case EMAIL -> {
                if (param1 != null && !param1.toLowerCase(Locale.ROOT).endsWith(".txt")) {
                    optionalChoice(param1, "EMAIL param1", Set.of(
                            "NAME_SAFE", "USER_SAFE", "HASH_LOCAL", "REDACT_LOCAL", "PRESERVE_DOMAIN"));
                }
                optionalChoice(param2, "EMAIL param2", Set.of("SAFE_DOMAIN", "PRESERVE_DOMAIN"));
            }
            case PHONE -> {
                optionalChoice(param1, "PHONE param1", Set.of(
                        "FORMAT_PRESERVE", "PRESERVE_AREA", "KEEP_LAST4", "REDACT", "DIGITS_ONLY"));
                optionalChoice(param2, "PHONE param2", Set.of("PRESERVE_COUNTRY", "OBFUSCATE_ALL", "COUNTRY_IN", "COUNTRY_IN_FAX", "COUNTRY_US"));
            }
            case SSN -> {
                optionalChoice(param1, "SSN param1", Set.of(
                        "VALID_PRESERVE_AREA", "VALID_RANDOM_AREA", "KEEP_LAST4", "REDACT", "FORMAT_PRESERVE"));
                optionalChoice(param2, "SSN param2", Set.of("PRESERVE_FORMAT", "DASHED", "DIGITS_ONLY"));
            }
            case CREDIT_CARD -> {
                optionalChoice(param1, "CREDIT_CARD param1", Set.of(
                        "VALID_PRESERVE_BIN", "VALID_RANDOM_BIN", "VALID_KEEP_LAST4", "KEEP_LAST4",
                        "FORMAT_PRESERVE", "REDACT"));
                optionalChoice(param2, "CREDIT_CARD param2", Set.of(
                        "PRESERVE_FORMAT", "SPACES", "DASHES", "DIGITS_ONLY"));
            }
            case DATE_SHIFT -> {
                validateDateShift(param1);
                validateDateFormat(param2, "DATE_SHIFT param2");
            }
            case DOB_AGE_BAND -> {
                if (param1 != null) {
                    int band = parseInteger(param1, "DOB_AGE_BAND param1 must be a positive integer");
                    if (band < 1) throw ApiException.bad("DOB_AGE_BAND param1 must be a positive integer");
                }
                validateDateFormat(param2, "DOB_AGE_BAND param2");
            }
            case ADDRESS_US -> {
                optionalChoice(param1, "ADDRESS_US param1", Set.of(
                        "FULL", "LINE1", "LINE2", "CITY", "STATE", "ZIP", "COUNTRY"));
                validateAddressMode(param2, "ADDRESS_US param2");
            }
            case ADDRESS_IN -> {
                optionalChoice(param1, "ADDRESS_IN part", Set.of("FULL", "LINE1", "LINE2", "CITY", "STATE", "PIN", "ZIP", "COUNTRY"));
                try { IndianAddressMask.options(param2); }
                catch (IllegalArgumentException e) { throw ApiException.bad(e.getMessage()); }
            }
            case CITY_STATE_ZIP -> {
                optionalChoice(param1, "CITY_STATE_ZIP param1", Set.of("FULL", "CITY", "STATE", "ZIP"));
                validateAddressMode(param2, "CITY_STATE_ZIP param2");
            }
            case CHARACTER_MAP -> {
                validatePreserveRanges(param1);
                optionalCase(param2, "CHARACTER_MAP param2");
            }
            case SECURE_LOOKUP -> require(param1, "SECURE_LOOKUP param1 needs pipe-delimited values, a seedlist file, or @value-list");
            case DIRECT_LOOKUP -> require(param1, "DIRECT_LOOKUP param1 needs source=>replacement pairs or @value-list");
            case HASH_LOOKUP -> require(param1, "HASH_LOOKUP param1 needs replacement rows or @value-list");
            case SCRIPT -> require(param1, "SCRIPT param1 needs a saved script name");
            case DERIVED -> {
                require(param1, "DERIVED param1 needs a template, e.g. ${first_name} ${last_name}");
                try { io.forgetdm.core.expr.FieldTemplate.compile(param1); }
                catch (IllegalArgumentException e) { throw ApiException.bad("DERIVED template: " + e.getMessage()); }
                optionalChoice(param2, "DERIVED param2", Set.of("FAIL", "EMPTY"));
            }
            case BY_INDICATOR -> validateIndicatorMap(param1, param2);
            case PARTIAL_MASK -> validatePartialMask(param1, param2);
            case PHONE_SPLIT -> validateSplitColumns(fn, param1, param2, 2);
            case SSN_SPLIT -> validateSplitColumns(fn, param1, param2, 3);
            case DATE_SPLIT -> validateDateSplit(param1, param2);
            case AGE -> {
                require(param1, "AGE param1 shift is required");
                if (!param1.trim().matches("(?i)(?:[+-]?\\d+\\s*[ymwd]\\s*)+"))
                    throw ApiException.bad("AGE param1 must contain only y/m/w/d shift tokens");
                validateDateFormat(param2, "AGE param2");
            }
            case TOKENIZE -> {
                if (param2 != null) {
                    int length = parseInteger(param2, "TOKENIZE param2 must be an integer from 12 to 64");
                    if (length < 12 || length > 64) throw ApiException.bad("TOKENIZE param2 must be from 12 to 64");
                }
            }
            case NUMERIC_NOISE -> validateNumericNoise(param1, param2);
            case MIN_MAX -> validateMinMax(param1, param2);
            case NUMERIC_BUCKET -> validateNumericBucket(param1, param2);
            case DATE_GENERALIZE -> {
                require(param1, "DATE_GENERALIZE param1 period is required");
                optionalChoice(param1, "DATE_GENERALIZE param1", Set.of("YEAR", "MONTH", "DAY"));
                dateGeneralizationFormatter(param2);
            }
            case REDACT -> validateRedact(param1, param2);
            case BANK_ACCOUNT -> optionalChoice(param1, "BANK_ACCOUNT param1",
                    Set.of("KEEP_LAST4", "FORMAT_PRESERVE", "REDACT"));
            case IBAN -> {
                optionalChoice(param1, "IBAN param1", Set.of("PRESERVE_COUNTRY", "RANDOM_COUNTRY"));
                optionalChoice(param2, "IBAN param2", Set.of("PRESERVE_FORMAT", "COMPACT"));
            }
            case SWIFT_BIC -> optionalChoice(param1, "SWIFT_BIC param1",
                    Set.of("PRESERVE_COUNTRY", "RANDOM_COUNTRY"));
            case ABA_ROUTING -> optionalChoice(param1, "ABA_ROUTING param1",
                    Set.of("PRESERVE_FED_DISTRICT", "RANDOM_DISTRICT"));
            case NATIONAL_ID -> {
                optionalChoice(param1, "NATIONAL_ID param1", Set.of("GENERIC", "US", "CA", "UK", "IN_PAN", "IN_AADHAAR", "IN_IFSC",
                        "IN_GSTIN", "IN_UPI", "IN_MICR", "IN_VID", "IN_PASSPORT", "IN_VOTER_ID", "IN_DRIVING_LICENCE"));
                if (param2 != null && param2.contains("=")) {
                    var links = io.forgetdm.core.synth.IndianIdentifiers.links(param2);
                    if (!("IN_PAN".equalsIgnoreCase(param1) || "IN_GSTIN".equalsIgnoreCase(param1))
                            || (links.containsKey("GST_STATE") && !"IN_GSTIN".equalsIgnoreCase(param1)))
                        throw ApiException.bad("SURNAME applies to PAN/GSTIN; GST_STATE applies only to GSTIN");
                } else optionalChoice(param2, "NATIONAL_ID param2", Set.of("PRESERVE_FORMAT", "DASHED", "DIGITS_ONLY"));
            }
            case IP_ADDRESS -> optionalChoice(param1, "IP_ADDRESS param1",
                    Set.of("SAFE_TEST_RANGE", "PRESERVE_PRIVATE"));
            case MAC_ADDRESS -> optionalChoice(param1, "MAC_ADDRESS param1",
                    Set.of("LOCAL_ADMIN", "PRESERVE_OUI"));
            case FIXED -> {
                require(param1, "FIXED param1 value is required");
                optionalCase(param2, "FIXED param2");
            }
            default -> { }
        }
    }

    private static void optionalCase(String value, String field) {
        optionalChoice(value, field, Set.of(
                "LOWER", "LOWERCASE", "UPPER", "UPPERCASE", "PROPER", "TITLE",
                "TITLE_CASE", "AS_IS", "PRESERVE", "ORIGINAL"));
    }

    private static void optionalChoice(String value, String field, Set<String> allowed) {
        if (value == null || value.isBlank()) return;
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (!allowed.contains(normalized))
            throw ApiException.bad(field + " must be one of: " + String.join(", ", allowed));
    }

    private static void validateDateShift(String value) {
        if (value == null || value.isBlank()) return;
        String spec = value.trim();
        if (spec.matches("[+-]?\\d+")) return;
        if (!spec.matches("[+-]?\\d+:[+-]?\\d+"))
            throw ApiException.bad("DATE_SHIFT param1 must be maxDays or minDays:maxDays");
        String[] parts = spec.split(":", -1);
        long min;
        long max;
        try {
            min = Long.parseLong(parts[0]);
            max = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            throw ApiException.bad("DATE_SHIFT param1 bounds must be integers");
        }
        if (min > max) throw ApiException.bad("DATE_SHIFT param1 minimum must be <= maximum");
    }

    private static void validateDateFormat(String value, String field) {
        if (value == null || value.isBlank()) return;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (Set.of("YYYYDDD", "JULIAN", "YYDDD", "CYYDDD", "JDE").contains(normalized)) return;
        try { DateTimeFormatter.ofPattern(value.trim()); }
        catch (IllegalArgumentException e) { throw ApiException.bad(field + " is not a valid date format"); }
    }

    private static void validatePreserveRanges(String value) {
        if (value == null || value.isBlank()) return;
        if (!value.trim().matches("(?i)(?:FIRST|LAST)\\s*[:=]\\s*\\d+(?:\\s*[,;]\\s*(?:FIRST|LAST)\\s*[:=]\\s*\\d+)*"))
            throw ApiException.bad("CHARACTER_MAP param1 must use FIRST:n and/or LAST:n");
    }

    private static void validateIndicatorMap(String indicator, String mapping) {
        require(indicator, "BY_INDICATOR param1 is required");
        require(mapping, "BY_INDICATOR param2 is required");
        for (String entry : mapping.split("\\|", -1)) {
            int equals = entry.indexOf('=');
            if (equals <= 0 || equals == entry.length() - 1)
                throw ApiException.bad("BY_INDICATOR param2 entries must use value=FUNCTION");
            String function = entry.substring(equals + 1).trim().toUpperCase(Locale.ROOT);
            MaskFunction nested;
            try { nested = MaskFunction.valueOf(function); }
            catch (IllegalArgumentException e) { throw ApiException.bad("BY_INDICATOR contains unknown function: " + function); }
            if (nested == MaskFunction.BY_INDICATOR)
                throw ApiException.bad("BY_INDICATOR cannot dispatch recursively");
        }
    }

    private static void validatePartialMask(String pattern, String function) {
        if (pattern != null && !pattern.isBlank()) {
            try { Pattern.compile(pattern); }
            catch (RuntimeException e) { throw ApiException.bad("PARTIAL_MASK param1 is not a valid regex"); }
        }
        if (function == null || function.isBlank()) return;
        MaskFunction nested;
        try { nested = MaskFunction.valueOf(function.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw ApiException.bad("PARTIAL_MASK param2 contains an unknown function"); }
        if (nested == MaskFunction.PARTIAL_MASK || nested == MaskFunction.BY_INDICATOR)
            throw ApiException.bad("PARTIAL_MASK cannot use a recursive function");
    }

    private static void validateSplitColumns(MaskFunction function, String self, String columns, int minimum) {
        require(self, function.name() + " param1 is required");
        require(columns, function.name() + " param2 is required");
        List<String> names = Arrays.stream(columns.split(",", -1)).map(String::trim).filter(s -> !s.isBlank()).toList();
        if (names.size() < minimum || names.stream().noneMatch(name -> name.equalsIgnoreCase(self.trim())))
            throw ApiException.bad(function.name() + " param2 must contain param1 and at least " + minimum + " columns");
    }

    private static void validateDateSplit(String self, String roles) {
        require(self, "DATE_SPLIT param1 is required");
        require(roles, "DATE_SPLIT param2 is required");
        Map<String, String> parsed = Arrays.stream(roles.split(",", -1))
                .map(String::trim)
                .filter(part -> part.contains("="))
                .map(part -> part.split("=", 2))
                .collect(java.util.stream.Collectors.toMap(
                        part -> part[0].trim().toLowerCase(Locale.ROOT), part -> part[1].trim(), (a, b) -> b));
        String year = parsed.containsKey("yyyy") ? parsed.get("yyyy") : parsed.get("yy");
        if (parsed.get("dd") == null || parsed.get("mm") == null || year == null
                || parsed.values().stream().noneMatch(name -> name.equalsIgnoreCase(self.trim())))
            throw ApiException.bad("DATE_SPLIT param2 needs dd, mm, yyyy/yy roles and must include param1");
    }

    private static void validateRedact(String mask, String mode) {
        if (mask != null && mask.codePointCount(0, mask.length()) != 1)
            throw ApiException.bad("REDACT param1 must be exactly one mask character");
        if (mode == null || mode.isBlank()) return;
        String normalized = mode.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("FULL|KEEP_LAST4|KEEP_FIRST2|KEEP_FIRST2_LAST4|KEEP_FIRST:\\d+|KEEP_LAST:\\d+|STANDARD:\\d+"))
            throw ApiException.bad("REDACT param2 is not a supported redaction mode");
    }

    private static void validateNumericNoise(String noiseSpec, String clampSpec) {
        String spec = noiseSpec == null ? "PERCENT:10" : noiseSpec.trim().toUpperCase(Locale.ROOT);
        if (!spec.matches("(PERCENT|ABS):[+]?(?:\\d+(?:\\.\\d+)?|\\.\\d+)"))
            throw ApiException.bad("NUMERIC_NOISE param1 must be PERCENT:n or ABS:n");
        if (clampSpec == null) return;
        String[] bounds = clampSpec.split(":", -1);
        if (bounds.length != 2) throw ApiException.bad("NUMERIC_NOISE param2 must be min:max");
        BigDecimal min = decimal(bounds[0], "NUMERIC_NOISE minimum must be numeric");
        BigDecimal max = decimal(bounds[1], "NUMERIC_NOISE maximum must be numeric");
        if (min.compareTo(max) > 0) throw ApiException.bad("NUMERIC_NOISE minimum must be <= maximum");
    }

    private static void validateMinMax(String minSpec, String maxSpec) {
        require(minSpec, "MIN_MAX param1 minimum is required");
        require(maxSpec, "MIN_MAX param2 maximum is required");
        BigDecimal min = decimal(minSpec, "MIN_MAX param1 must be numeric");
        BigDecimal max = decimal(maxSpec, "MIN_MAX param2 must be numeric");
        if (min.compareTo(max) > 0) throw ApiException.bad("MIN_MAX param1 must be <= param2");
    }

    private static BigDecimal decimal(String value, String message) {
        try { return new BigDecimal(String.valueOf(value).trim()); }
        catch (NumberFormatException e) { throw ApiException.bad(message); }
    }

    private static void validateNumericBucket(String widthSpec, String originSpec) {
        require(widthSpec, "NUMERIC_BUCKET param1 bucket width is required");
        BigDecimal width = decimal(widthSpec, "NUMERIC_BUCKET param1 must be numeric");
        if (width.signum() <= 0) throw ApiException.bad("NUMERIC_BUCKET param1 bucket width must be positive");
        if (originSpec != null && !originSpec.isBlank()) {
            decimal(originSpec, "NUMERIC_BUCKET param2 origin must be numeric");
        }
    }

    /** Full-date formatter shared with execution, including strict yyyy-era resolution. */
    static DateTimeFormatter dateGeneralizationFormatter(String format) {
        String pattern = format == null || format.isBlank() ? "yyyy-MM-dd" : format.trim();
        try {
            DateTimeFormatter formatter = new DateTimeFormatterBuilder()
                    .parseStrict()
                    .appendPattern(pattern)
                    .parseDefaulting(ChronoField.ERA, IsoEra.CE.getValue())
                    .toFormatter(Locale.ROOT)
                    .withResolverStyle(ResolverStyle.STRICT);
            LocalDate reference = LocalDate.of(1984, 2, 29);
            if (!reference.equals(LocalDate.parse(formatter.format(reference), formatter))) {
                throw new IllegalArgumentException("Date format loses calendar fields");
            }
            return formatter;
        } catch (java.time.DateTimeException | IllegalArgumentException e) {
            throw ApiException.bad("DATE_GENERALIZE param2 must be a Java date format containing a complete calendar date");
        }
    }

    private static int parseInteger(String value, String message) {
        try { return Integer.parseInt(value.trim()); }
        catch (NumberFormatException e) { throw ApiException.bad(message); }
    }

    private static void require(String value, String message) {
        if (value == null || value.isBlank()) throw ApiException.bad(message);
    }


    /**
     * PRESERVE_STATE (or OBFUSCATE_ALL, the default) and/or KEY=column, separated by ; or ,
     * (e.g. "PRESERVE_STATE;KEY=customer_id").
     */
    private static void validateAddressMode(String param2, String label) {
        if (param2 == null || param2.isBlank()) return;
        for (String token : param2.split("[;,]")) {
            String t = token.trim();
            if (t.isEmpty() || t.equalsIgnoreCase("PRESERVE_STATE") || t.equalsIgnoreCase("OBFUSCATE_ALL")) continue;
            String upper = t.toUpperCase(Locale.ROOT);
            if ((upper.startsWith("KEY=") || upper.startsWith("KEY:")) && t.substring(4).trim().matches("[A-Za-z_][A-Za-z0-9_$#.]{0,127}")) continue;
            throw ApiException.bad(label + " accepts PRESERVE_STATE and KEY=<column>, got '" + t + "'");
        }
    }
}

package io.forgetdm.discovery;

import io.forgetdm.core.util.PiiPatterns;

import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for identifiers inside prose: notes, comments, descriptions, call logs. Whole-value patterns
 * never fire on these columns because the identifier is only part of the text.
 * <p>
 * Each detector pairs a find-pattern with the same validator used for whole values (Luhn for cards,
 * MOD-97 for IBAN, Verhoeff for Aadhaar, issuance rules for SSN), so a reference number in a sentence
 * is not reported as a card. The suggested rule is PARTIAL_MASK: only the matching fragments are
 * replaced, with CHARACTER_MAP so the text keeps its shape.
 */
final class FreeTextPiiScanner {
    private FreeTextPiiScanner() {}

    /** Characters of each value inspected. Long CLOBs are cut here; the masking rule still covers all text. */
    static final int MAX_CHARS_PER_VALUE = 16_384;

    record Detector(String type, Pattern find, Predicate<String> valid, String maskRegex, int minRows) {}
    record Result(Map<String, Integer> rowsByType, int textRows, String fragment, String maskRegex) {
        boolean found() { return !rowsByType.isEmpty(); }
        int rowsWithAny() { return rowsByType.values().stream().max(Integer::compare).orElse(0); }
    }

    static final List<Detector> DETECTORS = List.of(
            new Detector("EMAIL", Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+"), v -> true,
                    "[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+", 1),
            new Detector("SSN", Pattern.compile("(?<![\\d-])\\d{3}-\\d{2}-\\d{4}(?![\\d-])"),
                    v -> PiiPatterns.ssnValid(v, false), "\\b\\d{3}-\\d{2}-\\d{4}\\b", 1),
            new Detector("CREDIT_CARD", Pattern.compile("(?<![\\d-])(?:\\d[ -]?){12,18}\\d(?![\\d-])"),
                    PiiPatterns::looksLikeIssuedCard, "\\b(?:\\d[ -]?){8,18}\\d\\b", 1),
            new Detector("IBAN", Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,4})?\\b"),
                    PiiPatterns::looksLikeIban, "\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,4})?\\b", 1),
            new Detector("AADHAAR", Pattern.compile("(?<![\\d-])[2-9]\\d{3}[ -]?\\d{4}[ -]?\\d{4}(?![\\d-])"),
                    PiiPatterns::looksLikeAadhaar, "\\b(?:\\d[ -]?){8,18}\\d\\b", 1),
            new Detector("IN_PAN", Pattern.compile("\\b[A-Z]{3}[ABCFGHJLPT][A-Z]\\d{4}[A-Z]\\b"), v -> true,
                    "\\b[A-Z]{5}\\d{4}[A-Z]\\b", 1),
            new Detector("UK_NINO", Pattern.compile("\\b(?!BG|GB|KN|NK|NT|TN|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z] ?\\d{2} ?\\d{2} ?\\d{2} ?[A-D]\\b"),
                    v -> true, "\\b[A-Z]{2} ?\\d{2} ?\\d{2} ?\\d{2} ?[A-D]\\b", 1),
            // Phone numbers need visible phone formatting, and two rows, because order and ticket numbers
            // in notes are common.
            new Detector("PHONE", Pattern.compile("(?<![\\w+])(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)\\s?|\\d{3}[ .-])\\d{3}[ .-]\\d{4}\\b"
                    + "|(?<![\\w+])\\+[1-9]\\d{0,2}[ .-]?\\d[\\d .-]{6,13}\\d\\b"), v -> true,
                    "\\+?\\(?\\d{3}\\)?[ .-]\\d{3}[ .-]\\d{4}|\\+\\d{1,3}[ .-]?\\d[\\d .-]{6,13}\\d", 2));

    /** The regex used when a reviewer resets a free-text rule to PARTIAL_MASK defaults: every detector. */
    static final String ALL_TYPES_MASK_REGEX = maskRegex(DETECTORS.stream().map(Detector::type).toList());

    /** True when the values read as prose rather than codes: several words, or long text. */
    static boolean looksLikeProse(List<String> values) {
        if (values.isEmpty()) return false;
        int wordy = 0;
        long chars = 0;
        for (String v : values) {
            chars += Math.min(v.length(), MAX_CHARS_PER_VALUE);
            if (v.trim().split("\\s+").length >= 3) wordy++;
        }
        return wordy * 10 >= values.size() * 3 || chars / values.size() >= 40;
    }

    static Result scan(List<String> values, Set<String> allowedTypes) {
        Map<String, Integer> rows = new LinkedHashMap<>();
        String fragment = null;
        for (String raw : values) {
            String v = raw.length() > MAX_CHARS_PER_VALUE ? raw.substring(0, MAX_CHARS_PER_VALUE) : raw;
            Set<String> hitInRow = new HashSet<>();
            for (Detector d : DETECTORS) {
                if (allowedTypes != null && !allowedTypes.contains(d.type())) continue;
                Matcher m = d.find().matcher(v);
                while (m.find()) {
                    if (!d.valid().test(m.group())) continue;
                    hitInRow.add(d.type());
                    if (fragment == null) fragment = m.group();
                    break;
                }
            }
            for (String t : hitInRow) rows.merge(t, 1, Integer::sum);
        }
        Map<String, Integer> kept = new LinkedHashMap<>();
        for (Detector d : DETECTORS) {
            Integer n = rows.get(d.type());
            if (n != null && n >= d.minRows()) kept.put(d.type(), n);
        }
        return new Result(kept, values.size(), kept.isEmpty() ? null : fragment,
                kept.isEmpty() ? null : maskRegex(new ArrayList<>(kept.keySet())));
    }

    /** One alternation of the mask regexes for these types, duplicates removed. Fits the 300-character parameter. */
    static String maskRegex(List<String> types) {
        LinkedHashSet<String> parts = new LinkedHashSet<>();
        for (Detector d : DETECTORS) if (types.contains(d.type())) parts.add(d.maskRegex());
        return String.join("|", parts);
    }
}

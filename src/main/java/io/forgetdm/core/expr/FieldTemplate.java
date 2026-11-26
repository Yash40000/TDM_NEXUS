package io.forgetdm.core.expr;

import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * A small, bounded template language shared by synthetic generation (TEMPLATE) and masking (DERIVED):
 * literal text plus {@code ${field}} references, each optionally piped through string functions.
 *
 * <pre>
 *   ${first_name} ${last_name}                     concatenation with literal text
 *   ${first_name | left(1) | upper}.${last_name}   functions, applied left to right
 *   ${card_number | right(4)}                      last four characters
 *   ${full_name:first}                             legacy modifier form (same as | first)
 *   $${not a field}                                 $$ writes a literal $
 * </pre>
 *
 * Functions: upper, lower, title, trim, left(n), right(n), substr(start[,length]) with a 1-based start,
 * pad(width[,char]), padright(width[,char]), replace(find,with), digits, letters, first, last, rest,
 * initial, slug, nospace, mask(keep[,char]), default(text), date(pattern), age, cardbrand, sha256.
 * Arguments are numbers or quoted text ('x' or "x"). Evaluation is pure string work: no I/O, no code.
 */
public final class FieldTemplate {

    public static final int MAX_TEMPLATE_LENGTH = 2000;
    public static final int MAX_OUTPUT_LENGTH = 4000;
    private static final int MAX_FUNCTIONS = 20;

    /** Functions and how many arguments they take (minimum, maximum). */
    public static final Map<String, int[]> FUNCTIONS = Map.ofEntries(
            Map.entry("upper", new int[]{0, 0}), Map.entry("lower", new int[]{0, 0}),
            Map.entry("title", new int[]{0, 0}), Map.entry("trim", new int[]{0, 0}),
            Map.entry("left", new int[]{1, 1}), Map.entry("right", new int[]{1, 1}),
            Map.entry("substr", new int[]{1, 2}), Map.entry("pad", new int[]{1, 2}),
            Map.entry("padright", new int[]{1, 2}), Map.entry("replace", new int[]{2, 2}),
            Map.entry("digits", new int[]{0, 0}), Map.entry("letters", new int[]{0, 0}),
            Map.entry("first", new int[]{0, 0}), Map.entry("last", new int[]{0, 0}),
            Map.entry("rest", new int[]{0, 0}), Map.entry("initial", new int[]{0, 0}),
            Map.entry("slug", new int[]{0, 0}), Map.entry("nospace", new int[]{0, 0}),
            Map.entry("mask", new int[]{1, 2}), Map.entry("default", new int[]{1, 1}),
            Map.entry("date", new int[]{1, 1}), Map.entry("age", new int[]{0, 0}),
            Map.entry("cardbrand", new int[]{0, 0}), Map.entry("sha256", new int[]{0, 0}));

    private sealed interface Part permits Text, Field { }
    private record Text(String text) implements Part { }
    private record Call(String name, List<String> args) { }
    private record Field(String name, List<Call> calls) implements Part { }

    private final String source;
    private final List<Part> parts;

    private FieldTemplate(String source, List<Part> parts) {
        this.source = source;
        this.parts = parts;
    }

    public String source() { return source; }

    /** Parse and check a template; the message of the exception says what to fix. */
    public static FieldTemplate compile(String template) {
        if (template == null || template.isEmpty()) throw new IllegalArgumentException("Template is empty");
        if (template.length() > MAX_TEMPLATE_LENGTH)
            throw new IllegalArgumentException("Template is longer than " + MAX_TEMPLATE_LENGTH + " characters");
        List<Part> parts = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int i = 0;
        while (i < template.length()) {
            char ch = template.charAt(i);
            if (ch == '$' && i + 1 < template.length() && template.charAt(i + 1) == '$') {
                text.append('$');
                i += 2;
                continue;
            }
            if (ch == '$' && i + 1 < template.length() && template.charAt(i + 1) == '{') {
                int end = closingBrace(template, i + 2);
                if (end < 0) throw new IllegalArgumentException("Missing } after " + clip(template.substring(i)));
                if (text.length() > 0) { parts.add(new Text(text.toString())); text.setLength(0); }
                parts.add(field(template.substring(i + 2, end)));
                i = end + 1;
                continue;
            }
            text.append(ch);
            i++;
        }
        if (text.length() > 0) parts.add(new Text(text.toString()));
        return new FieldTemplate(template, List.copyOf(parts));
    }

    /** Field names the template reads (in order of first use, special tokens included). */
    public Set<String> fields() {
        Set<String> out = new LinkedHashSet<>();
        for (Part part : parts) if (part instanceof Field f) out.add(f.name());
        return out;
    }

    /**
     * Render with a value per field. {@code values} returns null for an unknown field; the caller decides
     * whether that is an error (see {@link MissingFieldException}).
     */
    public String render(Function<String, String> values) {
        StringBuilder out = new StringBuilder();
        for (Part part : parts) {
            if (part instanceof Text t) out.append(t.text());
            else if (part instanceof Field f) {
                String value = values.apply(f.name());
                for (Call call : f.calls()) value = apply(call, value);
                if (value != null) out.append(value);
            }
            if (out.length() > MAX_OUTPUT_LENGTH) throw new IllegalArgumentException("Template output is longer than " + MAX_OUTPUT_LENGTH + " characters");
        }
        return out.toString();
    }

    /** Thrown by a value resolver when a referenced field cannot be resolved in this row. */
    public static final class MissingFieldException extends IllegalArgumentException {
        public MissingFieldException(String message) { super(message); }
    }

    // ------------------------------------------------------------------------------ parsing

    private static int closingBrace(String s, int from) {
        char quote = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') quote = c;
            else if (c == '}') return i;
        }
        return -1;
    }

    private static Field field(String body) {
        List<String> segments = splitPipes(body);
        String head = segments.get(0).trim();
        List<Call> calls = new ArrayList<>();
        String name = head;
        // Legacy ${field:modifier}. ${rand:a|b} and ${row} style specials keep their colon payload.
        int colon = head.indexOf(':');
        if (colon > 0 && !head.regionMatches(true, 0, "rand:", 0, 5)
                && !head.regionMatches(true, 0, "pick:", 0, 5)) {
            name = head.substring(0, colon).trim();
            String modifier = head.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
            if (!modifier.isEmpty()) calls.add(call(modifier, name));
        }
        if (colon > 0 && (head.regionMatches(true, 0, "rand:", 0, 5) || head.regionMatches(true, 0, "pick:", 0, 5))) {
            // ${rand:a|b|c} lists its choices with | — keep the whole body as one special token.
            return new Field(body.trim(), List.of());
        }
        if (name.isEmpty()) throw new IllegalArgumentException("Empty field name in ${" + clip(body) + "}");
        if (!name.matches("[A-Za-z_][A-Za-z0-9_.$#-]{0,127}"))
            throw new IllegalArgumentException("'" + clip(name) + "' is not a field name");
        for (int i = 1; i < segments.size(); i++) calls.add(call(segments.get(i).trim(), name));
        if (calls.size() > MAX_FUNCTIONS) throw new IllegalArgumentException("Too many functions on ${" + name + "}");
        return new Field(name, List.copyOf(calls));
    }

    private static List<String> splitPipes(String body) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        int depth = 0;
        for (char c : body.toCharArray()) {
            if (quote != 0) { current.append(c); if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') quote = c;
            else if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == '|' && depth == 0) { out.add(current.toString()); current.setLength(0); continue; }
            current.append(c);
        }
        out.add(current.toString());
        return out;
    }

    private static Call call(String text, String field) {
        if (text.isEmpty()) throw new IllegalArgumentException("Empty function after | in ${" + field + "}");
        int open = text.indexOf('(');
        String name = (open < 0 ? text : text.substring(0, open)).trim().toLowerCase(Locale.ROOT);
        List<String> args = new ArrayList<>();
        if (open >= 0) {
            if (!text.endsWith(")")) throw new IllegalArgumentException("Missing ) in " + name + " on ${" + field + "}");
            String inner = text.substring(open + 1, text.length() - 1).trim();
            if (!inner.isEmpty()) args.addAll(arguments(inner, name, field));
        }
        int[] arity = FUNCTIONS.get(name);
        if (arity == null) throw new IllegalArgumentException("Unknown function '" + name + "' on ${" + field + "}. Use one of: "
                + String.join(", ", FUNCTIONS.keySet().stream().sorted().toList()));
        if (args.size() < arity[0] || args.size() > arity[1])
            throw new IllegalArgumentException(name + " on ${" + field + "} takes " + (arity[0] == arity[1] ? arity[0] : arity[0] + " to " + arity[1])
                    + " argument" + (arity[1] == 1 ? "" : "s") + ", got " + args.size());
        for (String numeric : numericArgs(name, args)) {
            if (!numeric.matches("-?\\d{1,6}")) throw new IllegalArgumentException(name + " on ${" + field + "} needs a whole number, got '" + clip(numeric) + "'");
        }
        if (name.equals("date")) {
            try { DateTimeFormatter.ofPattern(args.get(0)); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("date on ${" + field + "}: '" + clip(args.get(0)) + "' is not a date pattern"); }
        }
        return new Call(name, List.copyOf(args));
    }

    private static List<String> numericArgs(String name, List<String> args) {
        return switch (name) {
            case "left", "right" -> args;
            case "substr" -> args;
            case "pad", "padright", "mask" -> args.subList(0, 1);
            default -> List.of();
        };
    }

    private static List<String> arguments(String inner, String name, String field) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        boolean quoted = false;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0; else current.append(c);
                continue;
            }
            if (c == '\'' || c == '"') {
                if (current.toString().isBlank()) current.setLength(0);   // spaces before a quoted argument
                quote = c; quoted = true; continue;
            }
            if (c == ',') { out.add(quoted ? current.toString() : current.toString().trim()); current.setLength(0); quoted = false; continue; }
            if (!quoted || !Character.isWhitespace(c)) current.append(c);
        }
        if (quote != 0) throw new IllegalArgumentException("Unclosed quote in " + name + " on ${" + field + "}");
        out.add(quoted ? current.toString() : current.toString().trim());
        return out;
    }

    private static String clip(String s) { return s.length() > 40 ? s.substring(0, 40) + "…" : s; }

    // ---------------------------------------------------------------------------- functions

    static String apply(Call call, String value) {
        List<String> a = call.args();
        if (call.name().equals("default")) return value == null || value.isBlank() ? a.get(0) : value;
        if (value == null) return null;
        return switch (call.name()) {
            case "upper" -> value.toUpperCase(Locale.ROOT);
            case "lower" -> value.toLowerCase(Locale.ROOT);
            case "title" -> title(value);
            case "trim" -> value.trim();
            case "left" -> { int n = Math.max(0, Integer.parseInt(a.get(0))); yield value.substring(0, Math.min(n, value.length())); }
            case "right" -> { int n = Math.max(0, Integer.parseInt(a.get(0))); yield value.substring(Math.max(0, value.length() - n)); }
            case "substr" -> {
                int start = Math.max(1, Integer.parseInt(a.get(0))) - 1;
                if (start >= value.length()) yield "";
                int end = a.size() > 1 ? Math.min(value.length(), start + Math.max(0, Integer.parseInt(a.get(1)))) : value.length();
                yield value.substring(start, end);
            }
            case "pad" -> pad(value, Integer.parseInt(a.get(0)), a.size() > 1 ? a.get(1) : "0", true);
            case "padright" -> pad(value, Integer.parseInt(a.get(0)), a.size() > 1 ? a.get(1) : " ", false);
            case "replace" -> a.get(0).isEmpty() ? value : value.replace(a.get(0), a.get(1));
            case "digits" -> value.replaceAll("\\D", "");
            case "letters" -> value.replaceAll("[^\\p{L}]", "");
            case "first" -> { String t = value.trim(); int sp = t.indexOf(' '); yield sp < 0 ? t : t.substring(0, sp); }
            case "last" -> { String t = value.trim(); int sp = t.lastIndexOf(' '); yield sp < 0 ? t : t.substring(sp + 1); }
            case "rest" -> { String t = value.trim(); int sp = t.indexOf(' '); yield sp < 0 ? "" : t.substring(sp + 1).trim(); }
            case "initial" -> {
                var grapheme = java.util.regex.Pattern.compile("\\X").matcher(value.strip());
                yield grapheme.find() ? grapheme.group().toUpperCase(Locale.ROOT) : value;
            }
            case "slug" -> value.toLowerCase(Locale.ROOT).trim().replaceAll("[^a-z0-9]+", ".").replaceAll("^\\.|\\.$", "");
            case "nospace" -> value.replaceAll("\\s+", "");
            case "mask" -> mask(value, Integer.parseInt(a.get(0)), a.size() > 1 && !a.get(1).isEmpty() ? a.get(1).charAt(0) : '*');
            case "date" -> date(value, a.get(0));
            case "age" -> age(value);
            case "cardbrand" -> cardBrand(value);
            case "sha256" -> sha256(value);
            default -> value;
        };
    }

    private static String title(String value) {
        StringBuilder out = new StringBuilder(value.length());
        boolean start = true;
        for (char c : value.toCharArray()) {
            out.append(start ? Character.toUpperCase(c) : Character.toLowerCase(c));
            start = Character.isWhitespace(c) || c == '-' || c == '\'';
        }
        return out.toString();
    }

    private static String pad(String value, int width, String fill, boolean left) {
        int w = Math.min(Math.max(0, width), MAX_OUTPUT_LENGTH);
        if (value.length() >= w || fill.isEmpty()) return value;
        String padding = String.valueOf(fill.charAt(0)).repeat(w - value.length());
        return left ? padding + value : value + padding;
    }

    /** Hide everything except the last {@code keep} letters/digits; separators stay in place. */
    private static String mask(String value, int keep, char with) {
        int alnum = 0;
        for (char c : value.toCharArray()) if (Character.isLetterOrDigit(c)) alnum++;
        int hide = Math.max(0, alnum - Math.max(0, keep));
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            if (Character.isLetterOrDigit(c) && hide > 0) { out.append(with); hide--; }
            else out.append(c);
        }
        return out.toString();
    }

    private static LocalDate isoDate(String value) {
        String v = value.trim();
        if (v.length() < 10) return null;
        try { return LocalDate.parse(v.substring(0, 10)); } catch (RuntimeException e) { return null; }
    }

    private static String date(String value, String pattern) {
        LocalDate d = isoDate(value);
        return d == null ? value : d.format(DateTimeFormatter.ofPattern(pattern, Locale.ROOT));
    }

    /** Lower-case hex SHA-256 of the UTF-8 text (e.g. a password hash column that matches its password). */
    static String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Card network from the leading digits of a card number: VISA, MASTERCARD, AMEX, DISCOVER, JCB, DINERS, UNIONPAY or empty. */
    static String cardBrand(String value) {
        String d = value.replaceAll("\\D", "");
        if (d.length() < 2) return "";
        int two = Integer.parseInt(d.substring(0, 2));
        int four = d.length() >= 4 ? Integer.parseInt(d.substring(0, 4)) : -1;
        int three = d.length() >= 3 ? Integer.parseInt(d.substring(0, 3)) : -1;
        if (d.charAt(0) == '4') return "VISA";
        if ((two >= 51 && two <= 55) || (four >= 2221 && four <= 2720)) return "MASTERCARD";
        if (two == 34 || two == 37) return "AMEX";
        if (four == 6011 || two == 65 || (three >= 644 && three <= 649)) return "DISCOVER";
        if (two == 35) return "JCB";
        if (two == 36 || two == 38 || two == 39 || (three >= 300 && three <= 305)) return "DINERS";
        if (two == 62) return "UNIONPAY";
        return "";
    }

    /** Whole years from an ISO date to today (a date of birth becomes an age). */
    private static String age(String value) {
        LocalDate d = isoDate(value);
        if (d == null) return value;
        return String.valueOf(Math.max(0, Period.between(d, LocalDate.now()).getYears()));
    }
}

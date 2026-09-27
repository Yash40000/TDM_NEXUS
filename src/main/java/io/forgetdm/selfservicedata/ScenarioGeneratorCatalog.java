package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.synth.Generators;
import io.forgetdm.core.synth.GeneratorPacks;
import io.forgetdm.core.util.PhoneNumbers;
import java.time.LocalDate;
import java.util.*;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

/** Capability adapter: the shared Forge catalog is authoritative; external dependencies fail closed. */
public final class ScenarioGeneratorCatalog {
    public record Entry(String name, String category, String description, String param1, String param2,
                        String example, List<String> types, boolean available, String reason, String kind) {}
    private static final Set<String> INTEGERS = Set.of("AGE", "INT_RANGE", "NORMAL_INT", "HTTP_STATUS");
    private static final Set<String> NUMBERS = Set.of("DECIMAL_RANGE", "CURRENCY_USD", "RISK_SCORE", "LATITUDE", "LONGITUDE", "PERCENT", "NORMAL_DECIMAL");
    private static final Set<String> BOOLEANS = Set.of("BOOLEAN", "BOOLEAN_WEIGHTED");
    private static final Set<String> FLEXIBLE = Set.of("LITERAL", "ENUM", "STATUS", "WEIGHTED", "COPY", "CASE");
    private static final Set<String> STRINGS = Set.of("FIRST_NAME", "LAST_NAME", "FULL_NAME", "MALE_FIRST_NAME", "FEMALE_FIRST_NAME",
        "FIRST_NAME_BY_LOCALE", "LAST_NAME_BY_LOCALE", "FULL_NAME_BY_LOCALE", "USERNAME", "EMAIL", "PHONE", "PHONE_US", "SSN", "DOB_ADULT", "GENDER", "GENDER_WEIGHTED",
        "STREET_ADDRESS", "CITY", "STATE", "ZIP", "GEO_TRIPLET", "COUNTRY_CODE", "CITY_BY_COUNTRY", "STATE_BY_COUNTRY", "POSTAL_BY_COUNTRY", "ADDRESS_BY_COUNTRY",
        "CREDIT_CARD", "CREDIT_CARD_VISA", "CREDIT_CARD_MC", "CREDIT_CARD_AMEX", "CREDIT_CARD_DISCOVER", "CREDIT_CARD_JCB", "CREDIT_CARD_DINERS", "CREDIT_CARD_UNIONPAY",
        "ACCOUNT_NUMBER", "ROUTING_NUMBER_US", "IBAN_LIKE", "IBAN", "BIC", "DATE_RECENT", "DATE_BETWEEN", "DATE_FUTURE", "TIMESTAMP_RECENT", "TIME",
        "UUID", "SEQUENCE", "ALPHA", "NUMERIC_STRING", "ALPHANUMERIC", "PATTERN", "JSON_OBJECT", "COMPANY", "PRODUCT_SKU", "ORDER_STATUS", "PAYMENT_STATUS",
        "LOREM_WORD", "LOREM_SENTENCE", "DOMAIN", "URL", "IPV4", "IPV6", "MAC_ADDRESS", "PADDED_SEQUENCE", "TEMPLATE", "DATE_AFTER");
    private static final List<String> SCALAR_TYPES = List.of("string", "integer", "number", "boolean");
    private static final Set<String> MODIFIERS = Set.of("lower", "upper", "slug", "nospace", "initial", "first", "last", "rest");
    private static final Pattern TOKEN = Pattern.compile("\\$\\{([^{}]+)}");
    private static final Map<String, Entry> ENTRIES = build();
    private ScenarioGeneratorCatalog() {}

    private static Map<String, Entry> build() {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (var s : Generators.catalogDetails()) {
            String n = s.name(), reason = "";
            List<String> types = STRINGS.contains(n) ? List.of("string") : INTEGERS.contains(n) ? List.of("integer", "number", "string")
                : NUMBERS.contains(n) ? List.of("number", "string") : BOOLEANS.contains(n) ? List.of("boolean", "string")
                : FLEXIBLE.contains(n) ? SCALAR_TYPES : n.equals("NULL") ? List.of("null") : List.of("string");
            boolean available = STRINGS.contains(n) || INTEGERS.contains(n) || NUMBERS.contains(n) || BOOLEANS.contains(n) || FLEXIBLE.contains(n) || n.equals("NULL");
            if (GeneratorPacks.contains(n)) { types = GeneratorPacks.types(n); available = true; }
            if (!available) reason = switch (n) {
                case "API" -> "Requires an approved API connection/run. Use optional API-flow setup; JSON generation never calls arbitrary URLs.";
                case "LOOKUP" -> "Requires a governed parent-table population and FK context. Use Entity Architecture generation; use REFERENCE/COPY for same-record links.";
                default -> "This shared generator has not yet been approved for bounded, repeatable JSON execution.";
            };
            String description = s.description();
            if (Set.of("DOB_ADULT", "DATE_RECENT", "DATE_FUTURE", "TIMESTAMP_RECENT").contains(n)) description += " Uses the saved UTC date anchor (timestamps start at midnight), not the run clock.";
            if (n.equals("JSON_OBJECT")) description += " Returns serialized JSON as a string; use field paths for a nested JSON object.";
            out.put(n, new Entry(n, s.category(), description, s.param1(), s.param2(), s.example(), types, available, reason,
                    GeneratorPacks.preset(n) ? "PRESET" : Set.of("PHONE_US", "FIRST_NAME_BY_LOCALE", "LAST_NAME_BY_LOCALE", "FULL_NAME_BY_LOCALE").contains(n) ? "ALIAS" : "GENERATOR"));
        }
        add(out, "CHOICE", "Pipe-separated typed choices.", "values separated by |", "", SCALAR_TYPES);
        add(out, "INTEGER", "Inclusive integer bounds.", "minimum", "maximum", List.of("integer", "number"));
        add(out, "DECIMAL", "Inclusive bounds, cent-aligned with two decimal places.", "minimum", "maximum", List.of("number"));
        add(out, "DATE_OFFSET", "Days relative to the saved UTC date anchor.", "minimum days", "maximum days", List.of("string"));
        add(out, "REFERENCE", "Copy a same-record field using reference, preserving its type.", "", "", SCALAR_TYPES);
        add(out, "NUMBER_OFFSET", "Referenced numeric field plus a fixed offset.", "offset", "", List.of("number", "integer"));
        return Collections.unmodifiableMap(out);
    }
    private static void add(Map<String, Entry> out, String name, String desc, String p1, String p2, List<String> types) {
        out.put(name, new Entry(name, "Scenario relationships & controls", desc, p1, p2, "", types, true, "", "SCENARIO_CONTROL"));
    }
    public static List<Entry> entries() { return List.copyOf(ENTRIES.values()); }
    public static List<String> names() { return List.copyOf(ENTRIES.keySet()); }
    public static boolean shared(String name) { return Generators.catalog().contains(name); }
    public static String modelCatalog() {
        StringJoiner result = new StringJoiner("\n");
        // Group identical signatures rather than dropping generators as the library grows.
        Map<String, List<String>> signatures = new LinkedHashMap<>();
        for (var e : entries()) if (e.available()) {
            String signature = " [" + String.join("/", e.types()) + "] p1=" + (e.param1().isEmpty() ? "-" : e.param1()) + ";p2=" + (e.param2().isEmpty() ? "-" : e.param2());
            signatures.computeIfAbsent(signature, k -> new ArrayList<>()).add(e.name());
        }
        signatures.forEach((signature, names) -> result.add(String.join(",", names) + signature));
        return result.toString();
    }
    public static void validate(JsonNode field) {
        String n = field.path("generator").asText(), a = field.path("param1").asText(), b = field.path("param2").asText(), type = field.path("type").asText();
        Entry e = ENTRIES.get(n);
        if (e == null) throw ApiException.bad("Unknown generator: " + n);
        if (!e.available()) throw ApiException.bad(n + ": " + e.reason());
        if (!e.types().contains(type)) throw ApiException.bad(n + " requires type " + String.join(" or ", e.types()));
        if (e.param1().isEmpty() && !a.isEmpty() || e.param2().isEmpty() && !b.isEmpty()) throw ApiException.bad("Unused parameters must be empty for " + n);
        if (!shared(n)) return;
        try {
            Generators.validateConfiguration(n, a, b);
            if (INTEGERS.contains(n) || NUMBERS.contains(n)) {
                if (!a.isBlank()) ScenarioDataEngine.scalar(a, "number");
                if (!b.isBlank()) ScenarioDataEngine.scalar(b, "number");
            }
            if (Set.of("ALPHA", "NUMERIC_STRING", "ALPHANUMERIC", "ACCOUNT_NUMBER", "PADDED_SEQUENCE").contains(n)) bound(a, 12, 1, 512);
            if (n.equals("LOREM_SENTENCE")) bound(a, 8, 1, 50);
            if (Set.of("DATE_RECENT", "DATE_FUTURE").contains(n)) bound(a, 365, 1, 36500);
            if (n.equals("TIMESTAMP_RECENT")) bound(a, 1440, 1, 52560000);
            if (n.equals("DATE_AFTER")) bound(b, 30, 0, 36500);
            if (Set.of("FIRST_NAME", "LAST_NAME", "FULL_NAME", "MALE_FIRST_NAME", "FEMALE_FIRST_NAME", "FIRST_NAME_BY_LOCALE", "LAST_NAME_BY_LOCALE", "FULL_NAME_BY_LOCALE", "USERNAME", "EMAIL").contains(n)) {
                choice(a, Set.of("US", "IN", "UK", "GLOBAL"), "locale"); choice(b, Set.of("M", "F", "ANY"), "gender");
            }
            if (n.equals("PHONE") || n.equals("PHONE_US")) {
                if (!a.isBlank() && !a.equalsIgnoreCase("RANDOM") && !PhoneNumbers.isValidNanpArea(a)) throw new IllegalArgumentException("Choose a valid NANP area code or RANDOM");
                choice(b, Set.of("NATIONAL", "E164", "DIGITS", "DASHED"), "phone format");
            }
            if (Set.of("CITY_BY_COUNTRY", "STATE_BY_COUNTRY", "POSTAL_BY_COUNTRY", "ADDRESS_BY_COUNTRY").contains(n)) Generators.validateLocationScope(a, b);
            if (n.equals("TEMPLATE")) dependencies(field); // Parse and reject unsupported expressions before execution.
            if (Set.of("ENUM", "STATUS", "WEIGHTED").contains(n)) {
                String choices = a.isBlank() ? n.equals("WEIGHTED") ? "A:1" : "ACTIVE|INACTIVE|PENDING" : a;
                for (String part : choices.split("\\|", -1)) ScenarioDataEngine.scalar(n.equals("WEIGHTED") ? part.substring(0, part.lastIndexOf(':')).trim() : part.trim(), type);
            }
            if (n.equals("CASE")) for (String part : b.split("\\|", -1)) ScenarioDataEngine.scalar(part.substring(part.indexOf('=') + 1), type);
        } catch (IllegalArgumentException ex) { throw ApiException.bad("Invalid " + n + " configuration: " + ex.getMessage()); }
    }
    private static void choice(String value, Set<String> allowed, String label) { if (!value.isBlank() && !allowed.contains(value.toUpperCase(Locale.ROOT))) throw new IllegalArgumentException("Invalid " + label); }
    private static int bound(String text, int fallback, int min, int max) {
        int n = text.isBlank() ? fallback : Integer.parseInt(text);
        if (n < min || n > max) throw new IllegalArgumentException("Parameter must be " + min + " to " + max); return n;
    }
    public static Set<String> dependencies(JsonNode field) {
        String n = field.path("generator").asText(), a = field.path("param1").asText();
        if (Set.of("REFERENCE", "NUMBER_OFFSET").contains(n)) return Set.of(field.path("reference").asText());
        if (Set.of("COPY", "CASE", "DATE_AFTER").contains(n)) return Set.of(a);
        if (!n.equals("TEMPLATE")) return Set.of();
        Set<String> deps = new LinkedHashSet<>(); var matcher = TOKEN.matcher(a);
        if (matcher.replaceAll("").contains("${")) throw ApiException.bad("Malformed TEMPLATE expression");
        matcher.reset();
        while (matcher.find()) {
            String token = matcher.group(1).trim();
            if (token.equals("domain")) continue;
            if (token.startsWith("rand:") || token.startsWith("pick:")) {
                for (String option : token.substring(token.indexOf(':') + 1).split("\\|", -1)) if (option.isBlank()) throw ApiException.bad("Empty TEMPLATE choice");
                continue;
            }
            String[] pair = token.split(":", -1);
            if (pair.length > 2 || pair.length == 2 && !MODIFIERS.contains(pair[1])) throw ApiException.bad("Unsupported TEMPLATE modifier");
            deps.add(pair[0]);
        }
        return deps;
    }
    public static JsonNode derived(JsonNode field, Map<String, JsonNode> values, Random random) {
        String n = field.path("generator").asText(), a = field.path("param1").asText(), b = field.path("param2").asText();
        if (n.equals("COPY")) return values.get(a);
        if (n.equals("NULL")) return NullNode.instance;
        if (n.equals("CASE")) {
            String source = values.get(a).asText(), fallback = null;
            for (String part : b.split("\\|", -1)) { int i = part.indexOf('='); String key = part.substring(0, i).trim(); if (key.equals("*")) fallback = part.substring(i + 1); else if (key.equalsIgnoreCase(source.trim())) return ScenarioDataEngine.scalar(part.substring(i + 1), field.path("type").asText()); }
            return ScenarioDataEngine.scalar(fallback == null ? source : fallback, field.path("type").asText());
        }
        if (n.equals("DATE_AFTER")) {
            try { return ScenarioDataEngine.scalar(LocalDate.parse(values.get(a).asText()).plusDays(random.nextInt(bound(b, 30, 0, 36500) + 1)).toString(), "string"); }
            catch (RuntimeException ex) { throw ApiException.bad("DATE_AFTER requires an ISO date in " + a); }
        }
        if (!n.equals("TEMPLATE")) return null;
        var matcher = TOKEN.matcher(a); StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String token = matcher.group(1).trim(), value;
            if (token.equals("domain")) value = Generators.of("DOMAIN", "", "").apply(1L, random);
            else if (token.startsWith("rand:") || token.startsWith("pick:")) { String[] options = token.substring(token.indexOf(':') + 1).split("\\|"); value = options[random.nextInt(options.length)].trim(); }
            else { String[] pair = token.split(":"); value = values.get(pair[0]).asText(); if (pair.length == 2) value = modify(value, pair[1]); }
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out); return ScenarioDataEngine.scalar(out.toString(), "string");
    }
    private static String modify(String s, String mod) {
        return switch (mod) {
            case "lower" -> s.toLowerCase(Locale.ROOT); case "upper" -> s.toUpperCase(Locale.ROOT);
            case "slug" -> s.toLowerCase(Locale.ROOT).trim().replaceAll("[^a-z0-9]+", ".").replaceAll("^\\.|\\.$", "");
            case "nospace" -> s.replaceAll("\\s+", ""); case "initial" -> s.isBlank() ? "" : s.trim().substring(0, 1).toUpperCase(Locale.ROOT);
            case "first" -> s.trim().split("\\s+")[0]; case "last" -> { String[] words = s.trim().split("\\s+"); yield words[words.length - 1]; }
            case "rest" -> s.trim().contains(" ") ? s.trim().substring(s.trim().indexOf(' ') + 1).trim() : "";
            default -> throw ApiException.bad("Unsupported TEMPLATE modifier");
        };
    }
    public static BiFunction<Long, Random, String> compile(JsonNode field, String seed, String anchor) {
        String n = field.path("generator").asText(), a = field.path("param1").asText(), b = field.path("param2").asText(); LocalDate date = LocalDate.parse(anchor);
        return switch (n) {
            case "DOB_ADULT" -> (row, r) -> date.minusYears(18 + r.nextInt(62)).minusDays(r.nextInt(365)).toString();
            case "DATE_RECENT" -> (row, r) -> date.minusDays(r.nextInt(bound(a, 365, 1, 36500))).toString();
            case "DATE_FUTURE" -> (row, r) -> date.plusDays(1 + r.nextInt(bound(a, 365, 1, 36500))).toString();
            case "TIMESTAMP_RECENT" -> (row, r) -> date.atStartOfDay().minusMinutes(r.nextInt(bound(a, 1440, 1, 52560000))).toString();
            default -> Generators.of(n, a, b, Long.parseUnsignedLong(ScenarioDataEngine.hash(seed).substring(0, 16), 16), field.path("path").asText());
        };
    }
    public static String randomDomain(JsonNode field) {
        String n = field.path("generator").asText(), path = field.path("path").asText();
        if (Set.of("CITY_BY_COUNTRY", "STATE_BY_COUNTRY", "POSTAL_BY_COUNTRY", "ADDRESS_BY_COUNTRY").contains(n)) {
            String container = path.contains(".") ? path.substring(0, path.lastIndexOf('.')) : "";
            return "location|" + container + "|" + field.path("param1").asText().toUpperCase(Locale.ROOT) + "|" + field.path("param2").asText().toUpperCase(Locale.ROOT);
        }
        return path;
    }
}

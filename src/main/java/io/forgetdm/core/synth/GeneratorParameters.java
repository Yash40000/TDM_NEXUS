package io.forgetdm.core.synth;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Typed description of each generator's two parameters, so designers show labelled inputs (choices,
 * numbers, dates, column pickers, value lists) instead of free-text "param 1 / param 2" boxes.
 *
 * <p>Values are still stored in {@code param1}/{@code param2} exactly as before; this class only
 * describes them. Every kind maps to one string: choices and numbers as typed, lists joined with
 * {@code |}, weights as {@code label:weight|...}, CASE mappings as {@code value=replacement|...}.
 */
public final class GeneratorParameters {
    private GeneratorParameters() {}

    /** Input kinds the designer knows how to render. */
    public static final String CHOICE = "choice", MULTI = "multi", INTEGER = "integer", DECIMAL = "decimal",
            DATE = "date", INSTANT = "instant", TEXT = "text", VALUES = "values", WEIGHTS = "weights",
            PATTERN = "pattern", TEMPLATE = "template", COLUMN = "column", PARENT_COLUMN = "parentColumn",
            FK_COLUMN = "fkColumn", MAPPING = "mapping", URL = "url";

    /**
     * One parameter. {@code optionsBy} + {@code dependsOn} give choices that depend on the other
     * parameter (for example states by country). {@code defaultValue} is what the generator uses when
     * the parameter is left empty. {@code shift} is added for display: the form shows stored + shift
     * and stores entered - shift (SEQUENCE keeps an offset but asks for the first number).
     */
    public record Field(int slot, String label, String kind, boolean required, String defaultValue,
                        List<String> options, Map<String, List<String>> optionsBy, Integer dependsOn,
                        Double min, Double max, String placeholder, String help, Integer shift) {
        public Field {
            options = options == null ? List.of() : List.copyOf(options);
            optionsBy = optionsBy == null ? Map.of() : Map.copyOf(optionsBy);
        }

        public Field(int slot, String label, String kind, boolean required, String defaultValue,
                     List<String> options, Map<String, List<String>> optionsBy, Integer dependsOn,
                     Double min, Double max, String placeholder, String help) {
            this(slot, label, kind, required, defaultValue, options, optionsBy, dependsOn, min, max, placeholder, help, null);
        }
    }

    private static final List<String> LOCALES = List.of("US", "IN", "UK", "GLOBAL");
    private static final List<String> GENDERS = List.of("ANY", "M", "F");
    private static final List<String> PHONE_FORMATS = List.of("NATIONAL", "E164", "DIGITS", "DASHED");
    private static final List<String> US_STATES = List.of("AK", "AL", "AR", "AZ", "CA", "CO", "CT", "DC", "DE", "FL",
            "GA", "HI", "IA", "ID", "IL", "IN", "KS", "KY", "LA", "MA", "MD", "ME", "MI", "MN", "MO", "MS", "MT", "NC",
            "ND", "NE", "NH", "NJ", "NM", "NV", "NY", "OH", "OK", "OR", "PA", "RI", "SC", "SD", "TN", "TX", "UT", "VA",
            "VT", "WA", "WI", "WV", "WY");
    private static final List<String> IN_STATES = List.of("DL", "GJ", "KA", "MH", "RJ", "TN", "TS", "WB");
    static final List<String> TEXT_MODIFIERS = List.of("first", "last", "rest", "lower", "upper", "slug", "nospace", "initial");
    private static final String MODIFIER_HELP = "Optional modifier after a colon: first, last, rest (words), lower, upper, "
            + "slug, nospace, initial.";

    private static final Map<String, List<Field>> FIELDS = build();

    /** Parameters of a generator; empty when it takes none. Unknown names get an empty list. */
    public static List<Field> of(String generator) {
        if (generator == null) return List.of();
        return FIELDS.getOrDefault(generator.trim().toUpperCase(Locale.ROOT), List.of());
    }

    // --------------------------------------------------------------------------------- catalogue

    private static Map<String, List<Field>> build() {
        Map<String, List<Field>> m = new LinkedHashMap<>();
        Field locale = choice(1, "Locale", LOCALES, "GLOBAL", "Name pool. GLOBAL mixes all pools; UK and US use English names; IN uses Indian names.");
        Field gender = choice(2, "Gender", GENDERS, "ANY", null);
        for (String g : List.of("FIRST_NAME", "FIRST_NAME_BY_LOCALE", "FULL_NAME", "FULL_NAME_BY_LOCALE", "USERNAME", "EMAIL"))
            m.put(g, List.of(locale, gender));
        for (String g : List.of("LAST_NAME", "LAST_NAME_BY_LOCALE", "MALE_FIRST_NAME", "FEMALE_FIRST_NAME"))
            m.put(g, List.of(locale));
        for (String g : List.of("PHONE", "PHONE_US")) m.put(g, List.of(
                text(1, "Area code", "", "e.g. 415", "Three-digit US area code. Leave empty to spread numbers across valid area codes."),
                choice(2, "Format", PHONE_FORMATS, "NATIONAL", "NATIONAL (415) 555-0184 · E164 +14155550184 · DIGITS 4155550184 · DASHED 415-555-0184")));
        m.put("AGE", List.of(integer(1, "Minimum age", "18", 0d, null), integer(2, "Maximum age", "79", 0d, null)));
        m.put("GENDER_WEIGHTED", List.of(weights(1, "Weights", "F:50|M:50|X:0", List.of("F", "M", "X"),
                "Relative weight per code, e.g. F:40 M:60 X:0 gives about 40% F and 60% M.")));

        m.put("LATITUDE", List.of(decimal(1, "Minimum", "24.5", -90d, 90d), decimal(2, "Maximum", "49.5", -90d, 90d)));
        m.put("LONGITUDE", List.of(decimal(1, "Minimum", "-124.8", -180d, 180d), decimal(2, "Maximum", "-66.9", -180d, 180d)));
        m.put("COUNTRY_CODE", List.of(text(1, "Country code", "US", "US", "Returned as given, upper-cased.")));
        Field country = choice(1, "Country", List.of("US", "IN"), "US", null);
        Field states = new Field(2, "States", MULTI, false, "", List.of(), Map.of("US", US_STATES, "IN", IN_STATES), 1,
                null, null, "All states", "Limit to these states. Leave empty for all states of the country.");
        for (String g : List.of("CITY_BY_COUNTRY", "STATE_BY_COUNTRY", "POSTAL_BY_COUNTRY", "ADDRESS_BY_COUNTRY"))
            m.put(g, List.of(country, states));

        m.put("ACCOUNT_NUMBER", List.of(integer(1, "Length (digits)", "12", 1d, 4096d)));
        m.put("CURRENCY_USD", List.of(decimal(1, "Maximum amount", "10000", 1d, null)));
        m.put("IBAN", List.of(choice(1, "Country", List.of("DE", "GB", "NL"), "DE", null),
                choice(2, "Format", List.of("COMPACT", "SPACED"), "COMPACT", "SPACED groups the IBAN in blocks of four.")));

        m.put("DATE_RECENT", List.of(integer(1, "Days back", "365", 1d, null)));
        m.put("DATE_FUTURE", List.of(integer(1, "Days ahead", "365", 1d, null)));
        m.put("DATE_BETWEEN", List.of(date(1, "Start date", "", "Default: 30 days ago"), date(2, "End date", "", "Default: 30 days from today")));
        m.put("TIMESTAMP_RECENT", List.of(integer(1, "Minutes back", "1440", 1d, null)));

        m.put("SEQUENCE", List.of(text(1, "Prefix", "", "e.g. CUST-", "Text before the running number, e.g. CUST- gives CUST-1, CUST-2 ... Leave empty for plain numbers."),
                new Field(2, "Start at", INTEGER, false, "1", List.of(), Map.of(), null, 1d, 1e15, "1",
                        "First number, e.g. 7 gives 7, 8, 9 ... When rows are inserted into a table that already has "
                                + "rows, numbering continues after its highest existing value if that is higher.", 1)));
        m.put("PADDED_SEQUENCE", List.of(integer(1, "Digits", "8", 1d, 4096d),
                text(2, "Prefix", "", "e.g. AC", "Text before the zero-padded number, e.g. AC + 10 digits gives AC0000000001.")));
        m.put("LITERAL", List.of(text(1, "Value", "", "Fixed value for every row", null)));
        m.put("API", List.of(new Field(1, "URL", URL, true, "", List.of(), Map.of(), null, null, null,
                        "https://svc.internal/account?seq={row}", "HTTPS endpoint on the allow-list. {row} is replaced by the row number. One call per row."),
                text(2, "JSON field", "", "e.g. accountNumber or data.id", "Dot path into the JSON response. Leave empty to use the whole response body.")));
        for (String g : List.of("ALPHA", "ALPHANUMERIC")) m.put(g, List.of(integer(1, "Length", "12", 1d, 4096d)));
        m.put("NUMERIC_STRING", List.of(integer(1, "Length", "10", 1d, 4096d)));
        m.put("PATTERN", List.of(new Field(1, "Pattern", PATTERN, true, "", List.of(), Map.of(), null, null, null, "CC-########",
                "# digit · A upper-case letter · a lower-case letter · * letter or digit · \\ before a symbol keeps it literal. Anything else is copied as is.")));
        m.put("INT_RANGE", List.of(integer(1, "Minimum", "0", null, null), integer(2, "Maximum", "100", null, null)));
        m.put("DECIMAL_RANGE", List.of(decimal(1, "Minimum", "0", null, null), decimal(2, "Maximum", "1000", null, null)));
        m.put("BOOLEAN_WEIGHTED", List.of(integer(1, "Chance of true (%)", "50", 0d, 100d)));
        m.put("ENUM", List.of(values(1, "Values", "ACTIVE|INACTIVE|PENDING", List.of(), "Picked at random with equal chance.")));
        m.put("STATUS", List.of(values(1, "Values", "ACTIVE|INACTIVE|PENDING", List.of("ACTIVE", "INACTIVE", "PENDING"), "Picked at random with equal chance.")));
        m.put("PRODUCT_SKU", List.of(text(1, "Prefix", "SKU", "SKU", null)));
        m.put("LOREM_SENTENCE", List.of(integer(1, "Words", "8", 1d, 4096d)));
        m.put("URL", List.of(text(1, "Path", "app", "app", "Path after the domain.")));
        m.put("NORMAL_INT", List.of(decimal(1, "Mean", "0", null, null), decimal(2, "Standard deviation", "1", 0d, null)));
        m.put("NORMAL_DECIMAL", List.of(decimal(1, "Mean", "0", null, null), decimal(2, "Standard deviation", "1", 0d, null)));
        m.put("CREDIT_CARD", List.of(weights(1, "Brand mix", Generators.CARD_MIX_DEFAULT,
                        List.of("VISA", "MASTERCARD", "AMEX", "DISCOVER", "JCB", "DINERS", "UNIONPAY"),
                        "Relative share per brand. Leave empty for the default mix; keep one brand for a single-brand column."),
                choice(2, "Format", List.of("DIGITS", "SPACES", "DASHES"), "DIGITS",
                        "DIGITS 4111111111111111 · SPACES 4111 1111 1111 1111 (Amex 4-6-5) · DASHES 4111-1111-1111-1111.")));
        m.put("WEIGHTED", List.of(new Field(1, "Weights", WEIGHTS, true, "", List.of(), Map.of(), null, 0d, null,
                "ACTIVE:80|DORMANT:15|CLOSED:5", "Relative weight per value, e.g. ACTIVE 80 · DORMANT 15 · CLOSED 5.")));

        m.put("TEMPLATE", List.of(new Field(1, "Template", TEMPLATE, true, "", List.of(), Map.of(), null, null, null,
                "${first_name | lower}.${last_name | lower}${row}@${domain}",
                "Any text you type is kept as is. ${field} inserts another field of this row; add functions with |, e.g. "
                        + "${first_name | left(1) | upper}, ${card | right(4)}, ${zip | pad(5)}, ${dob | age}. "
                        + "${domain} adds a test email domain, ${row} the row number, ${rand:A|B|C} one of the values.")));
        m.put("COPY", List.of(column(1, "Copy from field", "Another field in this table.")));
        m.put("LOOKUP", List.of(new Field(1, "Parent field", PARENT_COLUMN, true, "", TEXT_MODIFIERS, Map.of(), 2, null, null,
                        "full_name:first", "Field of the parent row reached through the foreign key. " + MODIFIER_HELP),
                new Field(2, "Through foreign key", FK_COLUMN, false, "", List.of(), Map.of(), null, null, null,
                        "Only foreign key", "Foreign key field in this table. Needed only when the table has more than one.")));
        m.put("CASE", List.of(column(1, "Based on field", "Field of this row whose value is mapped."),
                new Field(2, "Mapping", MAPPING, true, "", List.of(), Map.of(), 1, null, null, "CANCELLED=Y|*=N",
                        "When the field equals a value, write its replacement. * is the default for anything else; without it the value is copied.")));
        m.put("DATE_AFTER", List.of(column(1, "After date or timestamp field", "A date (yyyy-MM-dd) or timestamp (yyyy-MM-ddTHH:mm:ss) field of this row. The result has the same shape."),
                text(2, "Up to how much later", "365", "365 (days), 8h, 90m",
                        "A number of days, or add h for hours or m for minutes, e.g. 30, 8h, 90m. Each row gets a random amount from 0 up to this.")));
        m.put("SSN", List.of(choice(1, "Format", List.of("DASHED", "DIGITS", "SPACES"), "DASHED", "DASHED 123-45-6789 · DIGITS 123456789 · SPACES 123 45 6789."),
                choice(2, "Range", List.of("VALID", "NEVER_ISSUED"), "VALID",
                        "VALID looks like an issued number. NEVER_ISSUED uses areas 900-999, which the SSA never assigns to a person.")));
        m.put("DATE_OF_BIRTH", List.of(integer(1, "Minimum age", "18", 0d, 130d), integer(2, "Maximum age", "80", 0d, 130d)));
        m.put("CARD_EXPIRY", List.of(integer(1, "Months from now, at least", "1", -120d, 240d), integer(2, "Months from now, at most", "60", -120d, 240d)));

        addPacks(m);
        return Map.copyOf(m);
    }

    private static final Pattern DEFAULT_IN_LABEL = Pattern.compile("^(.*?)\\s*\\(([^()]*)\\)\\s*$");

    /** Pack entries (Generator packs) carry "label (default)" strings; give them typed fields. */
    private static void addPacks(Map<String, List<Field>> m) {
        for (String field : CountryGeneratorPack.FIELDS) {
            m.put("LOCALE_" + field, List.of(
                    choice(1, "Country", Arrays.asList(CountryGeneratorPack.supported().split("\\|")), "US",
                            "LOCALE_* fields with the same country and offset on one row describe the same place."),
                    integer(2, "Profile offset", "0", null, null)));
        }
        m.put("LIST_CYCLE", List.of(values(1, "Values in order", "A|B|C", List.of(), "Row 1 gets the first value, row 2 the second, and so on, wrapping at the end."),
                integer(2, "Start at position", "0", 0d, 1_000_000_000d)));
        m.put("COMBINATION_VALUE", List.of(values(1, "Values", "A|B|C", List.of(), null),
                integer(2, "Repeat each value for (rows)", "1", 1d, 1_000_000_000d)));
        m.put("BOUNDARY_INTEGER", List.of(integer(1, "Minimum", "0", -999_999_999d, 999_999_999d), integer(2, "Maximum", "100", -999_999_999d, 999_999_999d)));
        m.put("BOUNDARY_DECIMAL", List.of(decimal(1, "Minimum", "0", -999_999_999d, 999_999_999d), decimal(2, "Maximum", "100", -999_999_999d, 999_999_999d)));
        m.put("BINOMIAL", List.of(integer(1, "Trials", "10", 0d, 1000d), decimal(2, "Probability of success", "0.5", 0d, 1d)));
        m.put("POISSON", List.of(decimal(1, "Lambda (average)", "5", 0d, 100d)));
        m.put("EXPONENTIAL", List.of(decimal(1, "Rate", "1", 0.000001d, 1_000_000d), decimal(2, "Maximum", "1000000", 0d, 1_000_000_000d)));
        m.put("GEOMETRIC", List.of(decimal(1, "Probability of success", "0.5", 0.001d, 1d)));
        m.put("LOG_NORMAL", List.of(decimal(1, "Log mean", "0", -20d, 20d), decimal(2, "Log standard deviation", "1", 0d, 5d)));
        m.put("TRIANGULAR", List.of(decimal(1, "Minimum", "0", -1e9, 1e9), decimal(2, "Maximum", "100", -1e9, 1e9)));
        m.put("BETA", List.of(decimal(1, "Alpha", "2", 1d, 100d), decimal(2, "Beta", "2", 1d, 100d)));
        m.put("HEX_STRING", List.of(integer(1, "Characters", "32", 1d, 512d)));
        m.put("BASE64_BYTES", List.of(integer(1, "Bytes", "24", 1d, 384d), choice(2, "Alphabet", List.of("STANDARD", "URL"), "STANDARD", "URL uses the URL-safe alphabet without padding.")));
        m.put("SHA256_ROW", List.of(text(1, "Prefix", "test", "test", null)));
        m.put("LUHN_NUMBER", List.of(integer(1, "Total digits", "16", 2d, 64d),
                text(2, "Starts with (digits)", "", "e.g. 4000", "Optional numeric prefix, shorter than the total length.")));
        m.put("HTTP_TEST_URL", List.of(text(1, "Host name", "service", "service", "One lower-case DNS label; the URL uses the reserved .test domain.")));
        m.put("SEMVER", List.of(integer(1, "Largest component", "20", 0d, 10000d)));
        m.put("UNICODE_TEXT", List.of(choice(1, "Script", List.of("LATIN", "GREEK", "CYRILLIC", "ARABIC", "DEVANAGARI", "HAN", "EMOJI"), "LATIN", null),
                integer(2, "Characters", "12", 1d, 256d)));
        m.put("STRING_LENGTH_BOUNDARY", List.of(integer(1, "Minimum length", "1", 0d, 511d), integer(2, "Maximum length", "20", 0d, 511d)));
        m.put("DATE_SEQUENCE", List.of(date(1, "Start date", "2000-01-01", null), integer(2, "Step (days)", "1", -36500d, 36500d)));
        m.put("BUSINESS_DATE", List.of(date(1, "Start date", "2020-01-01", null), date(2, "End date", "2030-12-31", null)));
        m.put("MONTH_END", List.of(integer(1, "First year", "2020", 1d, 9999d), integer(2, "Last year", "2030", 1d, 9999d)));
        m.put("LEAP_DAY", List.of(integer(1, "First year", "2000", 1d, 9999d), integer(2, "Last year", "2040", 1d, 9999d)));
        m.put("UTC_TIMESTAMP", List.of(instant(1, "Start", "2020-01-01T00:00:00Z"), instant(2, "End", "2030-01-01T00:00:00Z")));
        m.put("PASSWORD", List.of(integer(1, "Length", "12", 4d, 128d),
                choice(2, "Style", List.of("STRONG", "ALNUM", "LETTERS", "PIN"), "STRONG",
                        "STRONG has upper- and lower-case letters, a digit and a symbol · ALNUM letters and digits · LETTERS only · PIN digits only. For a hash column use TEMPLATE ${password | sha256}.")));
        m.put("NATIONAL_ID", List.of(choice(1, "Type", List.of("UK_NINO", "CA_SIN", "IN_PAN", "IN_AADHAAR", "IN_GSTIN", "IN_UPI", "IN_MICR", "IN_VID", "IN_PASSPORT", "IN_VOTER_ID", "IN_DRIVING_LICENCE"), "UK_NINO",
                        "UK National Insurance number · Canadian SIN (Luhn) · Indian PAN · Indian Aadhaar (Verhoeff). US SSN has its own generator."),
                choice(2, "Format", List.of("PLAIN", "SPACED"), "PLAIN", "SPACED groups the digits, e.g. AB 12 34 56 C or 1234 5678 9012.")));
        m.put("PHONE_BY_COUNTRY", List.of(choice(1, "Country", List.of("US", "UK", "IN"), "US",
                        "US and UK numbers come from ranges reserved for fiction, so they never reach a real person."),
                choice(2, "Format", List.of("NATIONAL", "E164", "DIGITS"), "NATIONAL", "NATIONAL (202) 555-0142 · E164 +12025550142 · DIGITS 2025550142.")));
        m.put("ADDRESS_LINE2", List.of(integer(1, "Share of rows filled (%)", "40", 0d, 100d)));
        m.put("TIMESTAMP_SEQUENCE", List.of(instant(1, "Start", "2024-01-01T09:00:00Z"),
                new Field(2, "Step", TEXT, false, "1h", List.of(), Map.of(), null, null, null, "15m, 1h, 1d, 1w",
                        "Time between rows: a number with s, m, h, d or w. 15m gives 09:00, 09:15, 09:30 ...", null)));
        m.put("BUSINESS_HOURS_TIMESTAMP", List.of(date(1, "Start date", "2024-01-01", null), date(2, "End date", "2024-12-31", null)));
        m.put("CVV", List.of(choice(1, "Digits", List.of("3", "4"), "3", "3 for Visa, Mastercard and most cards; 4 for Amex.")));
        m.put("IFSC", List.of(text(1, "Bank code", "", "Random, or e.g. HDFC", "Four letters of the bank; leave empty for a random bank.")));
        m.put("FAX", List.of(choice(1, "Country", List.of("US", "IN"), "US", "Fictional endpoint shape, never dial."), choice(2, "Format", List.of("E164", "DIGITS", "NATIONAL"), "E164", "Not a verified fax service.")));
        m.put("SORT_CODE", List.of(choice(1, "Format", List.of("DASHED", "DIGITS"), "DASHED", "DASHED 20-45-77 · DIGITS 204577.")));
        m.put("EIN", List.of(choice(1, "Format", List.of("DASHED", "DIGITS"), "DASHED", "DASHED 27-1234567 · DIGITS 271234567.")));
        m.put("DURATION_ISO", List.of(integer(1, "Minimum seconds", "0", 0d, 1_000_000_000d), integer(2, "Maximum seconds", "86400", 0d, 1_000_000_000d)));

        // Vocabulary presets: the preset list is the default; users may pick a subset or add their own.
        for (Generators.GeneratorSpec spec : GeneratorPacks.specs()) {
            if (!GeneratorPacks.preset(spec.name())) continue;
            List<String> choices = presetChoices(spec.description());
            m.put(spec.name(), List.of(values(1, "Values", String.join("|", choices), choices,
                    "Leave empty for the preset list, or choose / type the values your application accepts.")));
        }
    }

    private static List<String> presetChoices(String description) {
        Matcher matcher = Pattern.compile("Choices: ([^ ]+)\\.").matcher(description == null ? "" : description);
        return matcher.find() ? Arrays.asList(matcher.group(1).split("\\|")) : List.of();
    }

    /** Label and default for a free-form "label (default)" string, used only as a fallback. */
    static String[] labelAndDefault(String raw) {
        if (raw == null) return new String[]{"", ""};
        Matcher matcher = DEFAULT_IN_LABEL.matcher(raw.trim());
        if (matcher.matches()) return new String[]{matcher.group(1).trim(), matcher.group(2).trim()};
        return new String[]{raw.trim(), ""};
    }

    /** A catalogue entry as the designer receives it: the existing spec plus its typed parameters. */
    public record GeneratorDetail(String name, String category, String description, String param1, String param2,
                                  String example, List<Field> params) {}

    public static List<GeneratorDetail> catalog() {
        return Generators.catalogDetails().stream().map(spec -> new GeneratorDetail(spec.name(), spec.category(),
                spec.description(), spec.param1(), spec.param2(), spec.example(),
                FIELDS.containsKey(spec.name()) ? FIELDS.get(spec.name()) : fallback(spec))).toList();
    }

    /** Fields for a generator missing from the catalogue above: plain labelled text boxes. */
    public static List<Field> fallback(Generators.GeneratorSpec spec) {
        List<Field> out = new ArrayList<>();
        if (spec.param1() != null && !spec.param1().isBlank()) {
            String[] p = labelAndDefault(spec.param1());
            out.add(text(1, capitalize(p[0]), p[1], p[1].isBlank() ? p[0] : p[1], null));
        }
        if (spec.param2() != null && !spec.param2().isBlank()) {
            String[] p = labelAndDefault(spec.param2());
            out.add(text(2, capitalize(p[0]), p[1], p[1].isBlank() ? p[0] : p[1], null));
        }
        return out;
    }

    // ---------------------------------------------------------------------------------- builders

    private static Field choice(int slot, String label, List<String> options, String dflt, String help) {
        return new Field(slot, label, CHOICE, false, dflt, options, Map.of(), null, null, null, dflt, help);
    }
    private static Field integer(int slot, String label, String dflt, Double min, Double max) {
        return new Field(slot, label, INTEGER, false, dflt, List.of(), Map.of(), null, min, max, dflt, null);
    }
    private static Field decimal(int slot, String label, String dflt, Double min, Double max) {
        return new Field(slot, label, DECIMAL, false, dflt, List.of(), Map.of(), null, min, max, dflt, null);
    }
    private static Field date(int slot, String label, String dflt, String placeholder) {
        return new Field(slot, label, DATE, false, dflt, List.of(), Map.of(), null, null, null,
                placeholder == null ? dflt : placeholder, "yyyy-MM-dd");
    }
    private static Field instant(int slot, String label, String dflt) {
        return new Field(slot, label, INSTANT, false, dflt, List.of(), Map.of(), null, null, null, dflt,
                "UTC, whole seconds, e.g. 2024-05-01T09:30:00Z");
    }
    private static Field text(int slot, String label, String dflt, String placeholder, String help) {
        return new Field(slot, label, TEXT, false, dflt, List.of(), Map.of(), null, null, null, placeholder, help);
    }
    private static Field values(int slot, String label, String dflt, List<String> suggestions, String help) {
        return new Field(slot, label, VALUES, false, dflt, suggestions, Map.of(), null, null, null,
                dflt.isBlank() ? "Type a value and press Enter" : dflt.replace("|", ", "), help);
    }
    private static Field weights(int slot, String label, String dflt, List<String> suggestions, String help) {
        return new Field(slot, label, WEIGHTS, false, dflt, suggestions, Map.of(), null, 0d, null, dflt, help);
    }
    private static Field column(int slot, String label, String help) {
        return new Field(slot, label, COLUMN, true, "", List.of(), Map.of(), null, null, null, "Choose a field", help);
    }
    private static String capitalize(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}

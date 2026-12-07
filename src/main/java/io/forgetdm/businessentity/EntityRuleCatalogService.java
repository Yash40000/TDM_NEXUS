package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.synth.Generators;
import io.forgetdm.core.synth.GeneratorPacks;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Read-only capability metadata. Runtime registries, not this metadata, determine membership. */
@Service
public class EntityRuleCatalogService {
    public record Parameter(String key, String label, boolean required, String placeholder) {}
    public record Item(String id, String kind, String name, String label, String category,
                       String description, List<Parameter> parameters, List<String> compatibleTypes,
                       String compatibility, String compatibilityReason, String readiness,
                       String readinessReason, List<String> dependencies, String example) {}
    public record Response(List<Item> items, int total, String query, String dataType, String typeFamily) {}

    private record Metadata(String category, String description, List<String> types,
                            List<Parameter> parameters, String readiness, String reason,
                            List<String> dependencies, String example) {
        Metadata context(String explanation, String... needs) {
            return new Metadata(category, description, types, parameters, "CONTEXT_REQUIRED", explanation,
                    List.of(needs), example);
        }
        Metadata review(String explanation) {
            return new Metadata(category, description, types, parameters, "REVIEW", explanation,
                    dependencies, example);
        }
    }

    private static final String SCALAR_READY = "Scalar implementation available. Parameters, column constraints and the governed execution plan still require validation.";
    private static final Set<String> TEXT_GENERATORS = words("FIRST_NAME LAST_NAME FULL_NAME MALE_FIRST_NAME FEMALE_FIRST_NAME FIRST_NAME_BY_LOCALE LAST_NAME_BY_LOCALE FULL_NAME_BY_LOCALE USERNAME EMAIL PHONE PHONE_US SSN GENDER GENDER_WEIGHTED STREET_ADDRESS CITY STATE ZIP GEO_TRIPLET COUNTRY_CODE CITY_BY_COUNTRY STATE_BY_COUNTRY POSTAL_BY_COUNTRY ADDRESS_BY_COUNTRY CREDIT_CARD CARD_EXPIRY CREDIT_CARD_VISA CREDIT_CARD_MC CREDIT_CARD_AMEX CREDIT_CARD_DISCOVER CREDIT_CARD_JCB CREDIT_CARD_DINERS CREDIT_CARD_UNIONPAY ACCOUNT_NUMBER ROUTING_NUMBER_US IBAN_LIKE IBAN BIC ALPHA NUMERIC_STRING ALPHANUMERIC STATUS COMPANY PRODUCT_SKU ORDER_STATUS PAYMENT_STATUS LOREM_WORD LOREM_SENTENCE DOMAIN URL IPV4 IPV6 MAC_ADDRESS PATTERN");
    private static final Set<String> INTEGER_GENERATORS = words("AGE INT_RANGE HTTP_STATUS NORMAL_INT");
    private static final Set<String> DECIMAL_GENERATORS = words("LATITUDE LONGITUDE CURRENCY_USD RISK_SCORE DECIMAL_RANGE PERCENT NORMAL_DECIMAL");
    private static final Set<String> DATE_GENERATORS = words("DOB_ADULT DATE_OF_BIRTH DATE_RECENT DATE_BETWEEN DATE_FUTURE DATE_AFTER");
    private static final Set<String> CONTEXT_GENERATORS = words("API TEMPLATE COPY LOOKUP CASE DATE_AFTER");
    private static final Set<String> REQUIRED_GENERATOR_PARAM1 = words("API TEMPLATE COPY LOOKUP CASE DATE_AFTER PATTERN REFERENCE_TABLE");

    public Response catalog(String kind, String query, String dataType, boolean compatibleOnly) {
        String selectedKind = normalizeKind(kind, true);
        String search = bounded(query, 160, "Search");
        String type = bounded(dataType, 128, "Data type");
        List<Item> items = new ArrayList<>();
        if (selectedKind == null || selectedKind.equals("MASK")) {
            for (MaskFunction function : MaskFunction.values()) {
                items.add(item("MASK", function.name(), maskingMetadata(function.name()), type));
            }
        }
        if (selectedKind == null || selectedKind.equals("GENERATE")) {
            for (Generators.GeneratorSpec spec : Generators.catalogDetails()) {
                items.add(item("GENERATE", spec.name(), generatorMetadata(spec), type));
            }
        }
        List<String> tokens = search.isBlank() ? List.of() : Arrays.asList(search.toLowerCase(Locale.ROOT).split("\\s+"));
        List<Item> filtered = items.stream()
                .filter(entry -> !compatibleOnly || entry.compatibility().equals("COMPATIBLE"))
                .filter(entry -> tokens.stream().allMatch(token -> searchable(entry).contains(token)))
                .sorted(Comparator.comparing(Item::kind).thenComparing(Item::category).thenComparing(Item::name))
                .toList();
        return new Response(filtered, filtered.size(), search, type, typeFamily(type));
    }

    Item requireItem(String kind, String name, String dataType) {
        String normalizedKind = normalizeKind(kind, false);
        String normalizedName = bounded(name, 80, "Rule name").toUpperCase(Locale.ROOT);
        return catalog(normalizedKind, "", dataType, false).items().stream()
                .filter(entry -> entry.name().equals(normalizedName)).findFirst()
                .orElseThrow(() -> ApiException.bad("Unknown " + normalizedKind.toLowerCase(Locale.ROOT) + " rule: " + normalizedName));
    }

    static String normalizeKind(String kind, boolean optional) {
        String clean = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        if (clean.isBlank() && optional) return null;
        if (!Set.of("MASK", "GENERATE").contains(clean)) throw ApiException.bad("Rule kind must be MASK or GENERATE");
        return clean;
    }

    private static Item item(String kind, String name, Metadata meta, String type) {
        String family = typeFamily(type);
        String compatibility;
        String explanation;
        if (family.equals("UNKNOWN")) {
            compatibility = "REVIEW";
            explanation = "Column type is not known; select a column or review its type before applying this rule.";
        } else if (meta.types().contains("ANY")) {
            compatibility = "COMPATIBLE";
            explanation = "Type-independent operation; nullability and business constraints still apply.";
        } else if (meta.types().contains("CONFIGURED") || meta.types().isEmpty()) {
            compatibility = "REVIEW";
            explanation = "Compatibility depends on configured values, referenced columns or the rule implementation.";
        } else if (meta.types().contains(family)) {
            compatibility = "COMPATIBLE";
            explanation = "Compatible type family: " + family + ". Length, precision, scale and business constraints still need review.";
        } else if (family.equals("TEXT") || numericRenderingNeedsReview(kind, name, family)) {
            compatibility = "REVIEW";
            explanation = "Review the value format and parameter-dependent rendering for this column type.";
        } else {
            compatibility = "INCOMPATIBLE";
            explanation = "This rule is intended for " + String.join(", ", meta.types()) + ", not " + family + ".";
        }
        return new Item(kind + ":" + name, kind, name, label(name), meta.category(), meta.description(),
                meta.parameters(), meta.types(), compatibility, explanation, meta.readiness(), meta.reason(),
                meta.dependencies(), meta.example());
    }

    private static boolean numericRenderingNeedsReview(String kind, String name, String family) {
        if (!Set.of("INTEGER", "DECIMAL").contains(family)) return false;
        return kind.equals("MASK") && words("FORMAT_PRESERVE CHARACTER_MAP SEQUENCE SSN CREDIT_CARD PHONE BANK_ACCOUNT ABA_ROUTING PHONE_SPLIT SSN_SPLIT DATE_SPLIT").contains(name)
                || kind.equals("GENERATE") && words("ACCOUNT_NUMBER ROUTING_NUMBER_US NUMERIC_STRING").contains(name);
    }

    /** Deliberately conservative: unrecognized domains/arrays do not become text by default. */
    static String typeFamily(String dataType) {
        String type = dataType == null ? "" : dataType.trim().toUpperCase(Locale.ROOT);
        if (type.isBlank() || type.contains("[]") || type.contains("ARRAY")) return "UNKNOWN";
        type = type.replaceAll("\\([^)]*\\)", "").trim().replaceAll("\\s+", " ");
        if (type.equals("UUID") || type.equals("UNIQUEIDENTIFIER")) return "UUID";
        if (type.equals("JSON") || type.equals("JSONB")) return "JSON";
        if (type.equals("XML") || type.equals("XMLTYPE")) return "XML";
        if (type.equals("BINARY_FLOAT") || type.equals("BINARY_DOUBLE")) return "DECIMAL";
        if (type.contains("BINARY") || type.contains("BLOB") || type.equals("BYTEA") || type.equals("RAW") || type.equals("LONG RAW")) return "BINARY";
        if (type.startsWith("TIMESTAMP") || type.startsWith("DATETIME") || type.equals("SMALLDATETIME")) return "TIMESTAMP";
        if (type.equals("DATE")) return "DATE";
        if (type.startsWith("TIME")) return "TIME";
        if (type.equals("BOOL") || type.equals("BOOLEAN") || type.equals("BIT")) return "BOOLEAN";
        if (type.contains("CHAR") || type.contains("TEXT") || type.contains("CLOB") || type.equals("STRING") || type.equals("ENUM") || type.equals("SYSNAME")) return "TEXT";
        if (type.matches("(?:TINYINT|SMALLINT|MEDIUMINT|INTEGER|INT|BIGINT|INT2|INT4|INT8|SERIAL|BIGSERIAL|SMALLSERIAL)(?: UNSIGNED)?")) return "INTEGER";
        if (type.matches("(?:DECIMAL|DEC|NUMERIC|NUMBER|FLOAT|FLOAT4|FLOAT8|REAL|DOUBLE|DOUBLE PRECISION|MONEY|SMALLMONEY|BINARY_FLOAT|BINARY_DOUBLE)(?: UNSIGNED)?")) return "DECIMAL";
        return "UNKNOWN";
    }

    private static Metadata maskingMetadata(String name) {
        return switch (name) {
            case "COMPANY" -> m("Identity", "Consistent company substitution; choose the original or expanded fictional catalogue. Not a uniqueness guarantee.", "TEXT", "Example Company", p(1, "Company catalogue", false, "CATALOG_V2 (optional)"), p(2, "Output case", false, "AS_IS"));
            case "FIRST_NAME", "MIDDLE_NAME", "LAST_NAME" -> m("Identity", "Deterministic substitution using the built-in " + label(name).toLowerCase(Locale.ROOT) + " seed list.", "TEXT", "Sample person", p(1, "Output case", false, "AS_IS, UPPER, LOWER or TITLE"), p(2, "Locale / output case", false, "LOCALE_IN, LOCALE_IN_V2 or AS_IS"));
            case "ADDRESS_STREET" -> m("Identity", "Deterministic street substitution.", "TEXT", "12 Example Street", p(1, "Output case", false, "AS_IS"), p(2, "Output case override", false, "AS_IS"));
            case "FULL_NAME" -> m("Identity", "Compose masked name parts; linked fields require consistent domains and row context.", "TEXT", "Alex Morgan", p(1, "Name order", false, "FIRST LAST"), p(2, "Output case", false, "AS_IS"));
            case "EMAIL" -> m("Identity", "Rebuild an email address with a safe test domain by default. Domain-preservation options need explicit privacy review.", "TEXT", "alex.morgan@example.test", p(1, "Email mode", false, "NAME_SAFE"), p(2, "Domain handling", false, "SAFE_DOMAIN"));
            case "PHONE" -> m("Identity", "Mask telephone digits with configurable country and area-code handling.", "TEXT", "+1 (202) 555-0142", p(1, "Phone mode", false, "FORMAT_PRESERVE"), p(2, "Country handling", false, "PRESERVE_COUNTRY"));
            case "SSN" -> m("Identity", "Mask US SSN components with configurable shape and redaction.", "TEXT", "318-42-0911", p(1, "SSN mode", false, "VALID_PRESERVE_AREA"), p(2, "Output format", false, "PRESERVE_FORMAT"));
            case "CREDIT_CARD" -> m("Finance", "Mask payment-card digits; validation modes repair the Luhn check digit. Not a live payment credential.", "TEXT", "4111111111111111", p(1, "Card mode", false, "VALID_PRESERVE_BIN"), p(2, "Output format", false, "PRESERVE_FORMAT"));
            case "DATE_SHIFT" -> m("Date / time", "Deterministically shift dates within a configured day range.", "DATE,TIMESTAMP", "2025-06-15", p(1, "Shift days or min:max", false, "365 or -30:30"), p(2, "Date format", false, "yyyy-MM-dd"));
            case "DOB_AGE_BAND" -> m("Date / time", "Mask date of birth within an age band; this alone is not an anonymity guarantee.", "DATE,TIMESTAMP", "1984-06-15", p(1, "Age-band width in years", false, "5"), p(2, "Date format", false, "yyyy-MM-dd"));
            case "AGE" -> m("Date / time", "Shift dates by the same fixed interval to preserve relative gaps.", "DATE,TIMESTAMP", "2025-06-15", p(1, "Date shift", true, "+1y -2m +3w +10d"), p(2, "Date format", false, "yyyy-MM-dd"));
            case "DATE_GENERALIZE" -> m("Generalization", "Reduce a full date to the start of its year, month or day. Not a k-anonymity guarantee.", "DATE", "2025-06-15", p(1, "Date precision", true, "YEAR, MONTH or DAY"), p(2, "Full-date format", false, "yyyy-MM-dd"));
            case "NUMERIC_BUCKET" -> m("Generalization", "Replace a number with its bucket's lower bound. May create duplicates; not a unique-key or k-anonymity solution.", "INTEGER,DECIMAL", "127.5", p(1, "Bucket width", true, "10"), p(2, "Bucket origin", false, "0"));
            case "ADDRESS_US" -> m("Location", "Coherent US address components with optional state preservation. KEY=<column> gives every address column keyed on that column the same fake address.", "TEXT", "42 Cedar Ave, Austin, TX 78701", p(1, "Address part", false, "FULL"), p(2, "Address options", false, "PRESERVE_STATE;KEY=customer_id"));
            case "ADDRESS_IN" -> m("Location", "Coherent Indian address across full/split columns and tables. Use the same identity value, group, salt and seed. CITY emits postal locality. Fictional premises; not postal delivery verification. Populates empty components when the identity is present.", "TEXT", "Fictional premises, postal locality, state PIN, India", p(1, "Indian address part", false, "FULL"), p(2, "Indian address options", true, "KEY=address_id;GROUP=home"));
            case "CITY_STATE_ZIP" -> m("Location", "Deterministic city/state/postal triplet from a coherent built-in location row. KEY=<column> keeps it on the same place as keyed ADDRESS_US columns.", "TEXT", "Austin,TX,78701", p(1, "Location part", false, "FULL, CITY, STATE or ZIP"), p(2, "Address options", false, "PRESERVE_STATE;KEY=customer_id"));
            case "DERIVED" -> m("Composite", "Build this column from other fields of the same row after they are masked, e.g. a full name from masked first and last names.", "TEXT", "", p(1, "Template", true, "${first_name} ${last_name}"), p(2, "Missing fields", false, "FAIL or EMPTY"))
                    .context("Requires the referenced columns in the same row.", "Sibling columns");
            case "FORMAT_PRESERVE" -> m("Format", "Substitute letters and digits while retaining punctuation and character shape. Not certified format-preserving encryption.", "TEXT", "AB-12345", p(1, "Output case", false, "AS_IS"), p(2, "Output case override", false, "AS_IS"));
            case "CHARACTER_MAP" -> m("Format", "Map characters while preserving configured leading/trailing ranges.", "TEXT", "AB-12345", p(1, "Preserved ranges", false, "FIRST:2,LAST:4"), p(2, "Output case", false, "AS_IS"));
            case "TOKENIZE" -> m("Tokenization", "Irreversible deterministic HMAC token, with optional prefix and bounded hexadecimal length.", "TEXT", "customer-42", p(1, "Token prefix", false, "TOK_"), p(2, "Hexadecimal length", false, "32 (12 to 64)"));
            case "SECURE_LOOKUP" -> m("Lookup", "Deterministic replacement from supplied values or a governed value-list reference.", "CONFIGURED", "", p(1, "Replacement values or reference", true, "A|B|C or @value-list"), p(2, "Lookup options / output case", false, "UPPER"))
                    .context("Replacement values and governed reference access must be resolved in the design.", "Replacement values or governed value list");
            case "DIRECT_LOOKUP" -> m("Lookup", "Map exact source values to configured replacements; preserve governed reference ownership.", "CONFIGURED", "", p(1, "Mappings or governed reference", true, "source=>replacement|other=>value"), p(2, "Lookup options", false, "TRIM=BOTH;CASE=UPPER"))
                    .context("Mappings and any governed lookup references require design validation.", "Source-to-replacement mapping");
            case "HASH_LOOKUP" -> m("Lookup", "Hash source identities into configured replacement rows; consistent domains are needed across linked fields.", "CONFIGURED", "", p(1, "Replacement rows or reference", true, "A|B|C or @value-list"), p(2, "Lookup options", false, "TRIM=BOTH;CASE=UPPER"))
                    .context("Replacement rows and any governed lookup references require design validation.", "Replacement rows", "Shared identity domain for related keys");
            case "HASH_LOV" -> m("Lookup", "Deterministic selection from a named seed list.", "CONFIGURED", "", p(1, "Seed-list name", false, "first_names.txt"), p(2, "Output case", false, "AS_IS"))
                    .context("A named seed list must be resolved and reviewed in the design.", "Seed list");
            case "REDACT" -> m("Redaction", "Replace characters, optionally preserving specified leading or trailing characters.", "TEXT", "Account 1234", p(1, "Mask character", false, "*"), p(2, "Redaction mode", false, "FULL, KEEP_LAST4 or KEEP_FIRST:2"));
            case "REDACT_KEEP_LAST4" -> m("Redaction", "Redact all but the final four characters; retained characters can still disclose information.", "TEXT", "1234567890");
            case "NUMERIC_NOISE" -> m("Numeric", "Deterministically perturb numbers with percentage or absolute noise and optional bounds.", "INTEGER,DECIMAL", "127.5", p(1, "Noise magnitude", false, "PERCENT:10 or ABS:5"), p(2, "Clamp range", false, "0:1000"));
            case "MIN_MAX" -> m("Numeric", "Choose a deterministic numeric value within configured bounds, retaining input scale.", "INTEGER,DECIMAL", "127.5", p(1, "Minimum", true, "0"), p(2, "Maximum", true, "1000"));
            case "BANK_ACCOUNT" -> m("Finance", "Mask numeric account identifiers with configurable shape or partial redaction.", "TEXT", "123456789012", p(1, "Account mode", false, "FORMAT_PRESERVE, KEEP_LAST4 or REDACT"));
            case "IBAN" -> m("Finance", "Mask IBANs with a repaired mod-97 checksum. Format validity does not imply a real account or uniqueness.", "TEXT", "DE89370400440532013000", p(1, "Country handling", false, "PRESERVE_COUNTRY"), p(2, "Output format", false, "PRESERVE_FORMAT or COMPACT"));
            case "SWIFT_BIC" -> m("Finance", "Mask BIC/SWIFT code shape with configurable country preservation.", "TEXT", "DEUTDEFF", p(1, "Country handling", false, "PRESERVE_COUNTRY"));
            case "ABA_ROUTING" -> m("Finance", "Mask US routing-number shape and repair its check digit; not a verified live bank routing.", "TEXT", "021000021", p(1, "District handling", false, "PRESERVE_FED_DISTRICT"));
            case "NATIONAL_ID" -> m("Identity", "Test identifiers: Aadhaar checksum, PAN and linked GSTIN, IFSC, MICR, UPI test handle, VID, passport, voter ID and driving licence shapes. Optional SURNAME=column links individual PAN to an already-masked Latin surname. No issuance or live branch verification.", "TEXT", "318-42-0911", p(1, "Country", false, "GENERIC, US, CA, UK, IN_PAN, IN_AADHAAR, IN_IFSC, IN_GSTIN, IN_UPI, IN_MICR, IN_VID, IN_PASSPORT, IN_VOTER_ID, IN_DRIVING_LICENCE"), p(2, "Output format", false, "PRESERVE_FORMAT or SURNAME=column for individual PAN/GSTIN"));
            case "IP_ADDRESS" -> m("Network", "Mask IPv4/IPv6 addresses using test ranges by default.", "TEXT", "192.0.2.42", p(1, "Address mode", false, "SAFE_TEST_RANGE or PRESERVE_PRIVATE"));
            case "MAC_ADDRESS" -> m("Network", "Mask a MAC address with locally administered output by default.", "TEXT", "02:42:ac:11:00:02", p(1, "Address mode", false, "LOCAL_ADMIN or PRESERVE_OUI"));
            case "UUID" -> m("Identifiers", "Deterministic UUID-shaped replacement. Consistent domains are required for linked keys.", "TEXT,UUID", "8e90e701-a501-4b60-8327-5bce9dccb005");
            case "FIXED" -> m("Control", "Emit a fixed configured value. Check target type, nullability and uniqueness constraints.", "CONFIGURED", "example", p(1, "Fixed value", true, "REDACTED"), p(2, "Output case", false, "AS_IS"));
            case "NULLIFY" -> m("Control", "Set the value to null; cannot satisfy a required non-null column.", "ANY", "example");
            case "PASSTHROUGH" -> m("Control", "Keep the original value unchanged. This does not mask personal or sensitive information.", "ANY", "example");
            case "SEQUENCE" -> m("Identifiers", "Prefix plus row index. Append collisions and linked-key consistency require execution-plan controls.", "TEXT", "example", p(1, "Prefix", false, "ID-"));
            case "BY_INDICATOR" -> m("Conditional", "Select a masking function based on another column in the row.", "CONFIGURED", "", p(1, "Indicator column", true, "contact_type"), p(2, "Function dispatch", true, "P=PHONE|E=EMAIL|*=FORMAT_PRESERVE"))
                    .context("Requires the indicator column and a validated dispatch map.", "Sibling column", "Nested masking rules");
            case "PARTIAL_MASK" -> m("Format", "Apply a masking function only to regular-expression matches, preserving the rest.", "TEXT", "example123", p(1, "Matching expression", false, "[A-Za-z]+"), p(2, "Nested masking function", false, "FIRST_NAME"))
                    .review("Review the regular expression and nested function. Arbitrary regex execution is not offered by the bounded catalogue preview.");
            case "PHONE_SPLIT", "SSN_SPLIT" -> m("Composite", "Reassemble sibling columns, mask the logical value once, then return this column's portion.", "TEXT", "", p(1, "This column", true, "area_code"), p(2, "Ordered sibling columns", true, "area_code,exchange,line_no"))
                    .context("Requires all sibling columns in the row and a consistent logical identity domain.", "Sibling columns", "Shared identity domain");
            case "DATE_SPLIT" -> m("Composite", "Mask a date stored across separate day, month and year columns.", "TEXT", "", p(1, "This column", true, "dob_day"), p(2, "Date-component roles", true, "dd=dob_day,mm=dob_month,yyyy=dob_year"))
                    .context("Requires the date-component columns from one row.", "Sibling date columns");
            case "SCRIPT" -> m("Extension", "Run a saved governed masking script; script behavior and referenced fields require review.", "CONFIGURED", "", p(1, "Saved script name", true, "approved-script"), p(2, "Script argument", false, ""))
                    .context("Saved-script access and dependencies must be resolved in the governed design.", "Approved saved script");
            case "SWIFT_MT" -> m("Structured", "Mask supported SWIFT MT party, account and reference fields while retaining the message structure. Other message values remain unchanged.", "TEXT", "")
                    .review("Requires a valid SWIFT MT message and field-level privacy review; a scalar canned preview is not evidence of full payload coverage.");
            default -> m("Needs review", "Registered masking implementation; detailed capability metadata has not yet been reviewed.", "", "")
                    .review("Review this newly registered function before selecting it for a governed rule.");
        };
    }

    private static Metadata generatorMetadata(Generators.GeneratorSpec spec) {
        String name = spec.name();
        List<Parameter> parameters = new ArrayList<>();
        List<io.forgetdm.core.synth.GeneratorParameters.Field> typed = io.forgetdm.core.synth.GeneratorParameters.of(name);
        for (int slot = 1; slot <= 2; slot++) {
            final int s = slot;
            String described = slot == 1 ? spec.param1() : spec.param2();
            var field = typed.stream().filter(f -> f.slot() == s).findFirst().orElse(null);
            boolean hasText = described != null && !described.isBlank();
            if (field == null && !hasText) continue;
            boolean legacyRequired = slot == 1 ? REQUIRED_GENERATOR_PARAM1.contains(name) : name.equals("CASE");
            // Typed settings give the same labels and placeholders as the Synthetic designer. A shifted
            // field (SEQUENCE "Start at") is shown differently from what is stored, so the raw slot keeps
            // the spec's own wording here.
            boolean useTyped = field != null && (field.shift() == null || field.shift() == 0) && !LEGACY_LABELS.contains(name);
            String label = useTyped ? field.label() : generatorParameterLabel(name, slot, hasText ? described : field.label());
            String placeholder = field != null && field.placeholder() != null && !field.placeholder().isBlank() && useTyped
                    ? field.placeholder() : hasText ? described : field == null || field.defaultValue() == null ? "" : field.defaultValue();
            parameters.add(p(slot, label, legacyRequired || (field != null && field.required()), placeholder));
        }
        String types = TEXT_GENERATORS.contains(name) ? "TEXT" : INTEGER_GENERATORS.contains(name) ? "INTEGER,DECIMAL,TEXT"
                : DECIMAL_GENERATORS.contains(name) ? "DECIMAL,TEXT" : DATE_GENERATORS.contains(name) ? "DATE,TIMESTAMP,TEXT"
                : switch (name) {
                    case "TIMESTAMP_RECENT" -> "TIMESTAMP,TEXT";
                    case "TIME" -> "TIME,TEXT";
                    case "UUID" -> "UUID,TEXT";
                    case "BOOLEAN", "BOOLEAN_WEIGHTED" -> "BOOLEAN,TEXT";
                    case "JSON_OBJECT" -> "JSON,TEXT";
                    case "NULL" -> "ANY";
                    case "LITERAL", "ENUM", "WEIGHTED", "SEQUENCE", "PADDED_SEQUENCE", "API", "COPY", "CASE", "LOOKUP", "TEMPLATE", "REFERENCE_TABLE" -> "CONFIGURED";
                    default -> "";
                };
        if (GeneratorPacks.contains(name)) {
            types = String.join(",", GeneratorPacks.types(name).stream().map(t -> switch (t) {
                case "integer" -> "INTEGER";
                case "number" -> "DECIMAL";
                case "boolean" -> "BOOLEAN";
                default -> "TEXT";
            }).toList());
            if (Set.of("DATE_SEQUENCE", "BUSINESS_DATE", "MONTH_END", "LEAP_DAY").contains(name)) types = "DATE,TIMESTAMP,TEXT";
            if (Set.of("UTC_TIMESTAMP", "TIMESTAMP_SEQUENCE", "BUSINESS_HOURS_TIMESTAMP").contains(name)) types = "TIMESTAMP,TEXT";
            if (name.equals("UUID_V4")) types = "UUID,TEXT";
        }
        Metadata meta = m(spec.category(), spec.description(), types, spec.example(), parameters.toArray(Parameter[]::new));
        if (name.equals("API")) return meta.context("Requires an approved endpoint, network access and runtime response handling. The catalogue never makes external calls.", "Approved HTTP endpoint", "Network policy", "Response field mapping");
        if (name.equals("LOOKUP")) return meta.context("Requires a governed parent relationship and the referenced parent-row column.", "Parent relationship", "Parent-row column");
        if (name.equals("REFERENCE_TABLE")) return meta.context("Requires access to the chosen source table. The run reads bounded original values without saving them in its plan; verify that reusing them is allowed and that target constraints can accept them.", "Readable source table", "Original value column", "Privacy and target constraint review");
        if (CONTEXT_GENERATORS.contains(name)) return meta.context("Requires referenced columns and dependency ordering in an executable generation design.", "Referenced columns", "Generation dependency order");
        if (types.isEmpty()) return meta.review("Registered generator; type and parameter capabilities still need review.");
        if (name.equals("IBAN_LIKE")) return meta.review("Shape-only fixture. It does not guarantee an IBAN checksum, a real account or unique values. Use IBAN when checksum validity is required.");
        return meta;
    }

    /** Generators whose Entity Architecture labels predate typed settings and are part of the catalog contract. */
    private static final Set<String> LEGACY_LABELS = Set.of("NORMAL_INT", "NORMAL_DECIMAL", "PADDED_SEQUENCE",
            "GENDER_WEIGHTED", "WEIGHTED", "ENUM", "STATUS", "API", "COPY", "LOOKUP", "CASE", "DATE_AFTER", "TEMPLATE", "PATTERN", "IBAN");

    private static String generatorParameterLabel(String name, int index, String fallback) {
        return switch (name) {
            case "NORMAL_INT", "NORMAL_DECIMAL" -> index == 1 ? "Mean" : "Standard deviation";
            case "PADDED_SEQUENCE" -> index == 1 ? "Numeric width" : "Prefix";
            case "GENDER_WEIGHTED", "WEIGHTED" -> "Values and weights";
            case "ENUM", "STATUS" -> "Allowed values";
            case "API" -> index == 1 ? "Endpoint URL" : "Response field path";
            case "COPY" -> "Source column";
            case "LOOKUP" -> index == 1 ? "Parent column / modifier" : "Foreign-key column";
            case "CASE" -> index == 1 ? "Condition column" : "Value mapping";
            case "DATE_AFTER" -> index == 1 ? "Reference date column" : "Up to how much later (days, or e.g. 8h / 90m)";
            case "TEMPLATE" -> "Row-value template";
            case "PATTERN" -> "Character pattern";
            case "IBAN" -> index == 1 ? "Country" : "Output format";
            default -> label(fallback);
        };
    }

    private static Metadata m(String category, String description, String types, String example, Parameter... parameters) {
        return new Metadata(category, description, types.isBlank() ? List.of() : List.of(types.split(",")),
                List.of(parameters), "AVAILABLE", SCALAR_READY, List.of(), example == null ? "" : example);
    }
    private static Parameter p(int number, String label, boolean required, String placeholder) {
        return new Parameter("param" + number, label, required, placeholder);
    }
    private static Set<String> words(String value) { return Set.of(value.split(" ")); }
    private static String label(String name) {
        String clean = name.replace('_', ' ').trim();
        if (clean.isEmpty()) return clean;
        return Character.toUpperCase(clean.charAt(0)) + clean.substring(1).toLowerCase(Locale.ROOT);
    }
    private static String searchable(Item item) {
        return (item.name() + " " + item.label() + " " + item.category() + " " + item.description() + " "
                + String.join(" ", item.dependencies()) + " " + item.readinessReason() + " "
                + item.parameters().stream().map(p -> p.label() + " " + p.placeholder()).reduce("", (a, b) -> a + " " + b))
                .toLowerCase(Locale.ROOT);
    }
    static String bounded(String value, int max, String field) {
        String clean = value == null ? "" : value.trim();
        if (clean.length() > max) throw ApiException.bad(field + " is limited to " + max + " characters");
        return clean;
    }
}

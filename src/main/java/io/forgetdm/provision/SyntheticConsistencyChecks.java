package io.forgetdm.provision;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Finds fields in one generated row that should agree but are generated independently (full name vs
 * first + last, email vs name, full address vs its parts, city vs state, age vs date of birth, card
 * last four vs card number) and proposes a TEMPLATE that derives the dependent field.
 *
 * <p>Fields are never linked automatically: each finding is a suggestion the designer shows with an
 * "Apply" action. Columns are recognised by name; a column that is already derived (TEMPLATE, COPY,
 * CASE, DATE_AFTER, LOOKUP) or inherits a foreign key is left alone.
 */
final class SyntheticConsistencyChecks {
    private SyntheticConsistencyChecks() {}

    /** A suggestion: set {@code column} of {@code table} to {@code generator}/{@code param1}. */
    record Finding(String table, String column, String kind, String message, String generator, String param1, String param2) {
        Finding(String table, String column, String kind, String message, String generator, String param1) {
            this(table, column, kind, message, generator, param1, "");
        }

        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("table", table);
            out.put("column", column);
            out.put("kind", kind);
            out.put("message", message);
            out.put("fix", Map.of("generator", generator, "param1", param1 == null ? "" : param1, "param2", param2 == null ? "" : param2));
            return out;
        }
    }

    private static final Set<String> DERIVED = Set.of("TEMPLATE", "COPY", "CASE", "DATE_AFTER", "LOOKUP");

    /** Business prefixes allowed in front of address field names (billing_city, home_zip ...). */
    private static final String ADDRESS_PREFIX = "(?:(?:billing|shipping|mailing|home|residential|postal|customer|cust|permanent|current|"
            + "office|work|contact|primary|secondary|mail|addr|address|registered|correspondence)_)?";

    private static final Pattern FIRST = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:first_?name|fname|given_?name|forename)$");
    private static final Pattern LAST = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:last_?name|lname|surname|family_?name)$");
    private static final Pattern FULL = Pattern.compile("(?i)^(?:(?:[a-z0-9]+_)?full_?name|display_?name|name|customer_?name|cust_?name|client_?name|"
            + "person_?name|party_?name|member_?name|patient_?name|employee_?name|(?:account_?)?holder_?name)$");
    private static final Pattern EMAIL = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:e_?mail(?:_?address)?|email_?id)$");
    private static final Pattern USERNAME = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:user_?name|login(?:_?id)?|login_?name)$");
    private static final Pattern STREET = Pattern.compile("(?i)^" + ADDRESS_PREFIX
            + "(?:street(?:_?address)?|street_?line|address_?line_?1|addr_?line_?1|address_?1|line_?1)$");
    private static final Pattern CITY = Pattern.compile("(?i)^" + ADDRESS_PREFIX + "(?:city|town|city_?name)$");
    private static final Pattern STATE = Pattern.compile("(?i)^" + ADDRESS_PREFIX + "(?:state|state_?code|province|state_?province)$");
    private static final Pattern ZIP = Pattern.compile("(?i)^" + ADDRESS_PREFIX + "(?:zip|zip_?code|postal_?code|post_?code|postcode|pin_?code)$");
    private static final Pattern FULL_ADDRESS = Pattern.compile("(?i)^" + ADDRESS_PREFIX + "(?:full_?address|address|complete_?address)$");
    private static final Pattern DOB = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:dob|date_?of_?birth|birth_?date|birth_?dt)$");
    private static final Pattern AGE = Pattern.compile("(?i)^(?:customer_|person_|member_|patient_)?(?:age|age_?years|current_?age)$");
    private static final Pattern CARD = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:card_?(?:number|no|num)|credit_?card(?:_?number)?|cc_?(?:number|no|num)|debit_?card_?(?:number|no|num))$");
    private static final Pattern BRAND = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:card_?(?:type|brand|network|scheme)|payment_?network)$");
    private static final Pattern LAST4 = Pattern.compile("(?i)^(?:[a-z0-9]+_)?(?:last_?4|last_?four|card_?last_?4|card_?last_?four|pan_?last_?4)$");

    static List<Finding> check(List<SyntheticGenService.GenTable> tables) {
        List<Finding> out = new ArrayList<>();
        if (tables == null) return out;
        for (SyntheticGenService.GenTable table : tables) {
            if (table == null || table.columns() == null || table.name() == null) continue;
            checkTable(table.name(), table.columns().stream().filter(Objects::nonNull).toList(), out);
        }
        return out;
    }

    private static void checkTable(String table, List<SyntheticGenService.GenColumn> cols, List<Finding> out) {
        SyntheticGenService.GenColumn first = find(cols, FIRST, c -> true);
        SyntheticGenService.GenColumn last = find(cols, LAST, c -> true);

        // Names: full name, email and username built from the row's first and last name.
        if (first != null && last != null) {
            SyntheticGenService.GenColumn full = find(cols, FULL, c -> c != first && c != last);
            if (independent(full)) out.add(new Finding(table, full.name(), "NAME",
                    full.name() + " is generated on its own (" + generator(full) + "), so it will not match "
                            + first.name() + " + " + last.name() + ".",
                    "TEMPLATE", "${" + first.name() + "} ${" + last.name() + "}"));
            SyntheticGenService.GenColumn email = find(cols, EMAIL, c -> true);
            if (independent(email)) out.add(new Finding(table, email.name(), "EMAIL",
                    email.name() + " is generated on its own (" + generator(email) + "), so the address will not use this row's name.",
                    "TEMPLATE", "${" + first.name() + " | lower}.${" + last.name() + " | lower}${row}@${domain}"));
            SyntheticGenService.GenColumn user = find(cols, USERNAME, c -> true);
            if (independent(user) && "USERNAME".equals(generator(user))) out.add(new Finding(table, user.name(), "USERNAME",
                    user.name() + " is generated on its own, so it will not use this row's name.",
                    "TEMPLATE", "${" + first.name() + " | left(1) | lower}${" + last.name() + " | lower}${row}"));
        }

        // Address: city, state and postal code from one tuple; a full address built from its parts.
        SyntheticGenService.GenColumn street = find(cols, STREET, c -> true);
        SyntheticGenService.GenColumn city = find(cols, CITY, c -> true);
        SyntheticGenService.GenColumn state = find(cols, STATE, c -> true);
        SyntheticGenService.GenColumn zip = find(cols, ZIP, c -> true);
        SyntheticGenService.GenColumn full = find(cols, FULL_ADDRESS, c -> c != street && c != city && c != state && c != zip);
        List<SyntheticGenService.GenColumn> parts = new ArrayList<>();
        for (SyntheticGenService.GenColumn c : new SyntheticGenService.GenColumn[]{city, state, zip})
            if (independent(c) && locationGenerator(generator(c))) parts.add(c);
        boolean ownStreet = independent(street);
        if (independent(full) && !ownStreet && "ADDRESS_BY_COUNTRY".equals(generator(full))) {
            // The full address leads: *_BY_COUNTRY parts with its country and states describe the same place.
            alignToPlace(table, full, full.param1(), full.param2(), city, state, parts, out);
        } else if (independent(full) && !ownStreet && !parts.isEmpty()) {
            // No street column to build from: generate the full address and its parts from one place.
            SyntheticGenService.GenColumn lead = parts.stream().filter(c -> generator(c).endsWith("_BY_COUNTRY")).findFirst().orElse(null);
            String country = lead == null ? "US" : nz(lead.param1()).isEmpty() ? "US" : nz(lead.param1());
            String states = lead == null ? "" : nz(lead.param2());
            out.add(new Finding(table, full.name(), "ADDRESS",
                    full.name() + " is generated on its own (" + generator(full) + "), so it will not describe the same place as "
                            + String.join(", ", parts.stream().map(SyntheticGenService.GenColumn::name).toList()) + ".",
                    "ADDRESS_BY_COUNTRY", country, states));
            alignToPlace(table, full, country, states, city, state, parts, out);
        } else {
            checkLocationFamily(table, city, state, zip, out);
            if (independent(full) && (street != null || city != null) && countNonNull(street, city, state, zip) >= 2) {
                out.add(new Finding(table, full.name(), "ADDRESS",
                        full.name() + " is generated on its own (" + generator(full) + "), so it will not match the separate address fields.",
                        "TEMPLATE", addressTemplate(street, city, state, zip)));
            }
        }

        // Age from date of birth.
        SyntheticGenService.GenColumn dob = find(cols, DOB, c -> true);
        SyntheticGenService.GenColumn age = find(cols, AGE, c -> true);
        if (dob != null && independent(age)) out.add(new Finding(table, age.name(), "AGE",
                age.name() + " is generated on its own (" + generator(age) + "), so it will not match " + dob.name() + ".",
                "TEMPLATE", "${" + dob.name() + " | age}"));

        // Card last four from the card number.
        SyntheticGenService.GenColumn card = find(cols, CARD, c -> true);
        SyntheticGenService.GenColumn last4 = find(cols, LAST4, c -> c != card);
        if (card != null && independent(last4)) out.add(new Finding(table, last4.name(), "CARD_LAST4",
                last4.name() + " is generated on its own (" + generator(last4) + "), so it will not match " + card.name() + ".",
                "TEMPLATE", "${" + card.name() + " | digits | right(4)}"));
        SyntheticGenService.GenColumn brand = find(cols, BRAND, c -> c != card);
        if (card != null && independent(brand)) out.add(new Finding(table, brand.name(), "CARD_BRAND",
                brand.name() + " is generated on its own (" + generator(brand) + "), so it will not match the brand of " + card.name() + ".",
                "TEMPLATE", "${" + card.name() + " | cardbrand}"));
    }

    /** CITY/STATE/ZIP share one row tuple; *_BY_COUNTRY fields share one when country and states match. */
    private static void checkLocationFamily(String table, SyntheticGenService.GenColumn city, SyntheticGenService.GenColumn state,
                                            SyntheticGenService.GenColumn zip, List<Finding> out) {
        List<SyntheticGenService.GenColumn> parts = new ArrayList<>();
        for (SyntheticGenService.GenColumn c : new SyntheticGenService.GenColumn[]{city, state, zip})
            if (independent(c) && locationGenerator(generator(c))) parts.add(c);
        if (parts.size() < 2) return;
        SyntheticGenService.GenColumn lead = parts.get(0);
        boolean byCountry = generator(lead).endsWith("_BY_COUNTRY");
        for (SyntheticGenService.GenColumn c : parts.subList(1, parts.size())) {
            boolean sameFamily = byCountry == generator(c).endsWith("_BY_COUNTRY");
            boolean sameScope = !byCountry || samePlace(lead.param1(), lead.param2(), c.param1(), c.param2());
            if (sameFamily && sameScope) continue;
            String role = c == city ? "CITY" : c == state ? "STATE" : "POSTAL";
            String fix = byCountry ? role + "_BY_COUNTRY" : (role.equals("POSTAL") ? "ZIP" : role);
            out.add(new Finding(table, c.name(), "LOCATION",
                    c.name() + " (" + generator(c) + ") and " + lead.name() + " (" + generator(lead) + ") come from different address sets, "
                            + "so the city, state and postal code in a row may not belong together.",
                    fix, byCountry ? nz(lead.param1()) : "", byCountry ? nz(lead.param2()) : ""));
        }
    }

    /** Parts that are not the *_BY_COUNTRY field of the given place (country and states) get that field as the fix. */
    private static void alignToPlace(String table, SyntheticGenService.GenColumn lead, String country, String states,
                                     SyntheticGenService.GenColumn city, SyntheticGenService.GenColumn state,
                                     List<SyntheticGenService.GenColumn> parts, List<Finding> out) {
        for (SyntheticGenService.GenColumn c : parts) {
            String role = c == city ? "CITY" : c == state ? "STATE" : "POSTAL";
            String wanted = role + "_BY_COUNTRY";
            if (generator(c).equals(wanted) && samePlace(country, states, c.param1(), c.param2())) continue;
            out.add(new Finding(table, c.name(), "LOCATION",
                    c.name() + " (" + generator(c) + ") is not taken from the same place as " + lead.name() + " (" + generator(lead)
                            + "), so the " + role.toLowerCase(Locale.ROOT).replace("postal", "postal code") + " may not belong to that address.",
                    wanted, nz(country).isEmpty() ? "US" : nz(country), nz(states)));
        }
    }

    /** Same country (US when empty) and the same set of states. */
    private static boolean samePlace(String countryA, String statesA, String countryB, String statesB) {
        String a = nz(countryA).isEmpty() ? "US" : nz(countryA).toUpperCase(Locale.ROOT);
        String b = nz(countryB).isEmpty() ? "US" : nz(countryB).toUpperCase(Locale.ROOT);
        return a.equals(b) && stateSet(statesA).equals(stateSet(statesB));
    }

    private static Set<String> stateSet(String states) {
        Set<String> out = new java.util.TreeSet<>();
        for (String s : nz(states).split("[|,]")) if (!s.isBlank()) out.add(s.trim().toUpperCase(Locale.ROOT));
        return out;
    }

    private static String nz(String s) { return s == null ? "" : s.trim(); }

    private static boolean locationGenerator(String g) {
        return Set.of("CITY", "STATE", "ZIP", "CITY_BY_COUNTRY", "STATE_BY_COUNTRY", "POSTAL_BY_COUNTRY").contains(g);
    }

    private static String addressTemplate(SyntheticGenService.GenColumn street, SyntheticGenService.GenColumn city,
                                          SyntheticGenService.GenColumn state, SyntheticGenService.GenColumn zip) {
        StringBuilder t = new StringBuilder();
        if (street != null) t.append("${").append(street.name()).append('}');
        if (city != null) t.append(t.length() > 0 ? ", " : "").append("${").append(city.name()).append('}');
        if (state != null) t.append(t.length() > 0 ? ", " : "").append("${").append(state.name()).append('}');
        if (zip != null) t.append(state != null ? " " : t.length() > 0 ? ", " : "").append("${").append(zip.name()).append('}');
        return t.toString();
    }

    /** First column (in design order) whose name fits and passes {@code extra}; shorter names win ties. */
    private static SyntheticGenService.GenColumn find(List<SyntheticGenService.GenColumn> cols, Pattern pattern,
                                                      Predicate<SyntheticGenService.GenColumn> extra) {
        SyntheticGenService.GenColumn best = null;
        for (SyntheticGenService.GenColumn c : cols) {
            if (c.name() == null || !pattern.matcher(c.name().trim()).matches() || !extra.test(c)) continue;
            if (best == null || c.name().trim().length() < best.name().trim().length()) best = c;
        }
        return best;
    }

    /** Generated by its own generator: not derived, not a foreign key, not empty. */
    private static boolean independent(SyntheticGenService.GenColumn c) {
        if (c == null) return false;
        if (c.fkTable() != null && !c.fkTable().isBlank()) return false;
        String g = generator(c);
        return !g.isEmpty() && !DERIVED.contains(g) && !g.equals("NULL") && !g.equals("LITERAL");
    }

    private static String generator(SyntheticGenService.GenColumn c) {
        return c.generator() == null ? "" : c.generator().trim().toUpperCase(Locale.ROOT);
    }

    private static int countNonNull(Object... values) {
        int n = 0;
        for (Object v : values) if (v != null) n++;
        return n;
    }
}

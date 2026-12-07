package io.forgetdm.core.util;

import java.util.*;

/**
 * Turns legacy column names into the words the name hints are written in, so CUST_NM, custNm,
 * ADR_LN1, BRTH_DT and phonenumber can be matched the same way as customer_name, address_line_1,
 * birth_date and phone_number.
 * <p>
 * Steps: split camelCase and letter/digit boundaries, lower-case, split on anything that is not a
 * letter or digit, expand known abbreviations, split run-together words when every piece is a known
 * word (phonenumber -> phone number, but statement and agency stay whole), and drop a plural s when
 * the singular is a known word. The original name is always matched too; expansion only adds
 * candidates.
 */
public final class ColumnNameExpander {
    private ColumnNameExpander() {}

    /** Abbreviations that are unambiguous in column names. Context-dependent ones are handled in expandTokens. */
    private static final Map<String, String> ABBREVIATIONS = new HashMap<>();
    /** Words the hints are built from; used for splitting run-together names and for plurals. */
    private static final Set<String> VOCABULARY = new HashSet<>();

    static {
        abbr("customer", "cust", "cst", "cus", "custmr", "cstmr");
        abbr("client", "clnt", "cli");
        abbr("name", "nm", "nme", "nam");
        abbr("first", "frst", "fst");
        abbr("middle", "mid", "mdl", "midl");
        abbr("last", "lst");
        abbr("given", "gvn");
        abbr("surname", "snm", "surnm");
        abbr("address", "adr", "addr", "adrs", "addrs", "adress", "addres");
        abbr("street", "strt");
        abbr("birth", "brth", "brt", "bth", "brith");
        abbr("dob", "bdate");
        abbr("date", "dt", "dte");
        abbr("phone", "ph", "phn", "phon", "tel", "tele", "telno");
        abbr("mobile", "mob", "mbl", "mobl");
        abbr("email", "eml", "emal", "emailid");
        abbr("account", "acct", "acc", "acnt", "accnt", "acount");
        abbr("number", "nbr", "num", "no", "nr", "nmbr", "numb");
        abbr("social", "soc");
        abbr("security", "sec");
        abbr("national", "natl", "ntnl", "nat");
        abbr("identifier", "ident");
        abbr("passport", "pssprt", "psprt", "pasprt", "pport");
        abbr("driver", "drv", "drvr");
        abbr("license", "lic", "lcns", "licence", "lisc");
        abbr("gender", "gndr");
        abbr("postal", "pstl");
        abbr("postcode", "pstcd", "postcd", "pcode");
        abbr("zip", "zipcd");
        abbr("code", "cd");
        abbr("city", "cty");
        abbr("country", "ctry", "cntry");
        abbr("user", "usr");
        abbr("password", "pswd", "passwd");
        abbr("employee", "emp", "empl");
        abbr("company", "cmpny");
        abbr("card", "crd");
        abbr("credit", "cr", "crdt");
                abbr("routing", "rtg", "rout");
        abbr("medical", "med");
        abbr("record", "rec");
        abbr("patient", "ptnt");
        abbr("contact", "cntct");
        abbr("telephone", "telephon");
        abbr("aadhaar", "aadhar", "adhaar", "adhar", "uidai");
        vocab("customer", "client", "name", "first", "middle", "last", "given", "full", "surname", "family",
                "address", "street", "line", "birth", "date", "of", "dob", "phone", "mobile", "cell", "email",
                "mail", "account", "number", "social", "security", "ssn", "national", "id", "identifier",
                "passport", "driver", "license", "gender", "postal", "postcode", "zip", "code", "city", "state",
                "country", "user", "login", "password", "employee", "company", "card", "credit", "expiry",
                "routing", "iban", "swift", "bic", "tax", "medical", "record", "patient", "contact",
                "telephone", "home", "work", "billing", "shipping", "mailing", "holder", "owner", "primary",
                "secondary", "alt", "nick", "maiden", "mother", "father", "spouse", "emergency", "residential",
                "permanent", "current", "aadhaar", "pan", "nino", "sin", "fax", "vehicle", "plate", "ip", "mac",
                "device", "health", "member", "bank", "sort", "pin", "cvv", "web", "url",
                "geo", "location", "latitude", "longitude", "race", "religion", "salary", "signature", "photo");
    }

    private static void abbr(String word, String... forms) {
        VOCABULARY.add(word);
        for (String form : forms) ABBREVIATIONS.put(form, word);
    }

    private static void vocab(String... words) { VOCABULARY.addAll(Arrays.asList(words)); }

    /**
     * Names to try against the hints, original first. Typical result for "CUST_NM1":
     * [CUST_NM1, customer_name_1, customer_name].
     */
    public static List<String> candidates(String column) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (column == null || column.isBlank()) return List.of();
        out.add(column);
        List<String> tokens = expandTokens(rawTokens(column));
        if (!tokens.isEmpty()) {
            out.add(String.join("_", tokens));
            List<String> words = tokens.stream().filter(t -> !t.chars().allMatch(Character::isDigit)).toList();
            if (!words.isEmpty()) out.add(String.join("_", words));
        }
        return List.copyOf(out);
    }

    /** The fully expanded form, or the lower-cased original when nothing expands. */
    public static String expand(String column) {
        List<String> c = candidates(column);
        return c.size() > 1 ? c.get(1) : (column == null ? "" : column.toLowerCase(Locale.ROOT));
    }

    static List<String> rawTokens(String column) {
        String split = column
                .replaceAll("([a-z])([A-Z])", "$1_$2")
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("([A-Za-z])(\\d)", "$1_$2")
                .replaceAll("(\\d)([A-Za-z])", "$1_$2")
                .toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String t : split.split("[^a-z0-9]+")) if (!t.isEmpty()) out.add(t);
        return out;
    }

    static List<String> expandTokens(List<String> raw) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            String t = raw.get(i);
            String next = i + 1 < raw.size() ? raw.get(i + 1) : null;
            String previous = out.isEmpty() ? null : out.get(out.size() - 1);
            // LN is "line" after an address word and "last name" before nothing else useful.
            if (t.equals("ln")) { out.add("address".equals(previous) || "street".equals(previous) ? "line" : "lname"); continue; }
            if (t.equals("fn") && (next == null || isDigits(next))) { out.add("fname"); continue; }
            // ST is street before "address"/"line"/"name", otherwise state (ST, ST_CD).
            if (t.equals("st")) { out.add(next != null && Set.of("addr", "adr", "address", "line", "ln", "nm", "name", "no", "nbr", "num").contains(next) ? "street" : "state"); continue; }
            // "sec" only means security next to "soc"/"social".
            if (t.equals("sec") && !("social".equals(previous) || "soc".equals(previous))) { out.add(t); continue; }
            String expanded = ABBREVIATIONS.get(t);
            if (expanded != null) { out.add(expanded); continue; }
            String singular = singular(t);
            if (singular != null) { out.add(singular); continue; }
            List<String> pieces = segment(t);
            if (pieces != null) { out.addAll(pieces); continue; }
            out.add(t);
        }
        return out;
    }

    private static boolean isDigits(String s) { return !s.isEmpty() && s.chars().allMatch(Character::isDigit); }

    private static String singular(String t) {
        // "names" is usually a list of object names (column_names, file_names), not a person.
        if (VOCABULARY.contains(t) || t.length() < 4 || t.equals("names")) return null;
        if (t.endsWith("es") && VOCABULARY.contains(t.substring(0, t.length() - 2))) return t.substring(0, t.length() - 2);
        if (t.endsWith("s") && VOCABULARY.contains(t.substring(0, t.length() - 1))) return t.substring(0, t.length() - 1);
        return null;
    }

    /** Splits a run-together token only when it is entirely made of known words or abbreviations. */
    static List<String> segment(String token) {
        if (token.length() < 5 || VOCABULARY.contains(token) || ABBREVIATIONS.containsKey(token)) return null;
        List<String> best = segmentFrom(token, 0, new HashMap<>());
        return best == null || best.size() < 2 ? null : best;
    }

    private static List<String> segmentFrom(String s, int start, Map<Integer, List<String>> memo) {
        if (start == s.length()) return new ArrayList<>();
        if (memo.containsKey(start)) return memo.get(start);
        List<String> best = null;
        for (int end = s.length(); end > start + 1; end--) {
            String piece = s.substring(start, end);
            String word = VOCABULARY.contains(piece) ? piece : ABBREVIATIONS.get(piece);
            // Abbreviations of two letters are too common inside ordinary words to split on.
            if (word == null || (piece.length() < 3 && !VOCABULARY.contains(piece))) continue;
            List<String> rest = segmentFrom(s, end, memo);
            if (rest == null) continue;
            List<String> candidate = new ArrayList<>();
            candidate.add(word);
            candidate.addAll(rest);
            if (best == null || candidate.size() < best.size()) best = candidate;
        }
        memo.put(start, best);
        return best;
    }
}

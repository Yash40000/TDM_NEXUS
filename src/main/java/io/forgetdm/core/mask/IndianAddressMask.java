package io.forgetdm.core.mask;

import io.forgetdm.core.util.Determinism;
import io.forgetdm.core.util.SeedLists;
import java.util.*;

/** Geography from a pinned attributed postal catalogue; premises are fictional, not deliverable. */
final class IndianAddressMask {
    private IndianAddressMask() {}
    record Options(String key, String group, String state, String script, String source, List<String> parts) {}
    static Options options(String raw) {
        Map<String,String> opts = new HashMap<>();
        if (raw != null) for (String token : raw.split(";")) {
            String[] pair = token.trim().split("=", 2);
            if (pair.length != 2 || pair[1].isBlank()) throw new IllegalArgumentException("Choose an address matching column (SOURCE), combined columns (PARTS), or shared identifier (KEY)");
            String name = pair[0].trim().toUpperCase(Locale.ROOT);
            if (!Set.of("KEY", "GROUP", "STATE", "SCRIPT", "SOURCE", "PARTS").contains(name) || opts.putIfAbsent(name, pair[1].trim()) != null)
                throw new IllegalArgumentException("Unknown or duplicate Indian address option");
        }
        String key = opts.get("KEY");
        String source = opts.get("SOURCE");
        List<String> parts = opts.containsKey("PARTS") ? Arrays.stream(opts.get("PARTS").split(",", -1)).map(String::trim).toList() : List.of();
        if ((key == null ? 0 : 1) + (source == null ? 0 : 1) + (parts.isEmpty() ? 0 : 1) != 1)
            throw new IllegalArgumentException("Choose one address matching method: KEY, SOURCE address column, or ordered PARTS columns");
        List<String> columns = new ArrayList<>(parts);
        if (key != null) columns.add(key);
        if (source != null) columns.add(source);
        if (columns.stream().anyMatch(column -> !column.matches("[A-Za-z_][A-Za-z0-9_$#.]{0,127}")))
            throw new IllegalArgumentException("Address matching requires valid column names");
        if (new HashSet<>(parts).size() != parts.size()) throw new IllegalArgumentException("Address parts must not repeat a column");
        String script = opts.getOrDefault("SCRIPT", "LATIN").toUpperCase(Locale.ROOT);
        if (!Set.of("LATIN", "HI", "LATIN_PAIRED").contains(script)) throw new IllegalArgumentException("Address SCRIPT must be LATIN, HI or LATIN_PAIRED");
        return new Options(key, opts.getOrDefault("GROUP", "default"), opts.get("STATE"), script, source, parts);
    }
    private static final class Catalogue {
        static final List<String[]> ALL = SeedLists.get("india-postal.tsv").stream().map(s -> s.split("\t", -1)).toList();
        static final Map<String,List<String[]>> STATES = index();
        static final List<String[]> PAIRED = SeedLists.get("india-postal-hi.tsv").stream().map(s -> {
            String[] row = s.split("\t", -1);
            if (row.length != 5 || !row[2].matches("[1-9][0-9]{5}") || row[3].isBlank() || row[4].isBlank())
                throw new IllegalStateException("Invalid paired Hindi postal catalogue");
            return row;
        }).toList();
        private static Map<String,List<String[]>> index() {
            Map<String,List<String[]>> result = new HashMap<>();
            for (String[] row : ALL) {
                if (row.length != 3 || !row[2].matches("[1-9][0-9]{5}")) throw new IllegalStateException("Invalid Indian postal catalogue");
                result.computeIfAbsent(row[1].toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(row);
            }
            return result;
        }
    }
    static String mask(String secret, String salt, String part, String raw, MaskContext ctx) {
        Options opts = options(raw);
        String key;
        if (opts.key() != null) key = ctx == null ? null : ctx.original(opts.key());
        else {
            List<String> columns = opts.source() == null ? opts.parts() : List.of(opts.source());
            List<String> values = new ArrayList<>();
            for (String column : columns) {
                if (ctx == null || !ctx.row.containsKey(column.toLowerCase(Locale.ROOT)))
                    throw new IllegalArgumentException("Address source column is missing: " + column);
                String original = ctx.original(column);
                if (original != null && !original.isBlank()) values.add(original);
            }
            key = java.text.Normalizer.normalize(String.join(" ", values), java.text.Normalizer.Form.NFKC)
                    .toLowerCase(Locale.ROOT).replaceAll("[,\\s]+", " ").trim();
        }
        if (key == null || key.isBlank()) throw new IllegalArgumentException("The selected address matching value is missing or blank");
        List<String[]> places = opts.state() == null ? Catalogue.ALL : Catalogue.STATES.get(opts.state().toLowerCase(Locale.ROOT));
        boolean hindi = opts.script().equals("HI");
        if (!opts.script().equals("LATIN")) places = Catalogue.PAIRED.stream()
                .filter(row -> opts.state() == null || row[1].equalsIgnoreCase(opts.state())).toList();
        if (places == null || places.isEmpty()) throw new IllegalArgumentException("State is not present in the Indian postal catalogue; use its full name");
        String domain = (salt == null || salt.isBlank() ? "addr.in" : salt) + "|group:" + opts.group();
        String source = key.trim(); // Exact, case-sensitive address identity: no fuzzy matching.
        String[] place = places.get(Determinism.pick(secret, domain + "|place", source, places.size()));
        Random rng = Determinism.rng(secret, domain + "|premises", source);
        String[] roads = {"Neem", "Ashoka", "Lotus", "Gulmohar", "Peepal", "Amaltas", "Palash", "Champa", "Kadamba", "Banyan", "Jasmine", "Tamarind"};
        String[] types = {"Road", "Lane", "Marg", "Cross", "Avenue", "Street"};
        if (hindi) {
            roads = new String[]{"नीम", "अशोक", "कमल", "गुलमोहर", "पीपल", "अमलतास", "पलाश", "चंपा", "कदंब", "बरगद", "चमेली", "इमली"};
            types = new String[]{"सड़क", "गली", "मार्ग", "चौराहा", "पथ", "सड़क"};
        }
        String line1 = (1 + rng.nextInt(9999)) + ", " + roads[rng.nextInt(roads.length)] + " " + types[rng.nextInt(types.length)] + " " + (1 + rng.nextInt(99));
        String line2 = (hindi ? "फ्लैट " : "Flat ") + (1 + rng.nextInt(999)) + (hindi ? ", ब्लॉक " : ", Block ") + (char)('A' + rng.nextInt(26)) + ", " + roads[rng.nextInt(roads.length)] + (hindi ? " निवास" : " Residency");
        String city = hindi ? place[3] : place[0], state = hindi ? place[4] : place[1], country = hindi ? "भारत" : "India";
        return switch (part == null ? "FULL" : part.trim().toUpperCase(Locale.ROOT)) {
            case "", "FULL" -> line1 + ", " + line2 + ", " + city + ", " + state + " " + place[2] + ", " + country;
            case "LINE1" -> line1;
            case "LINE2" -> line2;
            case "CITY" -> city;
            case "STATE" -> state;
            case "PIN", "ZIP" -> place[2];
            case "COUNTRY" -> country;
            default -> throw new IllegalArgumentException("Unsupported Indian address part");
        };
    }
}

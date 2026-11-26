package io.forgetdm.core.synth;

import java.util.Random;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;

/** Synthetic shapes only: no government issuance, payment routing or bank-master verification. */
public final class IndianIdentifiers {
    private IndianIdentifiers() { }
    private static final String ALNUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /** Explicit sibling columns; country/state names require a reviewed code mapping upstream. */
    public static Map<String,String> links(String raw) {
        Map<String,String> result = new LinkedHashMap<>();
        if (raw == null || !raw.contains("=")) return result;
        for (String token : raw.split(";", -1)) {
            String[] pair = token.trim().split("=", 2);
            if (pair.length != 2 || !pair[1].trim().matches("[A-Za-z_][A-Za-z0-9_$#.]{0,127}"))
                throw new IllegalArgumentException("Identifier links require SURNAME=column and/or GST_STATE=column");
            String name = pair[0].trim().toUpperCase(Locale.ROOT);
            if (!Set.of("SURNAME","GST_STATE").contains(name) || result.putIfAbsent(name,pair[1].trim()) != null)
                throw new IllegalArgumentException("Unknown or duplicate identifier link");
        }
        return result;
    }

    public static String generate(Random random, String type) {
        return switch (type) {
            case "IN_GSTIN" -> gstin("27", GeneratorPacks.nationalId(random, "IN_PAN", false), "1");
            case "IN_UPI" -> "test" + digits(random, 12) + "@scenara.test";
            case "IN_MICR" -> digits(random, 9);
            case "IN_VID" -> (1 + random.nextInt(9)) + digits(random, 15);
            case "IN_PASSPORT" -> "ABCDEFGHIJKLMNOPQRSTUVWXYZ".charAt(random.nextInt(26)) + digits(random, 7);
            case "IN_VOTER_ID" -> letters(random, 3) + digits(random, 7);
            case "IN_DRIVING_LICENCE" -> "DL" + "01" + "2020" + digits(random, 7);
            default -> throw new IllegalArgumentException("Unsupported Indian identifier type: " + type);
        };
    }

    public static String gstin(String state, String pan, String entity) {
        if (!state.matches("[0-9]{2}") || !pan.matches("[A-Z]{3}[PCHABGJLFT][A-Z][0-9]{4}[A-Z]")
                || !entity.matches("[1-9A-Z]")) throw new IllegalArgumentException("Invalid GSTIN components");
        String body = state + pan + entity + "Z";
        int sum = 0, factor = 2;
        for (int i = body.length() - 1; i >= 0; i--) {
            int product = ALNUM.indexOf(body.charAt(i)) * factor;
            sum += product / 36 + product % 36;
            factor = factor == 2 ? 1 : 2;
        }
        return body + ALNUM.charAt((36 - sum % 36) % 36);
    }

    private static String digits(Random r, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) out.append(r.nextInt(10));
        return out.toString();
    }
    private static String letters(Random r, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) out.append((char) ('A' + r.nextInt(26)));
        return out.toString();
    }
}

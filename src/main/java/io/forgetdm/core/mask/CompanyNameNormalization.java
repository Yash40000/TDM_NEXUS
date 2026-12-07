package io.forgetdm.core.mask;

import io.forgetdm.common.ApiException;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Opt-in versioned spelling equivalence, not corporate identity resolution. */
public final class CompanyNameNormalization {
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");
    private record Suffix(Pattern pattern, String replacement) {}
    private static Suffix suffix(String expression, String replacement) {
        return new Suffix(Pattern.compile("^(.+?)(?:, *| +)" + expression + "$"), replacement);
    }
    private static final Suffix[] SUFFIXES = {
            suffix("(?:pvt\\.?|private) +(?:ltd\\.?|limited)", "private limited"),
            suffix("(?:co\\.?|company) +(?:ltd\\.?|limited)", "company limited"),
            suffix("(?:ltd\\.?|limited)", "limited"),
            suffix("(?:inc\\.?|incorporated)", "incorporated"),
            suffix("(?:corp\\.?|corporation)", "corporation"),
            suffix("(?:llc\\.?|l\\.l\\.c\\.?)", "llc"),
            suffix("(?:llp\\.?|l\\.l\\.p\\.?)", "llp")
    };
    private CompanyNameNormalization() {}
    public record Options(String catalogue, boolean normalize) {}
    public static Options options(String value) {
        if (value == null || value.isBlank()) return new Options(null, false);
        String[] parts = value.split(";", -1);
        boolean enabled = false;
        for (int i = 1; i < parts.length; i++) {
            if (!"NORMALIZE=LEGAL_V1".equalsIgnoreCase(parts[i].trim()) || enabled)
                throw ApiException.bad("Company normalization must be NORMALIZE=LEGAL_V1, specified once");
            enabled = true;
        }
        String catalogue = parts[0].trim();
        if ("LEGACY".equalsIgnoreCase(catalogue) || catalogue.isEmpty()) catalogue = null;
        return new Options(catalogue, enabled);
    }
    public static String canonical(String value) {
        if (value == null) return null;
        String result = SPACES.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT))
                .replaceAll(" ").trim();
        // Match terminal legal forms only. Retain the legal form and base-name punctuation:
        // Acme Ltd != Acme LLP; A&B Ltd != A B Ltd; Ltd Foods is not rewritten.
        for (Suffix suffix : SUFFIXES) {
            var matcher = suffix.pattern().matcher(result);
            if (matcher.matches()) return matcher.group(1).trim() + " " + suffix.replacement();
        }
        return result;
    }
}

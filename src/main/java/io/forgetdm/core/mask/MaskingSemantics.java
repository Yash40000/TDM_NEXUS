package io.forgetdm.core.mask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Canonical logical salts and evaluation order shared by every masking adapter. */
public final class MaskingSemantics {
    private static final Map<String, String> DEFAULT_SALTS = Map.ofEntries(
            Map.entry("FIRST_NAME", "name.first"),
            Map.entry("MIDDLE_NAME", "name.middle"),
            Map.entry("LAST_NAME", "name.last"),
            Map.entry("FULL_NAME", "name.full"),
            Map.entry("EMAIL", "email"),
            Map.entry("SSN", "ssn"),
            Map.entry("CREDIT_CARD", "ccn"),
            Map.entry("PHONE", "phone"),
            Map.entry("CITY_STATE_ZIP", "geo"),
            Map.entry("ADDRESS_STREET", "addr"),
            Map.entry("ADDRESS_US", "addr.us"),
            Map.entry("ADDRESS_IN", "addr.in"),
            Map.entry("COMPANY", "company"),
            Map.entry("DOB_AGE_BAND", "dob"),
            Map.entry("BANK_ACCOUNT", "bank.account"),
            Map.entry("IBAN", "iban"),
            Map.entry("SWIFT_BIC", "swift.bic"),
            Map.entry("ABA_ROUTING", "routing.aba"),
            Map.entry("NATIONAL_ID", "national.id"),
            Map.entry("IP_ADDRESS", "network.ip"),
            Map.entry("MAC_ADDRESS", "network.mac"),
            Map.entry("DIRECT_LOOKUP", "lookup.direct"),
            Map.entry("HASH_LOOKUP", "lookup.hash")
    );

    private MaskingSemantics() { }

    public static String defaultSalt(String function) {
        if (function == null) return null;
        return DEFAULT_SALTS.get(function.trim().toUpperCase(Locale.ROOT));
    }

    public static String canonicalSalt(String function, String explicitSalt) {
        if (explicitSalt != null && !explicitSalt.isBlank()) return explicitSalt.trim();
        return defaultSalt(function);
    }

    /** Stable aliases consumed by context-dependent FULL_NAME and EMAIL transforms. */
    public static String contextAlias(String function) {
        if (function == null) return null;
        return switch (function.trim().toUpperCase(Locale.ROOT)) {
            case "FIRST_NAME" -> "first_name";
            case "MIDDLE_NAME" -> "middle_name";
            case "LAST_NAME" -> "last_name";
            default -> null;
        };
    }

    public static int evaluationPriority(String function) {
        if (function == null) return 1;
        return switch (function.trim().toUpperCase(Locale.ROOT)) {
            case "FIRST_NAME", "MIDDLE_NAME", "LAST_NAME" -> 0;
            case "FULL_NAME", "EMAIL", "SCRIPT" -> 2;
            case "DERIVED" -> 3;   // reads other masked fields of the row, so it runs last
            default -> 1;
        };
    }

    /**
     * Order in which one row's columns are masked: by {@link #evaluationPriority} (stable, so ties keep
     * column order), then DERIVED columns that read another DERIVED column after it. Cycles keep column
     * order and fail at run time with the missing-field message. Writers keep their own column order.
     *
     * @param function masking function of an item, or null when it is copied unchanged
     * @param target   output column the item writes (what templates refer to)
     * @param template DERIVED template of an item (param1); ignored for other functions
     */
    public static <T> List<T> evaluationOrder(List<T> items, Function<T, String> function,
                                              Function<T, String> target, Function<T, String> template) {
        List<T> order = new ArrayList<>(items);
        order.sort(Comparator.comparingInt(item -> evaluationPriority(function.apply(item))));
        List<T> derived = new ArrayList<>();
        for (T item : order) if (isDerived(function.apply(item))) derived.add(item);
        if (derived.size() < 2) return order;
        Map<T, Set<String>> refs = new HashMap<>();
        Set<String> derivedTargets = new HashSet<>();
        for (T item : derived) {
            derivedTargets.add(lower(target.apply(item)));
            Set<String> fields = new HashSet<>();
            try {
                for (String f : io.forgetdm.core.expr.FieldTemplate.compile(template.apply(item)).fields()) fields.add(lower(f));
            } catch (RuntimeException invalid) { /* validation reports it; keep column order */ }
            refs.put(item, fields);
        }
        List<T> placed = new ArrayList<>();
        Set<String> done = new HashSet<>();
        List<T> pending = new ArrayList<>(derived);
        while (!pending.isEmpty()) {
            T next = null;
            for (T item : pending) {
                String self = lower(target.apply(item));
                boolean ready = true;
                for (String f : refs.get(item)) {
                    if (derivedTargets.contains(f) && !done.contains(f) && !f.equals(self)) { ready = false; break; }
                }
                if (ready) { next = item; break; }
            }
            if (next == null) next = pending.get(0);
            pending.remove(next);
            placed.add(next);
            done.add(lower(target.apply(next)));
        }
        List<T> out = new ArrayList<>(order.size());
        for (T item : order) if (!isDerived(function.apply(item))) out.add(item);
        out.addAll(placed);
        return out;
    }

    public static boolean isDerived(String function) {
        return function != null && function.trim().equalsIgnoreCase("DERIVED");
    }

    /** Explicit identifier links may depend on derived state codes; sort the complete dependency graph. */
    public static <T> List<T> evaluationOrder(List<T> items, Function<T,String> function,
                                             Function<T,String> target, Function<T,String> template,
                                             Function<T,String> options) {
        List<T> pending = new ArrayList<>(evaluationOrder(items, function, target, template));
        boolean linkedIdentifiers = pending.stream().anyMatch(item -> "NATIONAL_ID".equalsIgnoreCase(function.apply(item))
                && !io.forgetdm.core.synth.IndianIdentifiers.links(options.apply(item)).isEmpty());
        if (!linkedIdentifiers) return pending; // Preserve the existing DERIVED-only execution contract.
        Set<String> targets = new HashSet<>();
        for (T item : pending) targets.add(lower(target.apply(item)));
        Map<T,Set<String>> dependencies = new HashMap<>();
        for (T item : pending) {
            Set<String> refs = new HashSet<>();
            if ("NATIONAL_ID".equalsIgnoreCase(function.apply(item)))
                io.forgetdm.core.synth.IndianIdentifiers.links(options.apply(item)).values().forEach(v -> refs.add(lower(v)));
            if (isDerived(function.apply(item)))
                io.forgetdm.core.expr.FieldTemplate.compile(template.apply(item)).fields().forEach(v -> refs.add(lower(v)));
            refs.retainAll(targets);
            dependencies.put(item, refs);
        }
        List<T> result = new ArrayList<>(); Set<String> done = new HashSet<>();
        while (!pending.isEmpty()) {
            T ready = null;
            for (T item : pending) if (done.containsAll(dependencies.get(item))) { ready = item; break; }
            if (ready == null) throw new IllegalArgumentException("Cyclic masking column dependencies");
            pending.remove(ready); result.add(ready); done.add(lower(target.apply(ready)));
        }
        return result;
    }

    private static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}

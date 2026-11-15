package io.forgetdm.core.synth;

import java.util.Locale;
import java.util.Set;

/** A governed, read-only source column for a generated value. Never contains source data or credentials. */
public record ReferenceTableSpec(long dataSourceId, String schema, String table, String column,
                                 String matchColumn, String inputField, String selection) {
    private static final Set<String> SELECTIONS = Set.of("CYCLE", "FIRST", "MATCH_BEFORE", "MATCH_EACH");

    public static ReferenceTableSpec parse(String binding, String selection) {
        if (binding == null || binding.length() > 520) throw new IllegalArgumentException("Choose a reference data source, schema, table and column");
        String[] parts = binding.split("\\|", -1);
        if (parts.length != 4 && parts.length != 6)
            throw new IllegalArgumentException("Reference binding must contain source, schema, table, value column, and optional match column and generated field");
        long dataSourceId;
        try { dataSourceId = Long.parseLong(parts[0]); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Reference data source ID must be a positive number", e); }
        if (dataSourceId <= 0) throw new IllegalArgumentException("Reference data source ID must be a positive number");
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].length() > 128 || !parts[i].matches("[A-Za-z_][A-Za-z0-9_$]*")) {
                throw new IllegalArgumentException("Reference schema, table and column must be simple database identifiers");
            }
        }
        String mode = selection == null || selection.isBlank() ? "CYCLE" : selection.trim().toUpperCase(Locale.ROOT);
        if (!SELECTIONS.contains(mode)) throw new IllegalArgumentException("Reference selection must be CYCLE, FIRST, MATCH_BEFORE or MATCH_EACH");
        boolean matched = mode.startsWith("MATCH_");
        if (matched != (parts.length == 6))
            throw new IllegalArgumentException("Matched reference selection requires both a source match column and a generated match field");
        return new ReferenceTableSpec(dataSourceId, parts[1], parts[2], parts[3],
                matched ? parts[4] : null, matched ? parts[5] : null, mode);
    }

    public boolean matched() { return selection.startsWith("MATCH_"); }
    public String binding() { return dataSourceId + "|" + schema + "|" + table + "|" + column
            + (matched() ? "|" + matchColumn + "|" + inputField : ""); }
}

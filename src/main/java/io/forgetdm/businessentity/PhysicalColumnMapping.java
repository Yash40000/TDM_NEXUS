package io.forgetdm.businessentity;

/**
 * Frozen physical projection from one selected source column to one target column.
 *
 * <p>The table names are intentionally repeated on every row. This keeps the JSON contract
 * unambiguous when an entity contains the same column name in several tables and makes the
 * approved execution plan self-contained.</p>
 */
public record PhysicalColumnMapping(String sourceTable,
                                    String targetTable,
                                    String sourceColumn,
                                    String targetColumn,
                                    String mappingAction) {
    /** Backward-compatible constructor for the original mapped-column contract. */
    public PhysicalColumnMapping(String sourceTable,
                                 String targetTable,
                                 String sourceColumn,
                                 String targetColumn) {
        this(sourceTable, targetTable, sourceColumn, targetColumn, "MAP");
    }

    public String effectiveAction() {
        return mappingAction == null || mappingAction.isBlank()
                ? "MAP" : mappingAction.trim().toUpperCase(java.util.Locale.ROOT);
    }

    public boolean omitted() {
        return "OMIT_DEFAULT".equals(effectiveAction());
    }
}

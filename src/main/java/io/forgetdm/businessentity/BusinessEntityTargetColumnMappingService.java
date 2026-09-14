package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Resolves and validates the physical column projection frozen into an Entity Architecture
 * execution plan. Metadata is read through {@link DataSourceService}, which also applies the
 * caller's datasource visibility checks and identifier safety rules.
 */
@Service
public class BusinessEntityTargetColumnMappingService {
    private static final TypeReference<List<PhysicalColumnMapping>> MAPPING_LIST = new TypeReference<>() {};

    private final DataSourceService dataSources;
    private final ObjectMapper json;

    public BusinessEntityTargetColumnMappingService(DataSourceService dataSources, ObjectMapper json) {
        this.dataSources = dataSources;
        this.json = json;
    }

    /**
     * Parse the request's row-array contract. The returned list is immutable but is not yet
     * metadata-validated; use {@link #validateAndCanonicalize} before freezing a plan.
     */
    public List<PhysicalColumnMapping> normalize(Object rawMappings) {
        if (rawMappings == null) return List.of();
        try {
            List<PhysicalColumnMapping> rows = json.convertValue(rawMappings, MAPPING_LIST);
            return rows == null ? List.of() : rows.stream().filter(Objects::nonNull).toList();
        } catch (IllegalArgumentException failure) {
            throw ApiException.bad("targetColumnMappings must be an array of "
                    + "{sourceTable,targetTable,sourceColumn,targetColumn,mappingAction} values.");
        }
    }

    /**
     * Suggest exact-name/case-insensitive-name matches. Unmatched source columns are deliberately
     * omitted so the caller can present them as requiring user selection rather than guessing.
     */
    public List<PhysicalColumnMapping> suggestSameNameMappings(Long sourceDataSourceId,
                                                               String sourceSchema,
                                                               Long targetDataSourceId,
                                                               String targetSchema,
                                                               Map<String, String> targetTableMappings,
                                                               Collection<String> selectedSourceTables) {
        Context context = inspect(sourceDataSourceId, sourceSchema, targetDataSourceId, targetSchema,
                targetTableMappings, selectedSourceTables);
        List<PhysicalColumnMapping> suggestions = new ArrayList<>();
        for (TableContext table : context.tables()) {
            for (String sourceColumn : table.sourceColumns()) {
                String targetColumn = uniqueFoldedMatch(sourceColumn, table.targetColumns());
                if (targetColumn != null) {
                    suggestions.add(new PhysicalColumnMapping(
                            table.sourceTable(), table.targetTable(), sourceColumn, targetColumn));
                }
            }
        }
        return List.copyOf(suggestions);
    }

    /**
     * Validate a complete user-approved projection and return exact physical identifier spelling.
     * Every selected source column must have exactly one explicit decision: MAP to a target column,
     * or OMIT_DEFAULT when that source column has no target counterpart. A target column may receive
     * at most one mapped source column within a table, preventing ambiguous writes at provisioning time.
     */
    public List<PhysicalColumnMapping> validateAndCanonicalize(Long sourceDataSourceId,
                                                               String sourceSchema,
                                                               Long targetDataSourceId,
                                                               String targetSchema,
                                                               Map<String, String> targetTableMappings,
                                                               Collection<String> selectedSourceTables,
                                                               Object rawMappings) {
        Context context = inspect(sourceDataSourceId, sourceSchema, targetDataSourceId, targetSchema,
                targetTableMappings, selectedSourceTables);
        List<PhysicalColumnMapping> supplied = normalize(rawMappings);
        if (supplied.isEmpty()) {
            throw ApiException.bad("Column mappings are required before this execution plan can be created. "
                    + "Open each physical table mapping and review its source-to-target columns.");
        }

        Map<String, TableContext> bySourceTable = new LinkedHashMap<>();
        for (TableContext table : context.tables()) bySourceTable.put(fold(table.sourceTable()), table);

        List<PhysicalColumnMapping> canonical = new ArrayList<>();
        Set<String> mappedSources = new LinkedHashSet<>();
        Set<String> mappedTargets = new LinkedHashSet<>();
        for (PhysicalColumnMapping row : supplied) {
            String requestedSourceTable = required(row.sourceTable(), "sourceTable");
            TableContext table = bySourceTable.get(fold(requestedSourceTable));
            if (table == null) {
                throw ApiException.bad("Column mapping references source table '" + requestedSourceTable
                        + "', which is not selected in this application route.");
            }
            String requestedTargetTable = required(row.targetTable(), "targetTable");
            if (!requestedTargetTable.equalsIgnoreCase(table.targetTable())) {
                throw ApiException.bad("Column mapping for source table '" + table.sourceTable()
                        + "' targets table '" + requestedTargetTable + "', but its physical table mapping targets '"
                        + table.targetTable() + "'.");
            }

            String sourceColumn = resolveColumn("source", table.sourceTable(),
                    required(row.sourceColumn(), "sourceColumn"), table.sourceColumns());
            String sourceKey = fold(table.sourceTable()) + "\u0000" + fold(sourceColumn);
            if (!mappedSources.add(sourceKey)) {
                throw ApiException.bad("Source column '" + table.sourceTable() + "." + sourceColumn
                        + "' has more than one mapping decision.");
            }

            String action = mappingAction(row);
            if ("OMIT_DEFAULT".equals(action)) {
                if (row.targetColumn() != null && !row.targetColumn().isBlank()) {
                    throw ApiException.bad("Omitted source column '" + table.sourceTable() + "." + sourceColumn
                            + "' must not name a target column.");
                }
                canonical.add(new PhysicalColumnMapping(
                        table.sourceTable(), table.targetTable(), sourceColumn, null, action));
                continue;
            }

            String targetColumn = resolveColumn("target", table.targetTable(),
                    required(row.targetColumn(), "targetColumn"), table.targetColumns());
            String targetKey = fold(table.targetTable()) + "\u0000" + fold(targetColumn);
            if (!mappedTargets.add(targetKey)) {
                throw ApiException.bad("Target column '" + table.targetTable() + "." + targetColumn
                        + "' receives more than one source column.");
            }
            canonical.add(new PhysicalColumnMapping(
                    table.sourceTable(), table.targetTable(), sourceColumn, targetColumn, action));
        }

        List<String> missing = new ArrayList<>();
        for (TableContext table : context.tables()) {
            for (String sourceColumn : table.sourceColumns()) {
                if (!mappedSources.contains(fold(table.sourceTable()) + "\u0000" + fold(sourceColumn))) {
                    missing.add(table.sourceTable() + "." + sourceColumn);
                }
            }
        }
        if (!missing.isEmpty()) {
            throw ApiException.bad("Column mapping decisions are incomplete. Map or intentionally omit: "
                    + summarize(missing) + ".");
        }
        List<String> requiredTargetGaps = new ArrayList<>();
        for (TableContext table : context.tables()) {
            for (ColumnMetadata targetColumn : table.targetColumnMetadata()) {
                String targetKey = fold(table.targetTable()) + "\u0000" + fold(targetColumn.name());
                if (!mappedTargets.contains(targetKey) && !targetColumn.acceptsDatabaseDefault()) {
                    requiredTargetGaps.add(table.targetTable() + "." + targetColumn.name());
                }
            }
        }
        if (!requiredTargetGaps.isEmpty()) {
            throw ApiException.bad("Required target columns have no source mapping or database default: "
                    + summarize(requiredTargetGaps) + ". Map them before building the execution plan.");
        }
        return List.copyOf(canonical);
    }

    private Context inspect(Long sourceDataSourceId,
                            String sourceSchema,
                            Long targetDataSourceId,
                            String targetSchema,
                            Map<String, String> targetTableMappings,
                            Collection<String> selectedSourceTables) {
        if (sourceDataSourceId == null) throw ApiException.bad("Source data source is required for column mapping.");
        if (targetDataSourceId == null) throw ApiException.bad("Target data source is required for column mapping.");
        if (Objects.equals(sourceDataSourceId, targetDataSourceId)
                && sameIdentifier(sourceSchema, targetSchema)) {
            dataSources.getInPlaceCapable(sourceDataSourceId, targetDataSourceId);
        } else {
            dataSources.getSourceCapable(sourceDataSourceId);
            dataSources.getTargetCapable(targetDataSourceId);
        }

        List<String> sourceTables = distinctRequiredTables(selectedSourceTables);
        if (sourceTables.isEmpty()) throw ApiException.bad("At least one source table is required for column mapping.");
        Map<String, String> physicalTables = targetTableMappings == null ? Map.of() : targetTableMappings;
        List<TableContext> tables = new ArrayList<>();
        for (String sourceTable : sourceTables) {
            String targetTable = physicalTable(sourceTable, physicalTables);
            List<Map<String, Object>> sourceMetadata = dataSources.columns(
                    sourceDataSourceId, sourceSchema, sourceTable);
            List<Map<String, Object>> targetMetadata = dataSources.columns(
                    targetDataSourceId, targetSchema, targetTable);
            List<String> sourceColumns = columnNames(sourceMetadata);
            List<String> targetColumns = columnNames(targetMetadata);
            if (sourceColumns.isEmpty()) {
                throw ApiException.bad("Source table '" + sourceTable + "' has no visible columns.");
            }
            if (targetColumns.isEmpty()) {
                throw ApiException.bad("Target table '" + targetTable + "' has no visible columns.");
            }
            tables.add(new TableContext(sourceTable, targetTable, sourceColumns, targetColumns,
                    columnMetadata(targetMetadata)));
        }
        return new Context(List.copyOf(tables));
    }

    private static boolean sameIdentifier(String left, String right) {
        String l = left == null ? null : left.trim();
        String r = right == null ? null : right.trim();
        return l == null || l.isEmpty()
                ? r == null || r.isEmpty()
                : r != null && l.equalsIgnoreCase(r);
    }

    private static String physicalTable(String sourceTable, Map<String, String> mappings) {
        List<Map.Entry<String, String>> matches = mappings.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().equalsIgnoreCase(sourceTable))
                .toList();
        if (matches.size() > 1) {
            throw ApiException.bad("Physical table mapping for source table '" + sourceTable + "' is ambiguous.");
        }
        if (matches.isEmpty()) return sourceTable;
        return required(matches.get(0).getValue(), "targetTable");
    }

    private static List<String> distinctRequiredTables(Collection<String> tables) {
        if (tables == null) return List.of();
        Map<String, String> distinct = new LinkedHashMap<>();
        for (String value : tables) {
            String table = required(value, "sourceTable");
            String previous = distinct.putIfAbsent(fold(table), table);
            if (previous != null && !previous.equals(table)) {
                throw ApiException.bad("Selected source table name is ambiguous: '" + previous + "' / '" + table + "'.");
            }
        }
        return List.copyOf(distinct.values());
    }

    private static List<String> columnNames(List<Map<String, Object>> metadata) {
        List<String> names = new ArrayList<>();
        if (metadata != null) {
            for (Map<String, Object> row : metadata) {
                Object raw = row == null ? null : row.get("column");
                if (raw != null && !String.valueOf(raw).isBlank()) names.add(String.valueOf(raw));
            }
        }
        return List.copyOf(names);
    }

    private static List<ColumnMetadata> columnMetadata(List<Map<String, Object>> metadata) {
        if (metadata == null) return List.of();
        List<ColumnMetadata> columns = new ArrayList<>();
        for (Map<String, Object> row : metadata) {
            if (row == null || row.get("column") == null || String.valueOf(row.get("column")).isBlank()) continue;
            columns.add(new ColumnMetadata(
                    String.valueOf(row.get("column")),
                    Boolean.TRUE.equals(row.get("nullable")),
                    row.get("defaultValue") == null ? null : String.valueOf(row.get("defaultValue")),
                    Boolean.TRUE.equals(row.get("autoIncrement")),
                    Boolean.TRUE.equals(row.get("generated"))));
        }
        return List.copyOf(columns);
    }

    private static String resolveColumn(String side, String table, String requested, List<String> available) {
        List<String> exact = available.stream().filter(requested::equals).toList();
        if (exact.size() == 1) return exact.get(0);
        List<String> folded = available.stream().filter(requested::equalsIgnoreCase).toList();
        if (folded.size() == 1) return folded.get(0);
        if (folded.size() > 1) {
            throw ApiException.bad("Ambiguous " + side + " column '" + table + "." + requested
                    + "'. Choose its exact physical spelling.");
        }
        throw ApiException.bad("No " + side + " column named '" + table + "." + requested + "' exists.");
    }

    private static String uniqueFoldedMatch(String requested, List<String> available) {
        List<String> matches = available.stream().filter(requested::equalsIgnoreCase).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static String summarize(List<String> values) {
        int limit = Math.min(values.size(), 12);
        String summary = String.join(", ", values.subList(0, limit));
        return values.size() > limit ? summary + " and " + (values.size() - limit) + " more" : summary;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) throw ApiException.bad(label + " is required in targetColumnMappings.");
        return value.trim();
    }

    private static String mappingAction(PhysicalColumnMapping row) {
        String action = row == null ? "MAP" : row.effectiveAction();
        if (!Set.of("MAP", "OMIT_DEFAULT").contains(action)) {
            throw ApiException.bad("mappingAction must be MAP or OMIT_DEFAULT.");
        }
        return action;
    }

    private static String fold(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private record TableContext(String sourceTable,
                                String targetTable,
                                List<String> sourceColumns,
                                List<String> targetColumns,
                                List<ColumnMetadata> targetColumnMetadata) {}

    private record ColumnMetadata(String name,
                                  boolean nullable,
                                  String defaultValue,
                                  boolean autoIncrement,
                                  boolean generated) {
        boolean acceptsDatabaseDefault() {
            return nullable || (defaultValue != null && !defaultValue.isBlank()) || autoIncrement || generated;
        }
    }

    private record Context(List<TableContext> tables) {}
}

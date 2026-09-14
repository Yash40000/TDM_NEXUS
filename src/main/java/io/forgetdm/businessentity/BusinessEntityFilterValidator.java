package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

@Component
public class BusinessEntityFilterValidator {
    private static final int MAX_WHERE_LENGTH = 4_000;
    private static final Set<String> OPERATORS = Set.of(
            "EQ", "NE", "GT", "GTE", "LT", "LTE", "LIKE", "NOT_LIKE",
            "IN", "NOT_IN", "BETWEEN", "IS_NULL", "IS_NOT_NULL");
    private static final Pattern BLOCKED_SQL = Pattern.compile(
            "(?i)(;|--|/\\*|\\*/|\\b(select|insert|update|delete|merge|drop|alter|create|truncate|grant|revoke|call|execute|exec|union|intersect|except)\\b)");

    private final ObjectMapper mapper;
    private final ConnectionFactory connections;

    public BusinessEntityFilterValidator(ObjectMapper mapper, ConnectionFactory connections) {
        this.mapper = mapper;
        this.connections = connections;
    }

    public record Criterion(String id, String column, String operator, String value, String secondValue) {}
    public record ValidationRequest(Long dataSourceId, String schemaName, String tableName,
                                    String subsetWhereClause, String selectionCriteriaJson) {}
    public record ValidationResult(boolean valid, String normalizedWhereClause, int criterionCount,
                                   String compiledFilterExpr, String message) {}
    public record TableMetadata(Set<String> columns, Map<String, Integer> jdbcTypes,
                                List<String> primaryKeyColumns) {
        public TableMetadata(Set<String> columns, Map<String, Integer> jdbcTypes) {
            this(columns, jdbcTypes, List.of());
        }

        public TableMetadata {
            columns = columns == null ? Set.of() : Set.copyOf(columns);
            jdbcTypes = jdbcTypes == null ? Map.of() : Map.copyOf(jdbcTypes);
            primaryKeyColumns = primaryKeyColumns == null ? List.of() : List.copyOf(primaryKeyColumns);
        }
    }

    public ValidationResult validate(DataSourceEntity source, String schema, String table,
                                     String whereClause, String criteriaJson) {
        String normalizedWhere = validatePredicateText(whereClause);
        List<Criterion> criteria = parseCriteria(criteriaJson);
        if ((normalizedWhere == null || normalizedWhere.isBlank()) && criteria.isEmpty()) {
            return new ValidationResult(true, null, 0, null, "No table filter configured");
        }
        try (Connection connection = connections.openPooled(source)) {
            String qualified = BusinessEntitySql.name(connection, schema, required(table, "Table name"));
            Map<String, Integer> columnTypes = columns(connection, qualified);
            CompiledCriteria compiled = compileCriteria(connection, criteria, columnTypes);
            List<String> predicates = new ArrayList<>();
            if (normalizedWhere != null) predicates.add("(" + normalizedWhere + ")");
            if (!compiled.sql().isBlank()) predicates.add("(" + compiled.sql() + ")");
            String sql = "SELECT 1 FROM " + qualified + " WHERE " + String.join(" AND ", predicates) + " AND 1=0";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                int index = 1;
                for (BoundValue bound : compiled.values()) {
                    bind(statement, index++, bound.value(), bound.jdbcType());
                }
                statement.executeQuery();
            }
            String compiledFilter = joinPredicates(normalizedWhere, compiled.renderedSql());
            return new ValidationResult(true, normalizedWhere, criteria.size(), compiledFilter,
                    "Filter is valid for " + source.getName() + "." + schema + "." + table);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.bad("Invalid selection filter for " + schema + "." + table + ": " + rootMessage(e));
        }
    }

    public void validateMember(DataSourceEntity source, BusinessEntityMemberEntity member) {
        ValidationResult result = validate(source, member.getSchemaName(), member.getTableName(),
                member.getSubsetWhereClause(), member.getSelectionCriteriaJson());
        member.setSubsetWhereClause(result.normalizedWhereClause());
        member.setCompiledFilterExpr(result.compiledFilterExpr());
    }

    /** Resolve a selected physical table and return its exact live column set. */
    public TableMetadata inspectTable(DataSourceEntity source, String schema, String table) {
        try (Connection connection = connections.openPooled(source)) {
            String qualified = BusinessEntitySql.name(connection, schema, required(table, "Table name"));
            Map<String, Integer> types = columns(connection, qualified);
            return new TableMetadata(Set.copyOf(types.keySet()), Map.copyOf(types),
                    primaryKeyColumns(connection, schema, table));
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.bad("Selected table does not exist or is not readable: "
                    + schema + "." + table + ": " + rootMessage(e));
        }
    }

    private static List<String> primaryKeyColumns(Connection connection, String schema, String table)
            throws SQLException {
        record Key(short sequence, String column) {}
        List<String> schemas = new ArrayList<>();
        if (schema != null && !schema.isBlank()) {
            schemas.add(schema);
            schemas.add(schema.toUpperCase(Locale.ROOT));
            schemas.add(schema.toLowerCase(Locale.ROOT));
        }
        schemas.add(null);
        List<String> tables = List.of(table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT));
        for (String schemaName : new LinkedHashSet<>(schemas)) {
            for (String tableName : new LinkedHashSet<>(tables)) {
                List<Key> keys = new ArrayList<>();
                try (ResultSet rs = connection.getMetaData().getPrimaryKeys(
                        connection.getCatalog(), schemaName, tableName)) {
                    while (rs.next()) {
                        String column = rs.getString("COLUMN_NAME");
                        if (column != null && !column.isBlank()) {
                            keys.add(new Key(rs.getShort("KEY_SEQ"), column));
                        }
                    }
                }
                if (!keys.isEmpty()) {
                    keys.sort(Comparator.comparingInt(Key::sequence));
                    return keys.stream().map(Key::column).distinct().toList();
                }
            }
        }
        return List.of();
    }

    static String validatePredicateText(String value) {
        if (value == null || value.isBlank()) return null;
        String predicate = value.trim();
        if (predicate.length() > MAX_WHERE_LENGTH) {
            throw ApiException.bad("Table predicate must be " + MAX_WHERE_LENGTH + " characters or fewer");
        }
        if (predicate.matches("(?i)^where\\b.*")) {
            throw ApiException.bad("Enter only the predicate, without the WHERE keyword");
        }
        if (BLOCKED_SQL.matcher(predicate).find()) {
            throw ApiException.bad("Table predicate contains a blocked SQL statement or separator");
        }
        return predicate;
    }

    private List<Criterion> parseCriteria(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<Criterion> rows = mapper.readValue(json, new TypeReference<>() {});
            return rows == null ? List.of() : rows.stream().filter(Objects::nonNull).toList();
        } catch (Exception e) {
            throw ApiException.bad("Column selection criteria are not valid");
        }
    }

    private static Map<String, Integer> columns(Connection connection, String qualified) throws SQLException {
        Map<String, Integer> types = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM " + qualified + " WHERE 1=0");
             ResultSet result = statement.executeQuery()) {
            ResultSetMetaData meta = result.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) types.put(meta.getColumnName(i), meta.getColumnType(i));
        }
        if (types.isEmpty()) throw ApiException.bad("Table has no columns: " + qualified);
        return types;
    }

    private static CompiledCriteria compileCriteria(Connection connection, List<Criterion> criteria,
                                                     Map<String, Integer> columnTypes) throws SQLException {
        List<String> sql = new ArrayList<>();
        List<String> rendered = new ArrayList<>();
        List<BoundValue> values = new ArrayList<>();
        for (Criterion criterion : criteria) {
            String column = required(criterion.column(), "Criterion column");
            Integer jdbcType = columnTypes.get(column);
            if (jdbcType == null) throw ApiException.bad("Unknown criterion column: " + column);
            String op = required(criterion.operator(), "Criterion operator").toUpperCase(Locale.ROOT);
            if (!OPERATORS.contains(op)) throw ApiException.bad("Unsupported criterion operator: " + op);
            if (("LIKE".equals(op) || "NOT_LIKE".equals(op)) && !isTextType(jdbcType)) {
                throw ApiException.bad(op + " is only valid for text columns: " + column);
            }
            String quoted = BusinessEntitySql.identifier(connection, column);
            switch (op) {
                case "IS_NULL" -> {
                    sql.add(quoted + " IS NULL");
                    rendered.add(quoted + " IS NULL");
                }
                case "IS_NOT_NULL" -> {
                    sql.add(quoted + " IS NOT NULL");
                    rendered.add(quoted + " IS NOT NULL");
                }
                case "BETWEEN" -> {
                    sql.add(quoted + " BETWEEN ? AND ?");
                    String lower = required(criterion.value(), column + " lower value");
                    String upper = required(criterion.secondValue(), column + " upper value");
                    values.add(new BoundValue(lower, jdbcType));
                    values.add(new BoundValue(upper, jdbcType));
                    rendered.add(quoted + " BETWEEN " + literal(lower, jdbcType) + " AND " + literal(upper, jdbcType));
                }
                case "IN", "NOT_IN" -> {
                    List<String> items = splitValues(criterion.value());
                    sql.add(quoted + (op.equals("NOT_IN") ? " NOT IN (" : " IN (")
                            + String.join(",", Collections.nCopies(items.size(), "?")) + ")");
                    items.forEach(item -> values.add(new BoundValue(item, jdbcType)));
                    rendered.add(quoted + (op.equals("NOT_IN") ? " NOT IN (" : " IN (")
                            + items.stream().map(item -> literal(item, jdbcType)).collect(java.util.stream.Collectors.joining(","))
                            + ")");
                }
                default -> {
                    String symbol = switch (op) {
                        case "EQ" -> "="; case "NE" -> "<>"; case "GT" -> ">"; case "GTE" -> ">=";
                        case "LT" -> "<"; case "LTE" -> "<="; case "LIKE" -> "LIKE";
                        case "NOT_LIKE" -> "NOT LIKE"; default -> throw ApiException.bad("Unsupported operator: " + op);
                    };
                    sql.add(quoted + " " + symbol + " ?");
                    String value = required(criterion.value(), column + " value");
                    values.add(new BoundValue(value, jdbcType));
                    rendered.add(quoted + " " + symbol + " " + literal(value, jdbcType));
                }
            }
        }
        return new CompiledCriteria(String.join(" AND ", sql), String.join(" AND ", rendered), values);
    }

    private static String joinPredicates(String where, String criteria) {
        if (where == null || where.isBlank()) return criteria == null || criteria.isBlank() ? null : criteria;
        if (criteria == null || criteria.isBlank()) return where;
        return "(" + where + ") AND (" + criteria + ")";
    }

    private static String literal(String value, int jdbcType) {
        try {
            return switch (jdbcType) {
                case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT ->
                        Long.toString(Long.parseLong(value));
                case Types.NUMERIC, Types.DECIMAL, Types.FLOAT, Types.REAL, Types.DOUBLE ->
                        new BigDecimal(value).toPlainString();
                case Types.BOOLEAN, Types.BIT -> Boolean.toString(parseBoolean(value));
                case Types.DATE -> "'" + LocalDate.parse(value) + "'";
                case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE ->
                        "'" + LocalDateTime.parse(value).toString().replace("'", "''") + "'";
                default -> "'" + value.replace("'", "''") + "'";
            };
        } catch (RuntimeException e) {
            throw ApiException.bad("Value '" + value + "' does not match the selected column type");
        }
    }

    private static boolean parseBoolean(String value) {
        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
            throw new IllegalArgumentException("Boolean value expected");
        }
        return Boolean.parseBoolean(value);
    }

    private static boolean isTextType(int jdbcType) {
        return switch (jdbcType) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
                    Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.CLOB, Types.NCLOB -> true;
            default -> false;
        };
    }

    private static List<String> splitValues(String value) {
        List<String> values = Arrays.stream(required(value, "IN values").split(","))
                .map(String::trim).filter(v -> !v.isEmpty()).toList();
        if (values.isEmpty()) throw ApiException.bad("IN requires at least one value");
        if (values.size() > 100) throw ApiException.bad("IN supports at most 100 values");
        return values;
    }

    private static void bind(PreparedStatement statement, int index, String value, int jdbcType) throws SQLException {
        try {
            switch (jdbcType) {
                case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> statement.setLong(index, Long.parseLong(value));
                case Types.NUMERIC, Types.DECIMAL, Types.FLOAT, Types.REAL, Types.DOUBLE -> statement.setBigDecimal(index, new BigDecimal(value));
                case Types.BOOLEAN, Types.BIT -> statement.setBoolean(index, parseBoolean(value));
                case Types.DATE -> statement.setDate(index, java.sql.Date.valueOf(LocalDate.parse(value)));
                case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> statement.setTimestamp(index, Timestamp.valueOf(LocalDateTime.parse(value)));
                default -> statement.setString(index, value);
            }
        } catch (RuntimeException e) {
            throw ApiException.bad("Value '" + value + "' does not match the selected column type");
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) throw ApiException.bad(label + " is required");
        return value.trim();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    private record BoundValue(String value, int jdbcType) {}
    private record CompiledCriteria(String sql, String renderedSql, List<BoundValue> values) {}
}

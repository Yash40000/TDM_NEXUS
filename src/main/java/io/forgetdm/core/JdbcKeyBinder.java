package io.forgetdm.core;

import java.math.BigDecimal;
import java.sql.*;
import java.util.UUID;

/** Bind keys by database metadata, never by whether their text happens to look numeric. */
public final class JdbcKeyBinder {
    public record KeyType(int jdbcType, String typeName) {}
    private JdbcKeyBinder() {}

    public static KeyType column(Connection connection, String schema, String table, String column) throws SQLException {
        String delimiter = connection.getMetaData().getIdentifierQuoteString();
        if (delimiter == null || delimiter.isBlank()) throw new SQLException("Database identifier quoting metadata is required");
        String name = schema == null || schema.isBlank() ? quote(table, delimiter) : quote(schema, delimiter) + "." + quote(table, delimiter);
        try (PreparedStatement statement = connection.prepareStatement("SELECT " + quote(column, delimiter) + " FROM " + name + " WHERE 1=0")) {
            statement.setQueryTimeout(30);
            try (ResultSet rows = statement.executeQuery()) {
                ResultSetMetaData metadata = rows.getMetaData();
                return new KeyType(metadata.getColumnType(1), metadata.getColumnTypeName(1));
            }
        }
    }

    public static void bind(PreparedStatement statement, int index, String value, KeyType type) throws SQLException {
        if (type == null) throw new SQLException("Key column metadata is required");
        if (value == null) { statement.setNull(index, type.jdbcType()); return; }
        try {
            switch (type.jdbcType()) {
                case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR -> statement.setString(index, value);
                case Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR -> statement.setNString(index, value);
                case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> {
                    BigDecimal number = new BigDecimal(value.trim());
                    number.toBigIntegerExact();
                    statement.setObject(index, number, type.jdbcType());
                }
                case Types.NUMERIC, Types.DECIMAL -> statement.setBigDecimal(index, new BigDecimal(value.trim()));
                case Types.DATE -> statement.setDate(index, Date.valueOf(value));
                case Types.TIMESTAMP -> statement.setTimestamp(index, Timestamp.valueOf(value));
                case Types.OTHER -> {
                    if (!"uuid".equalsIgnoreCase(type.typeName())) throw new SQLException("Unsupported key type: " + type.typeName());
                    statement.setObject(index, UUID.fromString(value));
                }
                default -> throw new SQLException("Unsupported key type: " + type.typeName());
            }
        } catch (IllegalArgumentException | ArithmeticException e) {
            // Do not include the source identifier in errors or logs.
            throw new SQLException("Key value is incompatible with column type " + type.typeName());
        }
    }

    private static String quote(String identifier, String delimiter) throws SQLException {
        if (identifier == null || identifier.isBlank() || identifier.indexOf('\0') >= 0) throw new SQLException("Invalid key identifier");
        String end = "[".equals(delimiter) ? "]" : delimiter;
        return delimiter + identifier.replace(end, end + end) + end;
    }
}

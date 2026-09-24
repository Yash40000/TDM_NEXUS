package io.forgetdm.core.temenos;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Read-only physical profile. Does not guess Temenos dictionaries or certify an installation. */
public final class OracleTafjMetadataAdapter {
    public record Column(String name, String type, String typeOwner, int length, Integer precision,
                         Integer scale, boolean nullable, boolean virtual, boolean hidden) {}
    public record Profile(String release, String databaseVersion, String owner, String table,
                          String keyColumn, String payloadColumn, String storage, List<Column> columns,
                          List<String> primaryKey, String fingerprint, boolean physicalReady,
                          boolean applicationCertified, List<String> blockers) {}
    private OracleTafjMetadataAdapter() {}

    public static Profile inspect(Connection connection, String release, String owner, String table,
                                  String key, String payload) throws Exception {
        if (!Set.of("20", "21", "22", "23", "24").contains(release)) throw new IllegalArgumentException("Choose a release from 20 through 24");
        for (String identifier : List.of(owner, table, key, payload))
            if (!identifier.matches("[A-Za-z][A-Za-z0-9_$#]{0,127}")) throw new IllegalArgumentException("Use exact Oracle identifiers, without SQL or quoting");
        if (!connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("oracle"))
            throw new IllegalArgumentException("This adapter requires an Oracle connection");
        String sql = "SELECT COLUMN_NAME, DATA_TYPE, DATA_TYPE_OWNER, DATA_LENGTH, DATA_PRECISION, DATA_SCALE, NULLABLE, VIRTUAL_COLUMN, HIDDEN_COLUMN"
                + " FROM ALL_TAB_COLS WHERE OWNER=? AND TABLE_NAME=? ORDER BY COLUMN_ID, COLUMN_NAME";
        List<Column> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, owner); statement.setString(2, table); statement.setQueryTimeout(20); statement.setMaxRows(1025);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    columns.add(new Column(rows.getString(1), rows.getString(2), rows.getString(3), rows.getInt(4),
                            integer(rows, 5), integer(rows, 6), "Y".equals(rows.getString(7)),
                            "YES".equals(rows.getString(8)), "YES".equals(rows.getString(9))));
                }
            }
        }
        if (columns.isEmpty()) throw new IllegalArgumentException("No visible columns: object may be missing or inaccessible. No privileges were changed.");
        if (columns.size() > 1024) throw new IllegalArgumentException("Column inventory exceeds the bounded profile limit");
        List<String> primary = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT cc.COLUMN_NAME FROM ALL_CONSTRAINTS c JOIN ALL_CONS_COLUMNS cc"
                + " ON cc.OWNER=c.OWNER AND cc.CONSTRAINT_NAME=c.CONSTRAINT_NAME AND cc.TABLE_NAME=c.TABLE_NAME"
                + " WHERE c.OWNER=? AND c.TABLE_NAME=? AND c.CONSTRAINT_TYPE='P' AND c.STATUS='ENABLED' ORDER BY cc.POSITION")) {
            statement.setString(1, owner); statement.setString(2, table); statement.setQueryTimeout(20); statement.setMaxRows(33);
            try (ResultSet rows = statement.executeQuery()) { while (rows.next()) primary.add(rows.getString(1)); }
        }
        Column keyShape = columns.stream().filter(c -> c.name().equals(key)).findFirst().orElse(null);
        Column payloadShape = columns.stream().filter(c -> c.name().equals(payload)).findFirst().orElse(null);
        List<String> blockers = new ArrayList<>();
        if (!primary.equals(List.of(key))) blockers.add("Pilot requires a verified single-column primary key matching the selected key");
        if (keyShape == null || !Set.of("VARCHAR2", "NVARCHAR2", "CHAR", "NCHAR", "NUMBER").contains(keyShape.type()))
            blockers.add("Selected key type is missing or unsupported");
        if (keyShape != null && (keyShape.virtual() || keyShape.hidden())) blockers.add("Key cannot be virtual or hidden");
        String storage = "UNSUPPORTED";
        if (payloadShape != null) {
            if ("XMLTYPE".equals(payloadShape.type()) && "SYS".equals(payloadShape.typeOwner())) storage = "ORACLE_XMLTYPE";
            else if (Set.of("CLOB", "NCLOB", "VARCHAR2", "NVARCHAR2").contains(payloadShape.type())) storage = "CHARACTER_PAYLOAD_REQUIRES_CODEC_VALIDATION";
            if (payloadShape.virtual() || payloadShape.hidden()) blockers.add("Payload cannot be virtual or hidden");
        }
        if (key.equals(payload)) blockers.add("Key and payload must be different columns");
        if ("UNSUPPORTED".equals(storage)) blockers.add("Payload is missing, opaque, or unsupported; no binary decoding will be guessed");
        String version = connection.getMetaData().getDatabaseProductVersion();
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                new ObjectMapper().writeValueAsString(List.of(release, version, owner, table, key, payload, columns, primary)).getBytes(StandardCharsets.UTF_8)));
        boolean physicalReady = blockers.isEmpty();
        blockers.add("Release-specific dictionary and local-field mappings still require review");
        blockers.add("Approved clone write/rebuild procedure and Temenos application tests are not established");
        return new Profile(release, version, owner, table, key, payload, storage, List.copyOf(columns), List.copyOf(primary),
                fingerprint, physicalReady, false, List.copyOf(blockers));
    }

    private static Integer integer(ResultSet rows, int index) throws SQLException {
        int value = rows.getInt(index); return rows.wasNull() ? null : value;
    }
}

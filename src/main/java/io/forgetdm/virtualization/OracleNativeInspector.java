package io.forgetdm.virtualization;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import org.springframework.stereotype.Component;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/** Fixed, bounded metadata reads only. No RMAN, source DDL, source rows or shell execution. */
@Component
public class OracleNativeInspector {
    private final ConnectionFactory connections;

    public OracleNativeInspector(ConnectionFactory connections) { this.connections = connections; }

    public record Inventory(int majorVersion, String version, String databaseName, String uniqueName,
                            String dbid, String resetlogsScn, String currentScn, String logMode,
                            String databaseRole, String openMode, String platform, String cdb,
                            String containerId, String clusterDatabase, long encryptedTablespaces,
                            @JsonIgnore List<String> physicalFiles) {}
    public record Result(Inventory inventory, String error) {}

    public Result inspect(DataSourceEntity source) {
        // Connection failures can contain credential-bearing JDBC URLs. Never forward their messages.
        try (Connection c = connections.open(source)) {
            int major = c.getMetaData().getDatabaseMajorVersion();
            String version = c.getMetaData().getDatabaseProductVersion();
            if (major != 19) return new Result(new Inventory(major, version, null, null, null,
                    null, null, null, null, null, null, null, null, null, -1, List.of()), null);
            String container = scalar(c, "SELECT SYS_CONTEXT('USERENV', 'CON_ID') FROM dual");
            String cluster = scalar(c, "SELECT value FROM v$parameter WHERE name = 'cluster_database'");
            long encrypted = Long.parseLong(scalar(c,
                    "SELECT COUNT(*) FROM v$encrypted_tablespaces WHERE encryptedts = 'YES'"));
            String name, uniqueName, dbid, resetlogs, current, mode, role, open, platform, cdb;
            try (Statement st = statement(c, 1); ResultSet rs = st.executeQuery(
                    "SELECT name, db_unique_name, dbid, resetlogs_change#, current_scn, log_mode, "
                            + "database_role, open_mode, platform_name, cdb FROM v$database")) {
                if (!rs.next()) throw new SQLException("Missing database identity");
                name = rs.getString(1); uniqueName = rs.getString(2); dbid = rs.getString(3);
                resetlogs = rs.getString(4); current = rs.getString(5); mode = rs.getString(6);
                role = rs.getString(7); open = rs.getString(8); platform = rs.getString(9); cdb = rs.getString(10);
            }
            List<String> files = new ArrayList<>();
            try (Statement st = statement(c, 10_001); ResultSet rs = st.executeQuery(
                    "SELECT name FROM v$datafile UNION ALL SELECT name FROM v$tempfile "
                            + "UNION ALL SELECT name FROM v$controlfile UNION ALL SELECT member FROM v$logfile")) {
                while (rs.next()) {
                    if (files.size() == 10_000) throw new SQLException("File inventory exceeds pilot limit");
                    String file = rs.getString(1);
                    if (file == null || file.isBlank()) throw new SQLException("Incomplete file inventory");
                    files.add(file);
                }
            }
            return new Result(new Inventory(major, version, name, uniqueName, dbid, resetlogs, current,
                    mode, role, open, platform, cdb, container, cluster, encrypted, List.copyOf(files)), null);
        } catch (Exception failure) {
            return new Result(null, "Oracle metadata inspection could not complete. Check connectivity and read access to "
                    + "V_$DATABASE, V_$PARAMETER, V_$ENCRYPTED_TABLESPACES, V_$DATAFILE, V_$TEMPFILE, "
                    + "V_$CONTROLFILE and V_$LOGFILE. No database settings were changed.");
        }
    }

    private static Statement statement(Connection c, int limit) throws SQLException {
        Statement st = c.createStatement();
        try { st.setQueryTimeout(15); st.setMaxRows(limit); return st; }
        catch (SQLException e) { st.close(); throw e; }
    }
    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement st = statement(c, 1); ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next() || rs.getString(1) == null) throw new SQLException("Missing metadata");
            return rs.getString(1);
        }
    }
}

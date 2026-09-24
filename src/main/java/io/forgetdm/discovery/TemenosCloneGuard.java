package io.forgetdm.discovery;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.TemenosTargetLoader.TargetTable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import java.sql.Connection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Separate lock rows allow durable ledger updates while all target operations are serialized. */
final class TemenosCloneGuard {
    private final JdbcTemplate jdbc;
    TemenosCloneGuard(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    static List<String> keys(List<TargetTable> tables) {
        return tables.stream().map(t -> {
            try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((t.schema().toUpperCase(Locale.ROOT) + "\0" + t.table().toUpperCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8))); }
            catch (Exception e) { throw new IllegalStateException(e); }
        }).distinct().sorted().toList();
    }
    Connection lock(List<TargetTable> tables) {
        var keys = keys(tables);
        for (String key : keys) {
            try { jdbc.update("INSERT INTO temenos_target_mutex(scope_key) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM temenos_target_mutex WHERE scope_key=?)", key, key); }
            catch (DuplicateKeyException concurrent) { /* Shared lock already installed. */ }
        }
        Connection c = null;
        try {
            c = Objects.requireNonNull(jdbc.getDataSource()).getConnection(); c.setAutoCommit(false);
            for (String key : keys) try (var s = c.prepareStatement("SELECT scope_key FROM temenos_target_mutex WHERE scope_key=? FOR UPDATE NOWAIT")) {
                s.setString(1, key); s.setQueryTimeout(5);
                try (var rows = s.executeQuery()) { if (!rows.next()) throw new IllegalStateException(); }
            }
            return c;
        } catch (Exception e) {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
            throw ApiException.conflict("Another target operation is active or the scope lock is unavailable. Refresh status; do not replay writes.");
        }
    }
    void requireReservation(List<TargetTable> tables, String expectedClone) {
        for (String key : keys(tables)) {
            var owners = jdbc.queryForList("SELECT clone_id FROM temenos_target_reservation WHERE scope_key=?", String.class, key);
            if (expectedClone == null ? !owners.isEmpty() : owners.size() != 1 || !expectedClone.equals(owners.get(0)))
                throw ApiException.conflict("Target scope is reserved or its reservation changed. Release the existing clone through its lifecycle controls before another delivery.");
        }
    }
}

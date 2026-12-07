package io.forgetdm.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.security.AccessContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.sql.Timestamp;
import java.util.List;

/** Durable terminal summaries. Contains scope/counters, never sampled values. */
@Service
public class DiscoveryRunHistory {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public DiscoveryRunHistory(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc; this.mapper = mapper;
    }
    public void save(DiscoveryJobService.JobSnapshot s) {
        try {
            var json = mapper.valueToTree(s);
            // Driver exception messages can include SQL and source values; do not archive them.
            ((com.fasterxml.jackson.databind.node.ObjectNode) json).putNull("error");
            if ("FAILED".equals(s.status())) ((com.fasterxml.jackson.databind.node.ObjectNode) json)
                    .put("message", "Scan failed; use the job ID to inspect diagnostic logs.");
            String payload = mapper.writeValueAsString(json);
            int changed = jdbc.update("UPDATE discovery_run_history SET snapshot_json=? WHERE job_id=?", payload, s.jobId());
            if (changed == 0) jdbc.update("INSERT INTO discovery_run_history(job_id,owner_username,data_source_id,requested_schema,resolved_schema,started_at,snapshot_json) VALUES (?,?,?,?,?,?,?)",
                    s.jobId(), s.ownerUsername(), s.dataSourceId(), s.requestedSchemaName(), s.schemaName(), Timestamp.from(s.startedAt()), payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize discovery history", e);
        }
    }
    public List<DiscoveryJobService.JobSnapshot> list() {
        return query(null, null, null);
    }
    public List<DiscoveryJobService.JobSnapshot> list(Long source, String schema) {
        return query(null, source, schema);
    }
    public java.util.Optional<DiscoveryJobService.JobSnapshot> find(String id) {
        return query(id, null, null).stream().findFirst();
    }
    private List<DiscoveryJobService.JobSnapshot> query(String id, Long source, String schema) {
        boolean admin = AccessContext.current().map(p -> p.hasPermission("admin.all")).orElse(false);
        String owner = AccessContext.current().map(p -> p.username()).orElse("system");
        var args = new java.util.ArrayList<Object>();
        String sql = "SELECT snapshot_json FROM discovery_run_history WHERE 1=1";
        if (!admin) { sql += " AND owner_username=?"; args.add(owner); }
        if (id != null) { sql += " AND job_id=?"; args.add(id); }
        if (source != null) { sql += " AND data_source_id=?"; args.add(source); }
        if (schema != null && !schema.isBlank()) {
            sql += " AND (LOWER(requested_schema)=LOWER(?) OR LOWER(resolved_schema)=LOWER(?))";
            args.add(schema); args.add(schema);
        }
        sql += " ORDER BY started_at DESC LIMIT 50";
        return jdbc.query(sql, (rs, n) -> {
            try { return mapper.readValue(rs.getString(1), DiscoveryJobService.JobSnapshot.class); }
            catch (Exception e) { throw new java.sql.SQLException("Cannot read discovery history", e); }
        }, args.toArray());
    }
}

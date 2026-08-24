package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** JDBC persistence for immutable connector configurations, previews and source provenance. */
@Repository
public class RequirementConnectorRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public RequirementConnectorRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json.copy().findAndRegisterModules();
    }

    public record Scope(long userId, Set<Long> groupIds, boolean admin) {
        public Scope { groupIds = groupIds == null ? Set.of() : Set.copyOf(groupIds); }
    }

    public record StoredConfig(long id, int currentVersion, boolean enabled, Long ownerUserId,
                               Long ownerGroupId, String visibility, String createdBy, Instant createdAt,
                               String updatedBy, Instant updatedAt, StoredRevision revision) {}

    public record StoredRevision(long id, long connectorId, int version, String name, String provider,
                                 String baseUrl, List<String> allowedProjects, List<String> allowedItemTypes,
                                 Map<String, String> fieldMap, String authMode, String authUsername,
                                 String credentialAlias, String fingerprint, String createdBy,
                                 Long createdByUserId, Instant createdAt) {}

    public record StoredPreview(String tokenHash, Long connectorId, Integer connectorVersion,
                                String provider, String selectorHash, String configFingerprint,
                                JsonNode items, int itemCount, int pagesFetched, boolean truncated,
                                String verificationStatus, Long ownerUserId, Long ownerGroupId,
                                String visibility, String createdBy, Long createdByUserId,
                                Instant createdAt, Instant expiresAt, Instant consumedAt) {}

    public long insertHead(long ownerUserId, Long ownerGroupId, String visibility,
                           String actor, long actorUserId) {
        KeyHolder keys = new GeneratedKeyHolder(); Instant now = Instant.now();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO forge_ai_requirement_connector_configs(" +
                            "current_version,enabled,owner_user_id,owner_group_id,visibility," +
                            "created_by,created_by_user_id,created_at,updated_by,updated_by_user_id,updated_at) " +
                            "VALUES(1,TRUE,?,?,?,?,?,?,?,?,?)", new String[]{"id"});
            int index = 0; statement.setLong(++index, ownerUserId);
            nullableLong(statement, ++index, ownerGroupId); statement.setString(++index, visibility);
            statement.setString(++index, actor); statement.setLong(++index, actorUserId);
            statement.setTimestamp(++index, timestamp(now)); statement.setString(++index, actor);
            statement.setLong(++index, actorUserId); statement.setTimestamp(++index, timestamp(now));
            return statement;
        }, keys);
        return key(keys);
    }

    public long insertRevision(long connectorId, int version,
                               RequirementConnectorContracts.ConfigInput input,
                               String fingerprint, String actor, long actorUserId) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO forge_ai_requirement_connector_config_revisions(" +
                            "connector_id,version_no,connector_name,provider,base_url,allowed_projects_json," +
                            "allowed_item_types_json,field_map_json,auth_mode,auth_username,credential_alias," +
                            "config_fingerprint,created_by,created_by_user_id,created_at) " +
                            "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", new String[]{"id"});
            int index = 0; statement.setLong(++index, connectorId); statement.setInt(++index, version);
            statement.setString(++index, input.name()); statement.setString(++index, input.provider());
            statement.setString(++index, input.baseUrl()); statement.setString(++index, write(input.allowedProjects()));
            statement.setString(++index, write(input.allowedItemTypes())); statement.setString(++index, write(input.fieldMap()));
            statement.setString(++index, input.authMode()); statement.setString(++index, input.authUsername());
            statement.setString(++index, input.credentialAlias()); statement.setString(++index, fingerprint);
            statement.setString(++index, actor); statement.setLong(++index, actorUserId);
            statement.setTimestamp(++index, timestamp(Instant.now())); return statement;
        }, keys);
        return key(keys);
    }

    public boolean activateRevision(long connectorId, int expectedVersion, int nextVersion,
                                    String actor, long actorUserId) {
        return jdbc.update("UPDATE forge_ai_requirement_connector_configs SET current_version=?,enabled=TRUE," +
                        "updated_by=?,updated_by_user_id=?,updated_at=? WHERE id=? AND current_version=?",
                nextVersion, actor, actorUserId, timestamp(Instant.now()), connectorId, expectedVersion) == 1;
    }

    public boolean disable(long connectorId, int expectedVersion, String actor, long actorUserId) {
        return jdbc.update("UPDATE forge_ai_requirement_connector_configs SET enabled=FALSE,updated_by=?," +
                        "updated_by_user_id=?,updated_at=? WHERE id=? AND current_version=? AND enabled=TRUE",
                actor, actorUserId, timestamp(Instant.now()), connectorId, expectedVersion) == 1;
    }

    public StoredConfig lockVisible(long id, Scope scope) { return one(id, scope, true); }
    public StoredConfig getVisible(long id, Scope scope) { return one(id, scope, false); }

    public List<StoredConfig> listVisible(Scope scope) {
        String base = configSql();
        if (scope.admin()) return jdbc.query(base + " ORDER BY c.updated_at DESC,c.id DESC", configMapper());
        Predicate predicate = visibility(scope, "c.");
        return jdbc.query(base + " WHERE 1=1" + predicate.sql() + " ORDER BY c.updated_at DESC,c.id DESC",
                configMapper(), predicate.args().toArray());
    }

    public StoredRevision revision(long connectorId, int version) {
        List<StoredRevision> rows = jdbc.query(revisionSql() + " WHERE r.connector_id=? AND r.version_no=?",
                revisionMapper(), connectorId, version);
        if (rows.isEmpty()) throw ApiException.notFound("Connector revision not found");
        return rows.get(0);
    }

    public void insertPreview(String tokenHash, Long connectorId, Integer connectorVersion,
                              String provider, String selectorHash, String configFingerprint,
                              JsonNode items, int pagesFetched, boolean truncated,
                              String verificationStatus, long ownerUserId, Long ownerGroupId,
                              int ownerSlot, String visibility, String actor, long actorUserId, Instant expiresAt) {
        jdbc.update("INSERT INTO forge_ai_requirement_connector_previews(" +
                        "token_hash,connector_id,connector_version,provider,selector_hash,config_fingerprint," +
                        "normalized_items_json,item_count,pages_fetched,truncated,verification_status," +
                        "owner_user_id,owner_slot,owner_group_id,visibility,created_by,created_by_user_id,created_at,expires_at) " +
                        "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                tokenHash, connectorId, connectorVersion, provider, selectorHash, configFingerprint,
                write(items), items.size(), pagesFetched, truncated, verificationStatus,
                ownerUserId, ownerSlot, ownerGroupId, visibility, actor, actorUserId,
                timestamp(Instant.now()), timestamp(expiresAt));
    }

    public int purgeStalePreviews(int limit) {
        int bounded = Math.max(1, Math.min(500, limit));
        return jdbc.update("DELETE FROM forge_ai_requirement_connector_previews WHERE token_hash IN (" +
                        "SELECT token_hash FROM forge_ai_requirement_connector_previews " +
                        "WHERE expires_at<=? OR consumed_at IS NOT NULL ORDER BY created_at LIMIT " + bounded + ")",
                timestamp(Instant.now()));
    }

    public int purgeOwnerStalePreviews(long ownerUserId) {
        return jdbc.update("DELETE FROM forge_ai_requirement_connector_previews " +
                        "WHERE owner_user_id=? AND (expires_at<=? OR consumed_at IS NOT NULL)",
                ownerUserId, timestamp(Instant.now()));
    }

    public Set<Integer> occupiedPreviewSlots(long ownerUserId) {
        return Set.copyOf(jdbc.queryForList(
                "SELECT owner_slot FROM forge_ai_requirement_connector_previews " +
                        "WHERE owner_user_id=? AND expires_at>? AND consumed_at IS NULL " +
                        "UNION SELECT owner_preview_slot FROM forge_ai_requirement_connector_preview_leases " +
                        "WHERE owner_user_id=? AND expires_at>?",
                Integer.class, ownerUserId, timestamp(Instant.now()), ownerUserId, timestamp(Instant.now())));
    }

    public void lockUser(long ownerUserId) {
        List<Long> rows = jdbc.queryForList("SELECT id FROM forge_users WHERE id=? FOR UPDATE",
                Long.class, ownerUserId);
        if (rows.isEmpty()) throw ApiException.notFound("Connector preview owner was not found");
    }

    public int purgeExpiredPreviewLeases(int limit) {
        int bounded = Math.max(1, Math.min(500, limit));
        return jdbc.update("DELETE FROM forge_ai_requirement_connector_preview_leases WHERE lease_hash IN (" +
                        "SELECT lease_hash FROM forge_ai_requirement_connector_preview_leases " +
                        "WHERE expires_at<=? ORDER BY created_at LIMIT " + bounded + ")",
                timestamp(Instant.now()));
    }

    public int purgeOwnerExpiredPreviewLeases(long ownerUserId) {
        return jdbc.update("DELETE FROM forge_ai_requirement_connector_preview_leases " +
                        "WHERE owner_user_id=? AND expires_at<=?", ownerUserId, timestamp(Instant.now()));
    }

    public Set<Integer> occupiedOwnerConcurrencySlots(long ownerUserId) {
        return Set.copyOf(jdbc.queryForList(
                "SELECT owner_concurrency_slot FROM forge_ai_requirement_connector_preview_leases " +
                        "WHERE owner_user_id=? AND expires_at>?", Integer.class,
                ownerUserId, timestamp(Instant.now())));
    }

    public Set<Integer> occupiedGlobalConcurrencySlots() {
        return Set.copyOf(jdbc.queryForList(
                "SELECT global_concurrency_slot FROM forge_ai_requirement_connector_preview_leases WHERE expires_at>?",
                Integer.class, timestamp(Instant.now())));
    }

    public Set<Integer> occupiedConnectorConcurrencySlots(long connectorId) {
        return Set.copyOf(jdbc.queryForList(
                "SELECT connector_concurrency_slot FROM forge_ai_requirement_connector_preview_leases " +
                        "WHERE connector_id=? AND expires_at>?", Integer.class,
                connectorId, timestamp(Instant.now())));
    }

    public void insertPreviewLease(String leaseHash, Long connectorId, long ownerUserId,
                                   int ownerPreviewSlot, int ownerConcurrencySlot,
                                   int globalConcurrencySlot, Integer connectorConcurrencySlot,
                                   Instant expiresAt) {
        jdbc.update("INSERT INTO forge_ai_requirement_connector_preview_leases(" +
                        "lease_hash,connector_id,owner_user_id,owner_preview_slot,owner_concurrency_slot," +
                        "global_concurrency_slot,connector_concurrency_slot,created_at,expires_at) " +
                        "VALUES(?,?,?,?,?,?,?,?,?)",
                leaseHash, connectorId, ownerUserId, ownerPreviewSlot, ownerConcurrencySlot,
                globalConcurrencySlot, connectorConcurrencySlot, timestamp(Instant.now()), timestamp(expiresAt));
    }

    public boolean deletePreviewLease(String leaseHash, long ownerUserId) {
        return jdbc.update("DELETE FROM forge_ai_requirement_connector_preview_leases " +
                "WHERE lease_hash=? AND owner_user_id=?", leaseHash, ownerUserId) == 1;
    }

    public StoredPreview lockPreview(String tokenHash, Scope scope) {
        Predicate predicate = visibility(scope, "p.");
        List<Object> args = new ArrayList<>(); args.add(tokenHash); args.add(timestamp(Instant.now()));
        args.addAll(predicate.args());
        List<StoredPreview> rows = jdbc.query(previewSql() + " WHERE p.token_hash=? AND p.expires_at>? " +
                        "AND p.consumed_at IS NULL" + predicate.sql() + " FOR UPDATE",
                previewMapper(), args.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Preview token is invalid, expired, consumed, or not visible");
        return rows.get(0);
    }

    public boolean consumePreview(String tokenHash, long actorUserId) {
        return jdbc.update("UPDATE forge_ai_requirement_connector_previews SET consumed_at=?,consumed_by_user_id=? " +
                        "WHERE token_hash=? AND consumed_at IS NULL AND expires_at>?",
                timestamp(Instant.now()), actorUserId, tokenHash, timestamp(Instant.now())) == 1;
    }

    public void insertSourceSnapshot(long requestId, int revisionNo, StoredPreview preview,
                                     RequirementConnectorContracts.NormalizedRequirement item,
                                     String actor, long actorUserId, JsonNode provenance) {
        jdbc.update("INSERT INTO forge_ai_requirement_source_snapshots(" +
                        "request_id,revision_no,connector_id,connector_version,provider,project_key,external_id," +
                        "provider_revision,source_hash,remote_item_hash,selector_hash,config_fingerprint," +
                        "normalization_schema,verification_status,retrieved_at,retrieved_by," +
                        "retrieved_by_user_id,provenance_json,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                requestId, revisionNo, preview.connectorId(), preview.connectorVersion(), preview.provider(),
                item.project(), item.externalId(), item.sourceRevision(), item.contentHash(),
                item.provenance().remoteItemHash(), preview.selectorHash(), preview.configFingerprint(),
                RequirementConnectorContracts.NORMALIZATION_SCHEMA, preview.verificationStatus(),
                timestamp(item.provenance().retrievedAt()), actor, actorUserId, write(provenance),
                timestamp(Instant.now()));
    }

    private StoredConfig one(long id, Scope scope, boolean lock) {
        Predicate predicate = visibility(scope, "c.");
        List<Object> args = new ArrayList<>(); args.add(id); args.addAll(predicate.args());
        List<StoredConfig> rows = jdbc.query(configSql() + " WHERE c.id=?" + predicate.sql()
                        + (lock ? " FOR UPDATE" : ""), configMapper(), args.toArray());
        if (rows.isEmpty()) throw ApiException.notFound("Requirement connector " + id + " not found");
        return rows.get(0);
    }

    private String configSql() {
        return "SELECT c.id,c.current_version,c.enabled,c.owner_user_id,c.owner_group_id,c.visibility," +
                "c.created_by,c.created_at,c.updated_by,c.updated_at," + revisionColumns() +
                " FROM forge_ai_requirement_connector_configs c JOIN forge_ai_requirement_connector_config_revisions r " +
                "ON r.connector_id=c.id AND r.version_no=c.current_version";
    }
    private String revisionSql() { return "SELECT " + revisionColumns() + " FROM forge_ai_requirement_connector_config_revisions r"; }
    private String revisionColumns() {
        return "r.id AS r_id,r.connector_id AS r_connector_id,r.version_no AS r_version_no," +
                "r.connector_name AS r_name,r.provider AS r_provider,r.base_url AS r_base_url," +
                "r.allowed_projects_json AS r_projects,r.allowed_item_types_json AS r_types," +
                "r.field_map_json AS r_fields,r.auth_mode AS r_auth_mode,r.auth_username AS r_auth_username," +
                "r.credential_alias AS r_credential_alias,r.config_fingerprint AS r_fingerprint," +
                "r.created_by AS r_created_by,r.created_by_user_id AS r_created_by_user_id,r.created_at AS r_created_at";
    }
    private String previewSql() {
        return "SELECT p.token_hash,p.connector_id,p.connector_version,p.provider,p.selector_hash," +
                "p.config_fingerprint,p.normalized_items_json,p.item_count,p.pages_fetched,p.truncated," +
                "p.verification_status,p.owner_user_id,p.owner_group_id,p.visibility,p.created_by," +
                "p.created_by_user_id,p.created_at,p.expires_at,p.consumed_at " +
                "FROM forge_ai_requirement_connector_previews p";
    }

    private RowMapper<StoredConfig> configMapper() { return (rs, row) -> new StoredConfig(
            rs.getLong("id"), rs.getInt("current_version"), rs.getBoolean("enabled"),
            nullableLong(rs, "owner_user_id"), nullableLong(rs, "owner_group_id"), rs.getString("visibility"),
            rs.getString("created_by"), instant(rs.getTimestamp("created_at")), rs.getString("updated_by"),
            instant(rs.getTimestamp("updated_at")), revisionMapper().mapRow(rs, row)); }

    private RowMapper<StoredRevision> revisionMapper() { return (rs, row) -> new StoredRevision(
            rs.getLong("r_id"), rs.getLong("r_connector_id"), rs.getInt("r_version_no"), rs.getString("r_name"),
            rs.getString("r_provider"), rs.getString("r_base_url"), stringList(rs.getString("r_projects")),
            stringList(rs.getString("r_types")), stringMap(rs.getString("r_fields")), rs.getString("r_auth_mode"),
            rs.getString("r_auth_username"), rs.getString("r_credential_alias"), rs.getString("r_fingerprint"),
            rs.getString("r_created_by"), nullableLong(rs, "r_created_by_user_id"),
            instant(rs.getTimestamp("r_created_at"))); }

    private RowMapper<StoredPreview> previewMapper() { return (rs, row) -> new StoredPreview(
            rs.getString("token_hash"), nullableLong(rs, "connector_id"), nullableInteger(rs, "connector_version"),
            rs.getString("provider"), rs.getString("selector_hash"), rs.getString("config_fingerprint"),
            readTree(rs.getString("normalized_items_json")), rs.getInt("item_count"), rs.getInt("pages_fetched"),
            rs.getBoolean("truncated"), rs.getString("verification_status"), nullableLong(rs, "owner_user_id"),
            nullableLong(rs, "owner_group_id"), rs.getString("visibility"), rs.getString("created_by"),
            nullableLong(rs, "created_by_user_id"), instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("expires_at")), instant(rs.getTimestamp("consumed_at"))); }

    private Predicate visibility(Scope scope, String alias) {
        if (scope.admin()) return new Predicate("", List.of());
        List<Object> args = new ArrayList<>(); args.add(scope.userId());
        StringBuilder sql = new StringBuilder(" AND ((").append(alias)
                .append("visibility='PRIVATE' AND ").append(alias).append("owner_user_id=?)");
        if (!scope.groupIds().isEmpty()) {
            sql.append(" OR (").append(alias).append("visibility='GROUP' AND ")
                    .append(alias).append("owner_group_id IN (")
                    .append(String.join(",", java.util.Collections.nCopies(scope.groupIds().size(), "?"))).append("))");
            args.addAll(scope.groupIds());
        }
        sql.append(')'); return new Predicate(sql.toString(), List.copyOf(args));
    }

    private record Predicate(String sql, List<Object> args) {}
    private String write(Object value) { try { return json.writeValueAsString(value); }
        catch (Exception exception) { throw new IllegalStateException("Could not serialize connector state", exception); } }
    private JsonNode readTree(String value) { try { return json.readTree(value); }
        catch (Exception exception) { throw new IllegalStateException("Stored connector JSON is invalid", exception); } }
    private List<String> stringList(String value) { try {
        return json.readValue(value, json.getTypeFactory().constructCollectionType(List.class, String.class));
    } catch (Exception exception) { throw new IllegalStateException("Stored connector list is invalid", exception); } }
    private Map<String, String> stringMap(String value) { try {
        return json.readValue(value, json.getTypeFactory().constructMapType(Map.class, String.class, String.class));
    } catch (Exception exception) { throw new IllegalStateException("Stored connector map is invalid", exception); } }

    private static long key(KeyHolder keys) {
        Number number = keys.getKey();
        if (number == null) throw new IllegalStateException("Connector insert did not return id");
        return number.longValue();
    }
    private static void nullableLong(PreparedStatement statement, int index, Long value) throws java.sql.SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.BIGINT); else statement.setLong(index, value);
    }
    private static Long nullableLong(java.sql.ResultSet rs, String name) throws java.sql.SQLException {
        long value = rs.getLong(name); return rs.wasNull() ? null : value;
    }
    private static Integer nullableInteger(java.sql.ResultSet rs, String name) throws java.sql.SQLException {
        int value = rs.getInt(name); return rs.wasNull() ? null : value;
    }
    private static Timestamp timestamp(Instant value) { return value == null ? null : Timestamp.from(value); }
    private static Instant instant(Timestamp value) { return value == null ? null : value.toInstant(); }
}

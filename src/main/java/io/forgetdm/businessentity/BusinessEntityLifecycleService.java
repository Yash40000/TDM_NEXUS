package io.forgetdm.businessentity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tester-level tasks on one business entity in a target environment:
 * <ul>
 *   <li><b>Clone</b>: load a capsule's rows N times, replacing every key (the root key, the keys that
 *       join the entity's tables, and each table's own primary key) with new values. Replacements are
 *       consistent: one old key gets the same new key in every table of a copy. The old→new list is
 *       kept as the ID-replacement report.</li>
 *   <li><b>Reload version</b>: delete what the entity has in the target, then load a stored capsule version.</li>
 *   <li><b>Delete</b>: remove the rows that belong to given business keys, children before parents.</li>
 * </ul>
 * The entity's shape comes from its members: the root table and key, and for each other table the
 * declared relationship, matching key columns, or a one-hop foreign key to the root (the same three
 * rules capsule capture uses). All writes to a target run in one transaction per target connection
 * and are rolled back on the first error. Every task is recorded in {@code be_entity_task_runs};
 * dry runs are recorded too, without touching the target.
 * <p>
 * A task runs only from its preview: the preview stores a hash of its plan, and the run names the
 * preview, must produce the same hash, and uses the preview once. Commits are tracked: the run is
 * COMMITTING while targets commit, and each committed target is recorded. A commit that reports an error
 * may still have committed, so the run becomes UNCERTAIN, keeps its key report, and blocks further runs
 * on the same entity and targets until it is reconciled. A failure after the commit (audit, lineage) is
 * reported as COMMITTED with a warning, never as FAILED.
 */
@Service
public class BusinessEntityLifecycleService {
    static final int MAX_COPIES = 1000;
    static final int MAX_CLONE_ROWS = 500_000;
    static final int MAX_FOOTPRINT_ROWS = 50_000;
    private static final int IN_CHUNK = 400;
    private static final int TUPLE_CHUNK = 100;
    private static final Pattern KEY_SHAPE = Pattern.compile("^(\\D*?)(\\d+)(\\D*)$");

    private final BusinessEntityService entities;
    private final BusinessEntityCapsuleService capsules;
    private final DataSourceService dataSources;
    private final ConnectionFactory connections;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private io.forgetdm.environment.EnvironmentService environments;
    @org.springframework.beans.factory.annotation.Autowired
    public void setEnvironments(io.forgetdm.environment.EnvironmentService environments) { this.environments = environments; }
    static final Duration PREVIEW_TTL = Duration.ofMinutes(30);
    /** Decimals in capsule rows are read as BigDecimal: a double would change 1234567890123456.78. */
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    public BusinessEntityLifecycleService(BusinessEntityService entities,
                                          BusinessEntityCapsuleService capsules,
                                          DataSourceService dataSources,
                                          ConnectionFactory connections,
                                          JdbcTemplate jdbc,
                                          AuditService audit) {
        this.entities = entities;
        this.capsules = capsules;
        this.dataSources = dataSources;
        this.connections = connections;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ API types

    /** Where rows of one source data source go. Without routes every table goes to the default target. */
    public record TargetRoute(Long sourceDataSourceId, Long targetDataSourceId, String targetSchema) {}

    /** {@code previewRunId}: the preview this run executes; required when {@code dryRun} is false. */
    public record CloneRequest(Integer versionNo, Integer copies, Long targetDataSourceId, String targetSchema,
                               List<TargetRoute> routes, Boolean dryRun, Boolean allowTruncated, Long previewRunId, Long environmentId) {
        public CloneRequest(Integer v, Integer c, Long t, String s, List<TargetRoute> r, Boolean d, Boolean a, Long p) { this(v,c,t,s,r,d,a,p,null); }
    }

    /** Recorded outcome of an UNCERTAIN run: COMMITTED or NOT_COMMITTED, with a note saying how it was checked. */
    public record ReconcileRequest(String outcome, String note) {}

    public record ReloadRequest(Long targetDataSourceId, String targetSchema, List<TargetRoute> routes, Boolean dryRun,
                                Long previewRunId, Long environmentId) {
        public ReloadRequest(Long t, String s, List<TargetRoute> r, Boolean d, Long p) { this(t,s,r,d,p,null); }
    }

    public record DeleteRequest(List<Map<String, Object>> businessKeys, Long targetDataSourceId, String targetSchema,
                                List<TargetRoute> routes, Boolean dryRun, Long previewRunId, Long environmentId) {
        public DeleteRequest(List<Map<String,Object>> k, Long t, String s, List<TargetRoute> r, Boolean d, Long p) { this(k,t,s,r,d,p,null); }
    }

    /**
     * Status: PLANNED or BLOCKED for a preview; SUCCEEDED, COMMITTED (data committed but a follow-up
     * step such as the audit entry failed), UNCERTAIN (a commit reported an error; the target may or may
     * not hold the changes) or FAILED (no commit was attempted) for a run. {@code blockers} explain why
     * a preview cannot be run.
     */
    public record TaskResult(Long runId, String taskType, String status, boolean dryRun, String message,
                             List<Map<String, Object>> tables, List<Map<String, Object>> keyGroups,
                             List<String> warnings, List<String> blockers) {}

    /**
     * A target's commit call threw. The commit may still have happened (the acknowledgement can be lost
     * after the database committed), so its outcome is unknown. {@code committed} lists the targets whose
     * commit returned normally before it; the targets after it were never committed.
     */
    static final class CommitFailure extends RuntimeException {
        final Long target;
        final List<Long> committed;
        CommitFailure(Long target, List<Long> committed, SQLException cause) {
            super(cause.getMessage(), cause);
            this.target = target;
            this.committed = committed;
        }
    }

    // ------------------------------------------------------------------ entity shape

    /** One table of the entity, with how it joins to its parent (null parent = root). */
    record Node(int index, Long memberId, String role, String table, String schema, Long sourceDataSourceId,
                Integer parent, List<String> parentColumns, List<String> childColumns, String skipReason) {
        boolean skipped() { return skipReason != null; }
    }

    record FkEdge(String childColumn, String parentColumn) {}

    /** Looks up a single-column foreign key from a member table to the root table. */
    interface FkLookup { FkEdge find(Node member, String rootTable); }

    static List<Node> buildGraph(BusinessEntityService.BusinessEntityDetail detail, FkLookup fks, ObjectMapper json) {
        List<BusinessEntityMemberEntity> members = detail.members();
        if (members.isEmpty()) throw ApiException.bad("Business Entity has no member tables.");
        BusinessEntityMemberEntity root = rootMember(detail);
        List<String> rootKey = columns(firstNonBlank(root.getKeyColumns(),
                equalsIgnoreCase(detail.entity().getRootTable(), root.getTableName()) ? detail.entity().getBusinessKeyColumns() : null));
        if (rootKey.isEmpty()) throw ApiException.bad("The root table " + root.getTableName() + " has no key columns configured.");

        List<Node> placed = new ArrayList<>();
        placed.add(new Node(0, root.getId(), root.getLogicalRole(), root.getTableName(), root.getSchemaName(),
                root.getDataSourceId(), null, List.of(), rootKey, null));
        List<BusinessEntityMemberEntity> pending = new ArrayList<>();
        for (BusinessEntityMemberEntity m : members) if (m != root) pending.add(m);

        // Place members whose parent is already placed; repeat until nothing moves (parents before children).
        boolean moved = true;
        while (!pending.isEmpty() && moved) {
            moved = false;
            for (Iterator<BusinessEntityMemberEntity> it = pending.iterator(); it.hasNext(); ) {
                BusinessEntityMemberEntity m = it.next();
                Node node = placeMember(m, placed, rootKey, fks, json);
                if (node == null) continue; // parent not placed yet
                placed.add(node);
                it.remove();
                moved = true;
            }
        }
        for (BusinessEntityMemberEntity m : pending) {
            placed.add(new Node(placed.size(), m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                    m.getDataSourceId(), null, List.of(), List.of(),
                    "Its declared parent is not a table of this entity, or the relationships form a loop."));
        }
        return placed;
    }

    private static Node placeMember(BusinessEntityMemberEntity m, List<Node> placed, List<String> rootKey,
                                    FkLookup fks, ObjectMapper json) {
        int index = placed.size();
        Node root = placed.get(0);
        Map<String, Object> relation = relation(m, json);
        if (relation != null) {
            String parentTable = text(relation.get("parentTable"));
            List<String> parentColumns = columns(text(relation.get("parentColumns")));
            List<String> childColumns = columns(text(relation.get("childColumns")));
            if (parentTable == null || parentColumns.isEmpty() || parentColumns.size() != childColumns.size()) {
                return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                        m.getDataSourceId(), null, List.of(), List.of(),
                        "Its relationship needs a parent table and the same number of parent and child columns.");
            }
            Node parent = null;
            String parentRole = blank(m.getJoinToRole());
            for (Node n : placed) {
                if (n.skipped()) continue;
                if (parentRole != null && parentRole.equalsIgnoreCase(n.role())) { parent = n; break; }
            }
            if (parent == null) {
                for (Node n : placed) if (!n.skipped() && parentTable.equalsIgnoreCase(n.table())) { parent = n; break; }
            }
            if (parent == null) return null;
            return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                    m.getDataSourceId(), parent.index(), parentColumns, childColumns, null);
        }
        List<String> memberKey = columns(m.getKeyColumns());
        if (!memberKey.isEmpty() && memberKey.equals(rootKey)) {
            return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                    m.getDataSourceId(), 0, rootKey, memberKey, null);
        }
        Node probe = new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                m.getDataSourceId(), null, List.of(), List.of(), null);
        FkEdge fk = fks == null ? null : fks.find(probe, root.table());
        if (fk != null) {
            return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                    m.getDataSourceId(), 0, List.of(fk.parentColumn()), List.of(fk.childColumn()), null);
        }
        return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
                m.getDataSourceId(), null, List.of(), List.of(),
                "No relationship, matching key columns or single-column foreign key to " + root.table() + " was found.");
    }

    // ------------------------------------------------------------------ targets

    /** Target connection and schema for each node, opened once per target data source. */
    final class Targets implements AutoCloseable {
        final Map<Long, DataSourceEntity> byId = new LinkedHashMap<>();
        final Map<Long, Connection> open = new LinkedHashMap<>();
        final Map<Integer, Long> nodeTarget = new HashMap<>();
        final Map<Integer, String> nodeSchema = new HashMap<>();
        private final Map<Integer, Map<String, Integer>> columnTypes = new HashMap<>();
        private final Map<Integer, Set<String>> identityColumns = new HashMap<>();
        private final Map<Integer, PhysicalTable> physicalTables = new HashMap<>();
        private final Map<Long, String> databaseKeys = new HashMap<>();
        private List<Node> nodes;
        private Long environmentId;
        private Integer environmentRevision;
        final List<Long> committedTargets = new ArrayList<>();

        Targets(List<Node> nodes, Long defaultTarget, String defaultSchema, List<TargetRoute> routes) {
            this.nodes = List.copyOf(nodes);
            Map<Long, TargetRoute> bySource = routesBySource(routes);
            for (Node n : nodes) {
                TargetRoute route = n.sourceDataSourceId() == null ? null : bySource.get(n.sourceDataSourceId());
                Long target = route != null ? route.targetDataSourceId() : defaultTarget;
                if (target == null) {
                    throw ApiException.bad("Choose a target data source" + (routes == null || routes.isEmpty() ? "."
                            : " for tables of source data source #" + n.sourceDataSourceId() + "."));
                }
                String schema = route != null && blank(route.targetSchema()) != null ? route.targetSchema().trim()
                        : blank(defaultSchema) != null ? defaultSchema.trim() : n.schema();
                nodeTarget.put(n.index(), target);
                nodeSchema.put(n.index(), schema);
                byId.computeIfAbsent(target, id -> guardedTarget(id));
            }
        }

        Connection connection(Node n) {
            Long id = nodeTarget.get(n.index());
            return open.computeIfAbsent(id, k -> {
                try {
                    Connection c = connections.openForBulk(byId.get(k));
                    c.setAutoCommit(false);
                    return c;
                } catch (ApiException e) {
                    throw e;
                } catch (Exception e) {
                    throw ApiException.bad("Cannot open target #" + k + ": " + e.getMessage());
                }
            });
        }

        String schema(Node n) { return nodeSchema.get(n.index()); }

        PhysicalTable physicalTable(Node n) throws SQLException {
            PhysicalTable cached = physicalTables.get(n.index());
            if (cached != null) return cached;
            Connection c = connection(n);
            PhysicalTable resolved = resolveTable(c, schema(n), n.table());
            physicalTables.put(n.index(), resolved);
            return resolved;
        }

        /** Server-derived identity, independent of the saved connection ID or credentials. Unknown
         * engines deliberately use a wildcard: an uncertain run must not be bypassed with an alias. */
        String databaseKey(Node n) throws SQLException {
            Long id = targetId(n);
            if (databaseKeys.containsKey(id)) return databaseKeys.get(id);
            Connection c = connection(n);
            String key = "*";
            if (isPostgres(c)) {
                try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT current_database()")) {
                    // Do not key by an IP/host: IPv4, IPv6 and proxies can reach the same server.
                    // Conservatively treat identical database namespaces on different clusters as overlapping.
                    if (rs.next() && rs.getString(1) != null) key = digest("postgresql:" + rs.getString(1));
                }
            } else if ("H2".equalsIgnoreCase(c.getMetaData().getDatabaseProductName())) {
                // H2 options and credentials are not part of the database's identity.
                String url = c.getMetaData().getURL().split(";", 2)[0];
                if (url.startsWith("jdbc:h2:mem:")) key = digest(url);
            }
            databaseKeys.put(id, key);
            return key;
        }

        Set<String> physicalTargetKeys() {
            Set<String> keys = new TreeSet<>();
            for (Node n : nodes) {
                if (n.skipped()) continue;
                try {
                    String database = databaseKey(n);
                    if ("*".equals(database)) return Set.of("*");
                    keys.add(digest(database + ":" + physicalTable(n)));
                } catch (SQLException e) {
                    return Set.of("*"); // No trustworthy identity: fail closed, never fall back to IDs.
                }
            }
            return keys.isEmpty() ? Set.of("*") : keys;
        }

        /** SQL types of a node's target table, by lower-case column name (read once per task). */
        Map<String, Integer> types(Node n) throws SQLException {
            Map<String, Integer> cached = columnTypes.get(n.index());
            if (cached == null) {
                Set<String> identity = new HashSet<>();
                cached = columnTypes(connection(n), schema(n), n.table(), identity);
                columnTypes.put(n.index(), cached);
                identityColumns.put(n.index(), identity);
            }
            return cached;
        }

        /** Auto-increment / identity columns of a node's target table (lower-case). */
        Set<String> identity(Node n) throws SQLException {
            types(n);
            return identityColumns.getOrDefault(n.index(), Set.of());
        }

        /** SQL types of the given columns, in order, so bound values match (a key typed as text into a BIGINT column). */
        List<Integer> types(Node n, List<String> cols) throws SQLException {
            Map<String, Integer> all = types(n);
            List<Integer> out = new ArrayList<>();
            for (String c : cols) out.add(all.get(c.toLowerCase(Locale.ROOT)));
            return out;
        }
        Long targetId(Node n) { return nodeTarget.get(n.index()); }
        DataSourceEntity target(Node n) { return byId.get(nodeTarget.get(n.index())); }

        private boolean committed;

        /**
         * Commit every target, calling {@code onCommitted} after each one so the run records it. If a
         * commit fails, the targets not yet committed are rolled back on close and the failure names
         * the ones that did commit.
         */
        void commit(Runnable onCommitted) {
            for (Map.Entry<Long, Connection> e : open.entrySet()) {
                try {
                    e.getValue().commit();
                } catch (SQLException ex) {
                    throw new CommitFailure(e.getKey(), List.copyOf(committedTargets), ex);
                }
                committedTargets.add(e.getKey());
                try { onCommitted.run(); } catch (RuntimeException ignored) { /* the status stays COMMITTING: uncertain */ }
            }
            committed = true;
        }

        void rollback() {
            for (Connection c : open.values()) {
                try { c.rollback(); } catch (Exception ignored) { /* the connection is closed next */ }
            }
        }

        @Override public void close() {
            // Some drivers commit pending work on close (Oracle does), so roll back explicitly first.
            if (!committed) rollback();
            for (Connection c : open.values()) {
                try { c.close(); } catch (Exception ignored) { /* nothing left to do */ }
            }
        }
    }

    /**
     * Routes by source data source. A route without a source or target, or a second route for the same
     * source, is refused: with duplicates the destination would depend on the order of the list.
     */
    static Map<Long, TargetRoute> routesBySource(List<TargetRoute> routes) {
        Map<Long, TargetRoute> bySource = new HashMap<>();
        if (routes == null) return bySource;
        for (TargetRoute r : routes) {
            if (r == null || r.sourceDataSourceId() == null || r.targetDataSourceId() == null) {
                throw ApiException.bad("Each route needs a sourceDataSourceId and a targetDataSourceId.");
            }
            if (bySource.put(r.sourceDataSourceId(), r) != null) {
                throw ApiException.bad("Source data source #" + r.sourceDataSourceId() + " has more than one route."
                        + " Give one route per source.");
            }
        }
        return bySource;
    }

    /** Targets must be target-capable, visible to the caller, and never production. */
    private DataSourceEntity guardedTarget(Long id) {
        DataSourceEntity ds = dataSources.getTargetCapable(id);
        if ("PROD".equalsIgnoreCase(blank(ds.getEnvironment()) == null ? "" : ds.getEnvironment().trim())) {
            throw ApiException.forbidden("Target '" + ds.getName() + "' is marked PROD. Entity tasks write only to non-production targets.");
        }
        return ds;
    }

    private FkLookup targetFkLookup(Targets targets) {
        return (member, rootTable) -> {
            try {
                Connection c = targets.connection(member);
                DatabaseMetaData md = c.getMetaData();
                for (String table : nameVariants(member.table())) {
                    Map<String, List<FkEdge>> byName = new LinkedHashMap<>();
                    try (ResultSet rs = md.getImportedKeys(null, schemaVariant(targets.schema(member), table), table)) {
                        while (rs.next()) {
                            if (!rootTable.equalsIgnoreCase(rs.getString("PKTABLE_NAME"))) continue;
                            byName.computeIfAbsent(String.valueOf(rs.getString("FK_NAME")), k -> new ArrayList<>())
                                    .add(new FkEdge(rs.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT),
                                            rs.getString("PKCOLUMN_NAME").toLowerCase(Locale.ROOT)));
                        }
                    }
                    Optional<FkEdge> single = byName.values().stream().filter(l -> l.size() == 1).map(l -> l.get(0)).findFirst();
                    if (single.isPresent()) return single.get();
                }
            } catch (ApiException e) {
                throw e;
            } catch (Exception ignored) {
                // no usable metadata: the member is reported as skipped
            }
            return null;
        };
    }

    // ------------------------------------------------------------------ footprint (read and delete)

    /** Rows of each table that belong to the given root keys in a target. Only the columns needed to
     *  reach child tables are read; leaf tables are counted. */
    record Footprint(Map<Integer, List<Map<String, Object>>> rows, Map<Integer, Long> counts) {}

    Footprint readFootprint(List<Node> nodes, Targets targets, List<List<Object>> rootKeys) throws SQLException {
        Map<Integer, Set<String>> neededBy = new HashMap<>();
        for (Node n : nodes) {
            if (n.skipped() || n.parent() == null) continue;
            neededBy.computeIfAbsent(n.parent(), k -> new LinkedHashSet<>()).addAll(lower(n.parentColumns()));
        }
        Map<Integer, List<Map<String, Object>>> rows = new HashMap<>();
        Map<Integer, Long> counts = new LinkedHashMap<>();
        for (Node n : nodes) {
            if (n.skipped()) continue;
            List<List<Object>> keys;
            if (n.parent() == null) {
                keys = rootKeys;
            } else {
                List<Map<String, Object>> parentRows = rows.getOrDefault(n.parent(), List.of());
                Set<List<Object>> distinct = new LinkedHashSet<>();
                for (Map<String, Object> row : parentRows) {
                    List<Object> tuple = new ArrayList<>();
                    for (String col : n.parentColumns()) tuple.add(row.get(col.toLowerCase(Locale.ROOT)));
                    if (tuple.stream().noneMatch(Objects::isNull)) distinct.add(tuple);
                }
                keys = new ArrayList<>(distinct);
            }
            Set<String> needed = neededBy.getOrDefault(n.index(), Set.of());
            if (keys.isEmpty()) {
                rows.put(n.index(), List.of());
                counts.put(n.index(), 0L);
                continue;
            }
            Connection c = targets.connection(n);
            String from = BusinessEntitySql.name(c, targets.schema(n), n.table());
            if (needed.isEmpty()) {
                long total = 0;
                for (List<List<Object>> chunk : chunks(keys, n.childColumns().size())) {
                    String sql = "SELECT COUNT(*) FROM " + from + " WHERE " + predicate(c, n.childColumns(), chunk.size());
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        bind(ps, chunk, targets.types(n, n.childColumns()));
                        try (ResultSet rs = ps.executeQuery()) { if (rs.next()) total += rs.getLong(1); }
                    }
                    if (total > MAX_FOOTPRINT_ROWS) {
                        throw ApiException.bad("More than " + MAX_FOOTPRINT_ROWS + " rows of " + n.table()
                                + " belong to these keys. Run the task for fewer keys at a time.");
                    }
                }
                counts.put(n.index(), total);
                rows.put(n.index(), List.of());
            } else {
                List<Map<String, Object>> found = new ArrayList<>();
                List<String> select = new ArrayList<>(needed);
                StringBuilder cols = new StringBuilder();
                for (String col : select) { if (cols.length() > 0) cols.append(", "); cols.append(BusinessEntitySql.identifier(c, col)); }
                for (List<List<Object>> chunk : chunks(keys, n.childColumns().size())) {
                    String sql = "SELECT " + cols + " FROM " + from + " WHERE " + predicate(c, n.childColumns(), chunk.size());
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        bind(ps, chunk, targets.types(n, n.childColumns()));
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                Map<String, Object> row = new HashMap<>();
                                for (int i = 0; i < select.size(); i++) row.put(select.get(i), rs.getObject(i + 1));
                                found.add(row);
                                if (found.size() > MAX_FOOTPRINT_ROWS) {
                                    throw ApiException.bad("More than " + MAX_FOOTPRINT_ROWS + " rows of " + n.table()
                                            + " belong to these keys. Run the task for fewer keys at a time.");
                                }
                            }
                        }
                    }
                }
                rows.put(n.index(), found);
                counts.put(n.index(), (long) found.size());
            }
        }
        return new Footprint(rows, counts);
    }

    /** Delete the footprint, deepest tables first, with the same predicates used to read it. */
    Map<Integer, Long> deleteRows(List<Node> nodes, Targets targets, List<List<Object>> rootKeys, Footprint footprint)
            throws SQLException {
        Map<Integer, Long> deleted = new LinkedHashMap<>();
        List<Node> reverse = new ArrayList<>(nodes);
        Collections.reverse(reverse);
        for (Node n : reverse) {
            if (n.skipped()) continue;
            List<List<Object>> keys;
            if (n.parent() == null) {
                keys = rootKeys;
            } else {
                Set<List<Object>> distinct = new LinkedHashSet<>();
                for (Map<String, Object> row : footprint.rows().getOrDefault(n.parent(), List.of())) {
                    List<Object> tuple = new ArrayList<>();
                    for (String col : n.parentColumns()) tuple.add(row.get(col.toLowerCase(Locale.ROOT)));
                    if (tuple.stream().noneMatch(Objects::isNull)) distinct.add(tuple);
                }
                keys = new ArrayList<>(distinct);
            }
            long total = 0;
            if (!keys.isEmpty()) {
                Connection c = targets.connection(n);
                String sql0 = "DELETE FROM " + BusinessEntitySql.name(c, targets.schema(n), n.table()) + " WHERE ";
                for (List<List<Object>> chunk : chunks(keys, n.childColumns().size())) {
                    try (PreparedStatement ps = c.prepareStatement(sql0 + predicate(c, n.childColumns(), chunk.size()))) {
                        bind(ps, chunk, targets.types(n, n.childColumns()));
                        total += ps.executeUpdate();
                    } catch (SQLException e) {
                        throw ApiException.conflict("Could not delete from " + n.table() + ": " + e.getMessage()
                                + " Another table outside this entity may still reference these rows; add it to the entity"
                                + " or remove those rows first. Nothing was changed.");
                    }
                }
            }
            deleted.put(n.index(), total);
        }
        return deleted;
    }

    // ------------------------------------------------------------------ cascade check

    /** One foreign key that references an entity table, as the target's catalog reports it. */
    record PhysicalTable(String catalog, String schema, String table) {}
    record IncomingFk(String table, String schema, String catalog, List<String> columns, List<String> parentColumns, int deleteRule) {}

    private static String metadataPattern(DatabaseMetaData md, String literal) throws SQLException {
        if (literal == null) return null;
        String escape = md.getSearchStringEscape();
        if (escape == null || escape.isEmpty()) return literal; // Exact result check remains mandatory.
        return literal.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%");
    }

    /** Resolve the same quoted identifier as the DML, not the first JDBC wildcard match. */
    static PhysicalTable resolveTable(Connection c, String schema, String table) throws SQLException {
        if (isPostgres(c)) {
            // to_regclass observes the actual search_path when the entity has no explicit schema.
            try (PreparedStatement ps = c.prepareStatement("SELECT current_database(), n.nspname, t.relname "
                    + "FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace WHERE t.oid = to_regclass(?)")) {
                ps.setString(1, BusinessEntitySql.name(c, schema, table));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return new PhysicalTable(rs.getString(1), rs.getString(2), rs.getString(3));
                }
            }
            throw new SQLException("Exact target table " + table + " was not found");
        }
        DatabaseMetaData md = c.getMetaData();
        String product = md.getDatabaseProductName().toLowerCase(Locale.ROOT);
        String catalog = blank(c.getCatalog());
        String resolvedSchema = blank(schema);
        if (resolvedSchema == null) resolvedSchema = blank(c.getSchema());
        if (product.contains("oracle") || product.contains("db2")) {
            table = table.toUpperCase(Locale.ROOT);
            if (resolvedSchema != null) resolvedSchema = resolvedSchema.toUpperCase(Locale.ROOT);
        }
        if (resolvedSchema == null && !product.contains("mysql"))
            throw new SQLException("Cannot resolve the current schema for " + table);
        PhysicalTable found = null;
        try (ResultSet rs = md.getTables(catalog, metadataPattern(md, resolvedSchema), metadataPattern(md, table), null)) {
            while (rs.next()) {
                if (!Objects.equals(table, rs.getString("TABLE_NAME"))
                        || !Objects.equals(resolvedSchema, blank(rs.getString("TABLE_SCHEM")))
                        || (catalog != null && !Objects.equals(catalog, rs.getString("TABLE_CAT")))) continue;
                if (found != null) throw new SQLException("Ambiguous target table " + table);
                found = new PhysicalTable(blank(rs.getString("TABLE_CAT")), blank(rs.getString("TABLE_SCHEM")), rs.getString("TABLE_NAME"));
            }
        }
        if (found == null) throw new SQLException("Exact target table " + table + " in schema " + resolvedSchema + " was not found");
        return found;
    }

    /**
     * Foreign keys whose delete rule would change rows the task does not select: ON DELETE CASCADE,
     * SET NULL or SET DEFAULT from a table outside the entity, or from an entity table that is not
     * joined on exactly those columns (a self-reference, for example). Deleting would silently remove
     * or change those rows, so they block the task. RESTRICT / NO ACTION references make the delete
     * fail instead, which rolls everything back.
     */
    List<String> cascadeBlockers(List<Node> nodes, Targets targets) {
        List<String> blockers = new ArrayList<>();
        for (Node n : nodes) {
            if (n.skipped()) continue;
            List<IncomingFk> incoming;
            try {
                incoming = incomingKeys(targets, n);
            } catch (ApiException e) {
                throw e;
            } catch (Exception e) {
                // Without the catalog, a cascade from another table cannot be ruled out: do not delete.
                blockers.add("The foreign keys that reference " + n.table() + " could not be read from the target's"
                        + " catalog (" + e.getMessage() + "), so cascading deletes from other tables cannot be ruled out.");
                continue;
            }
            for (IncomingFk fk : incoming) {
                String rule = switch (fk.deleteRule()) {
                    case DatabaseMetaData.importedKeyCascade -> "CASCADE";
                    case DatabaseMetaData.importedKeySetNull -> "SET NULL";
                    case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
                    default -> null;
                };
                if (rule == null || joinedOn(nodes, targets, n, fk)) continue;
                String line = fk.table() + " (" + String.join(", ", fk.columns()) + ") references " + n.table()
                        + " with ON DELETE " + rule + ". Deleting this entity's rows would "
                        + ("CASCADE".equals(rule) ? "also delete" : "change") + " rows of " + fk.table()
                        + " that are not part of the entity. Add " + fk.table() + " to the entity, joined on "
                        + String.join(", ", fk.columns()) + ", or change the rule on the target.";
                if (!blockers.contains(line)) blockers.add(line);
            }
        }
        return blockers;
    }

    /**
     * Foreign keys that reference a node's table. The table must be found in the catalog first (in the
     * node's schema, or the connection's current schema); an empty answer for a table the catalog does
     * not know would otherwise look like "no references".
     */
    private List<IncomingFk> incomingKeys(Targets targets, Node n) throws SQLException {
        Connection c = targets.connection(n);
        DatabaseMetaData md = c.getMetaData();
        PhysicalTable found = targets.physicalTable(n);
        {
            Map<String, IncomingFk> byName = new LinkedHashMap<>();
            try (ResultSet rs = md.getExportedKeys(found.catalog(), found.schema(), found.table())) {
                while (rs.next()) {
                    String fkTable = rs.getString("FKTABLE_NAME");
                    String fkSchema = rs.getString("FKTABLE_SCHEM");
                    String fkCatalog = rs.getString("FKTABLE_CAT");
                    String key = fkCatalog + "." + fkSchema + "." + fkTable + "." + rs.getString("FK_NAME");
                    IncomingFk fk = byName.computeIfAbsent(key, k -> {
                        try {
                            return new IncomingFk(fkTable, fkSchema, fkCatalog, new ArrayList<>(), new ArrayList<>(), rs.getShort("DELETE_RULE"));
                        } catch (SQLException e) {
                            throw new IllegalStateException(e.getMessage(), e);
                        }
                    });
                    fk.columns().add(rs.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT));
                    fk.parentColumns().add(rs.getString("PKCOLUMN_NAME").toLowerCase(Locale.ROOT));
                }
            }
            return new ArrayList<>(byName.values());
        }
    }

    /** True when an entity table is the referencing table and is joined to {@code parent} on exactly these columns. */
    private static boolean joinedOn(List<Node> nodes, Targets targets, Node parent, IncomingFk fk) {
        for (Node c : nodes) {
            if (c.skipped() || c.parent() == null || c.parent() != parent.index()) continue;
            if (!Objects.equals(targets.targetId(c), targets.targetId(parent))) continue;
            try {
                PhysicalTable physical = targets.physicalTable(c);
                if (!physical.equals(new PhysicalTable(blank(fk.catalog()), blank(fk.schema()), fk.table()))) continue;
            } catch (SQLException e) {
                continue; // A missing/ambiguous member is never proof that the referencing table is covered.
            }
            // Compare child -> parent column pairs: (a->x, b->y) is not the same join as (a->y, b->x).
            if (columnPairs(c.childColumns(), c.parentColumns()).equals(columnPairs(fk.columns(), fk.parentColumns()))) {
                return true;
            }
        }
        return false;
    }

    static Set<String> columnPairs(List<String> child, List<String> parent) {
        Set<String> pairs = new HashSet<>();
        for (int i = 0; i < child.size(); i++) {
            pairs.add(child.get(i).toLowerCase(Locale.ROOT) + "->" + (i < parent.size() ? parent.get(i).toLowerCase(Locale.ROOT) : "?"));
        }
        return pairs;
    }

    // ------------------------------------------------------------------ unresolved runs

    /**
     * Runs on this entity whose outcome is unknown (UNCERTAIN, or stopped while COMMITTING) and that wrote
     * to one of these targets. Another run could duplicate or undo what they did, so they must be
     * reconciled first.
     */
    List<String> unresolvedRunBlockers(Long entityId, Long currentRunId, Targets targets) {
        Set<String> mine = targets.physicalTargetKeys();
        List<String> blockers = new ArrayList<>();
        List<Map<String, Object>> open = jdbc.queryForList("""
                SELECT id, task_type AS "taskType", status, requested_by AS "requestedBy", target_ids AS "targetIds",
                       target_data_source_id AS "targetId", physical_targets_json AS "physicalTargets"
                  FROM be_entity_task_runs
                 WHERE entity_id = ? AND dry_run = FALSE AND status IN ('UNCERTAIN', 'COMMITTING') AND id <> ?
                 ORDER BY id
                """, entityId, currentRunId);
        for (Map<String, Object> r : open) {
            Set<Long> theirs = parseIds(r.get("targetIds"));
            if (theirs.isEmpty() && asLong(r.get("targetId")) != null) theirs.add(asLong(r.get("targetId")));
            Set<String> physical = physicalKeys(r.get("physicalTargets"));
            if (!physical.contains("*") && !mine.contains("*") && Collections.disjoint(physical, mine)) continue;
            blockers.add("Run #" + r.get("id") + " (" + r.get("taskType") + " by " + r.get("requestedBy") + ") is "
                    + r.get("status") + ": its commit on " + joinIds(new ArrayList<>(theirs)) + " did not confirm, so the"
                    + " target may or may not hold its changes. Connection aliases do not bypass this block. "
                    + ("COMMITTING".equals(r.get("status"))
                    ? "The worker may still be active; reconciliation is disabled until termination is verified."
                    : "Check the target and record the outcome (Reconcile) before running another task there."));
        }
        return blockers;
    }

    private void recordTargets(Long runId, Targets t) {
        jdbc.update("UPDATE be_entity_task_runs SET target_ids = ?, physical_targets_json = ? WHERE id = ?",
                joinIds(new ArrayList<>(t.byId.keySet())), write(t.physicalTargetKeys()), runId);
    }

    private void guardEnvironment(Long runId, Long id, io.forgetdm.environment.EnvironmentService.Action action,
                                  long count, Targets targets, List<Node> nodes) {
        if (environments == null) return; // Standalone unit fixtures; Spring always injects the guard.
        var routes=nodes.stream().filter(n->!n.skipped()).map(n->new io.forgetdm.environment.EnvironmentService.Route(
                n.role(),targets.targetId(n),targets.schema(n))).toList();
        var environment=environments.guardTargets(id,action,count,null,routes);
        targets.environmentId=id;
        targets.environmentRevision=environment==null?null:environment.revision();
        jdbc.update("UPDATE be_entity_task_runs SET environment_id=? WHERE id=?",id,runId);
    }

    private Set<String> physicalKeys(Object raw) {
        if (raw != null) try {
            Set<String> keys = json.readValue(String.valueOf(raw), new TypeReference<Set<String>>() {});
            if (keys != null && !keys.isEmpty() && keys.stream().allMatch(k -> "*".equals(k) || (k != null && k.matches("[a-f0-9]{64}"))))
                return keys;
        } catch (Exception ignored) { /* Older/unreadable runs block all targets of the entity. */ }
        return Set.of("*");
    }

    private static Set<Long> parseIds(Object raw) {
        Set<Long> ids = new LinkedHashSet<>();
        if (raw == null) return ids;
        for (String part : String.valueOf(raw).split(",")) {
            Long id = asLong(part.replace("#", "").trim());
            if (id != null) ids.add(id);
        }
        return ids;
    }

    /**
     * Record what an UNCERTAIN run actually did, after checking the target. Only the user who ran it or an
     * admin can do this. COMMITTING is never age-reconciled: a live worker can still commit. A crashed
     * worker needs operator recovery with verified termination, not a timeout-based UI override.
     */
    public Map<String, Object> reconcile(Long runId, ReconcileRequest req) {
        String outcome = req == null || req.outcome() == null ? "" : req.outcome().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("COMMITTED", "NOT_COMMITTED").contains(outcome)) {
            throw ApiException.bad("Outcome must be COMMITTED or NOT_COMMITTED.");
        }
        String note = req.note() == null ? null : blank(req.note());
        if (note == null) throw ApiException.bad("Say how the target was checked (for example, the rows found).");
        List<Map<String, Object>> found = jdbc.queryForList("""
                SELECT entity_id AS "entityId", status, requested_by AS "requestedBy", started_at AS "startedAt"
                  FROM be_entity_task_runs WHERE id = ?
                """, runId);
        if (found.isEmpty()) throw ApiException.notFound("Entity task run not found: " + runId);
        Map<String, Object> run = found.get(0);
        entities.getDetail(asLong(run.get("entityId")));
        AccessPrincipal principal = AccessContext.current().orElse(null);
        boolean admin = principal != null && principal.isAdmin();
        if (!admin && !currentUsername().equalsIgnoreCase(String.valueOf(run.get("requestedBy")))) {
            throw ApiException.forbidden("Only " + run.get("requestedBy") + " or an admin can reconcile run #" + runId + ".");
        }
        String status = String.valueOf(run.get("status"));
        if ("COMMITTING".equals(status)) {
            throw ApiException.conflict("Run #" + runId + " may still be committing. Its age does not prove worker termination."
                    + " Reconciliation is disabled; an operator must investigate a stopped worker before recovery.");
        } else if (!"UNCERTAIN".equals(status)) {
            throw ApiException.conflict("Run #" + runId + " is " + status + "; only UNCERTAIN runs need reconciling.");
        }
        int updated = jdbc.update("""
                UPDATE be_entity_task_runs SET status = 'RECONCILED', reconciled_outcome = ?, reconciled_by = ?,
                       reconciled_at = ?, reconcile_note = ?
                 WHERE id = ? AND status = 'UNCERTAIN'
                """, outcome, currentUsername(), Timestamp.from(Instant.now()), clip2000(note), runId);
        if (updated != 1) throw ApiException.conflict("Run #" + runId + " was reconciled by someone else.");
        safeAudit("BUSINESS_ENTITY_TASK_RECONCILE", "run=" + runId + " outcome=" + outcome);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", runId);
        out.put("status", "RECONCILED");
        out.put("outcome", outcome);
        return out;
    }

    // ------------------------------------------------------------------ previews and plans

    /**
     * The preview a run executes: same user, task, entity and capsule, still PLANNED, and recent.
     * Returns the preview row (its plan hash and version).
     */
    Map<String, Object> requirePreview(Long previewRunId, String type, Long entityId, Long instanceId, Integer versionNo) {
        if (previewRunId == null) {
            throw ApiException.bad("Preview the task first, then run it with the preview's previewRunId.");
        }
        List<Map<String, Object>> found = jdbc.queryForList("""
                SELECT id, entity_id AS "entityId", instance_id AS "instanceId", task_type AS "taskType", status,
                       dry_run AS "dryRun", version_no AS "versionNo", plan_hash AS "planHash",
                       requested_by AS "requestedBy", started_at AS "startedAt"
                  FROM be_entity_task_runs WHERE id = ?
                """, previewRunId);
        if (found.isEmpty()) throw ApiException.bad("Preview #" + previewRunId + " was not found. Preview again.");
        Map<String, Object> p = found.get(0);
        boolean sameTask = type.equals(p.get("taskType"))
                && (entityId == null || Objects.equals(entityId, asLong(p.get("entityId"))))
                && Objects.equals(instanceId, asLong(p.get("instanceId")))
                && (versionNo == null || Objects.equals(versionNo.longValue(), asLong(p.get("versionNo"))));
        if (!sameTask || !Boolean.TRUE.equals(p.get("dryRun"))) {
            throw ApiException.bad("Preview #" + previewRunId + " is not a preview of this task. Preview again.");
        }
        if (!currentUsername().equalsIgnoreCase(String.valueOf(p.get("requestedBy")))) {
            throw ApiException.forbidden("Preview #" + previewRunId + " belongs to another user. Preview the task yourself.");
        }
        if (!"PLANNED".equals(p.get("status"))) {
            throw ApiException.conflict("Preview #" + previewRunId + " is " + p.get("status")
                    + ("EXECUTED".equals(p.get("status")) ? " (already used)" : "") + ". Preview again.");
        }
        Instant started = p.get("startedAt") instanceof Timestamp ts ? ts.toInstant()
                : p.get("startedAt") instanceof java.time.OffsetDateTime odt ? odt.toInstant() : Instant.EPOCH;
        if (started.isBefore(Instant.now().minus(PREVIEW_TTL))) {
            throw ApiException.conflict("Preview #" + previewRunId + " is older than " + PREVIEW_TTL.toMinutes()
                    + " minutes. Preview again.");
        }
        return p;
    }

    /** Check the run matches its preview, then mark the preview used. Only one run can use a preview. */
    private void consumePreview(Map<String, Object> preview, String planHash) {
        Long id = asLong(preview.get("id"));
        if (!Objects.equals(planHash, preview.get("planHash"))) {
            throw ApiException.conflict("The settings, the capsule version or the entity's tables changed since preview #"
                    + id + ". Preview again.");
        }
        int used = jdbc.update("UPDATE be_entity_task_runs SET status = 'EXECUTED' WHERE id = ? AND status = 'PLANNED'", id);
        if (used != 1) throw ApiException.conflict("Preview #" + id + " was already used. Preview again.");
    }

    /** SHA-256 of everything the task would do: task, capsule version, targets, keys and the table graph. */
    String planHash(String type, Long entityId, Long instanceId, Integer versionNo, Integer copies, Boolean allowTruncated,
                    Long target, String schema, List<TargetRoute> routes, List<List<Object>> keys, List<Node> nodes,
                    Targets targets) {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("type", type);
        plan.put("entity", entityId);
        plan.put("instance", instanceId);
        plan.put("version", versionNo);
        plan.put("copies", copies);
        plan.put("allowTruncated", Boolean.TRUE.equals(allowTruncated));
        plan.put("target", target);
        plan.put("schema", blank(schema));
        List<String> r = new ArrayList<>();
        if (routes != null) for (TargetRoute route : routes) {
            if (route == null || route.sourceDataSourceId() == null || route.targetDataSourceId() == null) continue;
            r.add(route.sourceDataSourceId() + ">" + route.targetDataSourceId() + ":" + Objects.toString(blank(route.targetSchema()), ""));
        }
        Collections.sort(r);
        plan.put("routes", r);
        List<String> k = new ArrayList<>();
        if (keys != null) for (List<Object> tuple : keys) k.add(tupleKey(tuple));
        Collections.sort(k);
        plan.put("keys", k);
        List<String> g = new ArrayList<>();
        for (Node n : nodes) {
            // Where each table's rows actually go: the resolved data source, its connection, schema and table.
            DataSourceEntity ds = targets.target(n);
            String physical;
            try { physical = targets.physicalTable(n).toString(); }
            catch (SQLException e) { physical = "unresolved"; }
            g.add(n.memberId() + ":" + n.table() + ":" + n.schema() + ":" + n.parent() + ":" + n.parentColumns() + ":"
                    + n.childColumns() + ":" + (n.skipped() ? "skipped" : "") + " -> #" + targets.targetId(n) + " "
                    + (ds == null ? "" : ds.getJdbcUrl() + " " + ds.getUsername()) + " " + targets.schema(n) + "." + n.table() + " " + physical);
        }
        plan.put("graph", g);
        plan.put("physicalTargets", targets.physicalTargetKeys());
        plan.put("environmentId", targets.environmentId);
        plan.put("environmentRevision", targets.environmentRevision);
        return digest(write(plan));
    }

    private static String digest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Root key tuples with values converted to the root key columns' types, the way SQL binds them. */
    private List<List<Object>> normalizedKeys(Node root, Targets targets, List<Map<String, Object>> businessKeys) throws SQLException {
        List<Integer> types = targets.types(root, root.childColumns());
        List<List<Object>> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (List<Object> tuple : rootKeyTuples(root, businessKeys)) {
            List<Object> typed = new ArrayList<>();
            for (int i = 0; i < tuple.size(); i++) typed.add(coerce(tuple.get(i), types.get(i)));
            if (seen.add(tupleKey(typed))) out.add(typed);
        }
        return out;
    }

    // ------------------------------------------------------------------ run bookkeeping

    /** Commit all targets with the run marked COMMITTING, recording each target as it commits. */
    private void commitTracked(Long runId, Targets t) {
        jdbc.update("UPDATE be_entity_task_runs SET status = 'COMMITTING' WHERE id = ? AND status = 'RUNNING'", runId);
        t.commit(() -> jdbc.update("UPDATE be_entity_task_runs SET committed_targets = ? WHERE id = ?",
                clip(joinIds(t.committedTargets)), runId));
        try {
            jdbc.update("UPDATE be_entity_task_runs SET status = 'COMMITTED' WHERE id = ?", runId);
        } catch (RuntimeException ignored) {
            // the data is committed; the run stays COMMITTING (uncertain) and committed_targets says where
        }
    }

    /**
     * Steps after the commit (lineage, audit, history). They never turn a committed run into a failure:
     * if one fails, the run is reported as COMMITTED with the problem in its warnings.
     */
    private TaskResult afterCommit(Long runId, TaskResult result, String planHash, List<Runnable> steps) {
        List<String> notes = new ArrayList<>();
        for (Runnable step : steps) {
            try { step.run(); } catch (RuntimeException e) { notes.add("A step after the commit failed: " + e.getMessage()); }
        }
        TaskResult out = result;
        if (!notes.isEmpty()) {
            List<String> w = new ArrayList<>(result.warnings());
            w.addAll(notes);
            out = new TaskResult(result.runId(), result.taskType(), "COMMITTED", false,
                    result.message() + " The changes are committed, but the history is incomplete (see warnings).",
                    result.tables(), result.keyGroups(), w, result.blockers());
        }
        try {
            finishRun(runId, out, planHash);
        } catch (RuntimeException ignored) {
            // the run stays COMMITTED in the history
        }
        return out;
    }

    private void safeAudit(String action, String detail) {
        try { audit.log(currentUsername(), action, detail); } catch (RuntimeException ignored) { /* a preview needs no audit */ }
    }

    private static void refuseBlocked(List<String> blockers) {
        if (!blockers.isEmpty()) throw ApiException.conflict("The task is blocked: " + String.join(" ", blockers));
    }

    private static String previewMessage(List<String> blockers, String planned) {
        return blockers.isEmpty() ? planned : "Blocked: " + blockers.size() + " problem(s) must be fixed before this can run.";
    }

    // ------------------------------------------------------------------ DELETE task

    public TaskResult deleteFootprint(Long entityId, DeleteRequest req) {
        if (req == null || req.businessKeys() == null || req.businessKeys().isEmpty())
            throw ApiException.bad("Give at least one business key to delete.");
        if (req.businessKeys().size() > 1000) throw ApiException.bad("Delete at most 1,000 business keys per task.");
        boolean dryRun = req.dryRun() == null || req.dryRun();
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        Map<String, Object> preview = dryRun ? null : requirePreview(req.previewRunId(), "DELETE", entityId, null, null);
        Long runId = startRun(entityId, null, "DELETE", dryRun, req.targetDataSourceId(), null, null, req,
                dryRun ? null : req.previewRunId());
        try (Targets targets = new Targets(buildGraphUnchecked(detail), req.targetDataSourceId(), req.targetSchema(), req.routes())) {
            List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
            Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
            try {
                List<String> warnings = new ArrayList<>(warnings(nodes));
                recordTargets(runId, t);
                List<List<Object>> rootKeys = normalizedKeys(nodes.get(0), t, req.businessKeys());
                guardEnvironment(runId,req.environmentId(),io.forgetdm.environment.EnvironmentService.Action.DELETE,rootKeys.size(),t,nodes);
                String hash = planHash("DELETE", entityId, null, null, null, null, req.targetDataSourceId(),
                        req.targetSchema(), req.routes(), rootKeys, nodes, t);
                guardReservations(entityId, rootKeys, nodes.get(0), t);
                List<String> blockers = new ArrayList<>(unresolvedRunBlockers(entityId, runId, t));
                blockers.addAll(cascadeBlockers(nodes, t));
                Footprint footprint = readFootprint(nodes, t, rootKeys);
                if (dryRun) {
                    List<Map<String, Object>> tables = new ArrayList<>();
                    for (Node n : nodes) tables.add(tableLine(n, t, footprint.counts().get(n.index()), null, null));
                    TaskResult result = new TaskResult(runId, "DELETE", blockers.isEmpty() ? "PLANNED" : "BLOCKED", true,
                            previewMessage(blockers, "Preview: " + sum(footprint.counts()) + " row(s) in "
                                    + footprint.counts().size() + " table(s) would be deleted."),
                            tables, List.of(), warnings, blockers);
                    finishRun(runId, result, hash);
                    safeAudit("BUSINESS_ENTITY_DELETE_PLAN", "entity=" + entityId + " run=" + runId + " keys=" + rootKeys.size());
                    return result;
                }
                refuseBlocked(blockers);
                consumePreview(preview, hash);
                Map<Integer, Long> deleted = deleteRows(nodes, t, rootKeys, footprint);
                List<Map<String, Object>> tables = new ArrayList<>();
                for (Node n : nodes) tables.add(tableLine(n, t, footprint.counts().get(n.index()), deleted.get(n.index()), null));
                commitTracked(runId, t);
                TaskResult result = new TaskResult(runId, "DELETE", "SUCCEEDED", false,
                        "Deleted " + sum(deleted) + " row(s) for " + rootKeys.size() + " business key(s).",
                        tables, List.of(), warnings, List.of());
                return afterCommit(runId, result, hash, List.of(
                        () -> audit.log(currentUsername(), "BUSINESS_ENTITY_DELETE",
                                "entity=" + entityId + " run=" + runId + " keys=" + rootKeys.size())));
            } finally {
                if (t != targets) t.close();
            }
        } catch (RuntimeException | SQLException e) {
            throw fail(runId, e);
        }
    }

    // ------------------------------------------------------------------ RELOAD task

    public TaskResult reloadVersion(Long instanceId, int versionNo, ReloadRequest req) {
        if (req == null) throw ApiException.bad("Choose a target data source.");
        boolean dryRun = req.dryRun() == null || req.dryRun();
        BusinessEntityCapsuleService.ProvisionSource source = capsules.provisionSource(instanceId, versionNo);
        Long entityId = source.instance().getEntityId();
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        Map<String, Object> businessKey = readMap(source.instance().getBusinessKeyJson());
        Map<String, Object> preview = dryRun ? null : requirePreview(req.previewRunId(), "RELOAD", entityId, instanceId, versionNo);
        Long runId = startRun(entityId, instanceId, "RELOAD", dryRun, req.targetDataSourceId(), versionNo, null, req,
                dryRun ? null : req.previewRunId());
        try (Targets targets = new Targets(buildGraphUnchecked(detail), req.targetDataSourceId(), req.targetSchema(), req.routes())) {
            List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
            Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
            try {
                recordTargets(runId, t);
                List<String> warnings = new ArrayList<>(warnings(nodes));
                List<String> blockers = new ArrayList<>(unresolvedRunBlockers(entityId, runId, t));
                // Reload deletes before it inserts, so every table must have a complete, restorable fragment.
                Map<Integer, List<Map<String, Object>>> rows = fragmentRows(nodes, source.fragments(), warnings, blockers, versionNo);
                List<List<Object>> rootKeys = normalizedKeys(nodes.get(0), t, List.of(businessKey));
                guardEnvironment(runId,req.environmentId(),io.forgetdm.environment.EnvironmentService.Action.LOAD,rootKeys.size(),t,nodes);
                if(environments!=null && req.environmentId()!=null)
                    environments.authorize(req.environmentId(),io.forgetdm.environment.EnvironmentService.Action.DELETE,rootKeys.size(),null);
                String hash = planHash("RELOAD", entityId, instanceId, versionNo, null, null, req.targetDataSourceId(),
                        req.targetSchema(), req.routes(), rootKeys, nodes, t);
                guardReservations(entityId, rootKeys, nodes.get(0), t);
                blockers.addAll(cascadeBlockers(nodes, t));
                blockers.addAll(identityBlockers(nodes, t, rows, true));
                Footprint footprint = readFootprint(nodes, t, rootKeys);
                if (dryRun) {
                    List<Map<String, Object>> tables = new ArrayList<>();
                    for (Node n : nodes) {
                        Map<String, Object> line = tableLine(n, t, footprint.counts().get(n.index()), null, null);
                        line.put("versionRows", rows.getOrDefault(n.index(), List.of()).size());
                        tables.add(line);
                    }
                    TaskResult result = new TaskResult(runId, "RELOAD", blockers.isEmpty() ? "PLANNED" : "BLOCKED", true,
                            previewMessage(blockers, "Preview: would replace " + sum(footprint.counts()) + " row(s) with "
                                    + countRows(rows) + " row(s) from v" + versionNo + "."),
                            tables, List.of(), warnings, blockers);
                    finishRun(runId, result, hash);
                    safeAudit("BUSINESS_ENTITY_RELOAD_PLAN", "instance=" + instanceId + " version=" + versionNo + " run=" + runId);
                    return result;
                }
                refuseBlocked(blockers);
                consumePreview(preview, hash);
                Map<Integer, Long> deleted = deleteRows(nodes, t, rootKeys, footprint);
                Map<Integer, Long> inserted = new HashMap<>();
                for (Node n : nodes) {
                    List<Map<String, Object>> tableRows = rows.getOrDefault(n.index(), List.of());
                    if (!n.skipped() && !tableRows.isEmpty()) inserted.put(n.index(), insertRows(t, n, tableRows));
                }
                List<Map<String, Object>> tables = new ArrayList<>();
                for (Node n : nodes) {
                    Map<String, Object> line = tableLine(n, t, footprint.counts().get(n.index()),
                            deleted.get(n.index()), inserted.getOrDefault(n.index(), 0L));
                    line.put("versionRows", rows.getOrDefault(n.index(), List.of()).size());
                    tables.add(line);
                }
                commitTracked(runId, t);
                TaskResult result = new TaskResult(runId, "RELOAD", "SUCCEEDED", false,
                        "Reloaded v" + versionNo + ": deleted " + sum(deleted) + " row(s), inserted " + sum(inserted) + ".",
                        tables, List.of(), warnings, List.of());
                return afterCommit(runId, result, hash, List.of(
                        () -> capsules.recordLineage(instanceId, "RELOADED", Map.of("version", versionNo, "runId", runId,
                                "targetDataSourceId", String.valueOf(req.targetDataSourceId()))),
                        () -> audit.log(currentUsername(), "BUSINESS_ENTITY_RELOAD",
                                "instance=" + instanceId + " version=" + versionNo + " run=" + runId)));
            } finally {
                if (t != targets) t.close();
            }
        } catch (RuntimeException | SQLException e) {
            throw fail(runId, e);
        }
    }

    // ------------------------------------------------------------------ CLONE task

    /** A set of columns that hold the same identifier (a key and every column that refers to it). */
    record KeyGroup(String name, List<Map.Entry<Integer, String>> columns, String origin) {}

    public TaskResult clone(Long instanceId, CloneRequest req) {
        if (req == null) throw ApiException.bad("Choose a target data source and the number of copies.");
        int copies = req.copies() == null ? 1 : req.copies();
        if (copies < 1 || copies > MAX_COPIES) throw ApiException.bad("Copies must be between 1 and " + MAX_COPIES + ".");
        boolean dryRun = req.dryRun() == null || req.dryRun();
        Integer version = req.versionNo();
        Map<String, Object> preview = null;
        if (!dryRun) {
            // The run clones exactly the version that was previewed, even if a newer version exists now.
            // (the entity is checked through the plan hash, which includes it)
            preview = requirePreview(req.previewRunId(), "CLONE", null, instanceId, req.versionNo());
            version = asLong(preview.get("versionNo")) == null ? null : asLong(preview.get("versionNo")).intValue();
        }
        BusinessEntityCapsuleService.ProvisionSource source = capsules.provisionSource(instanceId, version);
        Long entityId = source.instance().getEntityId();
        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
        Long runId = startRun(entityId, instanceId, "CLONE", dryRun, req.targetDataSourceId(), source.versionNo(), copies, req,
                dryRun ? null : req.previewRunId());
        try (Targets targets = new Targets(buildGraphUnchecked(detail), req.targetDataSourceId(), req.targetSchema(), req.routes())) {
            List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
            Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
            try {
                recordTargets(runId, t);
                List<String> warnings = new ArrayList<>(warnings(nodes));
                List<String> blockers = new ArrayList<>(unresolvedRunBlockers(entityId, runId, t));
                if (Boolean.TRUE != req.allowTruncated()) {
                    for (BeEntityFragmentEntity f : source.fragments()) {
                        if (f.isTruncated()) {
                            blockers.add("The capsule's " + f.getTableName() + " fragment was cut off at the capture limit,"
                                    + " so a clone would be incomplete. Tick 'allow incomplete' to clone it anyway.");
                        }
                    }
                }
                Map<Integer, List<Map<String, Object>>> rows = fragmentRows(nodes, source.fragments(), warnings, null, source.versionNo());
                if (rows.getOrDefault(0, List.of()).isEmpty())
                    throw ApiException.bad("The capsule has no stored rows for the root table " + nodes.get(0).table() + ".");
                long perCopy = countRows(rows);
                guardEnvironment(runId,req.environmentId(),io.forgetdm.environment.EnvironmentService.Action.CLONE,
                        (long) rows.getOrDefault(0,List.of()).size()*copies,t,nodes);
                if (perCopy * copies > MAX_CLONE_ROWS) {
                    throw ApiException.bad(copies + " copies of " + perCopy + " rows is more than " + MAX_CLONE_ROWS
                            + " rows. Use fewer copies.");
                }
                String hash = planHash("CLONE", entityId, instanceId, source.versionNo(), copies, req.allowTruncated(),
                        req.targetDataSourceId(), req.targetSchema(), req.routes(), null, nodes, t);
                blockers.addAll(identityBlockers(nodes, t, rows, false));
                List<KeyGroup> groups = keyGroups(nodes, t, warnings);
                Map<String, Map<String, Object>> distinctByGroup = new LinkedHashMap<>();
                for (KeyGroup g : groups) distinctByGroup.put(g.name(), distinctValues(g, rows));

                if (dryRun) {
                    List<Map<String, Object>> groupLines = new ArrayList<>();
                    for (KeyGroup g : groups) {
                        Map<String, Object> line = groupLine(g, nodes, distinctByGroup.get(g.name()).size());
                        line.put("nextValueFrom", previewStart(g, nodes, t, distinctByGroup.get(g.name())));
                        groupLines.add(line);
                    }
                    TaskResult result = new TaskResult(runId, "CLONE", blockers.isEmpty() ? "PLANNED" : "BLOCKED", true,
                            previewMessage(blockers, "Preview: " + copies + " cop" + (copies == 1 ? "y" : "ies") + " of v"
                                    + source.versionNo() + ", " + perCopy + " row(s) each; " + groups.size()
                                    + " key group(s) get new values."),
                            cloneTables(nodes, t, rows, copies, null), groupLines, warnings, blockers);
                    finishRun(runId, result, hash);
                    safeAudit("BUSINESS_ENTITY_CLONE_PLAN", "instance=" + instanceId + " copies=" + copies + " run=" + runId);
                    return result;
                }
                refuseBlocked(blockers);
                consumePreview(preview, hash);

                List<Map<String, Object>> groupLines = new ArrayList<>();
                Map<String, List<Map<String, Object>>> assigned = new HashMap<>(); // group -> per copy: source -> new
                for (KeyGroup g : groups) {
                    Map<String, Object> distinct = distinctByGroup.get(g.name());
                    assigned.put(g.name(), allocate(g, nodes, t, distinct, copies));
                    groupLines.add(groupLine(g, nodes, distinct.size()));
                }
                Map<Integer, Map<String, String>> groupOfColumn = new HashMap<>();
                for (KeyGroup g : groups) for (Map.Entry<Integer, String> col : g.columns())
                    groupOfColumn.computeIfAbsent(col.getKey(), k -> new HashMap<>()).put(col.getValue(), g.name());
                Map<Integer, Long> inserted = new HashMap<>();
                for (Node n : nodes) {
                    List<Map<String, Object>> tableRows = rows.getOrDefault(n.index(), List.of());
                    if (n.skipped() || tableRows.isEmpty()) continue;
                    Map<String, String> replace = groupOfColumn.getOrDefault(n.index(), Map.of());
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (int copy = 0; copy < copies; copy++) {
                        for (Map<String, Object> row : tableRows) {
                            Map<String, Object> copyRow = new LinkedHashMap<>(row);
                            for (Map.Entry<String, String> r : replace.entrySet()) {
                                Object old = row.get(r.getKey());
                                if (old == null) continue;
                                Object fresh = assigned.get(r.getValue()).get(copy).get(String.valueOf(old));
                                if (fresh == null) {
                                    throw new IllegalStateException("No new value for " + n.table() + "." + r.getKey() + " = " + old);
                                }
                                copyRow.put(r.getKey(), fresh);
                            }
                            out.add(copyRow);
                        }
                    }
                    inserted.put(n.index(), insertRows(t, n, out));
                }
                // The report is stored before the commit, so committed data always has its report.
                saveMappings(runId, assigned);
                commitTracked(runId, t);
                TaskResult result = new TaskResult(runId, "CLONE", "SUCCEEDED", false,
                        "Cloned " + copies + " cop" + (copies == 1 ? "y" : "ies") + " of v" + source.versionNo()
                                + ": inserted " + sum(inserted) + " row(s).",
                        cloneTables(nodes, t, rows, copies, inserted), groupLines, warnings, List.of());
                int cloneVersion = source.versionNo();
                return afterCommit(runId, result, hash, List.of(
                        () -> capsules.recordLineage(instanceId, "CLONED", Map.of("copies", copies, "runId", runId,
                                "version", cloneVersion, "targetDataSourceId", String.valueOf(req.targetDataSourceId()))),
                        () -> audit.log(currentUsername(), "BUSINESS_ENTITY_CLONE",
                                "instance=" + instanceId + " copies=" + copies + " run=" + runId)));
            } finally {
                if (t != targets) t.close();
            }
        } catch (RuntimeException | SQLException e) {
            throw fail(runId, e);
        }
    }

    private List<Map<String, Object>> cloneTables(List<Node> nodes, Targets t, Map<Integer, List<Map<String, Object>>> rows,
                                                  int copies, Map<Integer, Long> inserted) {
        List<Map<String, Object>> tables = new ArrayList<>();
        for (Node n : nodes) {
            Map<String, Object> line = tableLine(n, t, null, null, inserted == null ? null : inserted.getOrDefault(n.index(), 0L));
            int per = rows.getOrDefault(n.index(), List.of()).size();
            line.put("rowsPerCopy", per);
            line.put("rowsToInsert", (long) per * copies);
            tables.add(line);
        }
        return tables;
    }

    /**
     * Key groups: the root key, every column joined to it through a relationship (union of the
     * parent/child column pairs), and each table's own primary key when no group covers it yet.
     */
    List<KeyGroup> keyGroups(List<Node> nodes, Targets targets, List<String> warnings) {
        Map<String, String> parent = new LinkedHashMap<>();
        Function<String, String> find = new Function<>() {
            @Override public String apply(String x) {
                String p = parent.get(x);
                if (p == null || p.equals(x)) return x;
                String r = apply(p);
                parent.put(x, r);
                return r;
            }
        };
        java.util.function.BiConsumer<String, String> union = (a, b) -> {
            parent.putIfAbsent(a, a);
            parent.putIfAbsent(b, b);
            String ra = find.apply(a), rb = find.apply(b);
            if (!ra.equals(rb)) parent.put(rb, ra); // the earlier (parent-side) column names the group
        };
        Map<String, String> origin = new HashMap<>();
        Node root = nodes.get(0);
        for (String col : root.childColumns()) { String id = cell(root.index(), col); parent.putIfAbsent(id, id); origin.putIfAbsent(id, "Root key"); }
        for (Node n : nodes) {
            if (n.skipped() || n.parent() == null) continue;
            for (int i = 0; i < n.childColumns().size(); i++) {
                String p = cell(n.parent(), n.parentColumns().get(i));
                union.accept(p, cell(n.index(), n.childColumns().get(i)));
                origin.putIfAbsent(find.apply(p), "Relationship key");
            }
        }
        for (Node n : nodes) {
            if (n.skipped()) continue;
            List<String> pk = primaryKey(targets, n);
            if (pk.isEmpty()) continue;
            boolean covered = pk.stream().anyMatch(col -> parent.containsKey(cell(n.index(), col)));
            if (covered) continue;
            String first = pk.get(0);
            String id = cell(n.index(), first);
            parent.putIfAbsent(id, id);
            origin.putIfAbsent(id, "Primary key of " + n.table());
            if (pk.size() > 1) {
                warnings.add(n.table() + " has a composite primary key; only " + first + " gets new values in each copy.");
            }
        }
        Map<String, List<Map.Entry<Integer, String>>> members = new LinkedHashMap<>();
        for (String id : parent.keySet()) {
            String rootId = find.apply(id);
            int bar = id.indexOf('|');
            members.computeIfAbsent(rootId, k -> new ArrayList<>())
                    .add(Map.entry(Integer.parseInt(id.substring(0, bar)), id.substring(bar + 1)));
        }
        List<KeyGroup> groups = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Map.Entry<String, List<Map.Entry<Integer, String>>> e : members.entrySet()) {
            int bar = e.getKey().indexOf('|');
            Node owner = nodes.get(Integer.parseInt(e.getKey().substring(0, bar)));
            // Named by the owner's target schema, table and column, so accounts.account_id in two schemas
            // are two groups with two sequences. A name used twice in one task gets the member id.
            String schema = blank(targets.schema(owner));
            String name = ((schema == null ? "" : schema + ".") + owner.table() + "." + e.getKey().substring(bar + 1))
                    .toLowerCase(Locale.ROOT);
            if (!used.add(name)) {
                name = name + "#" + owner.memberId();
                used.add(name);
            }
            groups.add(new KeyGroup(name, e.getValue(), origin.getOrDefault(e.getKey(), "Key")));
        }
        return groups;
    }

    private static String cell(int node, String column) { return node + "|" + column.toLowerCase(Locale.ROOT); }

    private List<String> primaryKey(Targets targets, Node n) {
        try {
            DatabaseMetaData md = targets.connection(n).getMetaData();
            for (String table : nameVariants(n.table())) {
                TreeMap<Integer, String> ordered = new TreeMap<>();
                try (ResultSet rs = md.getPrimaryKeys(null, schemaVariant(targets.schema(n), table), table)) {
                    while (rs.next()) ordered.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                }
                if (!ordered.isEmpty()) return new ArrayList<>(ordered.values());
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception ignored) {
            // without metadata the table keeps its own key values; the insert reports any clash
        }
        return List.of();
    }

    /** Distinct source values of a group, keyed by their text form (so 42 and "42" are one key). */
    private static Map<String, Object> distinctValues(KeyGroup g, Map<Integer, List<Map<String, Object>>> rows) {
        Map<String, Object> distinct = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> col : g.columns()) {
            for (Map<String, Object> row : rows.getOrDefault(col.getKey(), List.of())) {
                Object v = row.get(col.getValue());
                if (v != null) distinct.putIfAbsent(String.valueOf(v), v);
            }
        }
        return distinct;
    }

    /**
     * New values for every copy. A shared counter starts above both the stored high-water mark and
     * the highest value already in the target; each value keeps its shape (prefix, zero padding,
     * suffix, number or text) and is checked against every column of the group before use.
     */
    List<Map<String, Object>> allocate(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct, int copies)
            throws SQLException {
        Long targetId = targets.targetId(nodes.get(g.columns().get(0).getKey()));
        List<Map<String, Object>> perCopy = new ArrayList<>();
        for (int i = 0; i < copies; i++) perCopy.add(new LinkedHashMap<>());
        if (distinct.isEmpty()) return perCopy;
        List<String> sources = new ArrayList<>(distinct.keySet());
        long need = (long) sources.size() * copies;
        IdentitySequence sequence = groupSequence(g, nodes, targets);
        if (sequence != null) return allocateFromSequence(g, nodes, targets, distinct, sources, copies, sequence);
        long targetMax = targetMaxNumber(g, nodes, targets);
        for (int attempt = 0; attempt < 8; attempt++) {
            long highWater = readHighWater(g.name(), targetId);
            long counter = Math.max(highWater, targetMax);
            for (Map<String, Object> m : perCopy) m.clear();
            ArrayDeque<int[]> open = new ArrayDeque<>();
            for (int c = 0; c < copies; c++) for (int i = 0; i < sources.size(); i++) open.add(new int[]{c, i});
            long drawn = 0;
            while (!open.isEmpty()) {
                List<int[]> slots = new ArrayList<>();
                List<Object> values = new ArrayList<>();
                while (slots.size() < IN_CHUNK && !open.isEmpty()) {
                    int[] slot = open.poll();
                    slots.add(slot);
                    values.add(shape(distinct.get(sources.get(slot[1])), ++counter));
                }
                drawn += values.size();
                if (drawn > need * 4 + 10_000)
                    throw ApiException.conflict("Could not find free key values for " + g.name() + " in the target.");
                Set<String> taken = existingValues(g, nodes, targets, values);
                for (int k = 0; k < slots.size(); k++) {
                    if (taken.contains(String.valueOf(values.get(k)))) { open.add(slots.get(k)); continue; }
                    perCopy.get(slots.get(k)[0]).put(sources.get(slots.get(k)[1]), values.get(k));
                }
            }
            if (bumpHighWater(g.name(), targetId, highWater, counter)) return perCopy;
            // another task moved the high-water mark meanwhile: allocate again above it
        }
        throw ApiException.conflict("Key values for " + g.name() + " are being allocated by another task. Try again.");
    }

    /**
     * Values drawn with nextval from the identity column's own sequence: other sessions using the same
     * sequence can never be handed the same values, so the application's own inserts cannot collide with
     * cloned keys. Values already present in the target are skipped.
     */
    private List<Map<String, Object>> allocateFromSequence(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct,
                                                           List<String> sources, int copies, IdentitySequence sequence) throws SQLException {
        List<Map<String, Object>> perCopy = new ArrayList<>();
        for (int i = 0; i < copies; i++) perCopy.add(new LinkedHashMap<>());
        Connection c = targets.connection(sequence.owner());
        requireSafeSequence(c, sequence.name());
        ArrayDeque<int[]> open = new ArrayDeque<>();
        for (int k = 0; k < copies; k++) for (int i = 0; i < sources.size(); i++) open.add(new int[]{k, i});
        long need = (long) sources.size() * copies;
        long drawn = 0;
        while (!open.isEmpty()) {
            List<int[]> slots = new ArrayList<>();
            while (slots.size() < IN_CHUNK && !open.isEmpty()) slots.add(open.poll());
            List<Long> numbers = drawSequence(c, sequence.name(), slots.size());
            List<Object> values = new ArrayList<>();
            for (int k = 0; k < slots.size(); k++) values.add(shape(distinct.get(sources.get(slots.get(k)[1])), numbers.get(k)));
            drawn += values.size();
            if (drawn > need * 4 + 10_000)
                throw ApiException.conflict("Could not find free key values for " + g.name() + " in sequence " + sequence + ".");
            Set<String> taken = existingValues(g, nodes, targets, values);
            for (int k = 0; k < slots.size(); k++) {
                if (taken.contains(String.valueOf(values.get(k)))) { open.add(slots.get(k)); continue; }
                perCopy.get(slots.get(k)[0]).put(sources.get(slots.get(k)[1]), values.get(k));
            }
        }
        return perCopy;
    }

    /** The PostgreSQL sequence of the first identity column in a group, or null. */
    record IdentitySequence(Node owner, String name) {}

    private IdentitySequence groupSequence(KeyGroup g, List<Node> nodes, Targets targets) throws SQLException {
        for (Map.Entry<Integer, String> col : g.columns()) {
            Node n = nodes.get(col.getKey());
            if (!targets.identity(n).contains(col.getValue())) continue;
            Connection c = targets.connection(n);
            if (!isPostgres(c)) return null; // blocked earlier by identityBlockers
            String name = pgSequence(c, targets, n, col.getValue());
            return name == null ? null : new IdentitySequence(n, name);
        }
        return null;
    }

    /** A new value with the same shape as the old one: 10025 → 10026, "CUST-00042" → "CUST-00107". */
    static Object shape(Object source, long n) {
        if (source instanceof BigDecimal) return BigDecimal.valueOf(n);
        if (source instanceof BigInteger) return BigInteger.valueOf(n);
        if (source instanceof Integer) {
            if (n > Integer.MAX_VALUE) throw ApiException.bad("New key " + n + " does not fit an integer column.");
            return (int) n;
        }
        if (source instanceof Number) return n;
        String text = String.valueOf(source);
        Matcher m = KEY_SHAPE.matcher(text);
        if (m.matches()) {
            String digits = Long.toString(n);
            int width = m.group(2).length();
            if (digits.length() < width) digits = "0".repeat(width - digits.length()) + digits;
            return m.group(1) + digits + m.group(3);
        }
        return text + "-" + n;
    }

    private static long numberPart(Object value) {
        if (value == null) return 0;
        if (value instanceof Number num) return num.longValue();
        Matcher m = Pattern.compile("(\\d+)(?!.*\\d)").matcher(String.valueOf(value));
        if (!m.find()) return 0;
        String digits = m.group(1);
        if (digits.length() > 18) return 0;
        return Long.parseLong(digits);
    }

    private long targetMaxNumber(KeyGroup g, List<Node> nodes, Targets targets) throws SQLException {
        long max = 0;
        for (Map.Entry<Integer, String> col : g.columns()) {
            Node n = nodes.get(col.getKey());
            Connection c = targets.connection(n);
            String sql = "SELECT MAX(" + BusinessEntitySql.identifier(c, col.getValue()) + ") FROM "
                    + BusinessEntitySql.name(c, targets.schema(n), n.table());
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
                if (rs.next()) max = Math.max(max, numberPart(rs.getObject(1)));
            }
        }
        return max;
    }

    private Object previewStart(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct) throws SQLException {
        if (distinct.isEmpty()) return null;
        IdentitySequence sequence = groupSequence(g, nodes, targets);
        if (sequence != null) return "next values of " + sequence.name() + " on target #" + targets.targetId(sequence.owner());
        Long targetId = targets.targetId(nodes.get(g.columns().get(0).getKey()));
        long start = Math.max(readHighWater(g.name(), targetId), targetMaxNumber(g, nodes, targets)) + 1;
        return shape(distinct.values().iterator().next(), start);
    }

    private Set<String> existingValues(KeyGroup g, List<Node> nodes, Targets targets, List<Object> values) throws SQLException {
        Set<String> taken = new HashSet<>();
        for (Map.Entry<Integer, String> col : g.columns()) {
            Node n = nodes.get(col.getKey());
            Connection c = targets.connection(n);
            String column = BusinessEntitySql.identifier(c, col.getValue());
            String sql = "SELECT " + column + " FROM " + BusinessEntitySql.name(c, targets.schema(n), n.table())
                    + " WHERE " + column + " IN (" + String.join(",", Collections.nCopies(values.size(), "?")) + ")";
            Integer type = targets.types(n).get(col.getValue());
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < values.size(); i++) ps.setObject(i + 1, coerce(values.get(i), type));
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) taken.add(String.valueOf(rs.getObject(1))); }
            }
        }
        return taken;
    }

    private long readHighWater(String group, Long targetId) {
        List<Long> found = jdbc.queryForList(
                "SELECT high_water FROM be_key_sequences WHERE group_name = ? AND target_data_source_id = ?",
                Long.class, group, targetId);
        if (!found.isEmpty()) return found.get(0);
        try {
            jdbc.update("INSERT INTO be_key_sequences (group_name, target_data_source_id, high_water, updated_at) VALUES (?, ?, 0, ?)",
                    group, targetId, Timestamp.from(Instant.now()));
        } catch (DuplicateKeyException ignored) {
            // created by a concurrent task
        }
        return jdbc.queryForObject("SELECT high_water FROM be_key_sequences WHERE group_name = ? AND target_data_source_id = ?",
                Long.class, group, targetId);
    }

    private boolean bumpHighWater(String group, Long targetId, long expected, long next) {
        return jdbc.update("UPDATE be_key_sequences SET high_water = ?, updated_at = ? "
                        + "WHERE group_name = ? AND target_data_source_id = ? AND high_water = ?",
                next, Timestamp.from(Instant.now()), group, targetId, expected) == 1;
    }

    private void saveMappings(Long runId, Map<String, List<Map<String, Object>>> assigned) {
        List<Object[]> batch = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> g : assigned.entrySet()) {
            for (int copy = 0; copy < g.getValue().size(); copy++) {
                for (Map.Entry<String, Object> m : g.getValue().get(copy).entrySet()) {
                    batch.add(new Object[]{runId, g.getKey(), copy + 1, clip(m.getKey()), clip(String.valueOf(m.getValue()))});
                }
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO be_key_mappings (run_id, group_name, copy_no, source_value, target_value) VALUES (?, ?, ?, ?, ?)", batch);
        }
    }

    // ------------------------------------------------------------------ history and report

    public List<Map<String, Object>> runs(Long entityId) {
        entities.getDetail(entityId);
        List<Map<String, Object>> list = jdbc.queryForList("""
                SELECT id, entity_id AS "entityId", instance_id AS "instanceId", task_type AS "taskType", status,
                       dry_run AS "dryRun", target_data_source_id AS "targetDataSourceId", version_no AS "versionNo",
                       copies, message, requested_by AS "requestedBy", started_at AS "startedAt", finished_at AS "finishedAt",
                       target_ids AS "targetIds", reconciled_outcome AS "reconciledOutcome", reconciled_by AS "reconciledBy",
                       reconcile_note AS "reconcileNote"
                  FROM be_entity_task_runs WHERE entity_id = ? ORDER BY id DESC
                """, entityId);
        return list.size() > 100 ? list.subList(0, 100) : list;
    }

    /**
     * The ID replacement report. It exposes capsule keys and the target keys they became, so it needs
     * the same access as the capsule (READ grant) and visibility of every target the run wrote to.
     */
    public Map<String, Object> keyMappings(Long runId) {
        List<Map<String, Object>> run = jdbc.queryForList("""
                SELECT entity_id AS "entityId", instance_id AS "instanceId", task_type AS "taskType", status,
                       target_data_source_id AS "targetId", request_json AS "request", target_ids AS "targetIds",
                       reconciled_outcome AS "reconciledOutcome"
                  FROM be_entity_task_runs WHERE id = ?
                """, runId);
        if (run.isEmpty()) throw ApiException.notFound("Entity task run not found: " + runId);
        entities.getDetail(((Number) run.get(0).get("entityId")).longValue());
        Long instanceId = asLong(run.get(0).get("instanceId"));
        if (instanceId != null) capsules.assertReadable(instanceId);
        Set<Long> targetIds = new LinkedHashSet<>();
        if (asLong(run.get(0).get("targetId")) != null) targetIds.add(asLong(run.get(0).get("targetId")));
        targetIds.addAll(parseIds(run.get(0).get("targetIds")));
        try {
            Map<String, Object> request = json.readValue(String.valueOf(run.get(0).get("request")),
                    new TypeReference<LinkedHashMap<String, Object>>() {});
            if (request.get("routes") instanceof List<?> routes) for (Object r : routes) {
                if (r instanceof Map<?, ?> m && asLong(m.get("targetDataSourceId")) != null) targetIds.add(asLong(m.get("targetDataSourceId")));
            }
        } catch (Exception ignored) {
            // an unreadable request adds no route targets
        }
        for (Long id : targetIds) dataSources.get(id);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT group_name AS "group", copy_no AS "copy", source_value AS "oldValue", target_value AS "newValue"
                  FROM be_key_mappings WHERE run_id = ? ORDER BY group_name, copy_no, id
                """, runId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", runId);
        out.put("taskType", run.get(0).get("taskType"));
        out.put("status", run.get(0).get("status"));
        out.put("reconciledOutcome", run.get(0).get("reconciledOutcome"));
        out.put("mappings", rows);
        return out;
    }

    // ------------------------------------------------------------------ shared helpers

    /**
     * Rows per node from capsule fragments. Only MASKED fragments carry rows. With {@code blockers}
     * (reload, which deletes before it inserts) a missing, reference-only or truncated fragment blocks
     * the task, because its table would be emptied and not fully restored; without (clone) it is a warning.
     */
    private Map<Integer, List<Map<String, Object>>> fragmentRows(List<Node> nodes, List<BeEntityFragmentEntity> fragments,
                                                                List<String> warnings, List<String> blockers, int versionNo) {
        boolean reload = blockers != null;
        Map<Long, BeEntityFragmentEntity> byMember = new HashMap<>();
        for (BeEntityFragmentEntity f : fragments) if (f.getMemberId() != null) byMember.put(f.getMemberId(), f);
        Map<Integer, List<Map<String, Object>>> rows = new HashMap<>();
        for (Node n : nodes) {
            if (n.skipped()) continue;
            BeEntityFragmentEntity f = byMember.get(n.memberId());
            if (f == null) {
                if (reload) blockers.add(n.table() + ": v" + versionNo + " has no stored rows for this table (it was not"
                        + " part of the entity when the version was captured). Reload would delete its rows and not restore them."
                        + " Capture a new version first.");
                else warnings.add(n.table() + ": the capsule version has no fragment for this table.");
                continue;
            }
            if (!"MASKED".equalsIgnoreCase(f.getFragmentType()) || f.getPayloadJson() == null) {
                if (reload) blockers.add(n.table() + ": v" + versionNo + " stores this table as " + f.getFragmentType()
                        + " (no rows). Reload would delete its rows and not restore them.");
                else warnings.add(n.table() + ": fragment is " + f.getFragmentType() + ", so it has no stored rows to copy.");
                continue;
            }
            if (reload && f.isTruncated()) {
                blockers.add(n.table() + ": v" + versionNo + " holds only part of this table's rows (cut off at the capture"
                        + " limit). Reload would delete all of them and restore only part.");
                continue;
            }
            try {
                List<Map<String, Object>> parsed = json.readValue(f.getPayloadJson(), new TypeReference<List<Map<String, Object>>>() {});
                List<Map<String, Object>> lowered = new ArrayList<>();
                for (Map<String, Object> r : parsed) {
                    Map<String, Object> l = new LinkedHashMap<>();
                    r.forEach((k, v) -> l.put(k.toLowerCase(Locale.ROOT), v));
                    lowered.add(l);
                }
                rows.put(n.index(), lowered);
            } catch (Exception e) {
                throw ApiException.bad("Could not read stored rows of " + n.table() + ": " + e.getMessage());
            }
        }
        return rows;
    }

    // ------------------------------------------------------------------ identity columns

    static final long MAX_SEQUENCE_ADVANCE = 1_000_000;

    /**
     * Identity (auto-increment) columns that would receive explicit values. The table's own counter does
     * not know about those values and could hand them out again later. Only PostgreSQL is handled (the
     * values come from, or the counter is moved past them with, nextval on the column's sequence); on any
     * other engine the task is blocked. For reload, the counter must not be more than
     * MAX_SEQUENCE_ADVANCE behind the values.
     */
    List<String> identityBlockers(List<Node> nodes, Targets targets, Map<Integer, List<Map<String, Object>>> rows, boolean reload)
            throws SQLException {
        List<String> blockers = new ArrayList<>();
        for (Node n : nodes) {
            List<Map<String, Object>> tableRows = rows.getOrDefault(n.index(), List.of());
            if (n.skipped() || tableRows.isEmpty()) continue;
            List<String> cols = identityColumnsWithValues(targets, n, tableRows);
            if (cols.isEmpty()) continue;
            Connection c = targets.connection(n);
            if (!isPostgres(c)) {
                blockers.add(n.table() + "." + String.join(", ", cols) + " is an identity (auto-increment) column on "
                        + c.getMetaData().getDatabaseProductName() + ". Loading stored key values into identity columns is"
                        + " only supported on PostgreSQL targets, where the column's sequence is moved past them; on this"
                        + " engine the table's counter could later hand out the same values.");
                continue;
            }
            for (String col : cols) {
                String seq = pgSequence(c, targets, n, col);
                if (seq == null) {
                    blockers.add(n.table() + "." + col + " is generated by a default that is not an owned sequence, so its"
                            + " counter cannot be moved past the loaded values.");
                    continue;
                }
                String unsafe = sequenceBlocker(c, seq);
                if (unsafe != null) {
                    blockers.add(n.table() + "." + col + ": " + unsafe);
                    continue;
                }
                if (!reload) continue; // clone keys are drawn from the sequence itself
                long max = maxNumber(tableRows, col);
                long last = sequencePosition(c, seq);
                if (max - last > MAX_SEQUENCE_ADVANCE) {
                    blockers.add(n.table() + "." + col + ": sequence " + seq + " is at " + last + " and the version holds "
                            + max + "; moving it more than " + MAX_SEQUENCE_ADVANCE + " values is refused.");
                }
            }
        }
        return blockers;
    }

    private List<String> identityColumnsWithValues(Targets targets, Node n, List<Map<String, Object>> rows) throws SQLException {
        Set<String> identity = targets.identity(n);
        List<String> out = new ArrayList<>();
        if (identity.isEmpty()) return out;
        Set<String> present = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) present.addAll(r.keySet());
        for (String col : present) if (identity.contains(col)) out.add(col);
        return out;
    }

    private static boolean isPostgres(Connection c) throws SQLException {
        return String.valueOf(c.getMetaData().getDatabaseProductName()).toLowerCase(Locale.ROOT).contains("postgresql");
    }

    /** pg_get_serial_sequence for identity and serial columns; null when the default is not an owned sequence. */
    private String pgSequence(Connection c, Targets targets, Node n, String col) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_get_serial_sequence(?, ?)")) {
            ps.setString(1, BusinessEntitySql.name(c, targets.schema(n), n.table()));
            ps.setString(2, col);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }
    }

    private static long sequencePosition(Connection c, String seq) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(pg_sequence_last_value(CAST(? AS regclass)), 0)")) {
            ps.setString(1, seq);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        }
    }

    /** Explicit identity loads cannot account for cached values held by other sessions, nor for
     * descending/cycling counters. Do not silently change the application's sequence configuration. */
    static String sequenceBlocker(Connection c, String seq) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT seqincrement, seqcache, seqcycle FROM pg_sequence WHERE seqrelid = CAST(? AS regclass)")) {
            ps.setString(1, seq);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return "Sequence settings could not be verified for " + seq;
                if (rs.getLong(1) <= 0 || rs.getLong(2) != 1 || rs.getBoolean(3))
                    return "Sequence " + seq + " is not supported for explicit identity loads: require positive INCREMENT,"
                            + " CACHE 1 and NO CYCLE. Cached values in other sessions could collide with restored keys.";
                return null;
            }
        }
    }

    private static void requireSafeSequence(Connection c, String seq) throws SQLException {
        String blocker = sequenceBlocker(c, seq);
        if (blocker != null) throw ApiException.conflict(blocker);
    }

    /** {@code count} values from a sequence with nextval, in the order drawn. */
    private static List<Long> drawSequence(Connection c, String seq, long count) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT nextval(CAST(? AS regclass)) FROM generate_series(1, ?)")) {
            ps.setString(1, seq);
            ps.setLong(2, count);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getLong(1)); }
        }
        return out;
    }

    /**
     * Advance a verified ascending, noncycling CACHE 1 sequence using nextval, never setval.
     * Reload still requires coordination with applications that have already reserved explicit IDs.
     */
    private static void advanceSequence(Connection c, String seq, long max) throws SQLException {
        requireSafeSequence(c, seq); // Recheck at the write boundary, not just in the preview.
        long v = drawSequence(c, seq, 1).get(0);
        for (int round = 0; v < max; round++) {
            long need = max - v;
            if (need > MAX_SEQUENCE_ADVANCE || round >= 4) {
                throw ApiException.conflict("Sequence " + seq + " is at " + v + " and would have to move to " + max
                        + "; this is refused. Nothing was committed.");
            }
            List<Long> drawn = drawSequence(c, seq, need);
            v = drawn.isEmpty() ? v : Collections.max(drawn);
        }
    }

    private static long maxNumber(List<Map<String, Object>> rows, String col) {
        long max = Long.MIN_VALUE;
        for (Map<String, Object> r : rows) {
            Object v = r.get(col);
            if (v == null) continue;
            try { max = Math.max(max, new BigDecimal(String.valueOf(v).trim()).longValue()); } catch (NumberFormatException ignored) { }
        }
        return max == Long.MIN_VALUE ? 0 : max;
    }

    private long insertRows(Targets targets, Node n, List<Map<String, Object>> rows) throws SQLException {
        if (rows.isEmpty()) return 0;
        Connection c = targets.connection(n);
        List<String> cols = new ArrayList<>(rows.get(0).keySet());
        StringBuilder names = new StringBuilder();
        for (String col : cols) { if (names.length() > 0) names.append(','); names.append(BusinessEntitySql.identifier(c, col)); }
        String sql = "INSERT INTO " + BusinessEntitySql.name(c, targets.schema(n), n.table()) + " (" + names + ") VALUES ("
                + String.join(",", Collections.nCopies(cols.size(), "?")) + ")";
        Map<String, Integer> types = targets.types(n);
        List<String> identity = identityColumnsWithValues(targets, n, rows);
        if (!identity.isEmpty()) {
            if (!isPostgres(c)) {
                throw ApiException.conflict(n.table() + " has identity columns; loading them is only supported on PostgreSQL targets.");
            }
            // Move each column's sequence past the values first, so the application's next inserts do not
            // draw them; then allow explicit values for GENERATED ALWAYS columns.
            for (String col : identity) {
                String seq = pgSequence(c, targets, n, col);
                if (seq == null) throw ApiException.conflict(n.table() + "." + col + " has no owned sequence to move past the loaded values.");
                advanceSequence(c, seq, maxNumber(rows, col));
            }
            sql = sql.replace(") VALUES (", ") OVERRIDING SYSTEM VALUE VALUES (");
        }
        long inserted = 0;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int pending = 0;
            for (Map<String, Object> row : rows) {
                for (int i = 0; i < cols.size(); i++) ps.setObject(i + 1, coerce(row.get(cols.get(i)), types.get(cols.get(i))));
                ps.addBatch();
                if (++pending == 1000) { inserted += batchCount(ps.executeBatch()); pending = 0; }
            }
            if (pending > 0) inserted += batchCount(ps.executeBatch());
        } catch (SQLException e) {
            SQLException next = e.getNextException();
            throw ApiException.conflict("Could not insert into " + n.table() + ": "
                    + (next != null ? next.getMessage() : e.getMessage()) + " Nothing was committed.");
        }
        return inserted;
    }

    private static Map<String, Integer> columnTypes(Connection c, String schema, String table, Set<String> identity) throws SQLException {
        Map<String, Integer> types = new HashMap<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + BusinessEntitySql.name(c, schema, table) + " WHERE 1 = 0")) {
            java.sql.ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                String col = md.getColumnLabel(i).toLowerCase(Locale.ROOT);
                types.put(col, md.getColumnType(i));
                if (md.isAutoIncrement(i)) identity.add(col);
            }
        }
        return types;
    }

    /**
     * Capsules store dates, times, decimals and binary data as text (a portable JSON form). Turn them
     * back into typed values so drivers such as PostgreSQL accept them for typed columns.
     */
    static Object coerce(Object value, Integer sqlType) {
        if (value == null || sqlType == null) return value;
        try {
            switch (sqlType) {
                case java.sql.Types.DATE -> {
                    if (value instanceof String s) return java.sql.Date.valueOf(s.trim().substring(0, 10));
                }
                case java.sql.Types.TIMESTAMP -> {
                    if (value instanceof String s) return Timestamp.valueOf(s.trim().replace('T', ' ').replaceAll("(Z|[+-]\\d{2}:?\\d{2})$", ""));
                }
                case java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> {
                    if (value instanceof String s) {
                        String t = s.trim().replace(' ', 'T');
                        if (t.matches(".*[+-]\\d{2}$")) t = t + ":00";
                        return java.time.OffsetDateTime.parse(t);
                    }
                }
                case java.sql.Types.TIME -> {
                    if (value instanceof String s) return java.sql.Time.valueOf(s.trim().substring(0, 8));
                }
                case java.sql.Types.NUMERIC, java.sql.Types.DECIMAL -> {
                    if (value instanceof String || value instanceof Number) return new BigDecimal(String.valueOf(value).trim());
                }
                case java.sql.Types.BIGINT -> {
                    if (value instanceof String || value instanceof Number) return new BigDecimal(String.valueOf(value).trim()).longValueExact();
                }
                case java.sql.Types.INTEGER, java.sql.Types.SMALLINT, java.sql.Types.TINYINT -> {
                    if (value instanceof String || value instanceof Number) return new BigDecimal(String.valueOf(value).trim()).intValueExact();
                }
                case java.sql.Types.REAL, java.sql.Types.FLOAT, java.sql.Types.DOUBLE -> {
                    if (value instanceof String || value instanceof Number) return Double.parseDouble(String.valueOf(value).trim());
                }
                case java.sql.Types.BOOLEAN, java.sql.Types.BIT -> {
                    if (value instanceof String s) return Boolean.parseBoolean(s.trim()) || "1".equals(s.trim());
                }
                case java.sql.Types.BINARY, java.sql.Types.VARBINARY, java.sql.Types.LONGVARBINARY, java.sql.Types.BLOB -> {
                    if (value instanceof String s) return Base64.getDecoder().decode(s);
                }
                case java.sql.Types.CHAR, java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR, java.sql.Types.NCHAR,
                        java.sql.Types.NVARCHAR, java.sql.Types.LONGNVARCHAR, java.sql.Types.CLOB, java.sql.Types.NCLOB -> {
                    if (!(value instanceof String)) return String.valueOf(value);
                }
                default -> { }
            }
        } catch (RuntimeException ignored) {
            // leave the value as stored; the database reports a clear error if it cannot take it
        }
        return value;
    }

    private static long batchCount(int[] counts) {
        long total = 0;
        for (int n : counts) total += n == Statement.SUCCESS_NO_INFO ? 1 : Math.max(n, 0);
        return total;
    }

    private List<List<Object>> rootKeyTuples(Node root, List<Map<String, Object>> businessKeys) {
        List<List<Object>> tuples = new ArrayList<>();
        for (Map<String, Object> key : businessKeys) {
            Map<String, Object> lower = new HashMap<>();
            if (key != null) key.forEach((k, v) -> lower.put(k.toLowerCase(Locale.ROOT), v));
            List<Object> tuple = new ArrayList<>();
            for (String col : root.childColumns()) {
                Object v = lower.get(col.toLowerCase(Locale.ROOT));
                if (v == null) throw ApiException.bad("Each business key needs a value for " + col + ".");
                tuple.add(v);
            }
            tuples.add(tuple);
        }
        return tuples;
    }

    /**
     * Refuse to change an entity another user has reserved in the same environment. Only the declared
     * root key columns are compared, after converting both sides to the columns' types the way SQL binds
     * them, so "01" and 1 are the same customer and extra fields in a key change nothing.
     */
    private void guardReservations(Long entityId, List<List<Object>> rootKeys, Node root, Targets targets) throws SQLException {
        AccessPrincipal principal = AccessContext.current().orElse(null);
        if (principal != null && principal.isAdmin()) return;
        String me = principal == null ? "system" : principal.username();
        Set<String> environments = new HashSet<>();
        for (DataSourceEntity ds : targets.byId.values()) {
            if (blank(ds.getEnvironment()) != null) environments.add(ds.getEnvironment().trim().toUpperCase(Locale.ROOT));
        }
        List<Integer> types = targets.types(root, root.childColumns());
        List<List<String>> wanted = new ArrayList<>();
        for (List<Object> tuple : rootKeys) {
            List<String> w = new ArrayList<>();
            for (int i = 0; i < tuple.size(); i++) w.add(canonicalValue(coerce(tuple.get(i), types.get(i))));
            wanted.add(w);
        }
        List<Map<String, Object>> active = jdbc.queryForList("""
                SELECT id, reserved_by AS "reservedBy", environment, business_key_values_json AS "keys"
                  FROM business_entity_reservations
                 WHERE entity_id = ? AND status = 'ACTIVE' AND expires_at > ?
                """, entityId, Timestamp.from(Instant.now()));
        for (Map<String, Object> r : active) {
            String owner = String.valueOf(r.get("reservedBy"));
            if (owner.equalsIgnoreCase(me)) continue;
            String env = r.get("environment") == null ? null : blank(String.valueOf(r.get("environment")));
            if (env != null && !environments.isEmpty() && !environments.contains(env.toUpperCase(Locale.ROOT))) continue;
            List<Map<String, Object>> held;
            try {
                held = json.readValue(String.valueOf(r.get("keys")), new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception e) {
                continue; // unreadable reservation keys cannot be matched
            }
            for (Map<String, Object> h : held) {
                Map<String, Object> lowerHeld = new HashMap<>();
                if (h != null) h.forEach((k, v) -> lowerHeld.put(k.toLowerCase(Locale.ROOT), v));
                List<String> heldTuple = new ArrayList<>();
                boolean any = false;
                for (int i = 0; i < root.childColumns().size(); i++) {
                    Object v = lowerHeld.get(root.childColumns().get(i).toLowerCase(Locale.ROOT));
                    any |= v != null;
                    heldTuple.add(v == null ? null : canonicalValue(coerce(v, types.get(i))));
                }
                if (!any) continue;
                for (List<String> w : wanted) {
                    boolean match = true;
                    // a column missing from the reservation matches anything (the stricter reading)
                    for (int i = 0; i < w.size() && match; i++) match = heldTuple.get(i) == null || heldTuple.get(i).equals(w.get(i));
                    if (match) {
                        throw ApiException.conflict("Business key " + String.join(", ", w) + " is reserved by " + owner
                                + " (reservation #" + r.get("id") + "). Ask them to release it first.");
                    }
                }
            }
        }
    }

    /** One text form per value: numbers without format differences (01, 1.0 and 1 are "1"). */
    static String canonicalValue(Object v) {
        if (v == null) return null;
        if (v instanceof Number) {
            try {
                BigDecimal d = new BigDecimal(v.toString()).stripTrailingZeros();
                return d.signum() == 0 ? "0" : d.toPlainString();
            } catch (NumberFormatException e) {
                return v.toString();
            }
        }
        return String.valueOf(v);
    }

    private static String tupleKey(List<Object> tuple) {
        StringBuilder b = new StringBuilder();
        for (Object v : tuple) { if (b.length() > 0) b.append('\u0001'); b.append(canonicalValue(v)); }
        return b.toString();
    }

    private Map<String, Object> tableLine(Node n, Targets t, Long found, Long deleted, Long inserted) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("table", n.table());
        line.put("role", n.role());
        line.put("targetDataSourceId", t.targetId(n));
        line.put("targetSchema", t.schema(n));
        if (n.parent() != null) line.put("joinsOn", String.join(",", n.childColumns()));
        if (n.skipped()) line.put("skipped", n.skipReason());
        if (found != null) line.put("rowsFound", found);
        if (deleted != null) line.put("rowsDeleted", deleted);
        if (inserted != null) line.put("rowsInserted", inserted);
        return line;
    }

    private static Map<String, Object> groupLine(KeyGroup g, List<Node> nodes, int distinct) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("group", g.name());
        line.put("origin", g.origin());
        List<String> cols = new ArrayList<>();
        for (Map.Entry<Integer, String> c : g.columns()) cols.add(nodes.get(c.getKey()).table() + "." + c.getValue());
        line.put("columns", cols);
        line.put("distinctValues", distinct);
        return line;
    }

    private static List<String> warnings(List<Node> nodes) {
        List<String> w = new ArrayList<>();
        for (Node n : nodes) if (n.skipped()) w.add(n.table() + " is left out: " + n.skipReason());
        return w;
    }

    /** The graph without foreign-key lookups, used only to know which targets to open. */
    private List<Node> buildGraphUnchecked(BusinessEntityService.BusinessEntityDetail detail) {
        return buildGraph(detail, null, json);
    }

    /** Targets opened for the first graph also serve the final graph when every node maps the same way. */
    private Targets remap(Targets opened, List<Node> nodes, Long target, String schema, List<TargetRoute> routes) {
        boolean same = true;
        for (Node n : nodes) if (!opened.nodeTarget.containsKey(n.index())) { same = false; break; }
        if (same) {
            Targets fresh = new Targets(nodes, target, schema, routes);
            opened.nodeTarget.putAll(fresh.nodeTarget);
            opened.nodeSchema.putAll(fresh.nodeSchema);
            opened.nodes = List.copyOf(nodes);
            opened.physicalTables.clear();
            return opened;
        }
        return new Targets(nodes, target, schema, routes);
    }

    private Long startRun(Long entityId, Long instanceId, String type, boolean dryRun, Long targetId,
                          Integer versionNo, Integer copies, Object request, Long previewRunId) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        String requestJson = write(request);
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO be_entity_task_runs (entity_id, instance_id, task_type, status, dry_run, target_data_source_id,
                        version_no, copies, request_json, requested_by, started_at, preview_run_id)
                    VALUES (?, ?, ?, 'RUNNING', ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, entityId);
            ps.setObject(2, instanceId);
            ps.setString(3, type);
            ps.setBoolean(4, dryRun);
            ps.setObject(5, targetId);
            ps.setObject(6, versionNo);
            ps.setObject(7, copies);
            ps.setString(8, requestJson);
            ps.setString(9, currentUsername());
            ps.setTimestamp(10, Timestamp.from(Instant.now()));
            ps.setObject(11, previewRunId);
            return ps;
        }, keys);
        Number id = keys.getKeys() != null && keys.getKeys().get("id") != null ? (Number) keys.getKeys().get("id") : keys.getKey();
        return id.longValue();
    }

    private void finishRun(Long runId, TaskResult result, String planHash) {
        jdbc.update("UPDATE be_entity_task_runs SET status = ?, result_json = ?, message = ?, finished_at = ?, plan_hash = ? WHERE id = ?",
                result.status(), write(result), clip2000(result.message()), Timestamp.from(Instant.now()), planHash, runId);
    }

    /**
     * Record a failure. FAILED means no commit was attempted, so the target was not changed and the key
     * report is removed. If a commit call threw, the outcome is unknown: the run becomes UNCERTAIN, keeps
     * its key report, and blocks further runs on the entity and targets until it is reconciled.
     */
    private RuntimeException fail(Long runId, Exception e) {
        String message = e instanceof ApiException ? e.getMessage() : "Task failed: " + e.getMessage();
        String status = "FAILED";
        if (e instanceof CommitFailure cf) {
            status = "UNCERTAIN";
            message = "The commit on target #" + cf.target + " reported an error (" + cf.getMessage() + "). The database"
                    + " may have committed before the error, so the target may or may not hold this run's changes."
                    + (cf.committed.isEmpty() ? "" : " Target(s) " + joinIds(cf.committed) + " committed.")
                    + " Check the target, then record the outcome (Reconcile) before running this task again.";
        }
        try {
            jdbc.update("UPDATE be_entity_task_runs SET status = ?, message = ?, finished_at = ? "
                            + "WHERE id = ? AND status IN ('RUNNING', 'COMMITTING')",
                    status, clip2000(message), Timestamp.from(Instant.now()), runId);
            if ("FAILED".equals(status)) jdbc.update("DELETE FROM be_key_mappings WHERE run_id = ?", runId);
        } catch (Exception ignored) {
            // the original error matters more
        }
        if (e instanceof CommitFailure) return ApiException.conflict(message);
        if (e instanceof ApiException api) return api;
        return ApiException.bad(message);
    }

    private static String joinIds(List<Long> ids) {
        StringBuilder b = new StringBuilder();
        for (Long id : ids) { if (b.length() > 0) b.append(", "); b.append('#').append(id); }
        return b.toString();
    }

    private static Long asLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(v).trim()); } catch (NumberFormatException e) { return null; }
    }

    private static String predicate(Connection c, List<String> columns, int tuples) throws SQLException {
        if (columns.size() == 1) {
            return BusinessEntitySql.identifier(c, columns.get(0)) + " IN (" + String.join(",", Collections.nCopies(tuples, "?")) + ")";
        }
        StringBuilder one = new StringBuilder("(");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) one.append(" AND ");
            one.append(BusinessEntitySql.identifier(c, columns.get(i))).append(" = ?");
        }
        one.append(')');
        return String.join(" OR ", Collections.nCopies(tuples, one.toString()));
    }

    private static void bind(PreparedStatement ps, List<List<Object>> tuples, List<Integer> types) throws SQLException {
        int p = 1;
        for (List<Object> t : tuples) {
            for (int i = 0; i < t.size(); i++) ps.setObject(p++, coerce(t.get(i), i < types.size() ? types.get(i) : null));
        }
    }

    private static List<List<List<Object>>> chunks(List<List<Object>> keys, int width) {
        int size = width == 1 ? IN_CHUNK : TUPLE_CHUNK;
        List<List<List<Object>>> out = new ArrayList<>();
        for (int i = 0; i < keys.size(); i += size) out.add(keys.subList(i, Math.min(keys.size(), i + size)));
        return out;
    }

    private static List<String> nameVariants(String name) {
        LinkedHashSet<String> v = new LinkedHashSet<>();
        v.add(name);
        v.add(name.toUpperCase(Locale.ROOT));
        v.add(name.toLowerCase(Locale.ROOT));
        return new ArrayList<>(v);
    }

    private static String schemaVariant(String schema, String tableVariant) {
        if (schema == null || schema.isBlank()) return null;
        if (tableVariant.equals(tableVariant.toUpperCase(Locale.ROOT))) return schema.toUpperCase(Locale.ROOT);
        if (tableVariant.equals(tableVariant.toLowerCase(Locale.ROOT))) return schema.toLowerCase(Locale.ROOT);
        return schema;
    }

    private static Map<String, Object> relation(BusinessEntityMemberEntity m, ObjectMapper json) {
        String raw = blank(m.getRelationshipJson());
        if (raw == null) return null;
        try {
            Map<String, Object> r = json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
            return r.isEmpty() ? null : r;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static BusinessEntityMemberEntity rootMember(BusinessEntityService.BusinessEntityDetail detail) {
        String root = detail.entity().getRootTable();
        if (root != null) for (BusinessEntityMemberEntity m : detail.members()) if (root.equalsIgnoreCase(m.getTableName())) return m;
        return detail.members().get(0);
    }

    private static List<String> columns(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) if (!part.isBlank()) out.add(part.trim().toLowerCase(Locale.ROOT));
        return out;
    }

    private static List<String> lower(List<String> cols) {
        List<String> out = new ArrayList<>();
        for (String c : cols) out.add(c.toLowerCase(Locale.ROOT));
        return out;
    }

    private static long sum(Map<Integer, Long> counts) {
        long s = 0;
        for (Long v : counts.values()) s += v == null ? 0 : v;
        return s;
    }

    private static long countRows(Map<Integer, List<Map<String, Object>>> rows) {
        long s = 0;
        for (List<Map<String, Object>> r : rows.values()) s += r.size();
        return s;
    }

    private Map<String, Object> readMap(String raw) {
        try { return json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {}); }
        catch (Exception e) { throw ApiException.bad("Could not read the capsule's business key."); }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value == null ? Map.of() : value); }
        catch (Exception e) { return "{}"; }
    }

    private static String clip(String s) { return s == null ? "" : s.length() > 400 ? s.substring(0, 400) : s; }
    private static String clip2000(String s) { return s == null ? null : s.length() > 2000 ? s.substring(0, 2000) : s; }
    private static String text(Object v) { return v == null ? null : blank(String.valueOf(v)); }
    private static boolean equalsIgnoreCase(String a, String b) { return a != null && a.equalsIgnoreCase(b); }
    private static String firstNonBlank(String a, String b) { return blank(a) != null ? a : b; }

    private static String blank(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private static String currentUsername() {
        return AccessContext.current().map(AccessPrincipal::username).orElse("system");
    }
}

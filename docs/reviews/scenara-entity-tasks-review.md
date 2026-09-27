# Code review request: Entity tasks (clone with new keys, reload version, delete entity data)

**Project:** Scenara (ForgeTDM), a test data management platform. Backend: Java 17 / Spring Boot 3.5,
JdbcTemplate + JPA, Flyway on PostgreSQL. Frontend: Next.js 16, React 19, Mantine 8, TanStack Query.

**What to review:** the complete change is below. It consists of:

- one new backend service and one new controller;
- a small addition to an existing capsule service;
- one Flyway migration and one test class;
- one new React component, plus small edits to two frontend files.

Please look for correctness bugs, data-safety problems (this code deletes and inserts rows in customer
test databases), SQL injection, transaction/rollback gaps, concurrency issues, and anything that would
break on Oracle, SQL Server, Db2 or MySQL.

## Background (existing code the change builds on)

- **Business Entity.** An entity is defined by member tables:
  - one root table with a business key, e.g. `customers.customer_id`;
  - child tables, linked by a declared relationship (`parentTable/parentColumns → childTable/childColumns`),
    by key columns with the same names as the root key, or by a one-hop single-column FK to the root.
- **Capsule (Micro-DB).** A capsule is one entity instance (one business key), captured from the
  source into Scenara's metadata DB:
  - one fragment per member table;
  - rows masked by a masking policy, stored as AES-GCM encrypted JSON;
  - versioned (v1, v2, …), with at most 500 rows captured per table;
  - access grants READ < PROVISION < MANAGE < OWNER.
- `BusinessEntitySql.identifier()/name()` quote identifiers per dialect and reject anything not matching
  `[A-Za-z_][A-Za-z0-9_$#]*`.
- `ConnectionFactory.openForBulk(ds)` opens a JDBC connection to a registered data source.
- Route permissions are applied by a servlet filter: POST under `/api/business-entities` needs
  `datascope.manage`, GET needs `datascope.read`.

## What the change adds

| Task | Endpoint | Behaviour |
|---|---|---|
| Clone | `POST /api/business-entities/capsules/{instanceId}/clone` | Loads the capsule's rows into a target N times (1–1000). Every key column gets new values. |
| Reload | `POST /api/business-entities/capsules/{instanceId}/versions/{v}/reload` | Deletes the entity's current rows in the target (children first), then inserts version v. |
| Delete | `POST /api/business-entities/{entityId}/footprint/delete` | Deletes the rows belonging to given business keys, children first. |
| History | `GET /api/business-entities/{entityId}/entity-tasks` | Last 100 runs. |
| Key report | `GET /api/business-entities/entity-tasks/{runId}/key-mappings` | Old → new key values of a clone run. |

**Common behaviour:**
- Every request is a dry run unless `"dryRun": false`. A dry run reads the target and changes nothing.
- Every run, dry runs included, is recorded in `be_entity_task_runs`.

### Design decisions

1. **Entity graph.** `buildGraph` places the root first, then repeatedly places members whose parent
   is already placed, so tables are always parents before children, whatever order the members are
   stored in.
   - A member is joined by its declared relationship, by key columns equal to the root key's, or by a
     single-column FK to the root read from the target's JDBC metadata.
   - A member that cannot be joined is kept as a `skipped` node and reported as a warning.
2. **Footprint read.** Rows are read top-down:
   - the root by business key; each child by `childCols IN (parent values)`, chunked (400 values for
     one column, 100 tuples for composite keys).
   - Only the columns that children need are selected. Tables that nothing joins to are only counted.
   - More than 50,000 rows in any table aborts the task.
3. **Delete.** Tables are deleted bottom-up with the same predicates.
   - An FK violation from a table outside the entity becomes a 409 that names the table.
4. **Transactions.** One transaction per target connection (`autoCommit=false`).
   - Everything is committed at the end.
   - `close()` rolls back explicitly if the task did not commit, because Oracle commits on close.
5. **Clone key groups.** A union-find over `(node, column)` cells:
   - the root key columns;
   - every relationship's parent/child column pair (unioned);
   - each table's primary key (from `DatabaseMetaData.getPrimaryKeys`) when no group covers it yet. For
     a composite primary key, only its first column is used, with a warning.
6. **Clone value allocation**, per group:
   - A counter starts at `max(stored high-water mark, highest numeric part of MAX(col) over the group's
     columns in the target)`.
   - Each candidate keeps the old value's shape: integer type, or prefix + zero-padded digits + suffix
     for text, e.g. `ACC-00001` becomes `ACC-00151`.
   - Candidates are checked in blocks with `SELECT col … WHERE col IN (…)` against every column of the
     group; values already in use are re-queued.
   - The high-water mark is then bumped with an optimistic `UPDATE … WHERE high_water = ?`, retried up
     to 8 times.
   - One old value maps to one new value per copy in every table, so joins stay intact.
7. **Type coercion.** Capsules store dates, timestamps, decimals and binary data as text. On insert,
   and when binding key predicates, values are converted to the target column's JDBC type, which is
   read from `SELECT * … WHERE 1 = 0` metadata and cached per task.
8. **Guards.**
   - The target must be target-capable (`getTargetCapable`), and a target with `environment = PROD`
     is refused.
   - A business key held by another user's ACTIVE, unexpired reservation in the same environment is
     refused. Admins bypass this.
   - Clone and reload need a PROVISION grant on an ACTIVE capsule (the new
     `BusinessEntityCapsuleService.provisionSource`).
   - A clone is refused if any fragment was cut off at the 500-row capture limit, unless
     `allowTruncated` is set.
9. **UI.** A single dialog serves all three tasks. The run button is enabled only when the latest
   preview used exactly the current settings.

### Known limitations (deliberate, documented)

- Only key columns change per copy. Other columns, such as masked name and email, repeat, so a unique
  constraint on one of them makes the clone fail. This is reported, and nothing is inserted.
- When the entity spans several target databases, each connection commits separately at the end; there
  is no two-phase commit.
- Multi-hop or composite FKs without a declared relationship are not followed.

### Specific questions for the reviewer

1. Is the allocation loop in `allocate()` correct under concurrent clones into the same target? The
   high-water mark is read, values are drawn, the target is checked, then the mark is updated only if
   it is unchanged; otherwise the task redraws.
2. Is anything unsafe in `readFootprint`/`deleteRows` when parent values contain NULL (tuples containing
   NULL are skipped) or when a child table appears twice?
3. Are there dialect problems:
   - `SELECT MAX(col)` on text columns;
   - `IN` lists of 400 values;
   - `getGeneratedKeys` with `new String[]{"id"}`;
   - `TIMESTAMP WITH TIME ZONE` in the migration on Db2 or SQL Server if they are used as the metadata DB?
4. Does `coerce()` lose precision or mis-handle time zones anywhere?
5. Any path where a failure after `commit()` of one target leaves the run recorded as SUCCEEDED?

## Tests

`BusinessEntityLifecycleServiceTest` uses a real H2 database (PostgreSQL mode) for the target and for
the metadata tables. It covers:

- delete preview and delete, children first;
- a business key given as text matching a BIGINT column;
- clone ×3 with shape-kept keys, intact joins, the key report, and the high-water mark carrying over to
  the next clone;
- reload resetting one entity only, with the timestamp converted from text;
- PROD target refused, and another user's reservation refused;
- a table reached only through an FK;
- a failed insert rolling back everything.

The same test class was also run against PostgreSQL 16, and the whole flow was exercised through the
running API and UI.

---

## Diff

### Backend, migration, test (git diff)

```diff
diff --git a/src/main/java/io/forgetdm/businessentity/BusinessEntityCapsuleService.java b/src/main/java/io/forgetdm/businessentity/BusinessEntityCapsuleService.java
index 16544aa..492e3da 100755
--- a/src/main/java/io/forgetdm/businessentity/BusinessEntityCapsuleService.java
+++ b/src/main/java/io/forgetdm/businessentity/BusinessEntityCapsuleService.java
@@ -512,6 +512,31 @@ public class BusinessEntityCapsuleService {
         return summary;
     }
 
+    /** Rows of one capsule version (or the current one) for a lifecycle task that writes to a target. */
+    record ProvisionSource(BeEntityInstanceEntity instance, int versionNo, List<BeEntityFragmentEntity> fragments) {}
+
+    /**
+     * Decrypted fragments for clone / reload. Needs PROVISION scope on an ACTIVE capsule, like
+     * {@link #provisionToTarget}. {@code versionNo} null means the current version.
+     */
+    ProvisionSource provisionSource(Long instanceId, Integer versionNo) {
+        BeEntityInstanceEntity instance = get(instanceId);
+        assertAccess(instance, "PROVISION");
+        if (!"ACTIVE".equalsIgnoreCase(instance.getStatus()))
+            throw ApiException.conflict("Capsule is " + instance.getStatus() + "; only ACTIVE capsules can provision.");
+        int version = versionNo == null ? instance.getCurrentVersion() : versionNo;
+        List<BeEntityFragmentEntity> stored = versionNo == null
+                ? fragments.findByInstanceIdAndStatusOrderByIdAsc(instanceId, "CURRENT")
+                : fragments.findByInstanceIdAndVersionNoOrderByIdAsc(instanceId, versionNo);
+        if (stored.isEmpty()) throw ApiException.notFound("Capsule #" + instanceId + " has no fragments for v" + version + ".");
+        return new ProvisionSource(instance, version, stored.stream().map(f -> readCopy(f, instance)).toList());
+    }
+
+    /** Lineage for lifecycle tasks run against a capsule (clone, reload). */
+    void recordLineage(Long instanceId, String eventType, Map<String, Object> detail) {
+        lineage(instanceId, eventType, detail);
+    }
+
     @Transactional
     public CapsuleDetail retire(Long instanceId) {
         BeEntityInstanceEntity instance = get(instanceId);
diff --git a/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java
new file mode 100644
index 0000000..51c2f75
--- /dev/null
+++ b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleController.java
@@ -0,0 +1,49 @@
+package io.forgetdm.businessentity;
+
+import org.springframework.web.bind.annotation.*;
+
+import java.util.List;
+import java.util.Map;
+
+/**
+ * Entity tasks on a target: clone with new keys, reload a capsule version, delete an entity's rows.
+ * Every task is a dry run unless the request says {@code "dryRun": false}. Writes need
+ * datascope.manage (the Business Entity route rule) and, for capsule-based tasks, a PROVISION grant.
+ */
+@RestController
+@RequestMapping("/api/business-entities")
+public class BusinessEntityLifecycleController {
+    private final BusinessEntityLifecycleService lifecycle;
+
+    public BusinessEntityLifecycleController(BusinessEntityLifecycleService lifecycle) {
+        this.lifecycle = lifecycle;
+    }
+
+    @PostMapping("/capsules/{instanceId}/clone")
+    public BusinessEntityLifecycleService.TaskResult clone(@PathVariable Long instanceId,
+                                                          @RequestBody BusinessEntityLifecycleService.CloneRequest body) {
+        return lifecycle.clone(instanceId, body);
+    }
+
+    @PostMapping("/capsules/{instanceId}/versions/{versionNo}/reload")
+    public BusinessEntityLifecycleService.TaskResult reload(@PathVariable Long instanceId, @PathVariable int versionNo,
+                                                           @RequestBody BusinessEntityLifecycleService.ReloadRequest body) {
+        return lifecycle.reloadVersion(instanceId, versionNo, body);
+    }
+
+    @PostMapping("/{id}/footprint/delete")
+    public BusinessEntityLifecycleService.TaskResult delete(@PathVariable Long id,
+                                                           @RequestBody BusinessEntityLifecycleService.DeleteRequest body) {
+        return lifecycle.deleteFootprint(id, body);
+    }
+
+    @GetMapping("/{id}/entity-tasks")
+    public List<Map<String, Object>> runs(@PathVariable Long id) {
+        return lifecycle.runs(id);
+    }
+
+    @GetMapping("/entity-tasks/{runId}/key-mappings")
+    public Map<String, Object> keyMappings(@PathVariable Long runId) {
+        return lifecycle.keyMappings(runId);
+    }
+}
diff --git a/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java
new file mode 100644
index 0000000..694b8f4
--- /dev/null
+++ b/src/main/java/io/forgetdm/businessentity/BusinessEntityLifecycleService.java
@@ -0,0 +1,1298 @@
+package io.forgetdm.businessentity;
+
+import com.fasterxml.jackson.core.type.TypeReference;
+import com.fasterxml.jackson.databind.ObjectMapper;
+import io.forgetdm.audit.AuditService;
+import io.forgetdm.common.ApiException;
+import io.forgetdm.datasource.ConnectionFactory;
+import io.forgetdm.datasource.DataSourceEntity;
+import io.forgetdm.datasource.DataSourceService;
+import io.forgetdm.security.AccessContext;
+import io.forgetdm.security.AccessPrincipal;
+import org.springframework.dao.DuplicateKeyException;
+import org.springframework.jdbc.core.JdbcTemplate;
+import org.springframework.jdbc.support.GeneratedKeyHolder;
+import org.springframework.stereotype.Service;
+
+import java.math.BigDecimal;
+import java.math.BigInteger;
+import java.sql.Connection;
+import java.sql.DatabaseMetaData;
+import java.sql.PreparedStatement;
+import java.sql.ResultSet;
+import java.sql.SQLException;
+import java.sql.Statement;
+import java.sql.Timestamp;
+import java.time.Instant;
+import java.util.*;
+import java.util.function.Function;
+import java.util.regex.Matcher;
+import java.util.regex.Pattern;
+
+/**
+ * Tester-level tasks on one business entity in a target environment:
+ * <ul>
+ *   <li><b>Clone</b>: load a capsule's rows N times, replacing every key (the root key, the keys that
+ *       join the entity's tables, and each table's own primary key) with new values. Replacements are
+ *       consistent: one old key gets the same new key in every table of a copy. The old→new list is
+ *       kept as the ID-replacement report.</li>
+ *   <li><b>Reload version</b>: delete what the entity has in the target, then load a stored capsule version.</li>
+ *   <li><b>Delete</b>: remove the rows that belong to given business keys, children before parents.</li>
+ * </ul>
+ * The entity's shape comes from its members: the root table and key, and for each other table the
+ * declared relationship, matching key columns, or a one-hop foreign key to the root (the same three
+ * rules capsule capture uses). All writes to a target run in one transaction per target connection
+ * and are rolled back on the first error. Every task is recorded in {@code be_entity_task_runs};
+ * dry runs are recorded too, without touching the target.
+ */
+@Service
+public class BusinessEntityLifecycleService {
+    static final int MAX_COPIES = 1000;
+    static final int MAX_CLONE_ROWS = 500_000;
+    static final int MAX_FOOTPRINT_ROWS = 50_000;
+    private static final int IN_CHUNK = 400;
+    private static final int TUPLE_CHUNK = 100;
+    private static final Pattern KEY_SHAPE = Pattern.compile("^(\\D*?)(\\d+)(\\D*)$");
+
+    private final BusinessEntityService entities;
+    private final BusinessEntityCapsuleService capsules;
+    private final DataSourceService dataSources;
+    private final ConnectionFactory connections;
+    private final JdbcTemplate jdbc;
+    private final AuditService audit;
+    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
+
+    public BusinessEntityLifecycleService(BusinessEntityService entities,
+                                          BusinessEntityCapsuleService capsules,
+                                          DataSourceService dataSources,
+                                          ConnectionFactory connections,
+                                          JdbcTemplate jdbc,
+                                          AuditService audit) {
+        this.entities = entities;
+        this.capsules = capsules;
+        this.dataSources = dataSources;
+        this.connections = connections;
+        this.jdbc = jdbc;
+        this.audit = audit;
+    }
+
+    // ------------------------------------------------------------------ API types
+
+    /** Where rows of one source data source go. Without routes every table goes to the default target. */
+    public record TargetRoute(Long sourceDataSourceId, Long targetDataSourceId, String targetSchema) {}
+
+    public record CloneRequest(Integer versionNo, Integer copies, Long targetDataSourceId, String targetSchema,
+                               List<TargetRoute> routes, Boolean dryRun, Boolean allowTruncated) {}
+
+    public record ReloadRequest(Long targetDataSourceId, String targetSchema, List<TargetRoute> routes, Boolean dryRun) {}
+
+    public record DeleteRequest(List<Map<String, Object>> businessKeys, Long targetDataSourceId, String targetSchema,
+                                List<TargetRoute> routes, Boolean dryRun) {}
+
+    public record TaskResult(Long runId, String taskType, String status, boolean dryRun, String message,
+                             List<Map<String, Object>> tables, List<Map<String, Object>> keyGroups,
+                             List<String> warnings) {}
+
+    // ------------------------------------------------------------------ entity shape
+
+    /** One table of the entity, with how it joins to its parent (null parent = root). */
+    record Node(int index, Long memberId, String role, String table, String schema, Long sourceDataSourceId,
+                Integer parent, List<String> parentColumns, List<String> childColumns, String skipReason) {
+        boolean skipped() { return skipReason != null; }
+    }
+
+    record FkEdge(String childColumn, String parentColumn) {}
+
+    /** Looks up a single-column foreign key from a member table to the root table. */
+    interface FkLookup { FkEdge find(Node member, String rootTable); }
+
+    static List<Node> buildGraph(BusinessEntityService.BusinessEntityDetail detail, FkLookup fks, ObjectMapper json) {
+        List<BusinessEntityMemberEntity> members = detail.members();
+        if (members.isEmpty()) throw ApiException.bad("Business Entity has no member tables.");
+        BusinessEntityMemberEntity root = rootMember(detail);
+        List<String> rootKey = columns(firstNonBlank(root.getKeyColumns(),
+                equalsIgnoreCase(detail.entity().getRootTable(), root.getTableName()) ? detail.entity().getBusinessKeyColumns() : null));
+        if (rootKey.isEmpty()) throw ApiException.bad("The root table " + root.getTableName() + " has no key columns configured.");
+
+        List<Node> placed = new ArrayList<>();
+        placed.add(new Node(0, root.getId(), root.getLogicalRole(), root.getTableName(), root.getSchemaName(),
+                root.getDataSourceId(), null, List.of(), rootKey, null));
+        List<BusinessEntityMemberEntity> pending = new ArrayList<>();
+        for (BusinessEntityMemberEntity m : members) if (m != root) pending.add(m);
+
+        // Place members whose parent is already placed; repeat until nothing moves (parents before children).
+        boolean moved = true;
+        while (!pending.isEmpty() && moved) {
+            moved = false;
+            for (Iterator<BusinessEntityMemberEntity> it = pending.iterator(); it.hasNext(); ) {
+                BusinessEntityMemberEntity m = it.next();
+                Node node = placeMember(m, placed, rootKey, fks, json);
+                if (node == null) continue; // parent not placed yet
+                placed.add(node);
+                it.remove();
+                moved = true;
+            }
+        }
+        for (BusinessEntityMemberEntity m : pending) {
+            placed.add(new Node(placed.size(), m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                    m.getDataSourceId(), null, List.of(), List.of(),
+                    "Its declared parent is not a table of this entity, or the relationships form a loop."));
+        }
+        return placed;
+    }
+
+    private static Node placeMember(BusinessEntityMemberEntity m, List<Node> placed, List<String> rootKey,
+                                    FkLookup fks, ObjectMapper json) {
+        int index = placed.size();
+        Node root = placed.get(0);
+        Map<String, Object> relation = relation(m, json);
+        if (relation != null) {
+            String parentTable = text(relation.get("parentTable"));
+            List<String> parentColumns = columns(text(relation.get("parentColumns")));
+            List<String> childColumns = columns(text(relation.get("childColumns")));
+            if (parentTable == null || parentColumns.isEmpty() || parentColumns.size() != childColumns.size()) {
+                return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                        m.getDataSourceId(), null, List.of(), List.of(),
+                        "Its relationship needs a parent table and the same number of parent and child columns.");
+            }
+            Node parent = null;
+            String parentRole = blank(m.getJoinToRole());
+            for (Node n : placed) {
+                if (n.skipped()) continue;
+                if (parentRole != null && parentRole.equalsIgnoreCase(n.role())) { parent = n; break; }
+            }
+            if (parent == null) {
+                for (Node n : placed) if (!n.skipped() && parentTable.equalsIgnoreCase(n.table())) { parent = n; break; }
+            }
+            if (parent == null) return null;
+            return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                    m.getDataSourceId(), parent.index(), parentColumns, childColumns, null);
+        }
+        List<String> memberKey = columns(m.getKeyColumns());
+        if (!memberKey.isEmpty() && memberKey.equals(rootKey)) {
+            return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                    m.getDataSourceId(), 0, rootKey, memberKey, null);
+        }
+        Node probe = new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                m.getDataSourceId(), null, List.of(), List.of(), null);
+        FkEdge fk = fks == null ? null : fks.find(probe, root.table());
+        if (fk != null) {
+            return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                    m.getDataSourceId(), 0, List.of(fk.parentColumn()), List.of(fk.childColumn()), null);
+        }
+        return new Node(index, m.getId(), m.getLogicalRole(), m.getTableName(), m.getSchemaName(),
+                m.getDataSourceId(), null, List.of(), List.of(),
+                "No relationship, matching key columns or single-column foreign key to " + root.table() + " was found.");
+    }
+
+    // ------------------------------------------------------------------ targets
+
+    /** Target connection and schema for each node, opened once per target data source. */
+    final class Targets implements AutoCloseable {
+        final Map<Long, DataSourceEntity> byId = new LinkedHashMap<>();
+        final Map<Long, Connection> open = new LinkedHashMap<>();
+        final Map<Integer, Long> nodeTarget = new HashMap<>();
+        final Map<Integer, String> nodeSchema = new HashMap<>();
+        private final Map<Integer, Map<String, Integer>> columnTypes = new HashMap<>();
+
+        Targets(List<Node> nodes, Long defaultTarget, String defaultSchema, List<TargetRoute> routes) {
+            Map<Long, TargetRoute> bySource = new HashMap<>();
+            if (routes != null) for (TargetRoute r : routes) {
+                if (r != null && r.sourceDataSourceId() != null && r.targetDataSourceId() != null) bySource.put(r.sourceDataSourceId(), r);
+            }
+            for (Node n : nodes) {
+                TargetRoute route = n.sourceDataSourceId() == null ? null : bySource.get(n.sourceDataSourceId());
+                Long target = route != null ? route.targetDataSourceId() : defaultTarget;
+                if (target == null) {
+                    throw ApiException.bad("Choose a target data source" + (routes == null || routes.isEmpty() ? "."
+                            : " for tables of source data source #" + n.sourceDataSourceId() + "."));
+                }
+                String schema = route != null && blank(route.targetSchema()) != null ? route.targetSchema().trim()
+                        : blank(defaultSchema) != null ? defaultSchema.trim() : n.schema();
+                nodeTarget.put(n.index(), target);
+                nodeSchema.put(n.index(), schema);
+                byId.computeIfAbsent(target, id -> guardedTarget(id));
+            }
+        }
+
+        Connection connection(Node n) {
+            Long id = nodeTarget.get(n.index());
+            return open.computeIfAbsent(id, k -> {
+                try {
+                    Connection c = connections.openForBulk(byId.get(k));
+                    c.setAutoCommit(false);
+                    return c;
+                } catch (ApiException e) {
+                    throw e;
+                } catch (Exception e) {
+                    throw ApiException.bad("Cannot open target #" + k + ": " + e.getMessage());
+                }
+            });
+        }
+
+        String schema(Node n) { return nodeSchema.get(n.index()); }
+
+        /** SQL types of a node's target table, by lower-case column name (read once per task). */
+        Map<String, Integer> types(Node n) throws SQLException {
+            Map<String, Integer> cached = columnTypes.get(n.index());
+            if (cached == null) {
+                cached = columnTypes(connection(n), schema(n), n.table());
+                columnTypes.put(n.index(), cached);
+            }
+            return cached;
+        }
+
+        /** SQL types of the given columns, in order, so bound values match (a key typed as text into a BIGINT column). */
+        List<Integer> types(Node n, List<String> cols) throws SQLException {
+            Map<String, Integer> all = types(n);
+            List<Integer> out = new ArrayList<>();
+            for (String c : cols) out.add(all.get(c.toLowerCase(Locale.ROOT)));
+            return out;
+        }
+        Long targetId(Node n) { return nodeTarget.get(n.index()); }
+        DataSourceEntity target(Node n) { return byId.get(nodeTarget.get(n.index())); }
+
+        private boolean committed;
+
+        void commit() throws SQLException {
+            for (Connection c : open.values()) c.commit();
+            committed = true;
+        }
+
+        void rollback() {
+            for (Connection c : open.values()) {
+                try { c.rollback(); } catch (Exception ignored) { /* the connection is closed next */ }
+            }
+        }
+
+        @Override public void close() {
+            // Some drivers commit pending work on close (Oracle does), so roll back explicitly first.
+            if (!committed) rollback();
+            for (Connection c : open.values()) {
+                try { c.close(); } catch (Exception ignored) { /* nothing left to do */ }
+            }
+        }
+    }
+
+    /** Targets must be target-capable, visible to the caller, and never production. */
+    private DataSourceEntity guardedTarget(Long id) {
+        DataSourceEntity ds = dataSources.getTargetCapable(id);
+        if ("PROD".equalsIgnoreCase(blank(ds.getEnvironment()) == null ? "" : ds.getEnvironment().trim())) {
+            throw ApiException.forbidden("Target '" + ds.getName() + "' is marked PROD. Entity tasks write only to non-production targets.");
+        }
+        return ds;
+    }
+
+    private FkLookup targetFkLookup(Targets targets) {
+        return (member, rootTable) -> {
+            try {
+                Connection c = targets.connection(member);
+                DatabaseMetaData md = c.getMetaData();
+                for (String table : nameVariants(member.table())) {
+                    Map<String, List<FkEdge>> byName = new LinkedHashMap<>();
+                    try (ResultSet rs = md.getImportedKeys(null, schemaVariant(targets.schema(member), table), table)) {
+                        while (rs.next()) {
+                            if (!rootTable.equalsIgnoreCase(rs.getString("PKTABLE_NAME"))) continue;
+                            byName.computeIfAbsent(String.valueOf(rs.getString("FK_NAME")), k -> new ArrayList<>())
+                                    .add(new FkEdge(rs.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT),
+                                            rs.getString("PKCOLUMN_NAME").toLowerCase(Locale.ROOT)));
+                        }
+                    }
+                    Optional<FkEdge> single = byName.values().stream().filter(l -> l.size() == 1).map(l -> l.get(0)).findFirst();
+                    if (single.isPresent()) return single.get();
+                }
+            } catch (ApiException e) {
+                throw e;
+            } catch (Exception ignored) {
+                // no usable metadata: the member is reported as skipped
+            }
+            return null;
+        };
+    }
+
+    // ------------------------------------------------------------------ footprint (read and delete)
+
+    /** Rows of each table that belong to the given root keys in a target. Only the columns needed to
+     *  reach child tables are read; leaf tables are counted. */
+    record Footprint(Map<Integer, List<Map<String, Object>>> rows, Map<Integer, Long> counts) {}
+
+    Footprint readFootprint(List<Node> nodes, Targets targets, List<List<Object>> rootKeys) throws SQLException {
+        Map<Integer, Set<String>> neededBy = new HashMap<>();
+        for (Node n : nodes) {
+            if (n.skipped() || n.parent() == null) continue;
+            neededBy.computeIfAbsent(n.parent(), k -> new LinkedHashSet<>()).addAll(lower(n.parentColumns()));
+        }
+        Map<Integer, List<Map<String, Object>>> rows = new HashMap<>();
+        Map<Integer, Long> counts = new LinkedHashMap<>();
+        for (Node n : nodes) {
+            if (n.skipped()) continue;
+            List<List<Object>> keys;
+            if (n.parent() == null) {
+                keys = rootKeys;
+            } else {
+                List<Map<String, Object>> parentRows = rows.getOrDefault(n.parent(), List.of());
+                Set<List<Object>> distinct = new LinkedHashSet<>();
+                for (Map<String, Object> row : parentRows) {
+                    List<Object> tuple = new ArrayList<>();
+                    for (String col : n.parentColumns()) tuple.add(row.get(col.toLowerCase(Locale.ROOT)));
+                    if (tuple.stream().noneMatch(Objects::isNull)) distinct.add(tuple);
+                }
+                keys = new ArrayList<>(distinct);
+            }
+            Set<String> needed = neededBy.getOrDefault(n.index(), Set.of());
+            if (keys.isEmpty()) {
+                rows.put(n.index(), List.of());
+                counts.put(n.index(), 0L);
+                continue;
+            }
+            Connection c = targets.connection(n);
+            String from = BusinessEntitySql.name(c, targets.schema(n), n.table());
+            if (needed.isEmpty()) {
+                long total = 0;
+                for (List<List<Object>> chunk : chunks(keys, n.childColumns().size())) {
+                    String sql = "SELECT COUNT(*) FROM " + from + " WHERE " + predicate(c, n.childColumns(), chunk.size());
+                    try (PreparedStatement ps = c.prepareStatement(sql)) {
+                        bind(ps, chunk, targets.types(n, n.childColumns()));
+                        try (ResultSet rs = ps.executeQuery()) { if (rs.next()) total += rs.getLong(1); }
+                    }
+                }
+                counts.put(n.index(), total);
+                rows.put(n.index(), List.of());
+            } else {
+                List<Map<String, Object>> found = new ArrayList<>();
+                List<String> select = new ArrayList<>(needed);
+                StringBuilder cols = new StringBuilder();
+                for (String col : select) { if (cols.length() > 0) cols.append(", "); cols.append(BusinessEntitySql.identifier(c, col)); }
+                for (List<List<Object>> chunk : chunks(keys, n.childColumns().size())) {
+                    String sql = "SELECT " + cols + " FROM " + from + " WHERE " + predicate(c, n.childColumns(), chunk.size());
+                    try (PreparedStatement ps = c.prepareStatement(sql)) {
+                        bind(ps, chunk, targets.types(n, n.childColumns()));
+                        try (ResultSet rs = ps.executeQuery()) {
+                            while (rs.next()) {
+                                Map<String, Object> row = new HashMap<>();
+                                for (int i = 0; i < select.size(); i++) row.put(select.get(i), rs.getObject(i + 1));
+                                found.add(row);
+                                if (found.size() > MAX_FOOTPRINT_ROWS) {
+                                    throw ApiException.bad("More than " + MAX_FOOTPRINT_ROWS + " rows of " + n.table()
+                                            + " belong to these keys. Run the task for fewer keys at a time.");
+                                }
+                            }
+                        }
+                    }
+                }
+                rows.put(n.index(), found);
+                counts.put(n.index(), (long) found.size());
+            }
+        }
+        return new Footprint(rows, counts);
+    }
+
+    /** Delete the footprint, deepest tables first, with the same predicates used to read it. */
+    Map<Integer, Long> deleteRows(List<Node> nodes, Targets targets, List<List<Object>> rootKeys, Footprint footprint)
+            throws SQLException {
+        Map<Integer, Long> deleted = new LinkedHashMap<>();
+        List<Node> reverse = new ArrayList<>(nodes);
+        Collections.reverse(reverse);
+        for (Node n : reverse) {
+            if (n.skipped()) continue;
+            List<List<Object>> keys;
+            if (n.parent() == null) {
+                keys = rootKeys;
+            } else {
+                Set<List<Object>> distinct = new LinkedHashSet<>();
+                for (Map<String, Object> row : footprint.rows().getOrDefault(n.parent(), List.of())) {
+                    List<Object> tuple = new ArrayList<>();
+                    for (String col : n.parentColumns()) tuple.add(row.get(col.toLowerCase(Locale.ROOT)));
+                    if (tuple.stream().noneMatch(Objects::isNull)) distinct.add(tuple);
+                }
+                keys = new ArrayList<>(distinct);
+            }
+            long total = 0;
+            if (!keys.isEmpty()) {
+                Connection c = targets.connection(n);
+                String sql0 = "DELETE FROM " + BusinessEntitySql.name(c, targets.schema(n), n.table()) + " WHERE ";
+                for (List<List<Object>> chunk : chunks(keys, n.childColumns().size())) {
+                    try (PreparedStatement ps = c.prepareStatement(sql0 + predicate(c, n.childColumns(), chunk.size()))) {
+                        bind(ps, chunk, targets.types(n, n.childColumns()));
+                        total += ps.executeUpdate();
+                    } catch (SQLException e) {
+                        throw ApiException.conflict("Could not delete from " + n.table() + ": " + e.getMessage()
+                                + " Another table outside this entity may still reference these rows; add it to the entity"
+                                + " or remove those rows first. Nothing was changed.");
+                    }
+                }
+            }
+            deleted.put(n.index(), total);
+        }
+        return deleted;
+    }
+
+    // ------------------------------------------------------------------ DELETE task
+
+    public TaskResult deleteFootprint(Long entityId, DeleteRequest req) {
+        if (req == null || req.businessKeys() == null || req.businessKeys().isEmpty())
+            throw ApiException.bad("Give at least one business key to delete.");
+        if (req.businessKeys().size() > 1000) throw ApiException.bad("Delete at most 1,000 business keys per task.");
+        boolean dryRun = req.dryRun() == null || req.dryRun();
+        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
+        Long runId = startRun(entityId, null, "DELETE", dryRun, req.targetDataSourceId(), null, null, req);
+        try (Targets targets = new Targets(buildGraphUnchecked(detail), req.targetDataSourceId(), req.targetSchema(), req.routes())) {
+            List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
+            Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
+            try {
+                List<List<Object>> rootKeys = rootKeyTuples(nodes.get(0), req.businessKeys());
+                guardReservations(entityId, req.businessKeys(), t);
+                Footprint footprint = readFootprint(nodes, t, rootKeys);
+                List<Map<String, Object>> tables = new ArrayList<>();
+                Map<Integer, Long> deleted = dryRun ? Map.of() : deleteRows(nodes, t, rootKeys, footprint);
+                for (Node n : nodes) tables.add(tableLine(n, t, footprint.counts().get(n.index()), dryRun ? null : deleted.get(n.index()), null));
+                if (!dryRun) t.commit();
+                String message = dryRun
+                        ? "Dry run: " + sum(footprint.counts()) + " row(s) in " + footprint.counts().size() + " table(s) would be deleted."
+                        : "Deleted " + sum(deleted) + " row(s) for " + req.businessKeys().size() + " business key(s).";
+                TaskResult result = new TaskResult(runId, "DELETE", dryRun ? "PLANNED" : "SUCCEEDED", dryRun, message, tables, List.of(), warnings(nodes));
+                finishRun(runId, result);
+                audit.log(currentUsername(), dryRun ? "BUSINESS_ENTITY_DELETE_PLAN" : "BUSINESS_ENTITY_DELETE",
+                        "entity=" + entityId + " run=" + runId + " keys=" + req.businessKeys().size());
+                return result;
+            } finally {
+                if (t != targets) t.close();
+            }
+        } catch (RuntimeException | SQLException e) {
+            throw fail(runId, e);
+        }
+    }
+
+    // ------------------------------------------------------------------ RELOAD task
+
+    public TaskResult reloadVersion(Long instanceId, int versionNo, ReloadRequest req) {
+        if (req == null) throw ApiException.bad("Choose a target data source.");
+        boolean dryRun = req.dryRun() == null || req.dryRun();
+        BusinessEntityCapsuleService.ProvisionSource source = capsules.provisionSource(instanceId, versionNo);
+        Long entityId = source.instance().getEntityId();
+        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
+        Map<String, Object> businessKey = readMap(source.instance().getBusinessKeyJson());
+        Long runId = startRun(entityId, instanceId, "RELOAD", dryRun, req.targetDataSourceId(), versionNo, null, req);
+        try (Targets targets = new Targets(buildGraphUnchecked(detail), req.targetDataSourceId(), req.targetSchema(), req.routes())) {
+            List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
+            Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
+            try {
+                List<String> warnings = new ArrayList<>(warnings(nodes));
+                Map<Integer, List<Map<String, Object>>> rows = fragmentRows(nodes, source.fragments(), warnings, true);
+                List<List<Object>> rootKeys = rootKeyTuples(nodes.get(0), List.of(businessKey));
+                guardReservations(entityId, List.of(businessKey), t);
+                Footprint footprint = readFootprint(nodes, t, rootKeys);
+                Map<Integer, Long> deleted = dryRun ? Map.of() : deleteRows(nodes, t, rootKeys, footprint);
+                Map<Integer, Long> inserted = new HashMap<>();
+                if (!dryRun) {
+                    for (Node n : nodes) {
+                        List<Map<String, Object>> tableRows = rows.getOrDefault(n.index(), List.of());
+                        if (!n.skipped() && !tableRows.isEmpty()) inserted.put(n.index(), insertRows(t, n, tableRows));
+                    }
+                    t.commit();
+                }
+                List<Map<String, Object>> tables = new ArrayList<>();
+                for (Node n : nodes) {
+                    Map<String, Object> line = tableLine(n, t, footprint.counts().get(n.index()),
+                            dryRun ? null : deleted.get(n.index()), dryRun ? null : inserted.getOrDefault(n.index(), 0L));
+                    line.put("versionRows", rows.getOrDefault(n.index(), List.of()).size());
+                    tables.add(line);
+                }
+                String message = dryRun
+                        ? "Dry run: would replace " + sum(footprint.counts()) + " row(s) with " + countRows(rows) + " row(s) from v" + versionNo + "."
+                        : "Reloaded v" + versionNo + ": deleted " + sum(deleted) + " row(s), inserted " + sum(inserted) + ".";
+                TaskResult result = new TaskResult(runId, "RELOAD", dryRun ? "PLANNED" : "SUCCEEDED", dryRun, message, tables, List.of(), warnings);
+                finishRun(runId, result);
+                if (!dryRun) {
+                    capsules.recordLineage(instanceId, "RELOADED", Map.of("version", versionNo, "runId", runId,
+                            "targetDataSourceId", String.valueOf(req.targetDataSourceId())));
+                }
+                audit.log(currentUsername(), dryRun ? "BUSINESS_ENTITY_RELOAD_PLAN" : "BUSINESS_ENTITY_RELOAD",
+                        "instance=" + instanceId + " version=" + versionNo + " run=" + runId);
+                return result;
+            } finally {
+                if (t != targets) t.close();
+            }
+        } catch (RuntimeException | SQLException e) {
+            throw fail(runId, e);
+        }
+    }
+
+    // ------------------------------------------------------------------ CLONE task
+
+    /** A set of columns that hold the same identifier (a key and every column that refers to it). */
+    record KeyGroup(String name, List<Map.Entry<Integer, String>> columns, String origin) {}
+
+    public TaskResult clone(Long instanceId, CloneRequest req) {
+        if (req == null) throw ApiException.bad("Choose a target data source and the number of copies.");
+        int copies = req.copies() == null ? 1 : req.copies();
+        if (copies < 1 || copies > MAX_COPIES) throw ApiException.bad("Copies must be between 1 and " + MAX_COPIES + ".");
+        boolean dryRun = req.dryRun() == null || req.dryRun();
+        BusinessEntityCapsuleService.ProvisionSource source = capsules.provisionSource(instanceId, req.versionNo());
+        Long entityId = source.instance().getEntityId();
+        BusinessEntityService.BusinessEntityDetail detail = entities.getDetail(entityId);
+        Long runId = startRun(entityId, instanceId, "CLONE", dryRun, req.targetDataSourceId(), source.versionNo(), copies, req);
+        try (Targets targets = new Targets(buildGraphUnchecked(detail), req.targetDataSourceId(), req.targetSchema(), req.routes())) {
+            List<Node> nodes = buildGraph(detail, targetFkLookup(targets), json);
+            Targets t = remap(targets, nodes, req.targetDataSourceId(), req.targetSchema(), req.routes());
+            try {
+                List<String> warnings = new ArrayList<>(warnings(nodes));
+                if (Boolean.TRUE != req.allowTruncated()) {
+                    for (BeEntityFragmentEntity f : source.fragments()) {
+                        if (f.isTruncated()) {
+                            throw ApiException.bad("The capsule's " + f.getTableName() + " fragment was cut off at the capture limit,"
+                                    + " so a clone would be incomplete. Tick 'allow incomplete' to clone it anyway.");
+                        }
+                    }
+                }
+                Map<Integer, List<Map<String, Object>>> rows = fragmentRows(nodes, source.fragments(), warnings, false);
+                if (rows.getOrDefault(0, List.of()).isEmpty())
+                    throw ApiException.bad("The capsule has no stored rows for the root table " + nodes.get(0).table() + ".");
+                long perCopy = countRows(rows);
+                if (perCopy * copies > MAX_CLONE_ROWS) {
+                    throw ApiException.bad(copies + " copies of " + perCopy + " rows is more than " + MAX_CLONE_ROWS
+                            + " rows. Use fewer copies.");
+                }
+                List<KeyGroup> groups = keyGroups(nodes, t, warnings);
+                Map<String, Map<String, Object>> distinctByGroup = new LinkedHashMap<>();
+                for (KeyGroup g : groups) distinctByGroup.put(g.name(), distinctValues(g, rows));
+
+                List<Map<String, Object>> groupLines = new ArrayList<>();
+                Map<String, List<Map<String, Object>>> assigned = new HashMap<>(); // group -> per copy: source -> new
+                if (dryRun) {
+                    for (KeyGroup g : groups) {
+                        Map<String, Object> line = groupLine(g, nodes, distinctByGroup.get(g.name()).size());
+                        line.put("nextValueFrom", previewStart(g, nodes, t, distinctByGroup.get(g.name())));
+                        groupLines.add(line);
+                    }
+                } else {
+                    for (KeyGroup g : groups) {
+                        Map<String, Object> distinct = distinctByGroup.get(g.name());
+                        assigned.put(g.name(), allocate(g, nodes, t, distinct, copies));
+                        groupLines.add(groupLine(g, nodes, distinct.size()));
+                    }
+                }
+
+                Map<Integer, Long> inserted = new HashMap<>();
+                if (!dryRun) {
+                    Map<Integer, Map<String, String>> groupOfColumn = new HashMap<>();
+                    for (KeyGroup g : groups) for (Map.Entry<Integer, String> col : g.columns())
+                        groupOfColumn.computeIfAbsent(col.getKey(), k -> new HashMap<>()).put(col.getValue(), g.name());
+                    for (Node n : nodes) {
+                        List<Map<String, Object>> tableRows = rows.getOrDefault(n.index(), List.of());
+                        if (n.skipped() || tableRows.isEmpty()) continue;
+                        Map<String, String> replace = groupOfColumn.getOrDefault(n.index(), Map.of());
+                        List<Map<String, Object>> out = new ArrayList<>();
+                        for (int copy = 0; copy < copies; copy++) {
+                            for (Map<String, Object> row : tableRows) {
+                                Map<String, Object> copyRow = new LinkedHashMap<>(row);
+                                for (Map.Entry<String, String> r : replace.entrySet()) {
+                                    Object old = row.get(r.getKey());
+                                    if (old == null) continue;
+                                    Object fresh = assigned.get(r.getValue()).get(copy).get(String.valueOf(old));
+                                    if (fresh != null) copyRow.put(r.getKey(), fresh);
+                                }
+                                out.add(copyRow);
+                            }
+                        }
+                        inserted.put(n.index(), insertRows(t, n, out));
+                    }
+                    t.commit();
+                    saveMappings(runId, assigned, distinctByGroup);
+                }
+
+                List<Map<String, Object>> tables = new ArrayList<>();
+                for (Node n : nodes) {
+                    Map<String, Object> line = tableLine(n, t, null, null, dryRun ? null : inserted.getOrDefault(n.index(), 0L));
+                    int per = rows.getOrDefault(n.index(), List.of()).size();
+                    line.put("rowsPerCopy", per);
+                    line.put("rowsToInsert", (long) per * copies);
+                    tables.add(line);
+                }
+                String message = dryRun
+                        ? "Dry run: " + copies + " cop" + (copies == 1 ? "y" : "ies") + " of " + perCopy + " row(s) each; "
+                            + groups.size() + " key group(s) get new values."
+                        : "Cloned " + copies + " cop" + (copies == 1 ? "y" : "ies") + ": inserted " + sum(inserted) + " row(s).";
+                TaskResult result = new TaskResult(runId, "CLONE", dryRun ? "PLANNED" : "SUCCEEDED", dryRun, message, tables, groupLines, warnings);
+                finishRun(runId, result);
+                if (!dryRun) {
+                    capsules.recordLineage(instanceId, "CLONED", Map.of("copies", copies, "runId", runId,
+                            "version", source.versionNo(), "targetDataSourceId", String.valueOf(req.targetDataSourceId())));
+                }
+                audit.log(currentUsername(), dryRun ? "BUSINESS_ENTITY_CLONE_PLAN" : "BUSINESS_ENTITY_CLONE",
+                        "instance=" + instanceId + " copies=" + copies + " run=" + runId);
+                return result;
+            } finally {
+                if (t != targets) t.close();
+            }
+        } catch (RuntimeException | SQLException e) {
+            throw fail(runId, e);
+        }
+    }
+
+    /**
+     * Key groups: the root key, every column joined to it through a relationship (union of the
+     * parent/child column pairs), and each table's own primary key when no group covers it yet.
+     */
+    List<KeyGroup> keyGroups(List<Node> nodes, Targets targets, List<String> warnings) {
+        Map<String, String> parent = new LinkedHashMap<>();
+        Function<String, String> find = new Function<>() {
+            @Override public String apply(String x) {
+                String p = parent.get(x);
+                if (p == null || p.equals(x)) return x;
+                String r = apply(p);
+                parent.put(x, r);
+                return r;
+            }
+        };
+        java.util.function.BiConsumer<String, String> union = (a, b) -> {
+            parent.putIfAbsent(a, a);
+            parent.putIfAbsent(b, b);
+            String ra = find.apply(a), rb = find.apply(b);
+            if (!ra.equals(rb)) parent.put(rb, ra); // the earlier (parent-side) column names the group
+        };
+        Map<String, String> origin = new HashMap<>();
+        Node root = nodes.get(0);
+        for (String col : root.childColumns()) { String id = cell(root.index(), col); parent.putIfAbsent(id, id); origin.putIfAbsent(id, "Root key"); }
+        for (Node n : nodes) {
+            if (n.skipped() || n.parent() == null) continue;
+            for (int i = 0; i < n.childColumns().size(); i++) {
+                String p = cell(n.parent(), n.parentColumns().get(i));
+                union.accept(p, cell(n.index(), n.childColumns().get(i)));
+                origin.putIfAbsent(find.apply(p), "Relationship key");
+            }
+        }
+        for (Node n : nodes) {
+            if (n.skipped()) continue;
+            List<String> pk = primaryKey(targets, n);
+            if (pk.isEmpty()) continue;
+            boolean covered = pk.stream().anyMatch(col -> parent.containsKey(cell(n.index(), col)));
+            if (covered) continue;
+            String first = pk.get(0);
+            String id = cell(n.index(), first);
+            parent.putIfAbsent(id, id);
+            origin.putIfAbsent(id, "Primary key of " + n.table());
+            if (pk.size() > 1) {
+                warnings.add(n.table() + " has a composite primary key; only " + first + " gets new values in each copy.");
+            }
+        }
+        Map<String, List<Map.Entry<Integer, String>>> members = new LinkedHashMap<>();
+        for (String id : parent.keySet()) {
+            String rootId = find.apply(id);
+            int bar = id.indexOf('|');
+            members.computeIfAbsent(rootId, k -> new ArrayList<>())
+                    .add(Map.entry(Integer.parseInt(id.substring(0, bar)), id.substring(bar + 1)));
+        }
+        List<KeyGroup> groups = new ArrayList<>();
+        for (Map.Entry<String, List<Map.Entry<Integer, String>>> e : members.entrySet()) {
+            int bar = e.getKey().indexOf('|');
+            Node owner = nodes.get(Integer.parseInt(e.getKey().substring(0, bar)));
+            String name = (owner.table() + "." + e.getKey().substring(bar + 1)).toLowerCase(Locale.ROOT);
+            groups.add(new KeyGroup(name, e.getValue(), origin.getOrDefault(e.getKey(), "Key")));
+        }
+        return groups;
+    }
+
+    private static String cell(int node, String column) { return node + "|" + column.toLowerCase(Locale.ROOT); }
+
+    private List<String> primaryKey(Targets targets, Node n) {
+        try {
+            DatabaseMetaData md = targets.connection(n).getMetaData();
+            for (String table : nameVariants(n.table())) {
+                TreeMap<Integer, String> ordered = new TreeMap<>();
+                try (ResultSet rs = md.getPrimaryKeys(null, schemaVariant(targets.schema(n), table), table)) {
+                    while (rs.next()) ordered.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
+                }
+                if (!ordered.isEmpty()) return new ArrayList<>(ordered.values());
+            }
+        } catch (ApiException e) {
+            throw e;
+        } catch (Exception ignored) {
+            // without metadata the table keeps its own key values; the insert reports any clash
+        }
+        return List.of();
+    }
+
+    /** Distinct source values of a group, keyed by their text form (so 42 and "42" are one key). */
+    private static Map<String, Object> distinctValues(KeyGroup g, Map<Integer, List<Map<String, Object>>> rows) {
+        Map<String, Object> distinct = new LinkedHashMap<>();
+        for (Map.Entry<Integer, String> col : g.columns()) {
+            for (Map<String, Object> row : rows.getOrDefault(col.getKey(), List.of())) {
+                Object v = row.get(col.getValue());
+                if (v != null) distinct.putIfAbsent(String.valueOf(v), v);
+            }
+        }
+        return distinct;
+    }
+
+    /**
+     * New values for every copy. A shared counter starts above both the stored high-water mark and
+     * the highest value already in the target; each value keeps its shape (prefix, zero padding,
+     * suffix, number or text) and is checked against every column of the group before use.
+     */
+    List<Map<String, Object>> allocate(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct, int copies)
+            throws SQLException {
+        Long targetId = targets.targetId(nodes.get(g.columns().get(0).getKey()));
+        List<Map<String, Object>> perCopy = new ArrayList<>();
+        for (int i = 0; i < copies; i++) perCopy.add(new LinkedHashMap<>());
+        if (distinct.isEmpty()) return perCopy;
+        List<String> sources = new ArrayList<>(distinct.keySet());
+        long need = (long) sources.size() * copies;
+        long targetMax = targetMaxNumber(g, nodes, targets);
+        for (int attempt = 0; attempt < 8; attempt++) {
+            long highWater = readHighWater(g.name(), targetId);
+            long counter = Math.max(highWater, targetMax);
+            for (Map<String, Object> m : perCopy) m.clear();
+            ArrayDeque<int[]> open = new ArrayDeque<>();
+            for (int c = 0; c < copies; c++) for (int i = 0; i < sources.size(); i++) open.add(new int[]{c, i});
+            long drawn = 0;
+            while (!open.isEmpty()) {
+                List<int[]> slots = new ArrayList<>();
+                List<Object> values = new ArrayList<>();
+                while (slots.size() < IN_CHUNK && !open.isEmpty()) {
+                    int[] slot = open.poll();
+                    slots.add(slot);
+                    values.add(shape(distinct.get(sources.get(slot[1])), ++counter));
+                }
+                drawn += values.size();
+                if (drawn > need * 4 + 10_000)
+                    throw ApiException.conflict("Could not find free key values for " + g.name() + " in the target.");
+                Set<String> taken = existingValues(g, nodes, targets, values);
+                for (int k = 0; k < slots.size(); k++) {
+                    if (taken.contains(String.valueOf(values.get(k)))) { open.add(slots.get(k)); continue; }
+                    perCopy.get(slots.get(k)[0]).put(sources.get(slots.get(k)[1]), values.get(k));
+                }
+            }
+            if (bumpHighWater(g.name(), targetId, highWater, counter)) return perCopy;
+            // another task moved the high-water mark meanwhile: allocate again above it
+        }
+        throw ApiException.conflict("Key values for " + g.name() + " are being allocated by another task. Try again.");
+    }
+
+    /** A new value with the same shape as the old one: 10025 → 10026, "CUST-00042" → "CUST-00107". */
+    static Object shape(Object source, long n) {
+        if (source instanceof BigDecimal) return BigDecimal.valueOf(n);
+        if (source instanceof BigInteger) return BigInteger.valueOf(n);
+        if (source instanceof Integer) {
+            if (n > Integer.MAX_VALUE) throw ApiException.bad("New key " + n + " does not fit an integer column.");
+            return (int) n;
+        }
+        if (source instanceof Number) return n;
+        String text = String.valueOf(source);
+        Matcher m = KEY_SHAPE.matcher(text);
+        if (m.matches()) {
+            String digits = Long.toString(n);
+            int width = m.group(2).length();
+            if (digits.length() < width) digits = "0".repeat(width - digits.length()) + digits;
+            return m.group(1) + digits + m.group(3);
+        }
+        return text + "-" + n;
+    }
+
+    private static long numberPart(Object value) {
+        if (value == null) return 0;
+        if (value instanceof Number num) return num.longValue();
+        Matcher m = Pattern.compile("(\\d+)(?!.*\\d)").matcher(String.valueOf(value));
+        if (!m.find()) return 0;
+        String digits = m.group(1);
+        if (digits.length() > 18) return 0;
+        return Long.parseLong(digits);
+    }
+
+    private long targetMaxNumber(KeyGroup g, List<Node> nodes, Targets targets) throws SQLException {
+        long max = 0;
+        for (Map.Entry<Integer, String> col : g.columns()) {
+            Node n = nodes.get(col.getKey());
+            Connection c = targets.connection(n);
+            String sql = "SELECT MAX(" + BusinessEntitySql.identifier(c, col.getValue()) + ") FROM "
+                    + BusinessEntitySql.name(c, targets.schema(n), n.table());
+            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
+                if (rs.next()) max = Math.max(max, numberPart(rs.getObject(1)));
+            }
+        }
+        return max;
+    }
+
+    private Object previewStart(KeyGroup g, List<Node> nodes, Targets targets, Map<String, Object> distinct) throws SQLException {
+        if (distinct.isEmpty()) return null;
+        Long targetId = targets.targetId(nodes.get(g.columns().get(0).getKey()));
+        long start = Math.max(readHighWater(g.name(), targetId), targetMaxNumber(g, nodes, targets)) + 1;
+        return shape(distinct.values().iterator().next(), start);
+    }
+
+    private Set<String> existingValues(KeyGroup g, List<Node> nodes, Targets targets, List<Object> values) throws SQLException {
+        Set<String> taken = new HashSet<>();
+        for (Map.Entry<Integer, String> col : g.columns()) {
+            Node n = nodes.get(col.getKey());
+            Connection c = targets.connection(n);
+            String column = BusinessEntitySql.identifier(c, col.getValue());
+            String sql = "SELECT " + column + " FROM " + BusinessEntitySql.name(c, targets.schema(n), n.table())
+                    + " WHERE " + column + " IN (" + String.join(",", Collections.nCopies(values.size(), "?")) + ")";
+            Integer type = targets.types(n).get(col.getValue());
+            try (PreparedStatement ps = c.prepareStatement(sql)) {
+                for (int i = 0; i < values.size(); i++) ps.setObject(i + 1, coerce(values.get(i), type));
+                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) taken.add(String.valueOf(rs.getObject(1))); }
+            }
+        }
+        return taken;
+    }
+
+    private long readHighWater(String group, Long targetId) {
+        List<Long> found = jdbc.queryForList(
+                "SELECT high_water FROM be_key_sequences WHERE group_name = ? AND target_data_source_id = ?",
+                Long.class, group, targetId);
+        if (!found.isEmpty()) return found.get(0);
+        try {
+            jdbc.update("INSERT INTO be_key_sequences (group_name, target_data_source_id, high_water, updated_at) VALUES (?, ?, 0, ?)",
+                    group, targetId, Timestamp.from(Instant.now()));
+        } catch (DuplicateKeyException ignored) {
+            // created by a concurrent task
+        }
+        return jdbc.queryForObject("SELECT high_water FROM be_key_sequences WHERE group_name = ? AND target_data_source_id = ?",
+                Long.class, group, targetId);
+    }
+
+    private boolean bumpHighWater(String group, Long targetId, long expected, long next) {
+        return jdbc.update("UPDATE be_key_sequences SET high_water = ?, updated_at = ? "
+                        + "WHERE group_name = ? AND target_data_source_id = ? AND high_water = ?",
+                next, Timestamp.from(Instant.now()), group, targetId, expected) == 1;
+    }
+
+    private void saveMappings(Long runId, Map<String, List<Map<String, Object>>> assigned, Map<String, Map<String, Object>> distinct) {
+        List<Object[]> batch = new ArrayList<>();
+        for (Map.Entry<String, List<Map<String, Object>>> g : assigned.entrySet()) {
+            for (int copy = 0; copy < g.getValue().size(); copy++) {
+                for (Map.Entry<String, Object> m : g.getValue().get(copy).entrySet()) {
+                    batch.add(new Object[]{runId, g.getKey(), copy + 1, clip(m.getKey()), clip(String.valueOf(m.getValue()))});
+                }
+            }
+        }
+        if (!batch.isEmpty()) {
+            jdbc.batchUpdate("INSERT INTO be_key_mappings (run_id, group_name, copy_no, source_value, target_value) VALUES (?, ?, ?, ?, ?)", batch);
+        }
+    }
+
+    // ------------------------------------------------------------------ history and report
+
+    public List<Map<String, Object>> runs(Long entityId) {
+        entities.getDetail(entityId);
+        List<Map<String, Object>> list = jdbc.queryForList("""
+                SELECT id, entity_id AS "entityId", instance_id AS "instanceId", task_type AS "taskType", status,
+                       dry_run AS "dryRun", target_data_source_id AS "targetDataSourceId", version_no AS "versionNo",
+                       copies, message, requested_by AS "requestedBy", started_at AS "startedAt", finished_at AS "finishedAt"
+                  FROM be_entity_task_runs WHERE entity_id = ? ORDER BY id DESC
+                """, entityId);
+        return list.size() > 100 ? list.subList(0, 100) : list;
+    }
+
+    public Map<String, Object> keyMappings(Long runId) {
+        List<Map<String, Object>> run = jdbc.queryForList(
+                "SELECT entity_id AS \"entityId\", task_type AS \"taskType\", status FROM be_entity_task_runs WHERE id = ?", runId);
+        if (run.isEmpty()) throw ApiException.notFound("Entity task run not found: " + runId);
+        entities.getDetail(((Number) run.get(0).get("entityId")).longValue());
+        List<Map<String, Object>> rows = jdbc.queryForList("""
+                SELECT group_name AS "group", copy_no AS "copy", source_value AS "oldValue", target_value AS "newValue"
+                  FROM be_key_mappings WHERE run_id = ? ORDER BY group_name, copy_no, id
+                """, runId);
+        Map<String, Object> out = new LinkedHashMap<>();
+        out.put("runId", runId);
+        out.put("taskType", run.get(0).get("taskType"));
+        out.put("status", run.get(0).get("status"));
+        out.put("mappings", rows);
+        return out;
+    }
+
+    // ------------------------------------------------------------------ shared helpers
+
+    /** Rows per node from capsule fragments. Only MASKED fragments carry rows; others are reported. */
+    private Map<Integer, List<Map<String, Object>>> fragmentRows(List<Node> nodes, List<BeEntityFragmentEntity> fragments,
+                                                                List<String> warnings, boolean reload) {
+        Map<Long, BeEntityFragmentEntity> byMember = new HashMap<>();
+        for (BeEntityFragmentEntity f : fragments) if (f.getMemberId() != null) byMember.put(f.getMemberId(), f);
+        Map<Integer, List<Map<String, Object>>> rows = new HashMap<>();
+        for (Node n : nodes) {
+            if (n.skipped()) continue;
+            BeEntityFragmentEntity f = byMember.get(n.memberId());
+            if (f == null) {
+                warnings.add(n.table() + ": the capsule version has no fragment for this table" + (reload ? "; its rows are deleted and not reloaded." : "."));
+                continue;
+            }
+            if (!"MASKED".equalsIgnoreCase(f.getFragmentType()) || f.getPayloadJson() == null) {
+                warnings.add(n.table() + ": fragment is " + f.getFragmentType() + ", so it has no stored rows"
+                        + (reload ? "; its rows are deleted and not reloaded." : " to copy."));
+                continue;
+            }
+            try {
+                List<Map<String, Object>> parsed = json.readValue(f.getPayloadJson(), new TypeReference<List<Map<String, Object>>>() {});
+                List<Map<String, Object>> lowered = new ArrayList<>();
+                for (Map<String, Object> r : parsed) {
+                    Map<String, Object> l = new LinkedHashMap<>();
+                    r.forEach((k, v) -> l.put(k.toLowerCase(Locale.ROOT), v));
+                    lowered.add(l);
+                }
+                rows.put(n.index(), lowered);
+            } catch (Exception e) {
+                throw ApiException.bad("Could not read stored rows of " + n.table() + ": " + e.getMessage());
+            }
+        }
+        return rows;
+    }
+
+    private long insertRows(Targets targets, Node n, List<Map<String, Object>> rows) throws SQLException {
+        if (rows.isEmpty()) return 0;
+        Connection c = targets.connection(n);
+        List<String> cols = new ArrayList<>(rows.get(0).keySet());
+        StringBuilder names = new StringBuilder();
+        for (String col : cols) { if (names.length() > 0) names.append(','); names.append(BusinessEntitySql.identifier(c, col)); }
+        String sql = "INSERT INTO " + BusinessEntitySql.name(c, targets.schema(n), n.table()) + " (" + names + ") VALUES ("
+                + String.join(",", Collections.nCopies(cols.size(), "?")) + ")";
+        Map<String, Integer> types = targets.types(n);
+        long inserted = 0;
+        try (PreparedStatement ps = c.prepareStatement(sql)) {
+            int pending = 0;
+            for (Map<String, Object> row : rows) {
+                for (int i = 0; i < cols.size(); i++) ps.setObject(i + 1, coerce(row.get(cols.get(i)), types.get(cols.get(i))));
+                ps.addBatch();
+                if (++pending == 1000) { inserted += batchCount(ps.executeBatch()); pending = 0; }
+            }
+            if (pending > 0) inserted += batchCount(ps.executeBatch());
+        } catch (SQLException e) {
+            SQLException next = e.getNextException();
+            throw ApiException.conflict("Could not insert into " + n.table() + ": "
+                    + (next != null ? next.getMessage() : e.getMessage()) + " Nothing was changed.");
+        }
+        return inserted;
+    }
+
+    private static Map<String, Integer> columnTypes(Connection c, String schema, String table) throws SQLException {
+        Map<String, Integer> types = new HashMap<>();
+        try (Statement s = c.createStatement();
+             ResultSet rs = s.executeQuery("SELECT * FROM " + BusinessEntitySql.name(c, schema, table) + " WHERE 1 = 0")) {
+            java.sql.ResultSetMetaData md = rs.getMetaData();
+            for (int i = 1; i <= md.getColumnCount(); i++) types.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), md.getColumnType(i));
+        }
+        return types;
+    }
+
+    /**
+     * Capsules store dates, times, decimals and binary data as text (a portable JSON form). Turn them
+     * back into typed values so drivers such as PostgreSQL accept them for typed columns.
+     */
+    static Object coerce(Object value, Integer sqlType) {
+        if (value == null || sqlType == null) return value;
+        try {
+            switch (sqlType) {
+                case java.sql.Types.DATE -> {
+                    if (value instanceof String s) return java.sql.Date.valueOf(s.trim().substring(0, 10));
+                }
+                case java.sql.Types.TIMESTAMP -> {
+                    if (value instanceof String s) return Timestamp.valueOf(s.trim().replace('T', ' ').replaceAll("(Z|[+-]\\d{2}:?\\d{2})$", ""));
+                }
+                case java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> {
+                    if (value instanceof String s) {
+                        String t = s.trim().replace(' ', 'T');
+                        if (t.matches(".*[+-]\\d{2}$")) t = t + ":00";
+                        return java.time.OffsetDateTime.parse(t);
+                    }
+                }
+                case java.sql.Types.TIME -> {
+                    if (value instanceof String s) return java.sql.Time.valueOf(s.trim().substring(0, 8));
+                }
+                case java.sql.Types.NUMERIC, java.sql.Types.DECIMAL -> {
+                    if (value instanceof String || value instanceof Number) return new BigDecimal(String.valueOf(value).trim());
+                }
+                case java.sql.Types.BIGINT -> {
+                    if (value instanceof String || value instanceof Number) return new BigDecimal(String.valueOf(value).trim()).longValueExact();
+                }
+                case java.sql.Types.INTEGER, java.sql.Types.SMALLINT, java.sql.Types.TINYINT -> {
+                    if (value instanceof String || value instanceof Number) return new BigDecimal(String.valueOf(value).trim()).intValueExact();
+                }
+                case java.sql.Types.REAL, java.sql.Types.FLOAT, java.sql.Types.DOUBLE -> {
+                    if (value instanceof String || value instanceof Number) return Double.parseDouble(String.valueOf(value).trim());
+                }
+                case java.sql.Types.BOOLEAN, java.sql.Types.BIT -> {
+                    if (value instanceof String s) return Boolean.parseBoolean(s.trim()) || "1".equals(s.trim());
+                }
+                case java.sql.Types.BINARY, java.sql.Types.VARBINARY, java.sql.Types.LONGVARBINARY, java.sql.Types.BLOB -> {
+                    if (value instanceof String s) return Base64.getDecoder().decode(s);
+                }
+                case java.sql.Types.CHAR, java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR, java.sql.Types.NCHAR,
+                        java.sql.Types.NVARCHAR, java.sql.Types.LONGNVARCHAR, java.sql.Types.CLOB, java.sql.Types.NCLOB -> {
+                    if (!(value instanceof String)) return String.valueOf(value);
+                }
+                default -> { }
+            }
+        } catch (RuntimeException ignored) {
+            // leave the value as stored; the database reports a clear error if it cannot take it
+        }
+        return value;
+    }
+
+    private static long batchCount(int[] counts) {
+        long total = 0;
+        for (int n : counts) total += n == Statement.SUCCESS_NO_INFO ? 1 : Math.max(n, 0);
+        return total;
+    }
+
+    private List<List<Object>> rootKeyTuples(Node root, List<Map<String, Object>> businessKeys) {
+        List<List<Object>> tuples = new ArrayList<>();
+        for (Map<String, Object> key : businessKeys) {
+            Map<String, Object> lower = new HashMap<>();
+            if (key != null) key.forEach((k, v) -> lower.put(k.toLowerCase(Locale.ROOT), v));
+            List<Object> tuple = new ArrayList<>();
+            for (String col : root.childColumns()) {
+                Object v = lower.get(col.toLowerCase(Locale.ROOT));
+                if (v == null) throw ApiException.bad("Each business key needs a value for " + col + ".");
+                tuple.add(v);
+            }
+            tuples.add(tuple);
+        }
+        return tuples;
+    }
+
+    /** Refuse to change an entity another user has reserved in the same environment. */
+    private void guardReservations(Long entityId, List<Map<String, Object>> keys, Targets targets) {
+        AccessPrincipal principal = AccessContext.current().orElse(null);
+        if (principal != null && principal.isAdmin()) return;
+        String me = principal == null ? "system" : principal.username();
+        Set<String> environments = new HashSet<>();
+        for (DataSourceEntity ds : targets.byId.values()) {
+            if (blank(ds.getEnvironment()) != null) environments.add(ds.getEnvironment().trim().toUpperCase(Locale.ROOT));
+        }
+        Set<String> wanted = new HashSet<>();
+        for (Map<String, Object> k : keys) wanted.add(canonical(k));
+        List<Map<String, Object>> active = jdbc.queryForList("""
+                SELECT id, reserved_by AS "reservedBy", environment, business_key_values_json AS "keys"
+                  FROM business_entity_reservations
+                 WHERE entity_id = ? AND status = 'ACTIVE' AND expires_at > ?
+                """, entityId, Timestamp.from(Instant.now()));
+        for (Map<String, Object> r : active) {
+            String owner = String.valueOf(r.get("reservedBy"));
+            if (owner.equalsIgnoreCase(me)) continue;
+            String env = r.get("environment") == null ? null : blank(String.valueOf(r.get("environment")));
+            if (env != null && !environments.isEmpty() && !environments.contains(env.toUpperCase(Locale.ROOT))) continue;
+            try {
+                List<Map<String, Object>> held = json.readValue(String.valueOf(r.get("keys")), new TypeReference<List<Map<String, Object>>>() {});
+                for (Map<String, Object> h : held) {
+                    if (wanted.contains(canonical(h))) {
+                        throw ApiException.conflict("Business key " + canonical(h) + " is reserved by " + owner
+                                + " (reservation #" + r.get("id") + "). Ask them to release it first.");
+                    }
+                }
+            } catch (ApiException e) {
+                throw e;
+            } catch (Exception ignored) {
+                // unreadable reservation keys cannot be matched
+            }
+        }
+    }
+
+    private Map<String, Object> tableLine(Node n, Targets t, Long found, Long deleted, Long inserted) {
+        Map<String, Object> line = new LinkedHashMap<>();
+        line.put("table", n.table());
+        line.put("role", n.role());
+        line.put("targetDataSourceId", t.targetId(n));
+        line.put("targetSchema", t.schema(n));
+        if (n.parent() != null) line.put("joinsOn", String.join(",", n.childColumns()));
+        if (n.skipped()) line.put("skipped", n.skipReason());
+        if (found != null) line.put("rowsFound", found);
+        if (deleted != null) line.put("rowsDeleted", deleted);
+        if (inserted != null) line.put("rowsInserted", inserted);
+        return line;
+    }
+
+    private static Map<String, Object> groupLine(KeyGroup g, List<Node> nodes, int distinct) {
+        Map<String, Object> line = new LinkedHashMap<>();
+        line.put("group", g.name());
+        line.put("origin", g.origin());
+        List<String> cols = new ArrayList<>();
+        for (Map.Entry<Integer, String> c : g.columns()) cols.add(nodes.get(c.getKey()).table() + "." + c.getValue());
+        line.put("columns", cols);
+        line.put("distinctValues", distinct);
+        return line;
+    }
+
+    private static List<String> warnings(List<Node> nodes) {
+        List<String> w = new ArrayList<>();
+        for (Node n : nodes) if (n.skipped()) w.add(n.table() + " is left out: " + n.skipReason());
+        return w;
+    }
+
+    /** The graph without foreign-key lookups, used only to know which targets to open. */
+    private List<Node> buildGraphUnchecked(BusinessEntityService.BusinessEntityDetail detail) {
+        return buildGraph(detail, null, json);
+    }
+
+    /** Targets opened for the first graph also serve the final graph when every node maps the same way. */
+    private Targets remap(Targets opened, List<Node> nodes, Long target, String schema, List<TargetRoute> routes) {
+        boolean same = true;
+        for (Node n : nodes) if (!opened.nodeTarget.containsKey(n.index())) { same = false; break; }
+        if (same) {
+            Targets fresh = new Targets(nodes, target, schema, routes);
+            opened.nodeTarget.putAll(fresh.nodeTarget);
+            opened.nodeSchema.putAll(fresh.nodeSchema);
+            return opened;
+        }
+        return new Targets(nodes, target, schema, routes);
+    }
+
+    private Long startRun(Long entityId, Long instanceId, String type, boolean dryRun, Long targetId,
+                          Integer versionNo, Integer copies, Object request) {
+        GeneratedKeyHolder keys = new GeneratedKeyHolder();
+        String requestJson = write(request);
+        jdbc.update(con -> {
+            PreparedStatement ps = con.prepareStatement("""
+                    INSERT INTO be_entity_task_runs (entity_id, instance_id, task_type, status, dry_run, target_data_source_id,
+                        version_no, copies, request_json, requested_by, started_at)
+                    VALUES (?, ?, ?, 'RUNNING', ?, ?, ?, ?, ?, ?, ?)
+                    """, new String[]{"id"});
+            ps.setLong(1, entityId);
+            ps.setObject(2, instanceId);
+            ps.setString(3, type);
+            ps.setBoolean(4, dryRun);
+            ps.setObject(5, targetId);
+            ps.setObject(6, versionNo);
+            ps.setObject(7, copies);
+            ps.setString(8, requestJson);
+            ps.setString(9, currentUsername());
+            ps.setTimestamp(10, Timestamp.from(Instant.now()));
+            return ps;
+        }, keys);
+        Number id = keys.getKeys() != null && keys.getKeys().get("id") != null ? (Number) keys.getKeys().get("id") : keys.getKey();
+        return id.longValue();
+    }
+
+    private void finishRun(Long runId, TaskResult result) {
+        jdbc.update("UPDATE be_entity_task_runs SET status = ?, result_json = ?, message = ?, finished_at = ? WHERE id = ?",
+                result.status(), write(result), clip2000(result.message()), Timestamp.from(Instant.now()), runId);
+    }
+
+    private RuntimeException fail(Long runId, Exception e) {
+        String message = e instanceof ApiException ? e.getMessage() : "Task failed: " + e.getMessage();
+        try {
+            jdbc.update("UPDATE be_entity_task_runs SET status = 'FAILED', message = ?, finished_at = ? WHERE id = ?",
+                    clip2000(message), Timestamp.from(Instant.now()), runId);
+        } catch (Exception ignored) {
+            // the original error matters more
+        }
+        return e instanceof ApiException api ? api : ApiException.bad(message);
+    }
+
+    private static String predicate(Connection c, List<String> columns, int tuples) throws SQLException {
+        if (columns.size() == 1) {
+            return BusinessEntitySql.identifier(c, columns.get(0)) + " IN (" + String.join(",", Collections.nCopies(tuples, "?")) + ")";
+        }
+        StringBuilder one = new StringBuilder("(");
+        for (int i = 0; i < columns.size(); i++) {
+            if (i > 0) one.append(" AND ");
+            one.append(BusinessEntitySql.identifier(c, columns.get(i))).append(" = ?");
+        }
+        one.append(')');
+        return String.join(" OR ", Collections.nCopies(tuples, one.toString()));
+    }
+
+    private static void bind(PreparedStatement ps, List<List<Object>> tuples, List<Integer> types) throws SQLException {
+        int p = 1;
+        for (List<Object> t : tuples) {
+            for (int i = 0; i < t.size(); i++) ps.setObject(p++, coerce(t.get(i), i < types.size() ? types.get(i) : null));
+        }
+    }
+
+    private static List<List<List<Object>>> chunks(List<List<Object>> keys, int width) {
+        int size = width == 1 ? IN_CHUNK : TUPLE_CHUNK;
+        List<List<List<Object>>> out = new ArrayList<>();
+        for (int i = 0; i < keys.size(); i += size) out.add(keys.subList(i, Math.min(keys.size(), i + size)));
+        return out;
+    }
+
+    private static List<String> nameVariants(String name) {
+        LinkedHashSet<String> v = new LinkedHashSet<>();
+        v.add(name);
+        v.add(name.toUpperCase(Locale.ROOT));
+        v.add(name.toLowerCase(Locale.ROOT));
+        return new ArrayList<>(v);
+    }
+
+    private static String schemaVariant(String schema, String tableVariant) {
+        if (schema == null || schema.isBlank()) return null;
+        if (tableVariant.equals(tableVariant.toUpperCase(Locale.ROOT))) return schema.toUpperCase(Locale.ROOT);
+        if (tableVariant.equals(tableVariant.toLowerCase(Locale.ROOT))) return schema.toLowerCase(Locale.ROOT);
+        return schema;
+    }
+
+    private static Map<String, Object> relation(BusinessEntityMemberEntity m, ObjectMapper json) {
+        String raw = blank(m.getRelationshipJson());
+        if (raw == null) return null;
+        try {
+            Map<String, Object> r = json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
+            return r.isEmpty() ? null : r;
+        } catch (Exception e) {
+            return Map.of();
+        }
+    }
+
+    private static BusinessEntityMemberEntity rootMember(BusinessEntityService.BusinessEntityDetail detail) {
+        String root = detail.entity().getRootTable();
+        if (root != null) for (BusinessEntityMemberEntity m : detail.members()) if (root.equalsIgnoreCase(m.getTableName())) return m;
+        return detail.members().get(0);
+    }
+
+    private static List<String> columns(String raw) {
+        if (raw == null || raw.isBlank()) return List.of();
+        List<String> out = new ArrayList<>();
+        for (String part : raw.split(",")) if (!part.isBlank()) out.add(part.trim().toLowerCase(Locale.ROOT));
+        return out;
+    }
+
+    private static List<String> lower(List<String> cols) {
+        List<String> out = new ArrayList<>();
+        for (String c : cols) out.add(c.toLowerCase(Locale.ROOT));
+        return out;
+    }
+
+    private static String canonical(Map<String, Object> key) {
+        TreeMap<String, String> sorted = new TreeMap<>();
+        if (key != null) key.forEach((k, v) -> sorted.put(k.toLowerCase(Locale.ROOT), String.valueOf(v)));
+        StringBuilder b = new StringBuilder();
+        sorted.forEach((k, v) -> { if (b.length() > 0) b.append('|'); b.append(k).append('=').append(v); });
+        return b.toString();
+    }
+
+    private static long sum(Map<Integer, Long> counts) {
+        long s = 0;
+        for (Long v : counts.values()) s += v == null ? 0 : v;
+        return s;
+    }
+
+    private static long countRows(Map<Integer, List<Map<String, Object>>> rows) {
+        long s = 0;
+        for (List<Map<String, Object>> r : rows.values()) s += r.size();
+        return s;
+    }
+
+    private Map<String, Object> readMap(String raw) {
+        try { return json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {}); }
+        catch (Exception e) { throw ApiException.bad("Could not read the capsule's business key."); }
+    }
+
+    private String write(Object value) {
+        try { return json.writeValueAsString(value == null ? Map.of() : value); }
+        catch (Exception e) { return "{}"; }
+    }
+
+    private static String clip(String s) { return s == null ? "" : s.length() > 400 ? s.substring(0, 400) : s; }
+    private static String clip2000(String s) { return s == null ? null : s.length() > 2000 ? s.substring(0, 2000) : s; }
+    private static String text(Object v) { return v == null ? null : blank(String.valueOf(v)); }
+    private static boolean equalsIgnoreCase(String a, String b) { return a != null && a.equalsIgnoreCase(b); }
+    private static String firstNonBlank(String a, String b) { return blank(a) != null ? a : b; }
+
+    private static String blank(String v) {
+        if (v == null) return null;
+        String t = v.trim();
+        return t.isEmpty() ? null : t;
+    }
+
+    private static String currentUsername() {
+        return AccessContext.current().map(AccessPrincipal::username).orElse("system");
+    }
+}
diff --git a/src/main/resources/db/migration/V118__entity_lifecycle_tasks.sql b/src/main/resources/db/migration/V118__entity_lifecycle_tasks.sql
new file mode 100644
index 0000000..c4c6a59
--- /dev/null
+++ b/src/main/resources/db/migration/V118__entity_lifecycle_tasks.sql
@@ -0,0 +1,43 @@
+-- Entity lifecycle tasks on a target environment: clone an entity with new keys, reload a stored
+-- capsule version, and delete an entity's footprint. Each run is recorded with its request and result.
+CREATE TABLE be_entity_task_runs (
+    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
+    entity_id BIGINT NOT NULL,
+    instance_id BIGINT,
+    task_type VARCHAR(20) NOT NULL,
+    status VARCHAR(20) NOT NULL,
+    dry_run BOOLEAN NOT NULL DEFAULT FALSE,
+    target_data_source_id BIGINT,
+    version_no INTEGER,
+    copies INTEGER,
+    request_json TEXT NOT NULL,
+    result_json TEXT,
+    message VARCHAR(2000),
+    requested_by VARCHAR(200) NOT NULL,
+    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
+    finished_at TIMESTAMP WITH TIME ZONE
+);
+CREATE INDEX be_entity_task_runs_entity ON be_entity_task_runs(entity_id, id);
+
+-- High-water mark per key group and target, so repeated clones never hand out the same new key.
+-- A key group is named after its first column ("customers.customer_id"). Entities that share the
+-- name share the sequence, the way the same customer ID is shared across applications.
+CREATE TABLE be_key_sequences (
+    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
+    group_name VARCHAR(300) NOT NULL,
+    target_data_source_id BIGINT NOT NULL,
+    high_water BIGINT NOT NULL DEFAULT 0,
+    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
+    UNIQUE (group_name, target_data_source_id)
+);
+
+-- Old key -> new key for every clone run (the ID-replacement report).
+CREATE TABLE be_key_mappings (
+    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
+    run_id BIGINT NOT NULL REFERENCES be_entity_task_runs(id) ON DELETE CASCADE,
+    group_name VARCHAR(300) NOT NULL,
+    copy_no INTEGER NOT NULL,
+    source_value VARCHAR(400) NOT NULL,
+    target_value VARCHAR(400) NOT NULL
+);
+CREATE INDEX be_key_mappings_run ON be_key_mappings(run_id, group_name, copy_no);
diff --git a/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java b/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java
new file mode 100644
index 0000000..fc2f982
--- /dev/null
+++ b/src/test/java/io/forgetdm/businessentity/BusinessEntityLifecycleServiceTest.java
@@ -0,0 +1,295 @@
+package io.forgetdm.businessentity;
+
+import io.forgetdm.audit.AuditService;
+import io.forgetdm.common.ApiException;
+import io.forgetdm.datasource.ConnectionFactory;
+import io.forgetdm.datasource.DataSourceEntity;
+import io.forgetdm.datasource.DataSourceService;
+import io.forgetdm.security.AccessContext;
+import io.forgetdm.security.AccessPrincipal;
+import org.junit.jupiter.api.BeforeEach;
+import org.junit.jupiter.api.Test;
+import org.springframework.jdbc.core.JdbcTemplate;
+import org.springframework.jdbc.datasource.DriverManagerDataSource;
+
+import java.nio.file.Files;
+import java.nio.file.Path;
+import java.sql.Timestamp;
+import java.time.Instant;
+import java.util.*;
+
+import static org.junit.jupiter.api.Assertions.*;
+import static org.mockito.ArgumentMatchers.*;
+import static org.mockito.Mockito.*;
+
+/** Clone, reload and delete against a real (H2) target: key replacement, delete order and guards. */
+class BusinessEntityLifecycleServiceTest {
+    private static final String TARGET_URL = "jdbc:h2:mem:lifecycle_target;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
+    private static final String META_URL = "jdbc:h2:mem:lifecycle_meta;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
+
+    private JdbcTemplate target;
+    private JdbcTemplate meta;
+    private BusinessEntityService entities;
+    private BusinessEntityCapsuleService capsules;
+    private DataSourceService dataSources;
+    private DataSourceEntity targetDs;
+    private BusinessEntityLifecycleService service;
+
+    @BeforeEach
+    void setUp() throws Exception {
+        target = new JdbcTemplate(new DriverManagerDataSource(TARGET_URL));
+        meta = new JdbcTemplate(new DriverManagerDataSource(META_URL));
+        target.execute("DROP ALL OBJECTS");
+        meta.execute("DROP ALL OBJECTS");
+        target.execute("CREATE TABLE customers (customer_id BIGINT PRIMARY KEY, name VARCHAR(80))");
+        target.execute("CREATE TABLE accounts (account_id VARCHAR(20) PRIMARY KEY, customer_id BIGINT NOT NULL REFERENCES customers(customer_id))");
+        target.execute("CREATE TABLE transactions (txn_id BIGINT PRIMARY KEY, account_id VARCHAR(20) NOT NULL REFERENCES accounts(account_id),"
+                + " amount NUMERIC(10,2), posted_at TIMESTAMP)");
+        target.update("INSERT INTO customers VALUES (1, 'A'), (2, 'B')");
+        target.update("INSERT INTO accounts VALUES ('ACC-0001', 1), ('ACC-0002', 1), ('ACC-0003', 2)");
+        target.update("INSERT INTO transactions VALUES (10, 'ACC-0001', 1.00, TIMESTAMP '2026-01-01 09:00:00'),"
+                + " (11, 'ACC-0002', 2.00, NULL), (12, 'ACC-0003', 3.00, NULL), (13, 'ACC-0001', 4.00, NULL)");
+
+        String migration = Files.readString(Path.of("src/main/resources/db/migration/V118__entity_lifecycle_tasks.sql"))
+                .replaceAll("(?m)^--.*$", "");
+        for (String statement : migration.split(";")) {
+            String sql = statement.trim();
+            if (!sql.isEmpty()) meta.execute(sql);
+        }
+        meta.execute("CREATE TABLE business_entity_reservations (id BIGINT PRIMARY KEY, entity_id BIGINT, reserved_by VARCHAR(200),"
+                + " environment VARCHAR(120), business_key_values_json TEXT, status VARCHAR(40), expires_at TIMESTAMP)");
+
+        entities = mock(BusinessEntityService.class);
+        when(entities.getDetail(7L)).thenReturn(detail());
+        capsules = mock(BusinessEntityCapsuleService.class);
+        dataSources = mock(DataSourceService.class);
+        targetDs = new DataSourceEntity();
+        targetDs.setId(500L);
+        targetDs.setName("uat");
+        targetDs.setKind("H2");
+        targetDs.setJdbcUrl(TARGET_URL);
+        targetDs.setRole("BOTH");
+        targetDs.setEnvironment("UAT");
+        when(dataSources.getTargetCapable(500L)).thenReturn(targetDs);
+        service = new BusinessEntityLifecycleService(entities, capsules, dataSources, new ConnectionFactory(), meta, mock(AuditService.class));
+    }
+
+    @Test
+    void deletePlansFirstThenRemovesOnlyThatCustomerChildrenFirst() {
+        var plan = service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(
+                List.of(Map.of("customer_id", 1)), 500L, null, null, null));
+        assertTrue(plan.dryRun());
+        assertEquals(List.of(1L, 2L, 3L), plan.tables().stream().map(t -> (Long) t.get("rowsFound")).toList());
+        assertEquals(4, count("transactions"));
+
+        // Keys typed in the UI arrive as text; they must still match a BIGINT column.
+        var done = service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(
+                List.of(Map.of("customer_id", "1")), 500L, null, null, false));
+        assertEquals("SUCCEEDED", done.status());
+        assertEquals(List.of(1L, 2L, 3L), done.tables().stream().map(t -> (Long) t.get("rowsDeleted")).toList());
+        assertEquals(1, count("customers"));
+        assertEquals(1, count("accounts"));
+        assertEquals(List.of(12L), target.queryForList("SELECT txn_id FROM transactions", Long.class));
+        assertEquals("SUCCEEDED", meta.queryForObject("SELECT status FROM be_entity_task_runs WHERE id = ?", String.class, done.runId()));
+    }
+
+    @Test
+    void cloneGivesEveryCopyNewKeysAndKeepsTheJoinsIntact() {
+        capsuleVersion(1, "Masked A", List.of(
+                txn(10, "ACC-0001"), txn(11, "ACC-0002"), txn(13, "ACC-0001")));
+
+        var plan = service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 3, 500L, null, null, null, null));
+        assertTrue(plan.dryRun());
+        assertEquals(3, plan.keyGroups().size());
+        assertEquals(2, count("customers"));
+
+        var done = service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 3, 500L, null, null, false, null));
+        assertEquals("SUCCEEDED", done.status());
+        assertEquals(5, count("customers"));
+        assertEquals(List.of(3L, 4L, 5L), target.queryForList(
+                "SELECT customer_id FROM customers WHERE customer_id > 2 ORDER BY 1", Long.class));
+        assertEquals(9, count("accounts"));
+        assertEquals(13, count("transactions"));
+        // Each new account belongs to a new customer, keeps the ACC-nnnn shape, and every copied
+        // transaction points at an account of the same copy.
+        List<Map<String, Object>> newAccounts = target.queryForList(
+                "SELECT account_id, customer_id FROM accounts WHERE customer_id > 2 ORDER BY account_id");
+        assertEquals(6, newAccounts.size());
+        for (Map<String, Object> a : newAccounts) assertTrue(String.valueOf(a.get("account_id")).matches("ACC-\\d{4}"));
+        Integer orphans = target.queryForObject("""
+                SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.account_id = t.account_id
+                 WHERE t.txn_id > 13 AND a.customer_id <= 2
+                """, Integer.class);
+        assertEquals(0, orphans);
+        assertEquals(3, target.queryForObject("""
+                SELECT COUNT(DISTINCT a.customer_id) FROM transactions t JOIN accounts a ON a.account_id = t.account_id WHERE t.txn_id > 13
+                """, Integer.class));
+        assertEquals(new java.math.BigDecimal("5.50"), target.queryForObject(
+                "SELECT MIN(amount) FROM transactions WHERE txn_id > 13", java.math.BigDecimal.class));
+
+        Map<String, Object> report = service.keyMappings(done.runId());
+        @SuppressWarnings("unchecked") List<Map<String, Object>> mappings = (List<Map<String, Object>>) report.get("mappings");
+        assertEquals(3 + 6 + 9, mappings.size());
+        assertTrue(mappings.stream().anyMatch(m -> "customers.customer_id".equals(m.get("group"))
+                && "1".equals(m.get("oldValue")) && "3".equals(m.get("newValue"))));
+
+        // The high-water mark carries over: the next clone continues after the last value handed out.
+        service.clone(42L, new BusinessEntityLifecycleService.CloneRequest(null, 1, 500L, null, null, false, null));
+        assertEquals(6L, target.queryForObject("SELECT MAX(customer_id) FROM customers", Long.class));
+    }
+
+    @Test
+    void reloadPutsTheStoredVersionBackAndLeavesOtherCustomersAlone() {
+        target.update("UPDATE customers SET name = 'changed by a tester' WHERE customer_id = 1");
+        target.update("INSERT INTO transactions VALUES (14, 'ACC-0001', 9.00, NULL)");
+        capsuleVersion(2, "Masked A", List.of(txn(10, "ACC-0001"), txn(11, "ACC-0002")));
+
+        var plan = service.reloadVersion(42L, 2, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, null));
+        assertTrue(plan.dryRun());
+        assertEquals(5, count("transactions"));
+
+        var done = service.reloadVersion(42L, 2, new BusinessEntityLifecycleService.ReloadRequest(500L, null, null, false));
+        assertEquals("SUCCEEDED", done.status());
+        assertEquals("Masked A", target.queryForObject("SELECT name FROM customers WHERE customer_id = 1", String.class));
+        assertEquals(List.of(10L, 11L, 12L), target.queryForList("SELECT txn_id FROM transactions ORDER BY 1", Long.class));
+        assertEquals("B", target.queryForObject("SELECT name FROM customers WHERE customer_id = 2", String.class));
+        assertEquals(Timestamp.valueOf("2026-01-02 10:00:00"), target.queryForObject(
+                "SELECT posted_at FROM transactions WHERE txn_id = 10", Timestamp.class));
+    }
+
+    @Test
+    void refusesProductionTargetsAndEntitiesReservedByOthers() {
+        targetDs.setEnvironment("PROD");
+        assertThrows(ApiException.class, () -> service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(
+                List.of(Map.of("customer_id", 1)), 500L, null, null, false)));
+        targetDs.setEnvironment("UAT");
+
+        meta.update("INSERT INTO business_entity_reservations VALUES (1, 7, 'alice', 'UAT', '[{\"customer_id\":1}]', 'ACTIVE', ?)",
+                Timestamp.from(Instant.now().plusSeconds(3600)));
+        AccessPrincipal bob = new AccessPrincipal(2L, "bob", "Bob", Set.of("TESTER"), Set.of("datascope.manage"));
+        ApiException blocked = assertThrows(ApiException.class, () -> AccessContext.callAs(bob, null, () ->
+                service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(
+                        List.of(Map.of("customer_id", 1)), 500L, null, null, false))));
+        assertTrue(blocked.getMessage().contains("reserved by alice"), blocked.getMessage());
+        assertEquals(3, count("accounts"));
+        assertEquals("FAILED", meta.queryForObject("SELECT status FROM be_entity_task_runs ORDER BY id DESC LIMIT 1", String.class));
+
+        AccessPrincipal alice = new AccessPrincipal(1L, "alice", "Alice", Set.of("TESTER"), Set.of("datascope.manage"));
+        var own = AccessContext.callAs(alice, null, () -> service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(
+                List.of(Map.of("customer_id", 1)), 500L, null, null, false)));
+        assertEquals("SUCCEEDED", own.status());
+    }
+
+    @Test
+    void aTableReachedOnlyByForeignKeyIsPartOfTheFootprint() {
+        target.execute("CREATE TABLE profiles (profile_id BIGINT PRIMARY KEY, customer_ref BIGINT REFERENCES customers(customer_id), note VARCHAR(40))");
+        target.update("INSERT INTO profiles VALUES (70, 1, 'x'), (71, 2, 'y')");
+        BusinessEntityService.BusinessEntityDetail base = detail();
+        List<BusinessEntityMemberEntity> members = new ArrayList<>(base.members());
+        members.add(member(4L, "profile", "profiles", "profile_id", null, null));
+        when(entities.getDetail(7L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(base.entity(), members, null, Map.of()));
+
+        var done = service.deleteFootprint(7L, new BusinessEntityLifecycleService.DeleteRequest(
+                List.of(Map.of("customer_id", 1)), 500L, null, null, false));
+
+        assertEquals("SUCCEEDED", done.status(), done.message());
+        assertTrue(done.warnings().isEmpty(), String.valueOf(done.warnings()));
+        assertEquals(List.of(71L), target.queryForList("SELECT profile_id FROM profiles", Long.class));
+    }
+
+    @Test
+    void aFailedInsertLeavesTheTargetUnchanged() {
+        target.execute("CREATE UNIQUE INDEX customers_name ON customers(name)");
+        capsuleVersion(1, "Masked A", List.of(txn(10, "ACC-0001")));
+
+        ApiException failed = assertThrows(ApiException.class, () -> service.clone(42L,
+                new BusinessEntityLifecycleService.CloneRequest(null, 2, 500L, null, null, false, null)));
+
+        assertTrue(failed.getMessage().contains("customers"), failed.getMessage());
+        assertEquals(2, count("customers"));
+        assertEquals(3, count("accounts"));
+        assertEquals("FAILED", meta.queryForObject("SELECT status FROM be_entity_task_runs ORDER BY id DESC LIMIT 1", String.class));
+        assertEquals(0, meta.queryForObject("SELECT COUNT(*) FROM be_key_mappings", Integer.class));
+    }
+
+    @Test
+    void newKeysKeepTheShapeOfTheOldOnes() {
+        assertEquals("CUST-00107", BusinessEntityLifecycleService.shape("CUST-00042", 107));
+        assertEquals("A-12345-X", BusinessEntityLifecycleService.shape("A-00001-X", 12345));
+        assertEquals(8, BusinessEntityLifecycleService.shape(7, 8));
+        assertEquals(9L, BusinessEntityLifecycleService.shape(7L, 9));
+        assertEquals("ABC-4", BusinessEntityLifecycleService.shape("ABC", 4));
+    }
+
+    // ------------------------------------------------------------------ fixtures
+
+    private int count(String table) {
+        return target.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
+    }
+
+    private static Map<String, Object> txn(long id, String account) {
+        Map<String, Object> row = new LinkedHashMap<>();
+        row.put("txn_id", id);
+        row.put("account_id", account);
+        row.put("amount", "5.50");
+        row.put("posted_at", "2026-01-02 10:00:00");
+        return row;
+    }
+
+    private void capsuleVersion(int version, String name, List<Map<String, Object>> txns) {
+        BeEntityInstanceEntity instance = new BeEntityInstanceEntity();
+        instance.setId(42L);
+        instance.setEntityId(7L);
+        instance.setBusinessKeyJson("{\"customer_id\":1}");
+        instance.setCurrentVersion(version);
+        List<BeEntityFragmentEntity> fragments = List.of(
+                fragment(1L, "customers", List.of(Map.of("customer_id", 1, "name", name))),
+                fragment(2L, "accounts", List.of(Map.of("account_id", "ACC-0001", "customer_id", 1),
+                        Map.of("account_id", "ACC-0002", "customer_id", 1))),
+                fragment(3L, "transactions", txns));
+        when(capsules.provisionSource(eq(42L), any())).thenReturn(
+                new BusinessEntityCapsuleService.ProvisionSource(instance, version, fragments));
+    }
+
+    private static BeEntityFragmentEntity fragment(Long memberId, String table, List<Map<String, Object>> rows) {
+        BeEntityFragmentEntity f = new BeEntityFragmentEntity();
+        f.setMemberId(memberId);
+        f.setTableName(table);
+        f.setFragmentType("MASKED");
+        try {
+            f.setPayloadJson(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(rows));
+        } catch (Exception e) {
+            throw new IllegalStateException(e);
+        }
+        f.setRowCount(rows.size());
+        return f;
+    }
+
+    private static BusinessEntityService.BusinessEntityDetail detail() {
+        BusinessEntityDefinitionEntity entity = new BusinessEntityDefinitionEntity();
+        entity.setId(7L);
+        entity.setName("Customer");
+        entity.setRootTable("customers");
+        entity.setBusinessKeyColumns("customer_id");
+        BusinessEntityMemberEntity customers = member(1L, "customer", "customers", "customer_id", null, null);
+        BusinessEntityMemberEntity accounts = member(2L, "account", "accounts", "account_id", "customer",
+                "{\"parentTable\":\"customers\",\"parentColumns\":\"customer_id\",\"childTable\":\"accounts\",\"childColumns\":\"customer_id\"}");
+        BusinessEntityMemberEntity transactions = member(3L, "transaction", "transactions", "txn_id", "account",
+                "{\"parentTable\":\"accounts\",\"parentColumns\":\"account_id\",\"childTable\":\"transactions\",\"childColumns\":\"account_id\"}");
+        // Listed child-first on purpose: the service must still order parents before children.
+        return new BusinessEntityService.BusinessEntityDetail(entity, List.of(transactions, customers, accounts), null, Map.of());
+    }
+
+    private static BusinessEntityMemberEntity member(Long id, String role, String table, String keys, String joinTo, String relation) {
+        BusinessEntityMemberEntity m = new BusinessEntityMemberEntity();
+        m.setId(id);
+        m.setEntityId(7L);
+        m.setLogicalRole(role);
+        m.setTableName(table);
+        m.setKeyColumns(keys);
+        m.setJoinToRole(joinTo);
+        m.setRelationshipJson(relation);
+        m.setDataSourceId(100L);
+        return m;
+    }
+}
```

### Frontend: changed files

```diff
--- a/frontend/src/features/business-entity/components/microdb-panel.tsx
+++ b/frontend/src/features/business-entity/components/microdb-panel.tsx
@@ -13,6 +13,7 @@
 import { useCapsuleDetail } from '../hooks';
 import type { BusinessEntityDetail, CapsuleGrant, CapsuleInstance, CapsuleVersion } from '../types';
 import { formatDate, numberOrNull, parseBusinessKeyInput, statusDot, technicalInputProps } from '../utils';
+import { EntityTaskDialog, EntityTasksPanel, type EntityTask } from './entity-tasks';
 
 /**
  * Micro-DB capsules: one governed, encrypted, versioned store per business key.
@@ -37,7 +38,9 @@
   const keyPlaceholder = `${(detail.entity.businessKeyColumns || 'customer_id').split(',')[0].trim()}=CUST-10025`;
   const [form, setForm] = useState({ key: '', policyId: '', syncMode: 'MANUAL', staleMinutes: '', notes: '' });
   const [selectedId, setSelectedId] = useState<number | null>(null);
+  const [task, setTask] = useState<EntityTask | null>(null);
   const capsuleDetail = useCapsuleDetail(selectedId);
+  const keyColumns = (detail.entity.businessKeyColumns || '').split(',').map((column) => column.trim()).filter(Boolean);
 
   const invalidate = async (instanceId?: number | null) => {
     await queryClient.invalidateQueries({ queryKey: keys.businessEntity.capsules(entityId) });
@@ -242,16 +245,21 @@
         )}
       </div>
 
+      <EntityTasksPanel entityId={entityId} keyColumns={keyColumns.length ? keyColumns : ['customer_id']}
+        dataSources={dataSources} canManage={canManage} />
+
       {selected ? (
         <CapsuleDetailView
           detail={selected}
           dataSources={dataSources}
           canManage={canManage}
+          onTask={setTask}
           onRestore={(version) => void restore(selected.instance, version)}
           onRevoke={(grant) => void revokeGrant(selected.instance, grant)}
           onChanged={() => void invalidate(selected.instance.id)}
         />
       ) : null}
+      <EntityTaskDialog task={task} dataSources={dataSources} entityId={entityId} onClose={() => setTask(null)} />
     </Stack>
   );
 }
@@ -260,6 +268,7 @@
   detail,
   dataSources,
   canManage,
+  onTask,
   onRestore,
   onRevoke,
   onChanged
@@ -267,6 +276,7 @@
   detail: NonNullable<ReturnType<typeof useCapsuleDetail>['data']>;
   dataSources: DataSource[];
   canManage: boolean;
+  onTask: (task: EntityTask) => void;
   onRestore: (version: CapsuleVersion) => void;
   onRevoke: (grant: CapsuleGrant) => void;
   onChanged: () => void;
@@ -345,6 +355,11 @@
           <Button size="xs" variant="light" onClick={() => void provision()}>
             Provision
           </Button>
+          {instance.status === 'ACTIVE' ? (
+            <Button size="xs" onClick={() => onTask({ kind: 'CLONE', instanceId: instance.id, label: instance.canonicalKey })}>
+              Clone…
+            </Button>
+          ) : null}
         </Group> : null}
       </Group>
 
@@ -411,6 +426,12 @@
                   {version.fragmentCount || 0} fragments · {Number(version.totalRows || 0).toLocaleString()} rows · {formatDate(version.createdAt)}
                 </Text>
               </div>
+              {canManage && instance.status === 'ACTIVE' && version.kind !== 'RAW_REF_ONLY' ? (
+                <Button size="compact-xs" variant="subtle"
+                  onClick={() => onTask({ kind: 'RELOAD', instanceId: instance.id, versionNo: version.versionNo, label: instance.canonicalKey })}>
+                  Reload into target…
+                </Button>
+              ) : null}
               {canManage && version.versionNo !== instance.currentVersion && instance.status === 'ACTIVE' ? (
                 <Button size="compact-xs" variant="subtle" onClick={() => onRestore(version)}>
                   Restore
--- a/frontend/src/lib/keys.ts
+++ b/frontend/src/lib/keys.ts
@@ -158,6 +158,8 @@
     reservations: (id: number | null | undefined) => ['business-entities', id, 'reservations'] as const,
     capsules: (id: number | null | undefined) => ['business-entities', id, 'capsules'] as const,
     capsuleDetail: (instanceId: number | null | undefined) => ['business-entities', 'capsules', instanceId] as const,
+    entityTasks: (id: number | null | undefined) => ['business-entities', id, 'entity-tasks'] as const,
+    keyMappings: (runId: number | null | undefined) => ['business-entities', 'entity-tasks', runId, 'key-mappings'] as const,
     identities: (id: number | null | undefined) => ['business-entities', id, 'identities'] as const,
```

### Frontend: new file `frontend/src/features/business-entity/components/entity-tasks.tsx`

```tsx
'use client';

import { useMemo, useState } from 'react';
import { Alert, Badge, Button, Checkbox, Group, Modal, NumberInput, Select, Stack, Table, Text, Textarea, TextInput } from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { IconAlertTriangle, IconCopy, IconHistory, IconTrash } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';

import { apiFetch, apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { DataSource } from '@/lib/types';
import { formatDate, parseBusinessKeyInput, technicalInputProps } from '../utils';

/** Result of a clone, reload or delete task (dry run or real). */
export type EntityTaskResult = {
  runId: number;
  taskType: 'CLONE' | 'RELOAD' | 'DELETE';
  status: string;
  dryRun: boolean;
  message: string;
  tables: Array<{
    table: string;
    role?: string | null;
    joinsOn?: string;
    skipped?: string;
    rowsFound?: number;
    rowsDeleted?: number;
    rowsInserted?: number;
    rowsPerCopy?: number;
    rowsToInsert?: number;
    versionRows?: number;
  }>;
  keyGroups: Array<{ group: string; origin: string; columns: string[]; distinctValues: number; nextValueFrom?: string | number | null }>;
  warnings: string[];
};

type EntityTaskRun = {
  id: number;
  instanceId?: number | null;
  taskType: string;
  status: string;
  dryRun: boolean;
  targetDataSourceId?: number | null;
  versionNo?: number | null;
  copies?: number | null;
  message?: string | null;
  requestedBy: string;
  startedAt: string;
};

type KeyMappingReport = {
  runId: number;
  mappings: Array<{ group: string; copy: number; oldValue: string; newValue: string }>;
};

export type EntityTask =
  | { kind: 'CLONE'; instanceId: number; label: string }
  | { kind: 'RELOAD'; instanceId: number; versionNo: number; label: string }
  | { kind: 'DELETE'; entityId: number; keyColumns: string[] };

/** Targets a task may write to: target-capable and not marked PROD. */
export function taskTargets(dataSources: DataSource[]) {
  return dataSources
    .filter((source) => ['TARGET', 'BOTH'].includes(String(source.role || '').toUpperCase()))
    .filter((source) => String(source.environment || '').toUpperCase() !== 'PROD')
    .map((source) => ({ value: String(source.id), label: source.environment ? `${source.name} · ${source.environment}` : source.name }));
}

const TITLES = {
  CLONE: 'Clone with new keys',
  RELOAD: 'Reload a stored version',
  DELETE: 'Delete entity data from a test environment'
};

/**
 * One dialog for the three entity tasks. Every task is previewed first (a dry run that reads the
 * target and changes nothing); the run button is enabled only for the settings that were previewed.
 */
export function EntityTaskDialog({
  task,
  dataSources,
  entityId,
  onClose
}: {
  task: EntityTask | null;
  dataSources: DataSource[];
  entityId: number;
  onClose: () => void;
}) {
  const queryClient = useQueryClient();
  const [targetId, setTargetId] = useState('');
  const [schema, setSchema] = useState('');
  const [copies, setCopies] = useState<number>(1);
  const [allowTruncated, setAllowTruncated] = useState(false);
  const [keysText, setKeysText] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [preview, setPreview] = useState<{ settings: string; result: EntityTaskResult } | null>(null);
  const [done, setDone] = useState<EntityTaskResult | null>(null);
  const targets = useMemo(() => taskTargets(dataSources), [dataSources]);

  const businessKeys = useMemo(() => {
    if (task?.kind !== 'DELETE') return [];
    return keysText.split('\n').map((line) => line.trim()).filter(Boolean).map((line) => parseBusinessKeyInput(line));
  }, [keysText, task]);
  const keyError = task?.kind === 'DELETE' && businessKeys.some((key) => key === null)
    ? `Write one key per line as ${task.keyColumns.map((column) => `${column}=value`).join(', ')}`
    : null;

  const settings = JSON.stringify({ targetId, schema, copies, allowTruncated, keysText });
  const previewCurrent = preview?.settings === settings;

  if (!task) return null;

  const close = () => {
    setPreview(null);
    setDone(null);
    setError(null);
    onClose();
  };

  const request = (dryRun: boolean) => {
    const common = { targetDataSourceId: Number(targetId), targetSchema: schema.trim() || null, dryRun };
    switch (task.kind) {
      case 'CLONE':
        return apiPost<EntityTaskResult>(`/api/business-entities/capsules/${task.instanceId}/clone`,
          { ...common, copies, allowTruncated });
      case 'RELOAD':
        return apiPost<EntityTaskResult>(`/api/business-entities/capsules/${task.instanceId}/versions/${task.versionNo}/reload`, common);
      default:
        return apiPost<EntityTaskResult>(`/api/business-entities/${task.entityId}/footprint/delete`, { ...common, businessKeys });
    }
  };

  const run = async (dryRun: boolean) => {
    if (!targetId) { setError('Choose a target environment.'); return; }
    if (task.kind === 'DELETE' && (!businessKeys.length || keyError)) { setError(keyError || 'Enter at least one business key.'); return; }
    setBusy(true);
    setError(null);
    try {
      const result = await request(dryRun);
      if (dryRun) {
        setPreview({ settings, result });
      } else {
        setDone(result);
        notifications.show({ color: 'green', title: TITLES[task.kind], message: result.message });
        await queryClient.invalidateQueries({ queryKey: keys.businessEntity.entityTasks(entityId) });
        if (task.kind !== 'DELETE') {
          await queryClient.invalidateQueries({ queryKey: keys.businessEntity.capsuleDetail(task.instanceId) });
        }
      }
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'The task failed.');
    } finally {
      setBusy(false);
    }
  };

  const shown = done || (previewCurrent ? preview?.result : null);
  const runLabel = task.kind === 'CLONE' ? `Clone ${copies} ${copies === 1 ? 'copy' : 'copies'}`
    : task.kind === 'RELOAD' ? `Reload v${task.versionNo}` : 'Delete these rows';

  return (
    <Modal opened onClose={close} size="xl" title={<Text fw={800}>{TITLES[task.kind]}</Text>}>
      <Stack gap="md">
        <Text size="sm" c="dimmed">
          {task.kind === 'CLONE' ? `Loads ${task.label} into the target as new entities. Every key (the business key, the keys that join its tables and each table's own primary key) gets a new value, the same new value in every table of a copy. Values keep their shape, e.g. CUST-00042 becomes CUST-00107.`
            : task.kind === 'RELOAD' ? `Deletes what ${task.label} has in the target today, children first, then loads the stored version. Other entities are not touched.`
              : 'Deletes the rows that belong to these business keys in the target, children first. Preview shows the row counts before anything is deleted.'}
        </Text>
        <Group grow align="flex-start">
          <Select label="Target environment" placeholder="Choose a target" data={targets} value={targetId || null} searchable
            onChange={(value) => setTargetId(value || '')} disabled={Boolean(done)}
            description="Targets marked PROD are not offered." />
          <TextInput {...technicalInputProps} label="Target schema" placeholder="Same as the entity's tables" value={schema}
            onChange={(event) => setSchema(event.currentTarget.value)} disabled={Boolean(done)} />
          {task.kind === 'CLONE' ? (
            <NumberInput label="Copies" min={1} max={1000} value={copies} allowDecimal={false} disabled={Boolean(done)}
              onChange={(value) => setCopies(Math.max(1, Math.min(1000, Number(value) || 1)))} />
          ) : null}
        </Group>
        {task.kind === 'CLONE' ? (
          <Checkbox label="Allow incomplete: clone even if a table was cut off at the capture limit" checked={allowTruncated}
            onChange={(event) => setAllowTruncated(event.currentTarget.checked)} disabled={Boolean(done)} />
        ) : null}
        {task.kind === 'DELETE' ? (
          <Textarea {...technicalInputProps} label="Business keys" autosize minRows={3} maxRows={10} disabled={Boolean(done)}
            placeholder={task.keyColumns.map((column) => `${column}=`).join(', ') + '   (one entity per line)'}
            value={keysText} error={keyError} onChange={(event) => setKeysText(event.currentTarget.value)} />
        ) : null}

        {error ? <Alert color="red" icon={<IconAlertTriangle size={16} />}>{error}</Alert> : null}
        {shown ? <TaskResultView result={shown} /> : null}
        {done && done.taskType === 'CLONE' ? <KeyMappingView runId={done.runId} /> : null}

        <Group justify="space-between">
          <Text size="xs" c="dimmed">{done ? `Run #${done.runId} recorded in the task history.` : previewCurrent ? 'Preview is current.' : 'Preview first; it changes nothing.'}</Text>
          <Group gap="xs">
            <Button variant="default" onClick={close}>{done ? 'Close' : 'Cancel'}</Button>
            {!done ? <Button variant="light" loading={busy && !previewCurrent} onClick={() => void run(true)}>Preview</Button> : null}
            {!done ? (
              <Button color={task.kind === 'CLONE' ? 'blue' : 'red'} disabled={!previewCurrent || busy} loading={busy && previewCurrent}
                leftSection={task.kind === 'CLONE' ? <IconCopy size={15} /> : <IconTrash size={15} />} onClick={() => void run(false)}>
                {runLabel}
              </Button>
            ) : null}
          </Group>
        </Group>
      </Stack>
    </Modal>
  );
}

function TaskResultView({ result }: { result: EntityTaskResult }) {
  const clone = result.taskType === 'CLONE';
  const reload = result.taskType === 'RELOAD';
  return (
    <Stack gap="xs">
      <Alert color={result.dryRun ? 'blue' : 'green'} variant="light">{result.message}</Alert>
      <Table striped withTableBorder fz="sm">
        <Table.Thead>
          <Table.Tr>
            <Table.Th>Table</Table.Th>
            <Table.Th>Joins on</Table.Th>
            {clone ? <Table.Th ta="right">Rows per copy</Table.Th> : <Table.Th ta="right">Rows in target</Table.Th>}
            {reload ? <Table.Th ta="right">Rows in version</Table.Th> : null}
            {clone ? <Table.Th ta="right">{result.dryRun ? 'Rows to insert' : 'Inserted'}</Table.Th> : null}
            {!clone && !result.dryRun ? <Table.Th ta="right">Deleted</Table.Th> : null}
            {reload && !result.dryRun ? <Table.Th ta="right">Inserted</Table.Th> : null}
          </Table.Tr>
        </Table.Thead>
        <Table.Tbody>
          {result.tables.map((line) => (
            <Table.Tr key={line.table}>
              <Table.Td>
                <Text size="sm" fw={600}>{line.table}</Text>
                {line.skipped ? <Text size="xs" c="orange">Left out: {line.skipped}</Text> : null}
              </Table.Td>
              <Table.Td><Text size="xs" ff="monospace">{line.joinsOn || 'business key'}</Text></Table.Td>
              <Table.Td ta="right">{clone ? line.rowsPerCopy ?? 0 : line.rowsFound ?? 0}</Table.Td>
              {reload ? <Table.Td ta="right">{line.versionRows ?? 0}</Table.Td> : null}
              {clone ? <Table.Td ta="right">{result.dryRun ? line.rowsToInsert ?? 0 : line.rowsInserted ?? 0}</Table.Td> : null}
              {!clone && !result.dryRun ? <Table.Td ta="right">{line.rowsDeleted ?? 0}</Table.Td> : null}
              {reload && !result.dryRun ? <Table.Td ta="right">{line.rowsInserted ?? 0}</Table.Td> : null}
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
      {result.keyGroups.length ? (
        <div>
          <Text size="sm" fw={700} mb={4}>Keys that get new values</Text>
          <Table withTableBorder fz="sm">
            <Table.Thead>
              <Table.Tr>
                <Table.Th>Key group</Table.Th>
                <Table.Th>Columns</Table.Th>
                <Table.Th ta="right">Values per copy</Table.Th>
                {result.dryRun ? <Table.Th>First new value</Table.Th> : null}
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              {result.keyGroups.map((group) => (
                <Table.Tr key={group.group}>
                  <Table.Td><Text size="sm" fw={600}>{group.group}</Text><Text size="xs" c="dimmed">{group.origin}</Text></Table.Td>
                  <Table.Td><Text size="xs" ff="monospace">{group.columns.join(', ')}</Text></Table.Td>
                  <Table.Td ta="right">{group.distinctValues}</Table.Td>
                  {result.dryRun ? <Table.Td><Text size="xs" ff="monospace">{String(group.nextValueFrom ?? '-')}</Text></Table.Td> : null}
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </div>
      ) : null}
      {result.warnings.map((warning) => <Text key={warning} size="xs" c="orange">{warning}</Text>)}
    </Stack>
  );
}

/** The ID-replacement report of a clone run: old key → new key per copy. */
export function KeyMappingView({ runId }: { runId: number }) {
  const report = useQuery({
    queryKey: keys.businessEntity.keyMappings(runId),
    queryFn: () => apiFetch<KeyMappingReport>(`/api/business-entities/entity-tasks/${runId}/key-mappings`)
  });
  const [group, setGroup] = useState<string | null>(null);
  const groups = useMemo(() => Array.from(new Set((report.data?.mappings || []).map((m) => m.group))), [report.data]);
  const active = group || groups[0] || null;
  const rows = (report.data?.mappings || []).filter((m) => m.group === active);
  if (report.isPending) return <Text size="sm" c="dimmed">Loading the key report…</Text>;
  if (report.isError) return <Text size="sm" c="red">Could not load the key report.</Text>;
  if (!groups.length) return <Text size="sm" c="dimmed">No keys were replaced in this run.</Text>;
  return (
    <Stack gap={6}>
      <Group justify="space-between">
        <Text size="sm" fw={700}>ID replacement report</Text>
        <Select size="xs" data={groups} value={active} onChange={setGroup} w={260} aria-label="Key group" />
      </Group>
      <div style={{ maxHeight: 260, overflow: 'auto' }}>
        <Table striped withTableBorder fz="sm">
          <Table.Thead>
            <Table.Tr><Table.Th>Copy</Table.Th><Table.Th>Old value</Table.Th><Table.Th>New value</Table.Th></Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {rows.slice(0, 500).map((m, index) => (
              <Table.Tr key={`${m.copy}-${m.oldValue}-${index}`}>
                <Table.Td>{m.copy}</Table.Td>
                <Table.Td><Text size="xs" ff="monospace">{m.oldValue}</Text></Table.Td>
                <Table.Td><Text size="xs" ff="monospace">{m.newValue}</Text></Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      </div>
      {rows.length > 500 ? <Text size="xs" c="dimmed">Showing 500 of {rows.length} rows.</Text> : null}
    </Stack>
  );
}

/** Entity-level tasks: delete by business key, and the history of clone / reload / delete runs. */
export function EntityTasksPanel({
  entityId,
  keyColumns,
  dataSources,
  canManage
}: {
  entityId: number;
  keyColumns: string[];
  dataSources: DataSource[];
  canManage: boolean;
}) {
  const [task, setTask] = useState<EntityTask | null>(null);
  const [reportRun, setReportRun] = useState<number | null>(null);
  const history = useQuery({
    queryKey: keys.businessEntity.entityTasks(entityId),
    queryFn: () => apiFetch<EntityTaskRun[]>(`/api/business-entities/${entityId}/entity-tasks`)
  });
  const names = useMemo(() => new Map(dataSources.map((source) => [source.id, source.name])), [dataSources]);
  const runs = (history.data || []).filter((run) => !run.dryRun).slice(0, 15);

  return (
    <div>
      <Group justify="space-between" mb={6}>
        <div>
          <Text fw={650} size="sm">Test environment tasks</Text>
          <Text size="xs" c="dimmed">Clone a capsule with new keys or reload one of its versions from the capsule below; delete an entity&apos;s rows here.</Text>
        </div>
        {canManage ? (
          <Button size="xs" variant="light" color="red" leftSection={<IconTrash size={14} />}
            onClick={() => setTask({ kind: 'DELETE', entityId, keyColumns })}>
            Delete entity data…
          </Button>
        ) : null}
      </Group>
      {runs.length ? runs.map((run) => (
        <div className="be-line-row" key={run.id}>
          <span className="be-dot" style={{ background: run.status === 'SUCCEEDED' ? '#16a34a' : run.status === 'FAILED' ? '#dc2626' : '#94a3b8' }} aria-hidden />
          <div className="be-line-body">
            <Group gap={6} wrap="nowrap">
              <Text size="sm" fw={600}>
                {run.taskType === 'CLONE' ? `Clone × ${run.copies ?? 1}` : run.taskType === 'RELOAD' ? `Reload v${run.versionNo}` : 'Delete'}
              </Text>
              <Badge size="xs" variant="light" color={run.status === 'SUCCEEDED' ? 'green' : run.status === 'FAILED' ? 'red' : 'gray'}>{run.status}</Badge>
              {run.targetDataSourceId ? <Badge size="xs" variant="outline" color="gray">{names.get(run.targetDataSourceId) || `target #${run.targetDataSourceId}`}</Badge> : null}
            </Group>
            <Text size="xs" c="dimmed" lineClamp={2}>
              #{run.id} · {run.requestedBy} · {formatDate(run.startedAt)}{run.message ? ` · ${run.message}` : ''}
            </Text>
          </div>
          {run.taskType === 'CLONE' && run.status === 'SUCCEEDED' ? (
            <Button size="compact-xs" variant="subtle" leftSection={<IconHistory size={13} />} onClick={() => setReportRun(run.id)}>
              Key report
            </Button>
          ) : null}
        </div>
      )) : (
        <Text size="sm" c="dimmed">{history.isPending ? 'Loading task history…' : 'No clone, reload or delete has run for this entity yet.'}</Text>
      )}
      <EntityTaskDialog task={task} dataSources={dataSources} entityId={entityId} onClose={() => setTask(null)} />
      <Modal opened={reportRun !== null} onClose={() => setReportRun(null)} size="lg" title={<Text fw={800}>Run #{reportRun}</Text>}>
        {reportRun !== null ? <KeyMappingView runId={reportRun} /> : null}
      </Modal>
    </div>
  );
}
```

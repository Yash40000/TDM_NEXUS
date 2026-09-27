package io.forgetdm.virtualization;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceRepository;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.datasource.SqlDialect;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Snapshot-based logical TimeFlow engine.
 *
 * dSource ingestion pulls any registered database (Postgres, Oracle, DB2, SQL Server, H2)
 * into the storage pool as deduplicated, compressed, content-addressed chunks. A snapshot
 * is a manifest of chunk hashes — successive snapshots physically store only changed
 * blocks. TimeFlows record lineage: each VDB gets its own timeflow branched from the
 * snapshot it was provisioned from; bookmarks are named snapshots on a VDB timeflow.
 *
 * Provisioning materializes a snapshot into a writable layer (an H2 file, or a real
 * registered target DB) and registers it as a normal ForgeTDM data source. The shared
 * base chunks in the pool are never modified — refresh and rewind simply re-materialize
 * the writable layer from a different point in the timeflow.
 */
@Service
public class VirtualizationService {
    private static final String H2_OPTIONS = ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;ACCESS_MODE_DATA=rws";

    private final VirtualSnapshotRepository snapshots;
    private final VirtualDatabaseRepository vdbs;
    private final TimeFlowRepository timeflows;
    private final DataSourceRepository dataSourceRepo;
    private final DataSourceService dataSources;
    private final ConnectionFactory connections;
    private final AuditService audit;
    private final TimeFlowEngine engine;
    private final ChunkStore pool;
    private final ContainerVdbProvider containerProvider;
    private final ZfsVdbProvider zfsProvider;
    private final TargetEnvironmentRepository environments;
    private final VirtOps ops;
    private final Path root;
    // Same lifetime as VirtOps; these authorization bindings are not a durable operation journal.
    private final Map<String, OperationScope> operationScopes = new ConcurrentHashMap<>();
    private record OperationScope(Long userId, Set<Long> sourceIds, Set<Long> snapshotIds, Set<Long> vdbIds) {}

    public VirtualizationService(VirtualSnapshotRepository snapshots, VirtualDatabaseRepository vdbs,
                                 TimeFlowRepository timeflows, DataSourceRepository dataSourceRepo,
                                 DataSourceService dataSources, ConnectionFactory connections,
                                 AuditService audit, TimeFlowEngine engine, ChunkStore pool,
                                 ContainerVdbProvider containerProvider, ZfsVdbProvider zfsProvider,
                                 TargetEnvironmentRepository environments, VirtOps ops) {
        this.ops = ops;
        this.snapshots = snapshots;
        this.vdbs = vdbs;
        this.timeflows = timeflows;
        this.dataSourceRepo = dataSourceRepo;
        this.dataSources = dataSources;
        this.connections = connections;
        this.audit = audit;
        this.engine = engine;
        this.pool = pool;
        this.containerProvider = containerProvider;
        this.zfsProvider = zfsProvider;
        this.environments = environments;
        this.root = Path.of(System.getProperty("java.io.tmpdir")).resolve("forgetdm-virtualization");
    }

    // ------------------------------------------------------------- listings

    public List<VirtualSnapshotEntity> listSnapshots() {
        List<VirtualSnapshotEntity> out = new ArrayList<>(snapshots.findAll().stream().filter(this::canSeeSnapshot).toList());
        out.sort(Comparator.comparing(VirtualSnapshotEntity::getCreatedAt).reversed());
        return out;
    }

    public List<VirtualDatabaseEntity> listVdbs() {
        List<VirtualDatabaseEntity> out = new ArrayList<>(vdbs.findAll().stream().filter(this::canSeeVdb).toList());
        out.sort(Comparator.comparing(VirtualDatabaseEntity::getCreatedAt).reversed());
        return out;
    }

    public List<TimeFlowEntity> listTimeflows() {
        return timeflows.findAllByOrderByIdDesc().stream().filter(this::canSeeTimeflow).toList();
    }

    /** Storage-pool economics: physical (dedup+gzip) vs logical bytes across all snapshots. */
    public Map<String, Object> poolStats() {
        if (!unrestrictedContext()) {
            List<VirtualSnapshotEntity> visible = listSnapshots();
            return Map.of("scope", "VISIBLE_OBJECTS", "logicalBytes", visible.stream().mapToLong(VirtualSnapshotEntity::getLogicalBytes).sum(),
                    "snapshots", visible.size(), "timeflows", listTimeflows().size(), "vdbs", listVdbs().size(),
                    "physicalMetricsScope", "ADMIN_ONLY");
        }
        ChunkStore.PoolStats fs = pool.stats();
        long logical = snapshots.findAll().stream().mapToLong(VirtualSnapshotEntity::getLogicalBytes).sum();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("poolPath", pool.root().toAbsolutePath().toString());
        out.put("encryptedAtRest", pool.encryptedAtRest());
        out.put("chunkCount", fs.chunkCount());
        out.put("storedBytes", fs.storedBytes());
        out.put("logicalBytes", logical);
        out.put("dedupRatio", fs.storedBytes() <= 0 ? 1.0
                : Math.round((double) logical / fs.storedBytes() * 100.0) / 100.0);
        out.put("snapshots", snapshots.count());
        out.put("timeflows", timeflows.count());
        out.put("vdbs", vdbs.count());
        return out;
    }

    public Map<String, Object> dockerStatus() {
        return providerCall("Docker status", () -> safeOperationView(containerProvider.dockerStatus()));
    }

    public Map<String, Object> zfsStatus() {
        return providerCall("ZFS status", () -> safeOperationView(zfsProvider.status()));
    }

    /** Pre-flight the ZFS engine over SSH (zfs/docker/nfs probes) before capturing a snapshot. */
    public Map<String, Object> engineTest() {
        return providerCall("Engine test", () -> safeOperationView(zfsProvider.engineTest()));
    }

    // ------------------------------------------------ async ops with live progress

    static String normalizeProvider(String provider) {
        String value = provider == null || provider.isBlank() ? "POOL" : provider.trim().toUpperCase(Locale.ROOT);
        if ("ORACLE_RMAN_ZFS".equals(value) || "ORACLE_NATIVE".equals(value))
            throw ApiException.bad("Native Oracle RMAN/ZFS is planning-only. Use Oracle native readiness; no logical fallback was performed.");
        if (!Set.of("POOL", "CONTAINER", "ZFS").contains(value))
            throw ApiException.bad("Unknown snapshot provider. Choose POOL, CONTAINER or ZFS; native Oracle uses a separate planning workflow.");
        return value;
    }

    /** Kick off a dSource snapshot in the background; returns an opId to poll for live progress. */
    public Map<String, Object> startSnapshot(Long dataSourceId, String schemaName, String name, String note, String provider) {
        DataSourceEntity ds = dataSources.get(dataSourceId);   // validate now so a bad id fails fast (in the request)
        String prov = normalizeProvider(provider);
        String label = "Snapshot " + ds.getName() + " · " + prov;
        String opId = submitOperation("SNAPSHOT", label, Set.of(dataSourceId), Set.of(), Set.of(),
                () -> Map.of("snapshotId", snapshotDataSource(dataSourceId, schemaName, name, note, provider).getId()));
        return Map.of("opId", opId, "kind", "SNAPSHOT", "label", label);
    }

    /** Kick off a VDB provision in the background; returns an opId to poll for live progress. */
    public Map<String, Object> startProvision(Long snapshotId, String name, Long targetDataSourceId,
                                              String pointInTime, Long environmentId) {
        getSnapshot(snapshotId);
        if (targetDataSourceId != null) dataSources.get(targetDataSourceId);
        String label = "Provision VDB " + (name == null ? "" : name.trim());
        String opId = submitOperation("PROVISION", label, targetDataSourceId == null ? Set.of() : Set.of(targetDataSourceId), Set.of(snapshotId), Set.of(),
                () -> Map.of("vdbId", provision(snapshotId, name, targetDataSourceId, pointInTime, environmentId).getId()));
        return Map.of("opId", opId, "kind", "PROVISION", "label", label);
    }

    /** Kick off a VDB refresh in the background; returns an opId to poll for live progress. */
    public Map<String, Object> startRefresh(Long vdbId, Long snapshotId) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);   // validate now so a bad id fails fast (in the request)
        getSnapshot(snapshotId);
        String label = "Refresh VDB " + vdb.getName();
        String opId = submitOperation("REFRESH", label, Set.of(), Set.of(snapshotId), Set.of(vdbId), () -> Map.of("vdbId", refresh(vdbId, snapshotId).getId()));
        return Map.of("opId", opId, "kind", "REFRESH", "label", label);
    }

    /** Kick off a VDB rewind in the background; returns an opId to poll for live progress. */
    public Map<String, Object> startRewind(Long vdbId, Long snapshotId) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);
        getSnapshot(snapshotId);
        String label = "Rewind VDB " + vdb.getName();
        String opId = submitOperation("REWIND", label, Set.of(), Set.of(snapshotId), Set.of(vdbId), () -> Map.of("vdbId", rewind(vdbId, snapshotId).getId()));
        return Map.of("opId", opId, "kind", "REWIND", "label", label);
    }

    /** Kick off a VDB snapshot/bookmark in the background; returns an opId to poll for live progress. */
    public Map<String, Object> startVdbSnapshot(Long vdbId, String name, boolean bookmark) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);
        String label = (bookmark ? "Bookmark " : "Snapshot ") + vdb.getName();
        String kind = bookmark ? "BOOKMARK" : "VDB_SNAPSHOT";
        String opId = submitOperation(kind, label, Set.of(), Set.of(), Set.of(vdbId), () -> Map.of("snapshotId", snapshotVdb(vdbId, name, bookmark).getId()));
        return Map.of("opId", opId, "kind", kind, "label", label);
    }

    public Map<String, Object> operation(String id) {
        assertOperationVisible(id);
        Map<String, Object> v = ops.view(id);
        if (v == null) throw ApiException.notFound("Operation " + id + " not found");
        return safeOperationView(v);
    }

    public List<Map<String, Object>> operations() {
        return ops.recent().stream().filter(view -> canSeeOperation(String.valueOf(view.get("id"))))
                .map(VirtualizationService::safeOperationView).toList();
    }

    /** Cancel a running snapshot/provision op (kills the engine container + interrupts the worker). */
    public Map<String, Object> cancelOperation(String id) {
        operation(id); // Authorize before invoking provider cancellation hooks or interrupting a worker.
        if (!ops.cancel(id)) throw ApiException.bad("Operation is not running (already finished, or unknown id).");
        Map<String, Object> view = operation(id);
        audit.record(currentActor(), "VIRT_OPERATION_CANCEL_REQUESTED", "VIRTUALIZATION", "virtual-operation",
                id, String.valueOf(view.getOrDefault("label", id)), "SUCCESS",
                "Virtualization operation cancellation requested", operationMetadata(view));
        return view;
    }

    private static String currentActor() {
        return io.forgetdm.security.AccessContext.current()
                .map(io.forgetdm.security.AccessPrincipal::username).orElse("system");
    }

    private static String operationMetadata(Map<String, Object> view) {
        Object stages = view.get("stages");
        int stageCount = stages instanceof Collection<?> c ? c.size() : 0;
        return "{\"kind\":\"" + jsonSafe(String.valueOf(view.getOrDefault("kind", ""))) + "\""
                + ",\"status\":\"" + jsonSafe(String.valueOf(view.getOrDefault("status", ""))) + "\""
                + ",\"stageCount\":" + stageCount + "}";
    }

    private static String jsonSafe(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    // ------------------------------------------------------------ ingestion

    /**
     * Snapshot a registered source into its dSource timeflow.
     * provider POOL (default): logical chunk-store ingest, any DB.
     * provider CONTAINER: physical pg_basebackup into a Docker image layer (PostgreSQL only).
     */
    public VirtualSnapshotEntity snapshotDataSource(Long dataSourceId, String schemaName, String name, String note, String provider) {
        provider = normalizeProvider(provider);
        DataSourceEntity ds = dataSources.get(dataSourceId);
        ops.stage("Capturing from " + ds.getName());   // no-op unless running inside an async op
        if ("CONTAINER".equalsIgnoreCase(provider)) {
            return providerCall("Snapshot", () -> containerProvider.snapshotDataSource(ds, name, note));
        }
        if ("ZFS".equalsIgnoreCase(provider)) {
            return providerCall("Snapshot", () -> zfsProvider.snapshotDataSource(ds, schemaName, name, note));
        }
        try (Connection c = connections.open(ds)) {
            String schema = DataSourceService.normalizeSchema(c, schemaName);
            TimeFlowEntity flow = dsourceTimeflow(ds, schema);
            TimeFlowEngine.IngestResult r = engine.ingest(c, schema);
            requireCapturedTables(ds, schema, r);

            VirtualSnapshotEntity e = new VirtualSnapshotEntity();
            e.setName(name == null || name.isBlank() ? ds.getName() + " snapshot" : name.trim());
            e.setSnapshotType("DSOURCE");
            e.setSourceId(ds.getId());
            e.setSchemaName(schema);
            e.setTimeflowId(flow.getId());
            applyIngest(e, r);
            e.setNote(blankToNull(note));
            VirtualSnapshotEntity saved = snapshots.save(e);
            audit.log("system", "VIRT_DSOURCE_SNAPSHOT", "snapshot=" + saved.getId() + " source=" + ds.getName()
                    + " newChunks=" + r.newChunkCount() + "/" + r.chunkCount());
            return saved;
        } catch (ApiException e) { throw new ApiException(e.getStatus(), safeMessage(e.getMessage())); }
        catch (Exception e) { throw safeFailure("Snapshot", e); }
    }

    public VirtualSnapshotEntity snapshotVdb(Long vdbId, String name, boolean bookmark) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);
        if ("CONTAINER".equals(vdb.getProvider())) {
            String cleanName = requireName(name, bookmark ? "Bookmark name" : "Snapshot name");
            return providerCall("VDB snapshot", () -> containerProvider.snapshotVdb(vdb, cleanName, bookmark));
        }
        if ("ZFS".equals(vdb.getProvider())) {
            String cleanName = requireName(name, bookmark ? "Bookmark name" : "Snapshot name");
            return providerCall("VDB snapshot", () -> zfsProvider.snapshotVdb(vdb, cleanName, bookmark));
        }
        DataSourceEntity ds = dataSources.get(vdb.getDataSourceId());
        try (Connection c = connections.open(ds)) {
            VirtualSnapshotEntity current = vdb.getCurrentSnapshotId() == null
                    ? null : snapshots.findById(vdb.getCurrentSnapshotId()).orElse(null);
            String requestedSchema = current == null ? null : current.getSchemaName();
            String schema = DataSourceService.normalizeSchema(c, requestedSchema);
            TimeFlowEngine.IngestResult r = engine.ingest(c, schema);

            String type = bookmark ? "BOOKMARK" : "VDB_SNAPSHOT";
            VirtualSnapshotEntity e = new VirtualSnapshotEntity();
            e.setName(requireName(name, bookmark ? "Bookmark name" : "Snapshot name"));
            e.setSnapshotType(type);
            e.setSourceId(ds.getId());
            e.setVdbId(vdb.getId());
            e.setSchemaName(schema);
            e.setTimeflowId(vdb.getTimeflowId());
            applyIngest(e, r);
            e.setNote(bookmark ? "Named rewind point" : "VDB timeflow snapshot");
            VirtualSnapshotEntity saved = snapshots.save(e);
            vdb.setCurrentSnapshotId(saved.getId());
            vdb.setUpdatedAt(Instant.now());
            vdbs.save(vdb);
            audit.log("system", bookmark ? "VIRT_VDB_BOOKMARK" : "VIRT_VDB_SNAPSHOT",
                    "vdb=" + vdb.getName() + " snapshot=" + saved.getId()
                    + " newChunks=" + r.newChunkCount() + "/" + r.chunkCount());
            return saved;
        } catch (ApiException e) { throw new ApiException(e.getStatus(), safeMessage(e.getMessage())); }
        catch (Exception e) { throw safeFailure("VDB snapshot", e); }
    }

    private void applyIngest(VirtualSnapshotEntity e, TimeFlowEngine.IngestResult r) {
        e.setManifestHash(r.manifestHash());
        e.setStoragePath("pool:" + r.manifestHash());
        e.setTableCount(r.tableCount());
        e.setRowCount(r.rowCount());
        e.setChunkCount(r.chunkCount());
        e.setNewChunkCount(r.newChunkCount());
        e.setLogicalBytes(r.logicalBytes());
        e.setStoredBytes(r.storedBytes());
    }

    private TimeFlowEntity dsourceTimeflow(DataSourceEntity ds, String schema) {
        return timeflows.findFirstBySourceIdAndContainerTypeAndSchemaName(ds.getId(), "DSOURCE", schema)
                .orElseGet(() -> {
                    TimeFlowEntity f = new TimeFlowEntity();
                    f.setName(ds.getName() + (schema == null ? "" : "/" + schema));
                    f.setContainerType("DSOURCE");
                    f.setSourceId(ds.getId());
                    f.setSchemaName(schema);
                    return timeflows.save(f);
                });
    }

    // ---------------------------------------------------------- provisioning

    /**
     * Provision a VDB from a snapshot. targetDataSourceId null = embedded H2 writable layer;
     * otherwise the snapshot is materialized into the given registered TARGET database.
     */
    public VirtualDatabaseEntity provision(Long snapshotId, String name, Long targetDataSourceId,
                                           String pointInTime, Long environmentId) {
        ops.stage("Validating VDB request");
        VirtualSnapshotEntity snapshot = getSnapshot(snapshotId);
        if (targetDataSourceId != null) dataSources.get(targetDataSourceId);
        String cleanName = requireName(name, "VDB name");
        if (vdbs.findByName(cleanName).isPresent()) throw ApiException.bad("VDB '" + cleanName + "' already exists");
        if (snapshot.getTableCount() <= 0) {
            throw ApiException.bad("Snapshot '" + snapshot.getName() + "' contains no tables. Capture it again with the correct "
                    + "source schema (DB2 names are commonly uppercase, for example OMD1) before provisioning a VDB.");
        }
        if ("ZFS".equals(snapshot.getProvider())) {
            return providerCall("Provision VDB", () -> zfsProvider.provision(snapshot, cleanName, pointInTime, environmentId)); // block-level thin clone
        }
        if (pointInTime != null && !pointInTime.isBlank())
            throw ApiException.bad("Point-in-time provisioning requires a ZFS snapshot with LogSync enabled.");
        if (environmentId != null)
            throw ApiException.bad("Target environments are supported for ZFS snapshots.");
        if ("CONTAINER".equals(snapshot.getProvider())) {
            return providerCall("Provision VDB", () -> containerProvider.provision(snapshot, cleanName)); // thin clone, target selection n/a
        }
        requireTimeflowSnapshot(snapshot);

        ops.stage("Reading saved snapshot");
        SnapshotManifest manifest = engine.loadManifest(snapshot.getManifestHash());
        ops.stage("Validating snapshot content and timestamps");
        engine.validateRestore(manifest);
        VirtualDatabaseEntity vdb = new VirtualDatabaseEntity();
        vdb.setName(cleanName);
        vdb.setSourceSnapshotId(snapshot.getId());
        vdb.setCurrentSnapshotId(snapshot.getId());
        vdb.setStatus("ACTIVE");

        try {
            if (targetDataSourceId == null) {
                String dsName = "vdb-" + cleanName;
                if (dataSourceRepo.findByName(dsName).isPresent())
                    throw ApiException.bad("Data source '" + dsName + "' already exists");
                Files.createDirectories(root.resolve("vdbs"));
                Path base = root.resolve("vdbs").resolve(safeName(cleanName) + "-" + System.currentTimeMillis());
                String materializeUrl = h2FileUrl(base);
                ops.stage("Opening embedded VDB");
                try (Connection h2 = DriverManager.getConnection(materializeUrl, "demo", "demo")) {
                    engine.materialize(h2, SqlDialect.H2, manifest);
                    vdb.setSchemaName(DataSourceService.normalizeSchema(h2, manifest.schemaName()));
                }
                String jdbcUrl = h2FileUrl(base, vdb.getSchemaName());
                DataSourceEntity ds = new DataSourceEntity();
                ds.setName(dsName);
                ds.setKind("H2");
                ds.setRole("BOTH");
                ds.setJdbcUrl(jdbcUrl);
                ds.setUsername("demo");
                ds.setPassword("demo");
                ds = dataSources.create(ds);
                vdb.setDataSourceId(ds.getId());
                vdb.setJdbcUrl(jdbcUrl);
                vdb.setUsername("demo");
                vdb.setPassword("demo");
                vdb.setStoragePath(base.toAbsolutePath().toString());
                vdb.setTargetKind("H2");
            } else {
                DataSourceEntity target = dataSources.get(targetDataSourceId);
                if ("SOURCE".equalsIgnoreCase(target.getRole()))
                    throw ApiException.bad("Data source '" + target.getName() + "' is registered as SOURCE only");
                SqlDialect dialect = SqlDialect.of(target);
                try (Connection c = connections.open(target)) {
                    engine.materialize(c, dialect, manifest);
                    vdb.setSchemaName(DataSourceService.normalizeSchema(c, manifest.schemaName()));
                }
                vdb.setDataSourceId(target.getId());
                vdb.setTargetDataSourceId(target.getId());
                vdb.setJdbcUrl(target.getJdbcUrl());
                vdb.setUsername(target.getUsername());
                vdb.setPassword(target.getPassword());
                vdb.setStoragePath("target:" + target.getName());
                vdb.setTargetKind(dialect.name());
            }
            ops.stage("Registering restored VDB");
            VirtualDatabaseEntity saved = vdbs.save(vdb);

            TimeFlowEntity flow = new TimeFlowEntity();
            flow.setName("vdb-" + cleanName);
            flow.setContainerType("VDB");
            flow.setVdbId(saved.getId());
            flow.setParentSnapshotId(snapshot.getId());
            flow.setSchemaName(snapshot.getSchemaName());
            flow = timeflows.save(flow);
            saved.setTimeflowId(flow.getId());
            saved = vdbs.save(saved);

            audit.log("system", "VIRT_VDB_PROVISIONED", "vdb=" + cleanName + " snapshot=" + snapshot.getId()
                    + " target=" + saved.getTargetKind());
            return saved;
        } catch (VirtualizationFailure e) { throw e;
        } catch (ApiException e) { throw new ApiException(e.getStatus(), safeMessage(e.getMessage())); }
        catch (Exception e) { throw safeFailure("Provision VDB", e); }
    }

    public VirtualDatabaseEntity refresh(Long vdbId, Long snapshotId) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);
        VirtualSnapshotEntity snapshot = getSnapshot(snapshotId);
        if (!"DSOURCE".equals(snapshot.getSnapshotType())) {
            throw ApiException.bad("Refresh expects a parent dSource snapshot. Use Rewind for VDB snapshots or bookmarks.");
        }
        restoreIntoExisting(vdb, snapshot, "VIRT_VDB_REFRESH");
        return getVdb(vdbId);
    }

    public VirtualDatabaseEntity rewind(Long vdbId, Long snapshotId) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);
        VirtualSnapshotEntity snapshot = getSnapshot(snapshotId);
        if (!Objects.equals(snapshot.getVdbId(), vdbId)) {
            throw ApiException.bad("Rewind expects a snapshot or bookmark from the selected VDB timeflow.");
        }
        restoreIntoExisting(vdb, snapshot, "VIRT_VDB_REWIND");
        return getVdb(vdbId);
    }

    private void restoreIntoExisting(VirtualDatabaseEntity vdb, VirtualSnapshotEntity snapshot, String action) {
        if ("CONTAINER".equals(vdb.getProvider())) {
            try { containerProvider.restore(vdb, snapshot, action); }
            catch (RuntimeException exception) { throw restoreFailure(vdb, exception); }
            return;
        }
        if ("ZFS".equals(vdb.getProvider())) {
            // The physical PostgreSQL adapter owns its atomic maintenance claim and recovery fence.
            // A rejected preflight/concurrent request must not overwrite another operation's state.
            if ("ZFS_PG".equals(vdb.getTargetKind()) || "ZFS_NFS".equals(vdb.getTargetKind())) {
                providerCall("VDB restore", () -> { zfsProvider.restore(vdb, snapshot, action); return null; });
                return;
            }
            try { zfsProvider.restore(vdb, snapshot, action); }
            catch (RuntimeException exception) { throw restoreFailure(vdb, exception); }
            return;
        }
        requireTimeflowSnapshot(snapshot);
        boolean applying = false;
        try {
            SnapshotManifest manifest = engine.loadManifest(snapshot.getManifestHash());
            engine.validateRestore(manifest);
            Long previousId = vdb.getCurrentSnapshotId() == null ? vdb.getSourceSnapshotId() : vdb.getCurrentSnapshotId();
            SnapshotManifest previous = null;
            if (previousId != null) {
                VirtualSnapshotEntity previousSnapshot = getSnapshot(previousId);
                requireTimeflowSnapshot(previousSnapshot);
                previous = engine.loadManifest(previousSnapshot.getManifestHash());
            }
            if (!"H2".equalsIgnoreCase(vdb.getTargetKind()) && vdb.getTargetDataSourceId() != null) {
                DataSourceEntity target = dataSources.get(vdb.getTargetDataSourceId());
                try (Connection c = connections.open(target)) {
                    applying = true;
                    engine.materialize(c, SqlDialect.of(target), manifest, previous);
                    vdb.setSchemaName(DataSourceService.normalizeSchema(c, manifest.schemaName()));
                }
            } else {
                DataSourceEntity ds = dataSources.get(vdb.getDataSourceId());
                applying = true;
                shutdown(ds);
                Path base = Path.of(vdb.getStoragePath());
                deleteH2Files(base);
                try (Connection h2 = DriverManager.getConnection(h2FileUrl(base), "demo", "demo")) {
                    engine.materialize(h2, SqlDialect.H2, manifest);
                    vdb.setSchemaName(DataSourceService.normalizeSchema(h2, manifest.schemaName()));
                }
            }
            vdb.setCurrentSnapshotId(snapshot.getId());
            vdb.setStatus("ACTIVE");
            vdb.setUpdatedAt(Instant.now());
            vdbs.save(vdb);
            audit.log("system", action, "vdb=" + vdb.getName() + " snapshot=" + snapshot.getId());
        } catch (Exception e) {
            if (applying) throw restoreFailure(vdb, e);
            if (e instanceof VirtualizationFailure failure) throw failure;
            if (e instanceof ApiException api) throw new ApiException(api.getStatus(), safeMessage(api.getMessage()));
            throw safeFailure("VDB restore preflight", e);
        }
    }

    private void requireTimeflowSnapshot(VirtualSnapshotEntity snapshot) {
        if (snapshot.getManifestHash() == null || snapshot.getManifestHash().isBlank()) {
            throw ApiException.bad("Snapshot " + snapshot.getId()
                    + " predates the TimeFlow engine. Create a new snapshot of the source to use it.");
        }
    }

    // ---------------------------------------------------------------- utils

    public VirtualSnapshotEntity getSnapshot(Long id) {
        VirtualSnapshotEntity snapshot = snapshots.findById(id).orElseThrow(() -> ApiException.notFound("Snapshot " + id + " not found"));
        if (!canSeeSnapshot(snapshot)) throw ApiException.notFound("Snapshot " + id + " not found");
        return snapshot;
    }

    public VirtualDatabaseEntity getVdb(Long id) {
        VirtualDatabaseEntity vdb = vdbs.findById(id).orElseThrow(() -> ApiException.notFound("VDB " + id + " not found"));
        if (!canSeeVdb(vdb)) throw ApiException.notFound("VDB " + id + " not found");
        return vdb;
    }

    private boolean canSeeSnapshot(VirtualSnapshotEntity snapshot) {
        return visible(() -> assertSnapshotVisible(snapshot, new HashSet<>()));
    }

    private boolean canSeeVdb(VirtualDatabaseEntity vdb) {
        return visible(() -> assertVdbVisible(vdb, new HashSet<>()));
    }

    private boolean canSeeTimeflow(TimeFlowEntity flow) {
        if (unrestrictedContext()) return true;
        return visible(() -> {
            if ("VDB".equals(flow.getContainerType()) && flow.getVdbId() != null) {
                getVdb(flow.getVdbId());
            } else if ("DSOURCE".equals(flow.getContainerType()) && flow.getSourceId() != null) {
                dataSources.get(flow.getSourceId());
            } else throw ApiException.notFound("Timeflow not found");
            if (flow.getParentSnapshotId() != null) getSnapshot(flow.getParentSnapshotId());
        });
    }

    private void assertSnapshotVisible(VirtualSnapshotEntity snapshot, Set<String> visited) {
        if (unrestrictedContext()) return;
        if (snapshot == null || !visited.add("snapshot:" + snapshot.getId()) || snapshot.getSourceId() == null)
            throw ApiException.notFound("Snapshot not found");
        dataSources.get(snapshot.getSourceId());
        if (snapshot.getVdbId() != null) {
            VirtualDatabaseEntity owner = vdbs.findById(snapshot.getVdbId()).orElseThrow(() -> ApiException.notFound("Snapshot not found"));
            assertVdbVisible(owner, visited);
        }
    }

    private void assertVdbVisible(VirtualDatabaseEntity vdb, Set<String> visited) {
        if (unrestrictedContext()) return;
        if (vdb == null || !visited.add("vdb:" + vdb.getId()) || vdb.getDataSourceId() == null || vdb.getSourceSnapshotId() == null)
            throw ApiException.notFound("VDB not found");
        dataSources.get(vdb.getDataSourceId());
        if (vdb.getTargetDataSourceId() != null) dataSources.get(vdb.getTargetDataSourceId());
        VirtualSnapshotEntity origin = snapshots.findById(vdb.getSourceSnapshotId()).orElseThrow(() -> ApiException.notFound("VDB not found"));
        assertSnapshotVisible(origin, visited);
        if (vdb.getCurrentSnapshotId() != null && !Objects.equals(vdb.getCurrentSnapshotId(), vdb.getSourceSnapshotId())) {
            VirtualSnapshotEntity current = snapshots.findById(vdb.getCurrentSnapshotId()).orElseThrow(() -> ApiException.notFound("VDB not found"));
            if (current.getSourceId() == null) throw ApiException.notFound("VDB not found");
            dataSources.get(current.getSourceId());
            // Own-VDB bookmarks necessarily point back to this VDB; do not follow that benign cycle.
            if (current.getVdbId() != null && !Objects.equals(current.getVdbId(), vdb.getId())) assertSnapshotVisible(current, visited);
        }
    }

    private static boolean unrestrictedContext() {
        return AccessContext.current().map(AccessPrincipal::isAdmin).orElse(true);
    }

    private static boolean visible(Runnable check) {
        try { check.run(); return true; }
        catch (ApiException exception) {
            if (exception.getStatus().value() == 403 || exception.getStatus().value() == 404) return false;
            throw exception;
        }
    }

    /** Authorized shared submission boundary for virtualization and CDC TimeFlow operations. */
    public String submitOperation(String kind, String label, Set<Long> sourceIds, Set<Long> snapshotIds, Set<Long> vdbIds, Supplier<Object> work) {
        AccessPrincipal caller = AccessContext.current().orElse(null);
        OperationScope scope = new OperationScope(caller == null ? null : caller.userId(), Set.copyOf(sourceIds), Set.copyOf(snapshotIds), Set.copyOf(vdbIds));
        assertScopeResources(scope);
        String id = ops.run(kind, safeMessage(label), () -> AccessContext.callAs(caller, null, () -> {
            // Recheck current resource ownership at execution, not just at queue submission.
            assertScopeResources(scope);
            try { return work.get(); }
            catch (VirtualizationFailure exception) { throw exception; }
            catch (RuntimeException exception) {
                throw ApiException.bad("Virtualization operation failed. Provider details were withheld to protect connection credentials.");
            }
        }));
        operationScopes.put(id, scope);
        Set<String> retained = ops.recent().stream().map(view -> String.valueOf(view.get("id"))).collect(Collectors.toSet());
        if (!retained.isEmpty()) operationScopes.keySet().removeIf(existing -> !retained.contains(existing));
        return id;
    }

    private void assertScopeResources(OperationScope scope) {
        scope.sourceIds().forEach(dataSources::get);
        scope.snapshotIds().forEach(this::getSnapshot);
        scope.vdbIds().forEach(this::getVdb);
    }

    private void assertOperationVisible(String id) {
        if (unrestrictedContext()) return;
        OperationScope scope = operationScopes.get(id);
        Long caller = AccessContext.current().map(AccessPrincipal::userId).orElse(null);
        if (scope == null || scope.userId() == null || !Objects.equals(scope.userId(), caller)
                || !visible(() -> assertScopeResources(scope))) throw ApiException.notFound("Operation " + id + " not found");
    }

    private boolean canSeeOperation(String id) {
        return visible(() -> assertOperationVisible(id));
    }

    private static Map<String, Object> safeOperationView(Map<String, Object> view) {
        Map<String, Object> safe = new LinkedHashMap<>();
        String explanation = VirtualizationFailure.publicMessage(view.get("errorCode"), view.get("errorTable"), view.get("errorColumn"));
        view.forEach((key, value) -> {
            if (key.toLowerCase(Locale.ROOT).matches(".*(password|passwd|secret|token|jdbcurl).*")) return;
            safe.put(key, "error".equals(key)
                    ? explanation != null ? explanation : "Virtualization operation failed. Sensitive provider details are withheld. Review the authorized operation stages."
                    : safeOutput(value));
        });
        return safe;
    }

    private static Object safeOutput(Object value) {
        if (value instanceof String text) return safeMessage(text);
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> safe = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                String name = String.valueOf(key);
                if (!name.toLowerCase(Locale.ROOT).matches(".*(password|passwd|secret|token|jdbcurl).*")) safe.put(name, safeOutput(item));
            });
            return safe;
        }
        if (value instanceof Collection<?> values) return values.stream().map(VirtualizationService::safeOutput).toList();
        return value;
    }

    private static String safeMessage(String value) {
        if (value == null) return null;
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.contains("jdbc:") || lower.matches("(?s).*(password|passwd|pwd|secret|token)\\s*[:=].*")
                || lower.matches("(?s).*://[^/\\s]+:[^/\\s]+@.*")) return "Sensitive connection details withheld";
        return value;
    }

    private static ApiException safeFailure(String action, Exception exception) {
        return new ApiException(exception instanceof ApiException api ? api.getStatus() : org.springframework.http.HttpStatus.BAD_REQUEST,
                action + " failed. Connection/provider details were withheld to protect credentials.");
    }

    private static <T> T providerCall(String action, Supplier<T> work) {
        try { return work.get(); }
        catch (PostgresPhysicalSafety.Rejection exception) { throw exception; }
        catch (RuntimeException exception) { throw safeFailure(action, exception); }
    }

    private ApiException restoreFailure(VirtualDatabaseEntity vdb, Exception exception) {
        vdb.setStatus("RECOVERY_REQUIRED");
        vdb.setUpdatedAt(Instant.now());
        try { vdbs.save(vdb); }
        catch (RuntimeException persistenceFailure) {
            return ApiException.bad("VDB restore failed and recovery status could not be persisted. Do not use this VDB until an operator reconciles its state.");
        }
        return ApiException.bad("VDB restore failed; recovery requires operator review. Connection/provider details were withheld to protect credentials.");
    }

    private void shutdown(DataSourceEntity ds) {
        try (Connection c = connections.open(ds); Statement st = c.createStatement()) {
            st.execute("SHUTDOWN");
        } catch (Exception ignored) {
            // Best effort: closed request-scoped H2 connections normally release the file lock.
        }
    }

    private void deleteH2Files(Path base) throws Exception {
        Files.deleteIfExists(Path.of(base.toString() + ".mv.db"));
        Files.deleteIfExists(Path.of(base.toString() + ".trace.db"));
        Files.deleteIfExists(Path.of(base.toString() + ".lock.db"));
    }

    private static String h2FileUrl(Path base) {
        return "jdbc:h2:file:" + base.toAbsolutePath().toString().replace('\\', '/') + H2_OPTIONS;
    }

    private static String h2FileUrl(Path base, String defaultSchema) {
        String url = h2FileUrl(base);
        if (defaultSchema == null || defaultSchema.isBlank()) return url;
        if (!defaultSchema.matches("[A-Za-z0-9_]+"))
            throw ApiException.bad("Illegal VDB schema: " + defaultSchema);
        return url + ";INIT=SET SCHEMA \"" + defaultSchema + "\"";
    }

    private static String safeName(String name) {
        String safe = String.valueOf(name == null ? "snapshot" : name).trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return safe.isBlank() ? "snapshot" : safe;
    }

    private static String requireName(String value, String label) {
        if (value == null || value.isBlank()) throw ApiException.bad(label + " is required");
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void requireCapturedTables(DataSourceEntity ds, String schema, TimeFlowEngine.IngestResult result) {
        if (result.tableCount() > 0) return;
        throw ApiException.bad("No tables were found in schema '" + String.valueOf(schema) + "' on data source '"
                + ds.getName() + "'. Verify the schema in Browse and capture again; no empty snapshot was saved.");
    }

    // ------------------------------------------------------- delete operations

    /**
     * Delete a VDB. For ZFS: destroys all branch clones (refused if another VDB depends on any).
     * For CONTAINER: removes Docker container and images. For POOL: drops the H2 file or clears
     * the target schema and removes the registered data source.
     */
    public void deleteVdb(Long vdbId) {
        VirtualDatabaseEntity vdb = getVdb(vdbId);
        Set<Long> ownedHistory = snapshots.findAll().stream()
                .filter(snapshot -> vdbId.equals(snapshot.getVdbId())
                        || (vdb.getTargetDataSourceId() == null && vdb.getDataSourceId() != null
                        && vdb.getDataSourceId().equals(snapshot.getSourceId())))
                .map(VirtualSnapshotEntity::getId).collect(Collectors.toSet());
        ownedHistory.forEach(this::assertNoRecoveryReferences);
        if (vdbs.findAll().stream().anyMatch(other -> !Objects.equals(other.getId(), vdbId)
                && (ownedHistory.contains(other.getSourceSnapshotId()) || ownedHistory.contains(other.getCurrentSnapshotId())))) {
            throw ApiException.conflict("VDB history is required by another virtual database and cannot be deleted.");
        }
        if ("ZFS".equals(vdb.getProvider())) {
            providerCall("Delete VDB", () -> { zfsProvider.deleteVdb(vdb); return null; });
        } else if ("CONTAINER".equals(vdb.getProvider())) {
            // Collect Docker image refs from all snapshots on this VDB's timeflow
            List<String> imageRefs = snapshots.findAll().stream()
                    .filter(s -> vdbId.equals(s.getVdbId()) && s.getImageRef() != null)
                    .map(VirtualSnapshotEntity::getImageRef)
                    .collect(Collectors.toList());
            providerCall("Delete VDB", () -> { containerProvider.deleteVdb(vdb, imageRefs); return null; });
        } else {
            // POOL — drop H2 file or target schema, remove the registered data source
            try {
                if (vdb.getDataSourceId() != null) {
                    DataSourceEntity ds = dataSourceRepo.findById(vdb.getDataSourceId()).orElse(null);
                    if (ds != null) {
                        if ("H2".equalsIgnoreCase(ds.getKind()) && vdb.getStoragePath() != null
                                && !vdb.getStoragePath().startsWith("target:")) {
                            shutdown(ds);
                            deleteH2Files(Path.of(vdb.getStoragePath()));
                        } else if (vdb.getTargetDataSourceId() != null) {
                            DataSourceEntity target = dataSourceRepo.findById(vdb.getTargetDataSourceId()).orElse(null);
                            if (target != null) {
                                SnapshotManifest manifest = vdb.getCurrentSnapshotId() != null
                                        ? loadManifestSafe(vdb.getCurrentSnapshotId()) : null;
                                if (manifest != null) {
                                    try (Connection c = connections.open(target)) {
                                        engine.dropTables(c, manifest);
                                    }
                                }
                            }
                        }
                        if (!"H2".equalsIgnoreCase(ds.getKind()) || vdb.getStoragePath() == null
                                || vdb.getStoragePath().startsWith("target:")) {
                            // keep the registered target DS — only the data was cleaned up
                        } else {
                            dataSourceRepo.delete(ds);
                        }
                    }
                }
            } catch (Exception e) {
                throw safeFailure("Delete VDB", e);
            }
        }
        // Remove timeflow if this VDB was the only user
        if (vdb.getTimeflowId() != null) {
            timeflows.findById(vdb.getTimeflowId()).ifPresent(tf -> {
                boolean otherVdbs = vdbs.findAll().stream()
                        .anyMatch(v -> !v.getId().equals(vdbId) && vdb.getTimeflowId().equals(v.getTimeflowId()));
                if (!otherVdbs) timeflows.delete(tf);
            });
        }
        vdbs.delete(vdb);
        audit.log("system", "VIRT_VDB_DELETED", "vdb=" + vdb.getName() + " provider=" + vdb.getProvider());
    }

    /**
     * Delete a snapshot. Refused if any VDB is currently at or branched from this snapshot.
     * For ZFS: zfs destroy. For CONTAINER: docker rmi. For POOL: no physical removal (chunks
     * remain in the pool and are shared — just removes the manifest record).
     */
    public void deleteSnapshot(Long snapshotId) {
        VirtualSnapshotEntity snapshot = getSnapshot(snapshotId);
        assertNoRecoveryReferences(snapshotId);
        // Safety: refuse if any VDB is at this snapshot
        List<String> blocking = vdbs.findAll().stream()
                .filter(v -> snapshotId.equals(v.getSourceSnapshotId())
                          || snapshotId.equals(v.getCurrentSnapshotId()))
                .map(VirtualDatabaseEntity::getName)
                .collect(Collectors.toList());
        if (!blocking.isEmpty())
            throw ApiException.bad("Snapshot is in use by one or more VDBs and cannot be deleted.");

        if ("ZFS".equals(snapshot.getProvider())) {
            providerCall("Delete snapshot", () -> { zfsProvider.deleteSnapshot(snapshot); return null; });
        } else if ("CONTAINER".equals(snapshot.getProvider())) {
            providerCall("Delete snapshot", () -> { containerProvider.deleteSnapshot(snapshot); return null; });
        }
        // POOL: chunks are shared — just remove the manifest record
        snapshots.delete(snapshot);
        audit.log("system", "VIRT_SNAPSHOT_DELETED", "snapshot=" + snapshotId + " provider=" + snapshot.getProvider());
    }

    private void assertNoRecoveryReferences(Long snapshotId) {
        // Retention expiry does not authorize severing an immutable bookmark's manifest.
        // Keep all governed references intact until the owning lifecycle explicitly releases them.
        if (snapshots.countEntitySnapshotReferences(snapshotId) > 0) {
            throw ApiException.conflict("Snapshot is referenced by a governed entity bookmark or recovery record and cannot be deleted.");
        }
        if (snapshots.countCdcSnapshotReferences(snapshotId) > 0) {
            throw ApiException.conflict("Snapshot is required by derived CDC recovery points and cannot be deleted.");
        }
    }

    private SnapshotManifest loadManifestSafe(Long snapshotId) {
        try {
            VirtualSnapshotEntity s = snapshots.findById(snapshotId).orElse(null);
            return (s != null && s.getManifestHash() != null) ? engine.loadManifest(s.getManifestHash()) : null;
        } catch (Exception e) { return null; }
    }

    // --------------------------------------------------- LogSync (ZFS only)

    public Map<String, Object> enableLogSync(Long dataSourceId) {
        DataSourceEntity ds = dataSources.get(dataSourceId);
        return providerCall("Enable LogSync", () -> safeOperationView(zfsProvider.enableLogSync(ds)));
    }

    public Map<String, Object> disableLogSync(Long dataSourceId) {
        DataSourceEntity ds = dataSources.get(dataSourceId);
        return providerCall("Disable LogSync", () -> safeOperationView(zfsProvider.disableLogSync(ds)));
    }

    public Map<String, Object> getLogSyncStatus(Long dataSourceId) {
        DataSourceEntity ds = dataSources.get(dataSourceId);
        return providerCall("LogSync status", () -> safeOperationView(zfsProvider.logSyncStatus(ds)));
    }

    // ----------------------------------------------- target environments CRUD

    public List<TargetEnvironmentEntity> listEnvironments() {
        return environments.findAll();
    }

    public TargetEnvironmentEntity createEnvironment(TargetEnvironmentEntity req) {
        if (req.getName() == null || req.getName().isBlank())
            throw ApiException.bad("Environment name is required");
        if (req.getHost() == null || req.getHost().isBlank())
            throw ApiException.bad("Environment host is required");
        if (req.getSshUser() == null || req.getSshUser().isBlank())
            req.setSshUser("root");
        if (req.getSshPort() <= 0)
            req.setSshPort(22);
        if (req.getMountBase() == null || req.getMountBase().isBlank())
            req.setMountBase("/mnt/forgetdm");
        environments.findByName(req.getName()).ifPresent(e -> {
            throw ApiException.bad("Environment '" + req.getName() + "' already exists");
        });
        TargetEnvironmentEntity saved = environments.save(req);
        audit.log("system", "VIRT_ENV_CREATED", "env=" + saved.getName() + " host=" + saved.getHost());
        return saved;
    }

    public void deleteEnvironment(Long envId) {
        TargetEnvironmentEntity env = environments.findById(envId)
                .orElseThrow(() -> ApiException.notFound("Environment " + envId + " not found"));
        List<String> inUse = vdbs.findAll().stream()
                .filter(v -> envId.equals(v.getEnvironmentId()))
                .map(VirtualDatabaseEntity::getName)
                .collect(Collectors.toList());
        if (!inUse.isEmpty())
            throw ApiException.bad("Environment is in use by one or more VDBs and cannot be deleted.");
        environments.delete(env);
        audit.log("system", "VIRT_ENV_DELETED", "env=" + env.getName());
    }
}

package io.forgetdm.virtualization;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.*;
import org.springframework.stereotype.Service;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;
import static io.forgetdm.virtualization.ZfsCli.shq;

/** Experimental PostgreSQL 17 physical adapter. No logical fallback or in-place rollback. */
@Service
public class PostgresZfsService {
    private final ZfsCli zfs;
    private final VirtualSnapshotRepository snapshots;
    private final VirtualDatabaseRepository vdbs;
    private final TimeFlowRepository timeflows;
    private final DataSourceService sources;
    private final ConnectionFactory connections;
    private final AuditService audit;
    private final VirtOps ops;
    private static final String MARKER = "/scenara-postgres.evidence";

    public PostgresZfsService(ZfsCli zfs, VirtualSnapshotRepository snapshots, VirtualDatabaseRepository vdbs,
            TimeFlowRepository timeflows, DataSourceService sources, ConnectionFactory connections, AuditService audit, VirtOps ops) {
        this.zfs = zfs; this.snapshots = snapshots; this.vdbs = vdbs; this.timeflows = timeflows;
        this.sources = sources; this.connections = connections; this.audit = audit; this.ops = ops;
    }

    void requireEnabled() {
        if (!zfs.config().isPostgresNativeEnabled()) throw PostgresPhysicalSafety.rejected("Physical PostgreSQL is disabled until an isolated Linux/ZFS/Docker lab is configured. Enable forgetdm.virtualization.zfs.postgres-native-enabled after qualification.");
        String pool = zfs.config().getPool();
        if (pool == null || !pool.matches("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)+")) throw PostgresPhysicalSafety.rejected("Configure a dedicated child ZFS pool dataset.");
        PostgresPhysicalSafety.bind(zfs.config().getPostgresBindAddress());
        if (zfs.remote() && zfs.config().getPostgresBindAddress().startsWith("127."))
            throw PostgresPhysicalSafety.rejected("Remote physical PostgreSQL needs an explicit private engine bind address reachable by TDM Nexus; loopback is local only.");
        if (!zfs.available()) throw PostgresPhysicalSafety.rejected("The PostgreSQL ZFS engine is unavailable.");
    }

    public VirtualSnapshotEntity capture(DataSourceEntity source, String name, String note) {
        requireEnabled();
        var endpoint = ContainerVdbProvider.pgEndpoint(source);
        String systemId = inspectSource(source);
        String root = zfs.config().getPool() + "/dsources/ds-" + source.getId();
        zfs.exec(60, "zfs list -H " + shq(root) + " >/dev/null 2>&1 || zfs create -p " + shq(root));
        String dataset = root + "/pg-" + id();
        // Every capture owns a new dataset: interruption never corrupts the last recoverable image.
        zfs.exec(60, "zfs create -o compression=lz4 -o sharenfs=off " + shq(dataset));
        String mp = mount(dataset);
        String host = endpoint.host();
        if (zfs.remote() && (host.equals("localhost") || host.equals("127.0.0.1"))) {
            host = zfs.config().getLocalhostAlias();
            if (host == null || host.isBlank()) throw PostgresPhysicalSafety.rejected("Set the engine-visible source address before physical capture.");
        } else if (!zfs.remote() && (host.equals("localhost") || host.equals("127.0.0.1"))) host = "host.docker.internal";
        String password = Objects.toString(source.getPassword(), "");
        if (password.contains("\n") || password.contains("\r")) throw PostgresPhysicalSafety.rejected("Physical backup credentials must not contain line breaks.");
        String command = "IFS= read -r PGPASSWORD; export PGPASSWORD; exec pg_basebackup -w -h " + shq(host)
                + " -p " + endpoint.port() + " -U " + shq(source.getUsername())
                + " -D /image/data -Fp -Xs --checkpoint=spread --manifest-checksums=SHA256";
        String backupContainer = "scenara-pg-backup-" + id();
        ops.stage("Capturing a full physical PostgreSQL backup (not network-incremental)");
        zfs.exec(21600, "docker run --rm -i --name " + shq(backupContainer)
                + " --add-host=host.docker.internal:host-gateway -v " + shq(mp + ":/image")
                + " postgres:17 sh -c " + shq(command), password + "\n");
        ops.stage("Verifying backup manifest, file checksums and required WAL");
        verifyBackup(mp);
        String control = control(mp);
        if (!systemId.equals(PostgresPhysicalSafety.systemId(control))) throw PostgresPhysicalSafety.rejected("Backup belongs to a different PostgreSQL cluster.");
        var evidence = evidence(mp, "BASEBACKUP");
        write(mp + MARKER, evidence.encode());
        var flow = timeflows.findFirstBySourceIdAndContainerTypeAndSchemaName(source.getId(), "DSOURCE", "__pg17__")
                .orElseGet(() -> { var f = new TimeFlowEntity(); f.setName(source.getName() + " physical PostgreSQL");
                    f.setContainerType("DSOURCE"); f.setSourceId(source.getId()); f.setSchemaName("__pg17__"); return timeflows.save(f); });
        var snapshot = saveSnapshot(dataset, evidence, name == null || name.isBlank() ? source.getName() + " physical snapshot" : name,
                "DSOURCE", source.getId(), null, flow.getId(), note);
        // Snapshot is immutable; prevent accidental writes to its backing image as well.
        zfs.exec(30, "zfs set readonly=on " + shq(dataset));
        record("VIRT_PG_CAPTURE", "snapshot=" + snapshot.getId());
        return snapshot;
    }

    private String inspectSource(DataSourceEntity source) {
        try (var c = connections.open(source); var st = c.createStatement()) {
            st.setQueryTimeout(20);
            try (var rs = st.executeQuery("SELECT current_setting('server_version_num')::int / 10000, version(), system_identifier::text, pg_is_in_recovery(), current_setting('shared_preload_libraries') FROM pg_control_system()")) {
                rs.next(); PostgresPhysicalSafety.major(rs.getString(1));
                if (!rs.getString(2).toLowerCase(Locale.ROOT).contains("linux") || rs.getBoolean(4) || !rs.getString(5).isBlank())
                    throw PostgresPhysicalSafety.rejected("Physical capture currently requires a Linux PostgreSQL 17 primary without preload extensions.");
                String systemId = rs.getString(3);
                try (var check = c.createStatement()) {
                    check.setQueryTimeout(20);
                    try (var r = check.executeQuery("SELECT (SELECT count(*) FROM pg_tablespace WHERE spcname NOT IN ('pg_default','pg_global')) + (SELECT count(*) FROM pg_extension WHERE extname <> 'plpgsql') + (SELECT count(*) FROM pg_prepared_xacts) + (SELECT count(*) FROM pg_db_role_setting, unnest(setconfig) value WHERE value LIKE '%preload_libraries=%')")) {
                        r.next(); if (r.getInt(1) != 0) throw PostgresPhysicalSafety.rejected("Custom tablespaces and extensions need a qualified PostgreSQL image/mapping; capture is blocked.");
                    }
                    try (var r = check.executeQuery("SELECT current_setting('max_connections')::int <= 100 AND current_setting('max_worker_processes')::int <= 8 AND current_setting('max_wal_senders')::int <= 10 AND current_setting('max_prepared_transactions')::int = 0 AND current_setting('max_locks_per_transaction')::int <= 64")) {
                        r.next(); if (!r.getBoolean(1)) throw PostgresPhysicalSafety.rejected("Source recovery settings exceed this bounded lab profile; a qualified runtime profile is required.");
                    }
                    List<String> databases = new ArrayList<>();
                    try (var r = check.executeQuery("SELECT datname FROM pg_database WHERE datallowconn ORDER BY datname")) {
                        while (r.next()) {
                            if (databases.size() >= 32) throw PostgresPhysicalSafety.rejected("Whole-cluster extension inspection exceeds this lab's 32-database limit.");
                            databases.add(r.getString(1));
                        }
                    }
                    for (String database : databases) {
                        var probe = new DataSourceEntity(); probe.setKind("POSTGRES"); probe.setUsername(source.getUsername()); probe.setPassword(source.getPassword());
                        String url = source.getJdbcUrl(); int slash = url.indexOf('/', "jdbc:postgresql://".length()); int query = url.indexOf('?', slash);
                        probe.setJdbcUrl(url.substring(0, slash + 1) + java.net.URLEncoder.encode(database, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20")
                                + (query < 0 ? "" : url.substring(query)));
                        try (var db = connections.open(probe, 5); var extensions = db.createStatement()) {
                            extensions.setQueryTimeout(10);
                            try (var r = extensions.executeQuery("SELECT count(*) FROM pg_extension WHERE extname <> 'plpgsql'")) {
                                r.next(); if (r.getInt(1) != 0) throw PostgresPhysicalSafety.rejected("An included database needs extension binaries not qualified in the PostgreSQL runtime image.");
                            }
                        }
                    }
                }
                return systemId;
            }
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw PostgresPhysicalSafety.rejected("PostgreSQL physical preflight failed. The backup role needs pg_control_system access and replication rights."); }
    }

    public VirtualDatabaseEntity provision(VirtualSnapshotEntity snapshot, String name, String pointInTime, Long environmentId) {
        requireEnabled(); rejectUnsupported(pointInTime, environmentId);
        var source = sources.get(snapshot.getSourceId());
        var endpoint = ContainerVdbProvider.pgEndpoint(source);
        String dataset = branch(snapshot);
        String mp = mount(dataset);
        var evidence = validateImage(snapshot, mp);
        isolate(mp);
        String container = "scenara-pg-" + id();
        start(container, mp, 0);
        int port = port(container);
        String url = jdbc(endpoint.database(), port);
        ready(url, source.getUsername(), source.getPassword(), evidence.systemId());
        var ds = new DataSourceEntity(); ds.setName("vdb-" + name); ds.setKind("POSTGRES"); ds.setRole("BOTH");
        ds.setJdbcUrl(url); ds.setUsername(source.getUsername()); ds.setPassword(source.getPassword());
        ds = sources.create(ds);
        var vdb = new VirtualDatabaseEntity(); vdb.setName(name); vdb.setProvider("ZFS"); vdb.setTargetKind("ZFS_PG");
        vdb.setSourceSnapshotId(snapshot.getId()); vdb.setCurrentSnapshotId(snapshot.getId()); vdb.setDataSourceId(ds.getId());
        vdb.setJdbcUrl(url); vdb.setUsername(ds.getUsername()); vdb.setPassword(ds.getPassword());
        vdb.setStoragePath("zfs:" + dataset); vdb.setContainerId(container); vdb.setHostPort(port); vdb.setStatus("ACTIVE");
        vdb = vdbs.save(vdb);
        var flow = flow(vdb, snapshot); vdb.setTimeflowId(flow.getId()); vdb = vdbs.save(vdb);
        record("VIRT_PG_PROVISION", "vdb=" + vdb.getId() + " snapshot=" + snapshot.getId());
        return vdb;
    }

    static void rejectUnsupported(String pointInTime, Long environmentId) {
        if (pointInTime != null && !pointInTime.isBlank()) throw PostgresPhysicalSafety.rejected("Timestamp PITR is blocked: a verified cluster/timeline-bound WAL archive is required. Choose a verified snapshot or bookmark.");
        if (environmentId != null) throw PostgresPhysicalSafety.rejected("PostgreSQL NFS cutover is not qualified. Use the dedicated engine host.");
    }

    public VirtualSnapshotEntity bookmark(VirtualDatabaseEntity vdb, String label, boolean bookmark) {
        requireEnabled(); rejectUnsupported(null, vdb.getEnvironmentId());
        claim(vdb);
        try {
            String dataset = dataset(vdb), mp = mount(dataset);
            stopClean(vdb.getContainerId(), mp);
            var evidence = evidence(mp, "BOOKMARK");
            write(mp + MARKER, evidence.encode());
            var result = saveSnapshot(dataset, evidence, label, bookmark ? "BOOKMARK" : "VDB_SNAPSHOT",
                    vdb.getDataSourceId(), vdb.getId(), vdb.getTimeflowId(), "Cleanly stopped physical PostgreSQL bookmark");
            zfs.exec(60, "docker start " + shq(vdb.getContainerId()));
            ready(vdb.getJdbcUrl(), vdb.getUsername(), vdb.getPassword(), evidence.systemId());
            vdb.setCurrentSnapshotId(result.getId()); vdb.setStatus("ACTIVE"); vdb.setUpdatedAt(Instant.now()); vdbs.save(vdb);
            record("VIRT_PG_BOOKMARK", "vdb=" + vdb.getId() + " snapshot=" + result.getId());
            return result;
        } catch (RuntimeException e) { recovery(vdb); throw e; }
    }

    public void restore(VirtualDatabaseEntity vdb, VirtualSnapshotEntity snapshot, String action) {
        requireEnabled(); rejectUnsupported(null, vdb.getEnvironmentId());
        if (!"PG17:".equals(prefix(snapshot.getManifestHash()))) throw PostgresPhysicalSafety.rejected("Restore requires a verified PostgreSQL snapshot.");
        // Never refresh one source cluster from an unrelated source merely because schemas match.
        var current = snapshots.findById(vdb.getCurrentSnapshotId() == null ? vdb.getSourceSnapshotId() : vdb.getCurrentSnapshotId())
                .orElseThrow(() -> PostgresPhysicalSafety.rejected("Current snapshot lineage is missing."));
        var currentEvidence = readEvidence(current, snapshotMount(current));
        var nextEvidence = readEvidence(snapshot, snapshotMount(snapshot));
        if (!currentEvidence.systemId().equals(nextEvidence.systemId())) throw PostgresPhysicalSafety.rejected("Cross-cluster physical refresh/rewind is not allowed.");
        claim(vdb);
        try {
            String branch = branch(snapshot), mp = mount(branch);
            var evidence = validateImage(snapshot, mp);
            isolate(mp);
            String candidate = "scenara-pg-" + id();
            ops.stage("Recovering a separate candidate; current VDB remains running");
            start(candidate, mp, 0);
            String db = ContainerVdbProvider.pgEndpoint(sources.get(vdb.getDataSourceId())).database();
            ready(jdbc(db, port(candidate)), vdb.getUsername(), vdb.getPassword(), evidence.systemId());
            stopClean(candidate, mp);
            // Candidate is ours and stopped. Retain it too; a different final container owns the same branch.
            String finalContainer = "scenara-pg-" + id();
            Map<String, Object> transition = new LinkedHashMap<>();
            transition.put("vdbId", vdb.getId()); transition.put("snapshotId", snapshot.getId()); transition.put("action", action);
            transition.put("previousContainer", vdb.getContainerId()); transition.put("previousDataset", dataset(vdb));
            transition.put("candidateContainer", candidate); transition.put("nextContainer", finalContainer); transition.put("nextDataset", branch);
            transition.put("hostPort", vdb.getHostPort());
            journal(mp, transition, "OLD_STOP_REQUESTED");
            ops.stage("Candidate verified; switching endpoint while retaining the previous stopped container and dataset");
            stopClean(vdb.getContainerId(), mount(dataset(vdb)));
            journal(mp, transition, "NEW_START_REQUESTED");
            start(finalContainer, mp, vdb.getHostPort());
            ready(vdb.getJdbcUrl(), vdb.getUsername(), vdb.getPassword(), evidence.systemId());
            journal(mp, transition, "RECOVERY_VERIFIED");
            var flow = flow(vdb, snapshot);
            vdb.setContainerId(finalContainer); vdb.setStoragePath("zfs:" + branch); vdb.setTimeflowId(flow.getId());
            vdb.setCurrentSnapshotId(snapshot.getId()); vdb.setStatus("ACTIVE"); vdb.setUpdatedAt(Instant.now()); vdbs.save(vdb);
            record(action, "vdb=" + vdb.getId() + " snapshot=" + snapshot.getId() + " previous branch retained");
        } catch (RuntimeException e) { recovery(vdb); throw e; }
    }

    private void claim(VirtualDatabaseEntity vdb) {
        if (vdbs.claimMaintenance(vdb.getId()) != 1) throw PostgresPhysicalSafety.rejected("VDB is busy or requires recovery review. Do not retry an uncertain operation.");
        vdb.setStatus("MAINTENANCE");
    }
    private void recovery(VirtualDatabaseEntity vdb) {
        vdb.setStatus("RECOVERY_REQUIRED"); vdb.setUpdatedAt(Instant.now()); vdbs.save(vdb);
        // Intentionally no destroy, rollback, forced remove, or automatic replay on ambiguous SSH outcomes.
    }
    private void record(String action, String detail) {
        try { audit.log("system", action, detail); }
        catch (RuntimeException e) { ops.stage("Data operation completed; audit persistence needs operator review"); }
    }
    private TimeFlowEntity flow(VirtualDatabaseEntity vdb, VirtualSnapshotEntity snapshot) {
        var f = new TimeFlowEntity(); f.setName("vdb-" + vdb.getName() + "/" + id()); f.setContainerType("VDB");
        f.setVdbId(vdb.getId()); f.setParentSnapshotId(snapshot.getId()); return timeflows.save(f);
    }
    private VirtualSnapshotEntity saveSnapshot(String dataset, PostgresPhysicalSafety.Evidence evidence, String name,
            String kind, Long sourceId, Long vdbId, Long flowId, String note) {
        String ref = dataset + "@s-" + id();
        zfs.exec(60, "zfs snapshot " + shq(ref));
        zfs.exec(30, "zfs hold scenara:retain " + shq(ref));
        var s = new VirtualSnapshotEntity(); s.setProvider("ZFS"); s.setName(name); s.setSnapshotType(kind);
        s.setSourceId(sourceId); s.setVdbId(vdbId); s.setTimeflowId(flowId); s.setImageRef(ref); s.setStoragePath("zfs:" + ref);
        s.setManifestHash("PG17:" + PostgresPhysicalSafety.digest(evidence.encode())); s.setNote(note);
        String bytes = zfs.exec(30, "zfs get -Hp -o value referenced " + shq(ref)).trim();
        if (bytes.matches("[0-9]{1,18}")) { s.setLogicalBytes(Long.parseLong(bytes)); s.setStoredBytes(Long.parseLong(bytes)); }
        // No live-source row estimate is presented as a count of rows in this physical recovery image.
        return snapshots.save(s);
    }
    private String branch(VirtualSnapshotEntity snapshot) {
        String ref = PostgresPhysicalSafety.snapshotRef(snapshot.getImageRef(), zfs.config().getPool());
        if (!"PG17:".equals(prefix(snapshot.getManifestHash()))) throw PostgresPhysicalSafety.rejected("Legacy PostgreSQL snapshots have no verified physical evidence. Recapture the source first.");
        String parent = zfs.config().getPool() + "/vdbs";
        zfs.exec(30, "zfs list -H " + shq(parent) + " >/dev/null 2>&1 || zfs create " + shq(parent));
        String dataset = parent + "/pg-" + id();
        zfs.exec(60, "zfs clone -o readonly=off -o sharenfs=off " + shq(ref) + " " + shq(dataset));
        return dataset;
    }
    private String snapshotMount(VirtualSnapshotEntity snapshot) {
        String ref = PostgresPhysicalSafety.snapshotRef(snapshot.getImageRef(), zfs.config().getPool());
        return mount(ref.substring(0, ref.indexOf('@'))) + "/.zfs/snapshot/" + ref.substring(ref.indexOf('@') + 1);
    }
    private PostgresPhysicalSafety.Evidence readEvidence(VirtualSnapshotEntity s, String mp) {
        return PostgresPhysicalSafety.decode(zfs.exec(30, "cat " + shq(mp + MARKER)), s.getManifestHash());
    }
    private PostgresPhysicalSafety.Evidence validateImage(VirtualSnapshotEntity s, String mp) {
        var expected = readEvidence(s, mp);
        PostgresPhysicalSafety.major(zfs.exec(30, "cat " + shq(mp + "/data/PG_VERSION")));
        // External data/WAL/tablespace symlinks would escape the recovered cluster.
        zfs.exec(30, "test -z \"$(find " + shq(mp + "/data") + " -type l -print -quit)\"");
        if (expected.kind().equals("BASEBACKUP")) verifyBackup(mp);
        else PostgresPhysicalSafety.cleanShutdown(control(mp));
        var actual = evidence(mp, expected.kind());
        if (!expected.equals(actual)) throw PostgresPhysicalSafety.rejected("PostgreSQL control-file identity/checksum differs from the saved snapshot.");
        return expected;
    }
    private PostgresPhysicalSafety.Evidence evidence(String mp, String kind) {
        String hash = zfs.exec(30, "sha256sum " + shq(mp + "/data/global/pg_control")).split("\\s+")[0];
        if (!hash.matches("[0-9a-f]{64}")) throw PostgresPhysicalSafety.rejected("Invalid control-file checksum.");
        return new PostgresPhysicalSafety.Evidence(PostgresPhysicalSafety.systemId(control(mp)), kind, hash);
    }
    private String control(String mp) { return zfs.exec(60, inspect(mp) + " pg_controldata /image/data"); }
    private void verifyBackup(String mp) { zfs.exec(21600, inspect(mp) + " pg_verifybackup --exit-on-error /image/data"); }
    private String inspect(String mp) { return "docker run --rm --network none -e LC_ALL=C -v " + shq(mp + ":/image:ro") + " postgres:17"; }
    private void isolate(String mp) {
        zfs.exec(30, "test -z \"$(find " + shq(mp + "/data") + " -type l -print -quit)\"");
        // Only newly-created branch files are replaced; original snapshot and source are untouched.
        write(mp + "/data/postgresql.auto.conf", "# Scenara isolated branch\n");
        write(mp + "/data/postgresql.conf", PostgresPhysicalSafety.isolatedConfig());
        write(mp + "/data/scenara_hba.conf", "local all all trust\nhost all all 0.0.0.0/0 scram-sha-256\n");
        zfs.exec(30, "rm -f -- " + shq(mp + "/data/standby.signal") + " " + shq(mp + "/data/recovery.signal")
                + " && chmod 600 " + shq(mp + "/data/postgresql.auto.conf") + " " + shq(mp + "/data/postgresql.conf")
                + " && chmod 644 " + shq(mp + "/data/scenara_hba.conf"));
    }
    private void write(String path, String value) { zfs.exec(30, "printf '%s' " + shq(value) + " > " + shq(path)); }
    private void journal(String mp, Map<String, Object> transition, String stage) {
        transition.put("stage", stage); transition.put("updatedAt", Instant.now().toString());
        try {
            String path = mp + "/scenara-transition.json";
            write(path + ".tmp", new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(transition));
            zfs.exec(30, "chmod 600 " + shq(path + ".tmp") + " && sync -f " + shq(path + ".tmp")
                    + " && mv -- " + shq(path + ".tmp") + " " + shq(path) + " && sync -f " + shq(mp));
        } catch (java.io.IOException e) { throw PostgresPhysicalSafety.rejected("Cannot prepare the PostgreSQL cutover recovery journal."); }
    }
    private void start(String container, String mp, int port) {
        zfs.exec(120, "docker run -d --name " + shq(container) + " --label scenara.postgres.native=true"
                + " --memory=512m --cpus=1 -v " + shq(mp + "/data:/var/lib/postgresql/data")
                + " -p " + shq(PostgresPhysicalSafety.bind(zfs.config().getPostgresBindAddress()) + ":" + port + ":5432") + " postgres:17");
    }
    private void stopClean(String container, String mp) {
        zfs.exec(180, "docker stop -t 120 " + shq(container));
        String state = zfs.exec(30, "docker inspect -f '{{.State.Running}}:{{.State.ExitCode}}' " + shq(container));
        if (!"false:0".equals(state.trim())) throw PostgresPhysicalSafety.rejected("Database stop was not clean. Resources retained for operator review.");
        PostgresPhysicalSafety.cleanShutdown(control(mp));
    }
    private int port(String container) {
        String value = zfs.exec(30, "docker port " + shq(container) + " 5432/tcp").trim();
        var match = java.util.regex.Pattern.compile("^[0-9.]+:([0-9]+)$").matcher(value);
        if (!match.matches()) throw PostgresPhysicalSafety.rejected("PostgreSQL endpoint could not be verified.");
        return Integer.parseInt(match.group(1));
    }
    private String jdbc(String database, int port) {
        return "jdbc:postgresql://" + (zfs.remote() ? zfs.config().getHost() : zfs.config().getPostgresBindAddress())
                + ":" + port + "/" + database + "?connectTimeout=3&socketTimeout=5";
    }
    private void ready(String url, String user, String password, String expectedId) {
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(120);
        while (System.nanoTime() < until) {
            if (Thread.currentThread().isInterrupted()) throw PostgresPhysicalSafety.rejected("Recovery interrupted; reconcile retained resources before retrying.");
            var ds = new DataSourceEntity(); ds.setKind("POSTGRES"); ds.setJdbcUrl(url); ds.setUsername(user); ds.setPassword(password);
            boolean connected = false;
            try (Connection c = connections.open(ds, 5); var st = c.createStatement()) {
                connected = true;
                st.setQueryTimeout(5);
                try (var rs = st.executeQuery("SELECT system_identifier::text, pg_is_in_recovery(), current_setting('transaction_read_only'), current_setting('archive_mode'), current_setting('primary_conninfo'), current_setting('shared_preload_libraries') FROM pg_control_system()")) {
                    rs.next();
                    if (!expectedId.equals(rs.getString(1))) throw PostgresPhysicalSafety.rejected("Recovered PostgreSQL system identifier does not match the selected image.");
                    if (rs.getBoolean(2) || !"off".equals(rs.getString(3)) || !"off".equals(rs.getString(4))
                            || !rs.getString(5).isBlank() || !rs.getString(6).isBlank()) throw PostgresPhysicalSafety.rejected("Recovered PostgreSQL is not an isolated writable branch.");
                    return;
                }
            } catch (ApiException e) { if (connected) throw e; }
            catch (Exception notReady) { /* Startup may not yet accept SQL. */ }
            try { Thread.sleep(1000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw PostgresPhysicalSafety.rejected("Recovery interrupted; operator review required."); }
        }
        throw PostgresPhysicalSafety.rejected("PostgreSQL recovery could not be verified. Resources are retained; do not replay an uncertain run.");
    }
    private String mount(String dataset) { return PostgresPhysicalSafety.mount(zfs.exec(30, "zfs get -H -o value mountpoint " + shq(dataset)).trim()); }
    private String dataset(VirtualDatabaseEntity vdb) {
        String value = Objects.toString(vdb.getStoragePath(), "");
        if (!value.startsWith("zfs:" + zfs.config().getPool() + "/vdbs/pg-") || value.contains("..") || value.contains("@"))
            throw PostgresPhysicalSafety.rejected("Legacy PostgreSQL VDB must be recaptured before native lifecycle operations.");
        return value.substring(4);
    }
    private static String prefix(String value) { return value != null && value.startsWith("PG17:") ? "PG17:" : ""; }
    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
}

package io.forgetdm.virtualization;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.datasource.SqlDialect;
import io.forgetdm.security.AccessContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.time.Instant;
import java.util.*;

/**
 * Oracle-native onboarding. Free-form plans are never executable or provisionable.
 * The separate experimental execution service requires a server-configured isolated worker.
 */
@Service
public class OracleNativeService {
    public static final String MODE = "ORACLE_RMAN_ZFS";
    private final DataSourceService sources;
    private final OracleNativeInspector inspector;
    public OracleNativeService(DataSourceService sources, OracleNativeInspector inspector) {
        this.sources = sources; this.inspector = inspector;
    }

    public record Check(String code, String status, String detail) {}
    public record Readiness(Long sourceId, String sourceName, String mode, String status,
                            boolean sourceEligible, boolean executionEnabled, Instant inspectedAt,
                            OracleNativeInspector.Inventory inventory, List<Check> checks) {}
    public record PlanRequest(Long dataSourceId, String stagingHost, String stagingDatabaseName,
                              String stagingRoot, String backupDirectory, String oracleHome,
                              String zfsDataset, String untilScn, boolean wholeDatabaseAcknowledged) {}
    public record Artifact(String name, String content) {}
    public record Plan(String mode, String status, boolean executionEnabled, Instant createdAt,
                       Readiness readiness, Map<String, String> parameters, List<Artifact> artifacts,
                       List<String> steps, List<String> executionBlockers) {}

    public Readiness inspect(Long id) {
        requireManage();
        if (id == null || id <= 0) throw ApiException.bad("Choose an Oracle source.");
        DataSourceEntity source = sources.getSourceCapable(id); // object visibility before any JDBC connection
        if (SqlDialect.of(source) != SqlDialect.ORACLE) throw ApiException.bad("Native Oracle planning requires an Oracle source.");
        return readiness(id, source.getName(), inspector.inspect(source));
    }

    static Readiness readiness(Long id, String name, OracleNativeInspector.Result result) {
        List<Check> checks = new ArrayList<>();
        var i = result.inventory();
        if (i == null) {
            checks.add(new Check("METADATA", "BLOCKED", result.error()));
        } else {
            check(checks, "VERSION", i.majorVersion() == 19,
                    "First native plan targets Oracle 19c; detected major version " + i.majorVersion() + ". Other releases are not qualified.");
            if (i.majorVersion() == 19) {
                check(checks, "DATABASE_IDENTITY", positive(i.dbid()) && positive(i.resetlogsScn())
                                && positive(i.currentScn()) && validName(i.databaseName()),
                        "DBID, RESETLOGS incarnation and current SCN must be present. SCNs remain decimal strings without rounding.");
                check(checks, "ROOT_SCOPE", ("YES".equals(i.cdb()) && "1".equals(i.containerId()))
                                || ("NO".equals(i.cdb()) && "0".equals(i.containerId())),
                        "Use a CDB root connection (all PDBs included) or a non-CDB connection. A PDB/schema connection is not whole-database authorization.");
                check(checks, "ARCHIVELOG", "ARCHIVELOG".equals(i.logMode()), "ARCHIVELOG is required; TDM Nexus will not enable it automatically.");
                check(checks, "PRIMARY", "PRIMARY".equals(i.databaseRole()) && "READ WRITE".equals(i.openMode()),
                        "This plan supports an open primary database only; standby ingestion is separate work.");
                check(checks, "SINGLE_INSTANCE", "FALSE".equalsIgnoreCase(i.clusterDatabase()), "RAC recovery and multi-thread redo are outside the initial adapter.");
                check(checks, "PLATFORM", "Linux x86 64-bit".equals(i.platform()), "Initial native plan requires Linux x86-64 source and matching Oracle 19c target binaries.");
                check(checks, "TDE", i.encryptedTablespaces() == 0,
                        "TDE is not supported by this first plan. Keystore transfer and key custody must be designed separately.");
                check(checks, "FILESYSTEM", !i.physicalFiles().isEmpty() && i.physicalFiles().stream().allMatch(p -> p.startsWith("/")),
                        "Filesystem data/control/redo/temp files must be inventoried. ASM requires a separately qualified path.");
            }
        }
        boolean eligible = checks.stream().noneMatch(c -> "BLOCKED".equals(c.status()));
        checks.add(new Check("HOST_AND_STORAGE", "UNVERIFIED", "Dedicated Linux host, Oracle binaries, empty ZFS dataset, mounts, permissions and capacity are not probed by this source check."));
        checks.add(new Check("BACKUP_RECOVERY", "UNVERIFIED", "Backup inventory, DBID/incarnation match, complete archived redo and an actual recovery test are still required."));
        checks.add(new Check("EXECUTION", "BLOCKED", "This source check does not authorize execution. Use a separately configured isolated worker and its single-use execution preview; thin-clone recovery is not implemented."));
        return new Readiness(id, name, MODE, eligible ? "SOURCE_ELIGIBLE_PLAN_ONLY" : "SOURCE_BLOCKED",
                eligible, false, Instant.now(), i, List.copyOf(checks));
    }

    public Plan plan(PlanRequest request) {
        requireManage();
        if (request == null) throw ApiException.bad("Oracle plan settings are required.");
        if (!request.wholeDatabaseAcknowledged()) throw ApiException.bad("Confirm whole-database scope, including every PDB for a CDB. A schema selection is not sufficient.");
        String dbName = clean(request.stagingDatabaseName()).toUpperCase(Locale.ROOT);
        if (!validName(dbName)) throw ApiException.bad("Staging database name must be 1–8 ASCII letters/digits, starting with a letter.");
        String host = clean(request.stagingHost());
        if (!host.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,252}") || host.contains("..")
                || host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1"))
            throw ApiException.bad("Enter a dedicated staging host name, not localhost, a URL or a shell expression.");
        String root = path(request.stagingRoot(), "Staging root");
        String backups = path(request.backupDirectory(), "Backup directory");
        String oracleHome = path(request.oracleHome(), "Oracle home");
        if (overlaps(root, backups) || overlaps(root, oracleHome) || overlaps(backups, oracleHome))
            throw ApiException.bad("Staging root, read-only backup directory and Oracle home must be separate non-overlapping paths.");
        String dataset = clean(request.zfsDataset());
        if (!dataset.matches("[A-Za-z][A-Za-z0-9_-]*(/[A-Za-z0-9][A-Za-z0-9_-]*){2,}") || dataset.length() > 200)
            throw ApiException.bad("Use a dedicated child ZFS dataset such as tank/scenara/oracle-demo, not a pool root.");
        String scn = clean(request.untilScn());
        if (!positive(scn)) throw ApiException.bad("Enter the exclusive recovery stop SCN as a positive decimal integer (maximum 38 digits).");

        // Never accept client-provided probe evidence; check source identity again when compiling.
        Readiness readiness = inspect(request.dataSourceId());
        if (!readiness.sourceEligible()) throw ApiException.bad("Oracle source is not eligible for the native plan. Inspect source readiness and resolve its blockers first.");
        var i = readiness.inventory();
        if (dbName.equalsIgnoreCase(i.databaseName()) || dbName.equalsIgnoreCase(i.uniqueName()))
            throw ApiException.bad("Use a different staging database name from the source.");
        BigInteger stop = new BigInteger(scn);
        if (stop.compareTo(new BigInteger(i.resetlogsScn())) <= 0 || stop.compareTo(new BigInteger(i.currentScn())) > 0)
            throw ApiException.bad("Recovery stop SCN must be after the source RESETLOGS SCN and no later than the inspected current SCN. Backup/log coverage is still unverified.");
        if (i.physicalFiles().stream().anyMatch(p -> overlaps(root, p) || overlaps(backups, p)))
            throw ApiException.bad("Staging or backup path overlaps a source database file. Choose isolated paths.");

        String pfile = "# DBA REVIEW ONLY — not executed by TDM Nexus\n"
                + "db_name='" + dbName + "'\ndb_unique_name='" + dbName + "'\ndb_domain=''\n"
                + "db_create_file_dest='" + root + "/data'\n"
                + "db_create_online_log_dest_1='" + root + "/redo'\n"
                + "control_files='" + root + "/control/control01.ctl'\n"
                + "diagnostic_dest='" + root + "/diagnostics'\naudit_file_dest='" + root + "/audit'\n"
                + "cluster_database=false\njob_queue_processes=0\n"
                + ("YES".equals(i.cdb()) ? "enable_pluggable_database=true\n" : "")
                + "# DBA must size SGA/PGA, sessions and other required parameters for this auxiliary.\n";
        String rman = "# DBA REVIEW ONLY. On the isolated host, connect to AUXILIARY only using OS authentication.\n"
                + "# Do not connect TARGET or CATALOG. Do not add NOFILENAMECHECK.\n"
                + "# Validate available backups and archived redo against DBID " + i.dbid()
                + " and RESETLOGS SCN " + i.resetlogsScn() + " before execution.\n"
                + "DUPLICATE DATABASE '" + i.databaseName() + "' DBID " + i.dbid() + " TO '" + dbName + "'\n"
                + "  UNTIL SCN " + scn + "\n  BACKUP LOCATION '" + backups + "'\n"
                + "  PFILE='" + root + "/init" + dbName + ".ora'\n  NOOPEN;\n";
        var params = new LinkedHashMap<String, String>();
        params.put("stagingHost", host); params.put("stagingDatabaseName", dbName);
        params.put("stagingRoot", root); params.put("backupDirectory", backups);
        params.put("oracleHome", oracleHome); params.put("zfsDataset", dataset);
        params.put("sourceDbid", i.dbid()); params.put("sourceResetlogsScn", i.resetlogsScn());
        params.put("untilScnExclusive", scn); params.put("scope", "YES".equals(i.cdb()) ? "WHOLE_CDB_ALL_PDBS" : "WHOLE_DATABASE");
        return new Plan(MODE, "DBA_REVIEW_REQUIRED", false, Instant.now(), readiness,
                Collections.unmodifiableMap(params), List.of(new Artifact("init" + dbName + ".ora", pfile),
                new Artifact("duplicate-review.rman", rman)), List.of(
                "Verify a dedicated, empty Linux/ZFS staging environment and matching Oracle 19c patch level. Verify mount identity and no source files or services are exposed for writing.",
                "Make DBA-provided native backups, controlfile metadata and all required archived redo available read-only. Verify source DBID and RESETLOGS incarnation, file coverage and recovery range; current SCN alone proves none of these.",
                "Review the initialization file, create its directories on the dedicated dataset and verify the auxiliary SID. Start only the isolated auxiliary in NOMOUNT; no source startup/shutdown is part of this plan.",
                "Review and run backup-based RMAN DUPLICATE with an auxiliary-only connection. The stop SCN is exclusive. NOOPEN deliberately leaves recovery validation and opening to a separate reviewed step.",
                "Do not register a usable snapshot or VDB yet. Verify recovered database identity, all files/PDBs, recovery outcome, external dependencies, network isolation and application side effects before any OPEN RESETLOGS.",
                "Before ZFS snapshot/clone publication, qualify a database-consistent capture and clone-specific controlfile/datafile/redo/tempfile remapping, DBID/service isolation, startup and failure recovery. A filesystem clone alone is not a usable independent Oracle VDB."),
                List.of("This downloaded plan is not executable. Experimental native restore requires a separately configured isolated worker and its own single-use preview.",
                        "Host, filesystem identity, backup completeness, archived redo and recovery outcome are unverified.",
                        "The experimental worker's restore and closed snapshot path requires live qualification; incremental image-copy merge, redo retention and native VDB clone/refresh/rewind remain to implement.",
                        "RAC, ASM, TDE, standby sources, PDB-only copies and other Oracle versions are outside this initial plan."));
    }

    private static void requireManage() {
        var principal = AccessContext.current().orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Sign in to inspect native Oracle readiness."));
        if (!principal.hasPermission("virtualization.manage")) throw new ApiException(HttpStatus.FORBIDDEN, "Virtualization management permission is required.");
    }
    private static void check(List<Check> checks, String code, boolean ok, String message) {
        checks.add(new Check(code, ok ? "PASS" : "BLOCKED", message));
    }
    private static boolean validName(String name) { return name != null && name.matches("[A-Za-z][A-Za-z0-9]{0,7}"); }
    private static boolean positive(String value) { return value != null && value.matches("[1-9][0-9]{0,37}"); }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private static String path(String value, String label) {
        String p = clean(value);
        if (p.length() > 400 || !p.matches("(/[A-Za-z0-9_][A-Za-z0-9_.-]*){2,}")
                || Arrays.asList(p.split("/")).stream().anyMatch(s -> s.equals(".") || s.equals("..")))
            throw ApiException.bad(label + " must be a dedicated absolute Linux path, without traversal, spaces or shell expressions.");
        return p;
    }
    private static boolean overlaps(String a, String b) { return a.equals(b) || a.startsWith(b + "/") || b.startsWith(a + "/"); }
}

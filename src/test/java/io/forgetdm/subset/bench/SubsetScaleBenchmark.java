package io.forgetdm.subset.bench;

import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.subset.SubsetService;

import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Subset planning scale benchmark. Not a unit test: run it by hand.
 *
 * <p>Generates a schema of {@code --tables} tables shaped as a tree (each table has a parent-key FK to the table
 * above it; every tenth table also references a shared REF lookup table), fills it, and plans a subset from
 * {@code --drivers} root rows. It reports wall time, SQL statements executed, catalog (metadata) calls, peak heap
 * growth and a digest of the selected keys, so two engine versions can be compared for both cost and identical
 * results.</p>
 *
 * <pre>
 * # H2 in memory (default)
 * java -cp &lt;test-classpath&gt; io.forgetdm.subset.bench.SubsetScaleBenchmark --tables 200 --rows 2000 --drivers 200
 * # PostgreSQL / Oracle: point at an EMPTY schema you can create tables in
 * ... --url jdbc:postgresql://host:5432/bench --user u --password p --schema bench --tables 500
 * </pre>
 *
 * Options: --url --user --password --schema --tables (50) --rows (1000 per table) --drivers (100)
 * --branch (3, child tables per table) --fanout (1, child rows per parent row) --profiles (true: DataScope table-map directives, false: whole schema)
 * --setup (true: create and fill the schema; false: reuse an existing generated schema)
 * --keytable (-1: engine default; N: join key sets above N through a session temp table; 0: never)
 * --repeat (1; report the last of N plans on one engine instance, to see warm catalog-cache cost).
 */
public final class SubsetScaleBenchmark {

    private SubsetScaleBenchmark() {}

    /** Counts statements executed and catalog calls on every connection handed out. */
    public static final class Counters {
        public final AtomicLong statements = new AtomicLong();
        public final AtomicLong metadataCalls = new AtomicLong();
        public final java.util.List<String> sql = java.util.Collections.synchronizedList(new ArrayList<>());
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> opt = options(args);
        String url = opt.getOrDefault("url", "jdbc:h2:mem:subset_bench;DB_CLOSE_DELAY=-1");
        String user = opt.getOrDefault("user", "");
        String password = opt.getOrDefault("password", "");
        String schema = opt.getOrDefault("schema", "PUBLIC");
        int tables = Integer.parseInt(opt.getOrDefault("tables", "50"));
        int rows = Integer.parseInt(opt.getOrDefault("rows", "1000"));
        int drivers = Integer.parseInt(opt.getOrDefault("drivers", "100"));
        int branch = Integer.parseInt(opt.getOrDefault("branch", "3"));
        boolean profiles = Boolean.parseBoolean(opt.getOrDefault("profiles", "true"));
        boolean setup = Boolean.parseBoolean(opt.getOrDefault("setup", "true"));
        int fanout = Integer.parseInt(opt.getOrDefault("fanout", "1"));

        if (setup) createSchema(url, user, password, schema, tables, rows, branch, fanout);
        int keyTable = Integer.parseInt(opt.getOrDefault("keytable", "-1"));
        int repeat = Math.max(1, Integer.parseInt(opt.getOrDefault("repeat", "1")));
        Result result = run(url, user, password, schema, tables, drivers, profiles, keyTable, repeat);
        System.out.println(result.report(tables, rows, drivers, branch, profiles));
    }

    record Result(long millis, long statements, long metadataCalls, long heapGrowthBytes, long plannedRows,
                  int plannedTables, String digest, List<String> warnings) {
        String report(int tables, int rows, int drivers, int branch, boolean profiles) {
            return String.format(
                    "tables=%d rowsPerTable=%d drivers=%d branch=%d profiles=%s | planned: tables=%d rows=%d | "
                            + "time=%dms statements=%d metadataCalls=%d peakHeap=%dMB | digest=%s%s",
                    tables, rows, drivers, branch, profiles, plannedTables, plannedRows, millis, statements,
                    metadataCalls, heapGrowthBytes / (1024 * 1024), digest.substring(0, 16),
                    warnings.isEmpty() ? "" : " | warnings=" + warnings);
        }
    }

    /** Engines without the setter (older versions) simply keep IN-lists. */
    private static void setThreshold(SubsetService service, int threshold) {
        try {
            SubsetService.class.getMethod("setKeyTableThreshold", int.class).invoke(service, threshold);
        } catch (ReflectiveOperationException ignored) {
            // Older engine: no temp-table path.
        }
    }

    static Result run(String url, String user, String password, String schema, int tables, int drivers,
                      boolean profiles, int keyTableThreshold, int repeat) throws Exception {
        Counters counters = new Counters();
        SubsetService service = service(url, user, password, counters);
        Result last = null;
        for (int attempt = 0; attempt < repeat; attempt++) {
            counters.statements.set(0);
            counters.metadataCalls.set(0);
            last = runOnce(service, counters, schema, tables, drivers, profiles, keyTableThreshold);
        }
        return last;
    }

    private static Result runOnce(SubsetService service, Counters counters, String schema, int tables, int drivers,
                                  boolean profiles, int keyTableThreshold) throws Exception {
        List<SubsetService.TableDirective> directives = new ArrayList<>();
        if (profiles) {
            directives.add(new SubsetService.TableDirective("REF", true, null, "INHERIT", "YES", "NO", null));   // lookup: never pull its children
            for (int i = 0; i < tables; i++) {
                directives.add(new SubsetService.TableDirective(table(i), true, null, "INHERIT", "YES", "YES", null));
            }
        }
        if (keyTableThreshold >= 0) setThreshold(service, keyTableThreshold);
        System.gc();
        long heapBefore = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) pool.resetPeakUsage();
        long start = System.nanoTime();
        SubsetService.SubsetPlan plan = service.planWithDirectives(1L, schema, table(0), null, drivers,
                true, true, directives, List.of(), Map.of());
        long millis = (System.nanoTime() - start) / 1_000_000;
        long heapAfter = 0;
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == java.lang.management.MemoryType.HEAP) heapAfter += pool.getPeakUsage().getUsed();
        }
        return new Result(millis, counters.statements.get(), counters.metadataCalls.get(),
                Math.max(0, heapAfter - heapBefore), plan.totalRows, plan.slices.size(), digest(plan),
                List.copyOf(plan.warnings));
    }

    /** Order-independent digest of every selected key, to prove two versions select the same rows. */
    static String digest(SubsetService.SubsetPlan plan) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        Map<String, List<String>> sorted = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        plan.slices.forEach((t, s) -> {
            List<String> keys = new ArrayList<>(s.pkValues());
            keys.sort(null);
            sorted.put(t, keys);
        });
        sorted.forEach((t, keys) -> {
            md.update(t.toUpperCase().getBytes(StandardCharsets.UTF_8));
            for (String k : keys) md.update((k + ",").getBytes(StandardCharsets.UTF_8));
        });
        return HexFormat.of().formatHex(md.digest());
    }

    static String table(int i) {
        return "T" + i;
    }

    /** Parent of table i in a tree with the given fan-out; table 0 is the root. */
    static int parent(int i, int branch) {
        return (i - 1) / Math.max(1, branch);
    }

    static void createSchema(String url, String user, String password, String schema, int tables, int rows,
                             int branch, int fanout) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                String prefix = schema == null || schema.isBlank() ? "" : schema + ".";
                for (int i = tables - 1; i >= 0; i--) dropQuietly(c, prefix + table(i));
                dropQuietly(c, prefix + "REF");
                st.execute("CREATE TABLE " + prefix + "REF (ID INT PRIMARY KEY, CODE VARCHAR(20))");
                st.execute("CREATE TABLE " + prefix + table(0) + " (ID INT PRIMARY KEY, NAME VARCHAR(40))");
                for (int i = 1; i < tables; i++) {
                    boolean ref = i % 10 == 0;
                    st.execute("CREATE TABLE " + prefix + table(i) + " (ID INT PRIMARY KEY, P_ID INT NOT NULL REFERENCES "
                            + prefix + table(parent(i, branch)) + "(ID)"
                            + (ref ? ", REF_ID INT REFERENCES " + prefix + "REF(ID)" : "") + ")");
                }
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + prefix(schema) + "REF VALUES (?, ?)")) {
                for (int r = 1; r <= 100; r++) { ps.setInt(1, r); ps.setString(2, "C" + r); ps.addBatch(); }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + prefix(schema) + table(0) + " VALUES (?, ?)")) {
                for (int r = 1; r <= rows; r++) {
                    ps.setInt(1, r); ps.setString(2, "N" + r); ps.addBatch();
                    if (r % 5000 == 0) ps.executeBatch();
                }
                ps.executeBatch();
            }
            for (int i = 1; i < tables; i++) {
                boolean ref = i % 10 == 0;
                String sql = "INSERT INTO " + prefix(schema) + table(i) + (ref ? " VALUES (?, ?, ?)" : " VALUES (?, ?)");
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    for (int r = 1; r <= rows; r++) {
                        ps.setInt(1, r);
                        ps.setInt(2, ((r - 1) / Math.max(1, fanout)) + 1);   // each parent row has `fanout` children
                        if (ref) ps.setInt(3, (r % 100) + 1);
                        ps.addBatch();
                        if (r % 5000 == 0) ps.executeBatch();
                    }
                    ps.executeBatch();
                }
            }
            c.commit();
        }
    }

    private static String prefix(String schema) {
        return schema == null || schema.isBlank() ? "" : schema + ".";
    }

    private static void dropQuietly(Connection c, String table) {
        try (Statement st = c.createStatement()) {
            st.execute("DROP TABLE " + table);
            c.commit();
        } catch (SQLException ignored) {
            try { c.rollback(); } catch (SQLException ignore) { /* nothing to undo */ }
        }
    }

    static SubsetService service(String url, String user, String password, Counters counters) {
        DataSourceEntity source = new DataSourceEntity();
        source.setId(1L);
        source.setKind(url.startsWith("jdbc:postgresql") ? "POSTGRES" : url.startsWith("jdbc:oracle") ? "ORACLE" : "H2");
        source.setJdbcUrl(url);
        DataSourceService dataSources = new DataSourceService(null, null, null, null, null) {
            @Override
            public DataSourceEntity get(Long id) {
                return source;
            }
        };
        ConnectionFactory connections = new ConnectionFactory() {
            @Override
            public Connection open(DataSourceEntity ds) {
                try {
                    return counting(DriverManager.getConnection(url, user, password), counters);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        return new SubsetService(connections, dataSources);
    }

    private static final Set<String> EXECUTE = Set.of("execute", "executeQuery", "executeUpdate", "executeBatch",
            "executeLargeUpdate");

    public static Connection counting(Connection real, Counters counters) {
        InvocationHandler handler = (proxy, method, args) -> {
            Object result = invoke(real, method, args);
            if (result instanceof PreparedStatement ps) return wrap(ps, PreparedStatement.class, counters);
            if (result instanceof Statement st) return wrap(st, Statement.class, counters);
            if (result instanceof DatabaseMetaData md) return metadata(md, counters);
            return result;
        };
        return (Connection) Proxy.newProxyInstance(SubsetScaleBenchmark.class.getClassLoader(),
                new Class<?>[]{Connection.class}, handler);
    }

    private static Object wrap(Statement target, Class<? extends Statement> type, Counters counters) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (EXECUTE.contains(method.getName())) {
                counters.statements.incrementAndGet();
                if (args != null && args.length > 0 && args[0] instanceof String text) counters.sql.add(text);
            }
            return invoke(target, method, args);
        };
        return Proxy.newProxyInstance(SubsetScaleBenchmark.class.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static DatabaseMetaData metadata(DatabaseMetaData target, Counters counters) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().startsWith("get") && method.getReturnType() == java.sql.ResultSet.class) {
                counters.metadataCalls.incrementAndGet();
            }
            return invoke(target, method, args);
        };
        return (DatabaseMetaData) Proxy.newProxyInstance(SubsetScaleBenchmark.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class}, handler);
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (args[i].startsWith("--")) out.put(args[i].substring(2), args[i + 1]);
        }
        return out;
    }
}

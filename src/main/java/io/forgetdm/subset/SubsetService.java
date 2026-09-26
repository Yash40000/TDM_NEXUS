package io.forgetdm.subset;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import org.springframework.stereotype.Service;

import java.sql.*;
import java.util.*;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Entity-based subsetting (entity-driven): pick a driver table + WHERE filter,
 * then walk the foreign-key graph in BOTH directions —
 *   parents (referenced rows you must have, or inserts break)
 *   children (dependent rows that make the entity complete)
 * — producing a referentially intact slice, loaded parents-first.
 */
@Service
public class SubsetService {

    public static final int MAX_DRIVER_ROWS = 100_000;
    private static final int KEY_CHUNK_SIZE = 5_000;
    /** Heap safety: max total PK values held across all tables during FK closure (override via env). */
    private static final long MAX_TOTAL_SUBSET_KEYS = envLong("FORGETDM_SUBSET_MAX_KEYS", 5_000_000L);
    /** How long catalog facts (keys, key types, foreign keys) are shared between planning calls; 0 disables. */
    private static final long CATALOG_TTL_MILLIS = catalogTtlMillis();
    private final ConnectionFactory connections;
    private final DataSourceService dataSources;
    private final Map<String, CatalogCache> catalogs = new ConcurrentHashMap<>();
    private volatile int keyTableThreshold = KeyTempTable.threshold();

    public SubsetService(ConnectionFactory connections, DataSourceService dataSources) {
        this.connections = connections; this.dataSources = dataSources;
    }

    // ---- model ----
    public record FkEdge(String childTable, String childColumn, String parentTable, String parentColumn,
                         String source, Long relRefId) {
        public FkEdge(String childTable, String childColumn, String parentTable, String parentColumn) {
            this(childTable, childColumn, parentTable, parentColumn, "DB", null);
        }
    }
    public record TableCriterion(String table, String filter, Integer rowLimit) {}

    /**
     * A user-defined FK edge contributed by the DataScope's custom-relationship table.
     * Multiple UserRelEdges may share the same parent/child tables (for composite keys).
     */
    public record UserRelEdge(String parentTable, String parentColumn,
                              String childTable,  String childColumn,
                              String relName, Long relRefId) {
        public UserRelEdge(String parentTable, String parentColumn,
                           String childTable, String childColumn, String relName) {
            this(parentTable, parentColumn, childTable, childColumn, relName, null);
        }
    }

    /**
     * Per-table directive from an Access Definition.
     * Carries all the per-level controls that TableProfile stores in the database.
     *
     * @param table               table name (case-insensitive match)
     * @param included            false = exclude from extract and FK traversal
     * @param filterExpr          SQL WHERE expression (guards are applied); null = no extra filter
     * @param referentialStrategy INHERIT | FOLLOW_PARENT | INDEPENDENT
     * @param q1Mode              null = use global; YES/NO = per-table Q1 (include parents);
     *                            DEFER = Q1 only after the primary closure converges (Optim defer)
     * @param q2Mode              null = use global; YES/NO = per-table Q2 (include children);
     *                            DEFER = Q2 only after the primary closure converges (Optim defer)
     * @param rowLimit            optional per-table sampling cap; null/0 = no table-specific cap
     */
    public record TableDirective(String table, boolean included, String filterExpr,
                                 String referentialStrategy, String q1Mode, String q2Mode,
                                 Integer rowLimit) {}

    public record TableSlice(String table, String pkColumn, LinkedHashSet<String> pkValues,
                             String filter, Integer rowLimit, boolean keyless) {
        public static TableSlice keyed(String table, String pkColumn, LinkedHashSet<String> pkValues) {
            return new TableSlice(table, pkColumn, pkValues, null, null, false);
        }

        public static TableSlice keyless(String table, String filter, int rowLimit) {
            return new TableSlice(table, null, new LinkedHashSet<>(), filter, rowLimit, true);
        }
    }
    /**
     * Explicit starting values for a seeded plan: select the rows of {@code table} whose {@code column}
     * matches one of {@code values}, then run the normal referential closure from there. Used by coordinated
     * cross-application extraction, where the root application's selected keys decide which rows the linked
     * applications must deliver. No driver filter or driver row limit applies to seeded rows.
     *
     * @param origin short, non-sensitive description of where the values came from (for plan warnings)
     */
    public record SeedKeys(String table, String column, Set<String> values, String origin) {}

    public static class SubsetPlan {
        public String driverTable;
        public String schemaName;
        public String filter;
        public Integer driverRowLimit;
        /** True when the plan started from explicit {@link SeedKeys} instead of a driver filter/limit. */
        public boolean seeded;
        public boolean includeRelated = true;
        public boolean includeParents = true; // Q1: include parent rows for selected children
        public boolean includeChildren = true; // Q2: include child rows for selected parents
        public String mode = "REFERENTIAL_CLOSURE";
        public List<TableCriterion> criteria = new ArrayList<>();
        public List<String> warnings = new ArrayList<>();
        public List<String> loadOrder = new ArrayList<>();              // parents first
        public Map<String, TableSlice> slices = new LinkedHashMap<>();  // table -> selected PKs
        public Map<String, Integer> rowCounts = new LinkedHashMap<>();
        public long totalRows;
    }

    /**
     * Build a subset plan driven by an Access Definition's TableDirectives.
     * Backward-compat bridge — delegates to the full overload with empty user edges + rules.
     */
    public SubsetPlan planWithDirectives(Long dataSourceId, String schemaName,
                                         String driverTable, String driverFilter,
                                         int maxDriverRows, boolean globalQ1, boolean globalQ2,
                                         List<TableDirective> directives) {
        return planWithDirectives(dataSourceId, schemaName, driverTable, driverFilter,
                maxDriverRows, globalQ1, globalQ2, directives, List.of(), Map.of());
    }

    /**
     * Full overload: adds user-defined FK edges and per-relationship traversal direction rules.
     *
     * Key behaviours beyond the base plan():
     *   userEdges           — appended to the DB-catalog FK edge list before closure begins.
     *   traversalDirections — key: "parentLower->childLower"; value: BOTH|Q1_ONLY|Q2_ONLY|NONE.
     *                         Takes precedence over per-table q1Override/q2Override when present.
     *   EXCLUDED tables     — never added to slices; FK edges to/from them are skipped.
     *   INDEPENDENT         — table rows seeded from its own filter_expr before FK closure.
     *   q1/q2 per-table     — fallback when no traversal-direction rule exists for an edge.
     */
    public SubsetPlan planWithDirectives(Long dataSourceId, String schemaName,
                                         String driverTable, String driverFilter,
                                         int maxDriverRows, boolean globalQ1, boolean globalQ2,
                                         List<TableDirective> directives,
                                         List<UserRelEdge> userEdges,
                                         Map<String, String> traversalDirections) {
        return planCore(dataSourceId, schemaName, driverTable, driverFilter, maxDriverRows,
                globalQ1, globalQ2, directives, userEdges, traversalDirections, null);
    }

    /**
     * Seeded variant of {@link #planWithDirectives}: instead of selecting driver rows with a filter and a row
     * limit, start from the rows that match explicit key values (one or more {@link SeedKeys}) and run the same
     * directive-aware closure. INDEPENDENT tables still seed from their own filters. Per-table row caps that
     * would drop seeded or propagated rows are reported as plan warnings, because they break the linked entity.
     */
    public SubsetPlan planWithSeeds(Long dataSourceId, String schemaName,
                                    List<SeedKeys> seeds, boolean globalQ1, boolean globalQ2,
                                    List<TableDirective> directives,
                                    List<UserRelEdge> userEdges,
                                    Map<String, String> traversalDirections) {
        if (seeds == null || seeds.isEmpty()) {
            throw ApiException.bad("A seeded subset plan needs at least one seed table, column and value set");
        }
        return planCore(dataSourceId, schemaName, null, null, 0,
                globalQ1, globalQ2, directives, userEdges, traversalDirections, seeds);
    }

    /**
     * Extend an already-closed plan with new linked key values. Only the new values are selected and expanded; every
     * key already in {@code base} is treated as expanded. The result equals planning from scratch with the old and new
     * seeds together, apart from per-table caps and filters, which are re-applied to the whole result.
     */
    public SubsetPlan extendWithSeeds(Long dataSourceId, String schemaName, SubsetPlan base,
                                      List<SeedKeys> newSeeds, boolean globalQ1, boolean globalQ2,
                                      List<TableDirective> directives,
                                      List<UserRelEdge> userEdges,
                                      Map<String, String> traversalDirections) {
        if (base == null) {
            return planWithSeeds(dataSourceId, schemaName, newSeeds, globalQ1, globalQ2, directives, userEdges,
                    traversalDirections);
        }
        if (newSeeds == null || newSeeds.isEmpty()) return copyOf(base);
        return planCore(dataSourceId, schemaName, null, null, 0, globalQ1, globalQ2, directives, userEdges,
                traversalDirections, newSeeds, base);
    }

    /**
     * Distinct values of {@code column} across the rows of {@code table} that {@code plan} selected. Used to hand
     * one application's selected keys to a linked application. Returns an empty set when the table is absent from
     * the plan or was planned without key tracking (keyless). Null values are never returned.
     */
    public LinkedHashSet<String> columnValues(Long dataSourceId, String schemaName, SubsetPlan plan,
                                              String table, String column) {
        if (plan == null || table == null || column == null) return new LinkedHashSet<>();
        TableSlice slice = plan.slices.get(table);
        if (slice == null) {
            String actual = plan.slices.keySet().stream().filter(k -> k.equalsIgnoreCase(table)).findFirst().orElse(null);
            slice = actual == null ? null : plan.slices.get(actual);
        }
        if (slice == null || slice.keyless() || slice.pkValues().isEmpty()) return new LinkedHashSet<>();
        if (column.equalsIgnoreCase(slice.pkColumn())) return new LinkedHashSet<>(slice.pkValues());
        DataSourceEntity ds = dataSources.get(dataSourceId);
        try (Connection c = connections.open(ds)) {
            String schema = DataSourceService.normalizeSchema(c, schemaName);
            return selectColumnIn(c, catalog(c, ds, schema), schema, slice.table(), column, slice.pkColumn(), slice.pkValues());
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Reading linked key values failed: " + e.getMessage()); }
    }

    private SubsetPlan planCore(Long dataSourceId, String schemaName,
                                String driverTable, String driverFilter,
                                int maxDriverRows, boolean globalQ1, boolean globalQ2,
                                List<TableDirective> directives,
                                List<UserRelEdge> userEdges,
                                Map<String, String> traversalDirections,
                                List<SeedKeys> seeds) {
        return planCore(dataSourceId, schemaName, driverTable, driverFilter, maxDriverRows, globalQ1, globalQ2,
                directives, userEdges, traversalDirections, seeds, null);
    }

    /**
     * @param base when not null, extend this already-closed plan instead of starting a new one: only the
     *             {@code seeds} are new, no driver or INDEPENDENT seeding runs, and the closure starts from the
     *             newly added keys only (every key already in {@code base} has been expanded).
     */
    private SubsetPlan planCore(Long dataSourceId, String schemaName,
                                String driverTable, String driverFilter,
                                int maxDriverRows, boolean globalQ1, boolean globalQ2,
                                List<TableDirective> directives,
                                List<UserRelEdge> userEdges,
                                Map<String, String> traversalDirections,
                                List<SeedKeys> seeds,
                                SubsetPlan base) {
        boolean seededPlan = seeds != null && !seeds.isEmpty();
        boolean extending = base != null;
        DataSourceEntity ds = dataSources.get(dataSourceId);
        try (Connection c = connections.open(ds)) {
            String schema = DataSourceService.normalizeSchema(c, schemaName);
            Catalog cat = catalog(c, ds, schema);
            if (traversalDirections == null) traversalDirections = Map.of();
            // Normalised directive map: lower-cased table name → directive
            Map<String, TableDirective> dmap = new HashMap<>();
            if (directives != null) {
                for (TableDirective d : directives) {
                    if (d != null && d.table() != null)
                        dmap.put(d.table().toLowerCase(Locale.ROOT), d);
                }
            }

            final boolean hasProfileFilter = !dmap.isEmpty();
            Set<String> includedLower = new LinkedHashSet<>();
            List<String> scopedTables = new ArrayList<>();
            for (TableDirective d : dmap.values()) {
                if (d.included() && d.table() != null && !d.table().isBlank()) {
                    String lower = d.table().toLowerCase(Locale.ROOT);
                    if (includedLower.add(lower)) scopedTables.add(d.table());
                }
            }
            if (driverTable != null && !driverTable.isBlank() &&
                    includedLower.add(driverTable.toLowerCase(Locale.ROOT))) {
                scopedTables.add(driverTable);
            }
            if (seededPlan) {
                for (SeedKeys seed : seeds) {
                    if (seed == null || seed.table() == null || seed.table().isBlank()
                            || seed.column() == null || seed.column().isBlank()) {
                        throw ApiException.bad("Every seed needs a table and a column");
                    }
                    String lower = seed.table().toLowerCase(Locale.ROOT);
                    TableDirective seedDir = dmap.get(lower);
                    if (hasProfileFilter && (seedDir == null || !seedDir.included())) {
                        throw ApiException.conflict("Linked application keys target table '" + seed.table()
                                + "', which is not included in this DataScope. Include the table or remove the "
                                + "cross-application relationship.");
                    }
                    if (includedLower.add(lower)) scopedTables.add(seed.table());
                }
            }
            if (extending) {
                for (String table : base.slices.keySet()) {
                    if (includedLower.add(table.toLowerCase(Locale.ROOT))) scopedTables.add(table);
                }
            }

            List<FkEdge> edges = hasProfileFilter ? cat.scopedGraph(scopedTables) : cat.schemaGraph();
            // Merge user-defined relationships as additional FK edges. In DataScope mode, keep
            // them inside the included profile so unrelated custom edges cannot expand the plan.
            for (UserRelEdge ue : userEdges == null ? List.<UserRelEdge>of() : userEdges) {
                if (ue.parentTable() == null || ue.childTable() == null ||
                        ue.parentTable().isBlank() || ue.childTable().isBlank()) {
                    continue;
                }
                String parentLower = ue.parentTable().toLowerCase(Locale.ROOT);
                String childLower = ue.childTable().toLowerCase(Locale.ROOT);
                if (hasProfileFilter && (!includedLower.contains(parentLower) || !includedLower.contains(childLower))) {
                    continue;
                }
                edges.add(new FkEdge(ue.childTable(), ue.childColumn(),
                                     ue.parentTable(), ue.parentColumn(), "USER", ue.relRefId()));
            }
            edges = selectRelationshipEdges(edges, traversalDirections);

            SubsetPlan plan;
            if (extending) {
                plan = copyOf(base);
                plan.schemaName = schema;
                plan.seeded = true;
                plan.rowCounts = new LinkedHashMap<>();
            } else {
                plan = new SubsetPlan();
                plan.driverTable = driverTable;
                plan.schemaName = schema;
                plan.filter = driverFilter;
                plan.driverRowLimit = normalizeRowLimit(maxDriverRows);
                plan.includeRelated = globalQ1 || globalQ2;
                plan.includeParents = globalQ1;
                plan.includeChildren = globalQ2;
                plan.mode = traversalMode(plan.includeRelated, plan.includeParents, plan.includeChildren);
                guardFilter(driverFilter);
            }
            Closure closure = new Closure(c, schema, cat, plan, edges);
            // An extension starts with every existing key already expanded along every relationship.
            if (extending) closure.markAllProcessed();

            // 1a) Seeded plan: start from the explicit linked-application key values. Unlike a driver, the
            //     seeded rows carry no filter or row limit of their own — the root application already decided
            //     which business entities are in scope.
            if (seededPlan) {
                plan.seeded = true;
                if (!extending) plan.driverRowLimit = null;
                for (SeedKeys seed : seeds) {
                    // Use the same table spelling as the FK graph: the DataScope profile name when profiles scope
                    // the plan, otherwise the catalog's stored identifier case.
                    TableDirective seedDir = dmap.get(seed.table().toLowerCase(Locale.ROOT));
                    String seedTable = seedDir != null ? seedDir.table()
                            : hasProfileFilter ? seed.table() : metadataIdentifier(c, seed.table());
                    if (extending) seedTable = existingSliceName(plan, seedTable);
                    if (plan.driverTable == null) plan.driverTable = seedTable;
                    Optional<String> seedPk = cat.pk(seedTable);
                    if (seedPk.isEmpty()) {
                        throw ApiException.conflict("Table '" + seedTable + "' receives linked application keys "
                                + "but has no primary key, so the selected rows cannot be tracked. Add a primary key "
                                + "or a custom key for this table.");
                    }
                    Set<String> values = seed.values() == null ? Set.of() : seed.values();
                    LinkedHashSet<String> keys = selectKeysIn(c, cat, schema, seedTable, seedPk.get(), seed.column(), values);
                    closure.add(seedTable, seedPk.get(), keys);
                }
            }

            // 1) Seed driver table — OPTIONAL. A multi-start blueprint can have no driver and instead seed
            //    from one or more INDEPENDENT tables (step 2). Only seed the driver when one is configured.
            if (!extending && !seededPlan && driverTable != null && !driverTable.isBlank()) {
                TableDirective driverDir = dmap.get(driverTable.toLowerCase(Locale.ROOT));
                int driverLimit = Math.min(plan.driverRowLimit == null ? MAX_DRIVER_ROWS : plan.driverRowLimit,
                        directiveLimit(driverDir));
                Optional<String> driverPkOpt = cat.pk(driverTable);
                if (driverPkOpt.isEmpty()) {
                    plan.slices.put(driverTable, TableSlice.keyless(driverTable, driverFilter, driverLimit));
                    plan.loadOrder = new ArrayList<>(plan.slices.keySet());
                    plan.rowCounts.put(driverTable, countRows(c, schema, driverTable, driverFilter, driverLimit));
                    plan.totalRows = plan.rowCounts.values().stream().mapToLong(Integer::longValue).sum();
                    return plan;
                }
                String driverPk = driverPkOpt.get();
                LinkedHashSet<String> driverKeys = selectKeys(c, schema, driverTable, driverPk, driverFilter, driverLimit);
                plan.slices.put(driverTable, TableSlice.keyed(driverTable, driverPk, driverKeys));
            }

            // 2) Seed all INDEPENDENT tables up front (before FK closure)
            for (TableDirective d : extending ? List.<TableDirective>of() : dmap.values()) {
                if (!d.included()) continue;
                if (d.table().equalsIgnoreCase(driverTable)) continue;
                if (!"INDEPENDENT".equals(d.referentialStrategy())) continue;
                guardFilter(d.filterExpr());
                Optional<String> pk = cat.pk(d.table());
                int tableLimit = directiveLimit(d);
                if (pk.isEmpty()) {
                    plan.slices.put(d.table(), TableSlice.keyless(d.table(), d.filterExpr(), tableLimit));
                } else {
                    LinkedHashSet<String> keys = selectKeys(c, schema, d.table(), pk.get(), d.filterExpr(), tableLimit);
                    if (!plan.slices.containsKey(d.table())) {
                        plan.slices.put(d.table(), TableSlice.keyed(d.table(), pk.get(), keys));
                    } else {
                        plan.slices.get(d.table()).pkValues().addAll(keys);
                        capKeys(plan.slices.get(d.table()), tableLimit);
                    }
                }
            }
            if (!extending) closure.resetOrder();   // seeding may have capped sets; rebuild insertion order

            // 3) FK closure with per-table Q1/Q2 and strategy.
            //    Optim-style DEFER runs as a second phase: deferred directions sit out the primary
            //    closure entirely, then activate once every primary extraction path has converged.
            //    Their consequences (new rows pulling further parents/children) still cascade,
            //    because the phase itself loops to convergence under the same guard.
            //    Each relationship only expands keys it has not expanded before (frontier closure):
            //    the result is the same fixpoint as re-running every relationship over every key.
            int guardLimit = Math.max(12, edges.size() * 2 + plan.slices.size() + 4);
            boolean[] phases = hasDeferredDirectives(dmap.values()) ? new boolean[]{false, true} : new boolean[]{false};
            boolean exhausted = false;
            final Map<String, String> directions = traversalDirections;
            for (boolean deferPhase : phases) {
                EdgeRule q2 = e -> {
                    TableDirective parentDir = dmap.get(e.parentTable().toLowerCase(Locale.ROOT));
                    String dirQ2 = traversalDirection(directions, e);
                    return dirQ2 != null ? ("BOTH".equals(dirQ2) || "Q2_ONLY".equals(dirQ2))
                            : resolveQ2(parentDir, globalQ2, deferPhase);
                };
                EdgeRule childEligible = e -> {
                    TableDirective childDir = dmap.get(e.childTable().toLowerCase(Locale.ROOT));
                    if (childDir != null && !childDir.included()) return false;          // excluded
                    if (hasProfileFilter && childDir == null) return false;              // outside the profile
                    return childDir == null || !"INDEPENDENT".equals(childDir.referentialStrategy()); // seeded already
                };
                EdgeRule q1 = e -> {
                    TableDirective childDir = dmap.get(e.childTable().toLowerCase(Locale.ROOT));
                    String dirQ1 = traversalDirection(directions, e);
                    return dirQ1 != null ? ("BOTH".equals(dirQ1) || "Q1_ONLY".equals(dirQ1))
                            : resolveQ1(childDir, globalQ1, deferPhase);
                };
                EdgeRule parentEligible = e -> {
                    TableDirective parentDir = dmap.get(e.parentTable().toLowerCase(Locale.ROOT));
                    if (parentDir != null && !parentDir.included()) return false;
                    return !hasProfileFilter || parentDir != null;
                };
                exhausted |= closure.run(q2, childEligible, q1, parentEligible, guardLimit,
                        table -> "Skipping child '" + table + "': no primary key.",
                        table -> "Skipping parent '" + table + "': no primary key.");
            }
            if (exhausted) warnOnce(plan, "Traversal stopped after " + guardLimit + " passes. Review FK cycles or directive settings.");

            // Build a canonical lower-case → actual-key map for case-insensitive lookup into plan.slices
            Map<String, String> sliceKeyMap = new HashMap<>();
            for (String k : plan.slices.keySet()) sliceKeyMap.put(k.toLowerCase(Locale.ROOT), k);

            // 4) Apply per-table filter_expr to FOLLOW_PARENT or INHERIT tables that have one.
            //    Re-queries the PK set filtered by filterExpr, retaining only rows that satisfy both
            //    the FK-closure selection AND the per-table filter.
            for (TableDirective d : dmap.values()) {
                if (!d.included()) continue;
                if ("INDEPENDENT".equals(d.referentialStrategy())) continue; // already used during seeding
                if (d.filterExpr() == null || d.filterExpr().isBlank()) continue;
                String actualKey = sliceKeyMap.get(d.table().toLowerCase(Locale.ROOT));
                TableSlice slice = actualKey != null ? plan.slices.get(actualKey) : null;
                if (slice != null) {
                    guardFilter(d.filterExpr());
                    if (!slice.keyless() && !slice.pkValues().isEmpty()) {
                        LinkedHashSet<String> filtered = filterKeys(c, schema, slice.table(), slice.pkColumn(), slice.pkValues(), d.filterExpr());
                        slice.pkValues().retainAll(filtered);
                    }
                }
            }

            // 5) Remove EXCLUDED tables from final slices (case-insensitive)
            Set<String> excludedLower = dmap.values().stream()
                    .filter(d -> !d.included())
                    .map(d -> d.table().toLowerCase(Locale.ROOT))
                    .collect(java.util.stream.Collectors.toSet());
            plan.slices.keySet().removeIf(k -> excludedLower.contains(k.toLowerCase(Locale.ROOT)));
            Map<String, Integer> beforeCaps = new LinkedHashMap<>();
            if (plan.seeded) for (TableSlice s : plan.slices.values()) beforeCaps.put(s.table(), s.pkValues().size());
            applyRowLimits(plan, dmap);
            if (plan.seeded) {
                for (TableSlice s : plan.slices.values()) {
                    int before = beforeCaps.getOrDefault(s.table(), s.pkValues().size());
                    if (s.pkValues().size() < before) {
                        warnOnce(plan, "Per-table row limit on '" + s.table() + "' dropped " + (before - s.pkValues().size())
                                + " row(s) selected through linked application keys; the linked entity would be incomplete.");
                    }
                }
            }

            plan.loadOrder = topoOrder(plan.slices.keySet(), edges);
            plan.rowCounts = new LinkedHashMap<>();
            for (TableSlice s : plan.slices.values()) plan.rowCounts.put(s.table(), s.pkValues().size());
            plan.totalRows = plan.rowCounts.values().stream().mapToLong(Integer::longValue).sum();
            return plan;
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Subset planning failed: " + e.getMessage()); }
    }

    private static String existingSliceName(SubsetPlan plan, String table) {
        if (plan.slices.containsKey(table)) return table;
        for (String existing : plan.slices.keySet()) if (existing.equalsIgnoreCase(table)) return existing;
        return table;
    }

    /** Independent deep copy, so a frozen plan can be handed to a job without sharing mutable key sets. */
    public static SubsetPlan copyOf(SubsetPlan source) {
        if (source == null) return null;
        SubsetPlan copy = new SubsetPlan();
        copy.driverTable = source.driverTable;
        copy.schemaName = source.schemaName;
        copy.filter = source.filter;
        copy.driverRowLimit = source.driverRowLimit;
        copy.seeded = source.seeded;
        copy.includeRelated = source.includeRelated;
        copy.includeParents = source.includeParents;
        copy.includeChildren = source.includeChildren;
        copy.mode = source.mode;
        copy.criteria = new ArrayList<>(source.criteria);
        copy.warnings = new ArrayList<>(source.warnings);
        copy.loadOrder = new ArrayList<>(source.loadOrder);
        for (Map.Entry<String, TableSlice> entry : source.slices.entrySet()) {
            TableSlice s = entry.getValue();
            copy.slices.put(entry.getKey(), new TableSlice(s.table(), s.pkColumn(), new LinkedHashSet<>(s.pkValues()),
                    s.filter(), s.rowLimit(), s.keyless()));
        }
        copy.rowCounts = new LinkedHashMap<>(source.rowCounts);
        copy.totalRows = source.totalRows;
        return copy;
    }

    /** Build the FK graph from JDBC metadata. */
    public List<FkEdge> fkGraph(Connection c) throws SQLException {
        return fkGraph(c, DataSourceService.schemaOf(c));
    }

    public List<FkEdge> fkGraph(Connection c, String schema) throws SQLException {
        List<FkEdge> edges = new ArrayList<>();
        List<String> tables = new ArrayList<>();
        try (ResultSet rs = c.getMetaData().getTables(null, schema, "%", new String[]{"TABLE"})) {
            while (rs.next()) tables.add(rs.getString("TABLE_NAME"));
        }
        for (String t : tables) {
            try (ResultSet rs = c.getMetaData().getImportedKeys(null, schema, t)) {
                while (rs.next()) {
                    edges.add(new FkEdge(rs.getString("FKTABLE_NAME"), rs.getString("FKCOLUMN_NAME"),
                                         rs.getString("PKTABLE_NAME"), rs.getString("PKCOLUMN_NAME")));
                }
            }
        }
        return edges;
    }

    public List<FkEdge> fkGraph(Connection c, String schema, Collection<String> scopeTables) throws SQLException {
        if (scopeTables == null || scopeTables.isEmpty()) return fkGraph(c, schema);
        List<FkEdge> edges = new ArrayList<>();
        Set<String> scopeLower = new LinkedHashSet<>();
        Map<String, String> requestedNames = new LinkedHashMap<>();
        List<String> tables = new ArrayList<>();
        for (String table : scopeTables) {
            if (table == null || table.isBlank()) continue;
            String lower = table.toLowerCase(Locale.ROOT);
            if (scopeLower.add(lower)) {
                requestedNames.put(lower, table);
                tables.add(metadataIdentifier(c, table));
            }
        }
        if (tables.isEmpty()) return edges;
        for (String t : tables) {
            try (ResultSet rs = c.getMetaData().getImportedKeys(null, schema, t)) {
                while (rs.next()) {
                    String childTable = rs.getString("FKTABLE_NAME");
                    String parentTable = rs.getString("PKTABLE_NAME");
                    if (!scopeLower.contains(childTable.toLowerCase(Locale.ROOT)) ||
                            !scopeLower.contains(parentTable.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    edges.add(new FkEdge(requestedNames.get(childTable.toLowerCase(Locale.ROOT)), rs.getString("FKCOLUMN_NAME"),
                                         requestedNames.get(parentTable.toLowerCase(Locale.ROOT)), rs.getString("PKCOLUMN_NAME")));
                }
            }
        }
        return edges;
    }

    public String primaryKey(Connection c, String table) throws SQLException {
        return primaryKey(c, null, table);
    }

    public String primaryKey(Connection c, String schema, String table) throws SQLException {
        return primaryKeyOptional(c, schema, table)
                .orElseThrow(() -> ApiException.bad("Table " + table + " has no primary key - subsetting needs PKs"));
    }

    public Optional<String> primaryKeyOptional(Connection c, String table) throws SQLException {
        return primaryKeyOptional(c, null, table);
    }

    public Optional<String> primaryKeyOptional(Connection c, String schema, String table) throws SQLException {
        try (ResultSet rs = c.getMetaData().getPrimaryKeys(null, schema == null ? DataSourceService.schemaOf(c) : schema,
                metadataIdentifier(c, table))) {
            if (rs.next()) return Optional.of(rs.getString("COLUMN_NAME"));
        }
        return Optional.empty();
    }

    /**
     * Compute a referentially intact subset plan.
     * @param filter SQL boolean expression over the driver table (validated read-only by statement shape)
     */
    public SubsetPlan plan(Long dataSourceId, String driverTable, String filter, int maxDriverRows) {
        return plan(dataSourceId, null, driverTable, filter, maxDriverRows, true, List.of());
    }

    public SubsetPlan plan(Long dataSourceId, String driverTable, String filter, int maxDriverRows, boolean includeRelated) {
        return plan(dataSourceId, null, driverTable, filter, maxDriverRows, includeRelated, List.of());
    }

    public SubsetPlan plan(Long dataSourceId, String schemaName, String driverTable, String filter,
                           int maxDriverRows, boolean includeRelated, List<TableCriterion> tableCriteria) {
        return plan(dataSourceId, schemaName, driverTable, filter, maxDriverRows,
                includeRelated, includeRelated, includeRelated, tableCriteria);
    }

    public SubsetPlan plan(Long dataSourceId, String schemaName, String driverTable, String filter,
                           int maxDriverRows, boolean includeRelated, boolean includeParents,
                           boolean includeChildren, List<TableCriterion> tableCriteria) {
        DataSourceEntity ds = dataSources.get(dataSourceId);
        try (Connection c = connections.open(ds)) {
            String schema = DataSourceService.normalizeSchema(c, schemaName);
            Catalog cat = catalog(c, ds, schema);
            List<FkEdge> edges = cat.schemaGraph();
            SubsetPlan plan = new SubsetPlan();
            plan.driverTable = driverTable;
            plan.schemaName = schema;
            plan.filter = filter;
            plan.driverRowLimit = normalizeRowLimit(maxDriverRows);
            plan.includeRelated = includeRelated;
            plan.includeParents = includeRelated && includeParents;
            plan.includeChildren = includeRelated && includeChildren;
            plan.mode = traversalMode(plan.includeRelated, plan.includeParents, plan.includeChildren);
            plan.criteria = normalizeCriteria(tableCriteria);
            guardFilter(filter);

            // 1) driver PKs
            Optional<String> driverPkOpt = cat.pk(driverTable);
            if (driverPkOpt.isEmpty()) {
                int limit = plan.driverRowLimit == null ? MAX_DRIVER_ROWS : plan.driverRowLimit;
                plan.includeRelated = false;
                plan.includeParents = false;
                plan.includeChildren = false;
                plan.mode = "DRIVER_ROW_LIMIT";
                plan.warnings.add("Driver table '" + driverTable + "' has no primary key. Planned a driver-only row-limited slice; FK closure requires key metadata.");
                plan.slices.put(driverTable, TableSlice.keyless(driverTable, filter, limit));
                plan.loadOrder = List.of(driverTable);
                int rows = countRows(c, schema, driverTable, filter, limit);
                plan.rowCounts.put(driverTable, rows);
                plan.totalRows = rows;
                return plan;
            }

            String driverPk = driverPkOpt.get();
            LinkedHashSet<String> driverKeys = selectKeys(c, schema, driverTable, driverPk, filter,
                    plan.driverRowLimit == null ? MAX_DRIVER_ROWS : plan.driverRowLimit);
            plan.slices.put(driverTable, TableSlice.keyed(driverTable, driverPk, driverKeys));

            for (TableCriterion criterion : plan.criteria) {
                if (criterion.table().equalsIgnoreCase(driverTable)) continue;
                Optional<String> pk = cat.pk(criterion.table());
                if (pk.isEmpty()) {
                    warnOnce(plan, "Skipping criterion for '" + criterion.table() + "' because it has no primary key for subset tracking.");
                    continue;
                }
                LinkedHashSet<String> keys = selectKeys(c, schema, criterion.table(), pk.get(), criterion.filter(),
                        criterion.rowLimit() == null ? MAX_DRIVER_ROWS : criterion.rowLimit());
                merge(plan, criterion.table(), pk.get(), keys);
            }

            if (!plan.includeRelated || (!plan.includeParents && !plan.includeChildren)) {
                plan.includeRelated = false;
                plan.includeParents = false;
                plan.includeChildren = false;
                plan.mode = "DRIVER_ROW_LIMIT";
                plan.loadOrder = new ArrayList<>(plan.slices.keySet());
                for (TableSlice s : plan.slices.values()) plan.rowCounts.put(s.table(), s.pkValues().size());
                plan.totalRows = plan.rowCounts.values().stream().mapToLong(Integer::longValue).sum();
                return plan;
            }

            // 2) closure: Q2 children, Q1 parents, repeated until cycles stop adding rows (frontier-based).
            int guardLimit = Math.max(12, edges.size() * 2 + plan.slices.size() + 4);
            boolean children = plan.includeChildren;
            boolean parents = plan.includeParents;
            boolean changed = new Closure(c, schema, cat, plan, edges).run(
                    e -> children, e -> true, e -> parents, e -> true, guardLimit,
                    table -> "Skipping child table '" + table + "' because it has no primary key for subset tracking.",
                    table -> "Skipping parent table '" + table + "' because it has no primary key for subset tracking.");
            if (changed) {
                warnOnce(plan, "Traversal stopped after " + guardLimit + " passes. Review FK cycles, filters, or Q1/Q2 settings.");
            }

            // 3) load order: topological, parents before children
            plan.loadOrder = topoOrder(plan.slices.keySet(), edges);
            for (TableSlice s : plan.slices.values()) plan.rowCounts.put(s.table(), s.pkValues().size());
            plan.totalRows = plan.rowCounts.values().stream().mapToLong(Integer::longValue).sum();
            return plan;
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.bad("Subset planning failed: " + e.getMessage()); }
    }

    private boolean merge(SubsetPlan plan, String table, String pk, LinkedHashSet<String> keys) {
        TableSlice existing = plan.slices.get(table);
        boolean changed;
        if (existing == null) {
            plan.slices.put(table, TableSlice.keyed(table, pk, keys));
            changed = !keys.isEmpty();
        } else {
            changed = existing.pkValues().addAll(keys);
        }
        enforceKeyBudget(plan);
        return changed;
    }

    /**
     * Bound the in-memory key set built during FK closure. The closure holds selected primary-key values on the
     * heap; a wide fan-out (large driver set × many related tables) could otherwise exhaust memory. Fail fast
     * with actionable guidance instead of OOM-ing. Raise the ceiling with FORGETDM_SUBSET_MAX_KEYS when heap allows.
     */
    private void enforceKeyBudget(SubsetPlan plan) {
        long total = 0;
        for (TableSlice s : plan.slices.values()) total += s.pkValues().size();
        if (total > MAX_TOTAL_SUBSET_KEYS)
            throw ApiException.bad("Subset closure exceeded the key budget (" + total + " > " + MAX_TOTAL_SUBSET_KEYS
                    + " keys across " + plan.slices.size() + " tables). Narrow the extraction: lower Max driver rows, "
                    + "add a driver or per-table filter, or turn off Q1/Q2 on tables that fan out widely. "
                    + "(Raise the limit with FORGETDM_SUBSET_MAX_KEYS if you have the heap.)");
    }

    private static long catalogTtlMillis() {
        try {
            String v = System.getenv("FORGETDM_SUBSET_CATALOG_CACHE_SECONDS");
            return (v == null || v.isBlank() ? 120L : Math.max(0L, Long.parseLong(v.trim()))) * 1000L;
        } catch (RuntimeException e) {
            return 120_000L;
        }
    }

    private static long envLong(String name, long fallback) {
        try {
            String v = System.getenv(name);
            return v == null || v.isBlank() ? fallback : Math.max(1L, Long.parseLong(v.trim()));
        } catch (Exception e) { return fallback; }
    }

    private static int directiveLimit(TableDirective d) {
        if (d == null || d.rowLimit() == null || d.rowLimit() <= 0) return MAX_DRIVER_ROWS;
        return Math.min(d.rowLimit(), MAX_DRIVER_ROWS);
    }

    private static void applyRowLimits(SubsetPlan plan, Map<String, TableDirective> dmap) {
        if (dmap == null || dmap.isEmpty()) return;
        for (Map.Entry<String, TableDirective> entry : dmap.entrySet()) {
            TableDirective d = entry.getValue();
            if (d == null || d.rowLimit() == null || d.rowLimit() <= 0) continue;
            TableSlice slice = plan.slices.get(d.table());
            if (slice == null) {
                String actualKey = plan.slices.keySet().stream()
                        .filter(k -> k.equalsIgnoreCase(d.table()))
                        .findFirst().orElse(null);
                slice = actualKey == null ? null : plan.slices.get(actualKey);
            }
            if (slice != null) capKeys(slice, directiveLimit(d));
        }
    }

    private static void capKeys(TableSlice slice, int limit) {
        if (slice == null || slice.keyless() || limit <= 0 || slice.pkValues().size() <= limit) return;
        int seen = 0;
        Iterator<String> it = slice.pkValues().iterator();
        while (it.hasNext()) {
            it.next();
            if (++seen > limit) it.remove();
        }
    }

    private LinkedHashSet<String> selectKeys(Connection c, String table, String pk, String filter, int max) throws SQLException {
        return selectKeys(c, null, table, pk, filter, max);
    }

    private LinkedHashSet<String> selectKeys(Connection c, String schema, String table, String pk, String filter, int max) throws SQLException {
        String sql = "SELECT " + q(c, pk) + " FROM " + q(c, schema, table) + where(filter) + " ORDER BY " + q(c, pk);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        try (Statement st = c.createStatement()) {
            st.setMaxRows(max);
            try (ResultSet rs = st.executeQuery(sql)) { while (rs.next()) out.add(rs.getString(1)); }
        }
        return out;
    }

    private LinkedHashSet<String> chunkedIn(Connection c, String prefix, Set<String> values, Integer inColumnSqlType) throws SQLException {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (values == null || values.isEmpty()) return out;
        List<String> all = new ArrayList<>(values);
        int chunkLimit = keyChunkSize(c);
        for (int i = 0; i < all.size(); i += chunkLimit) {
            List<String> chunk = all.subList(i, Math.min(i + chunkLimit, all.size()));
            String sql = prefix + " IN (" + String.join(",", Collections.nCopies(chunk.size(), "?")) + ")";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int j = 0; j < chunk.size(); j++) bindTyped(ps, j + 1, chunk.get(j), inColumnSqlType);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) { String v = rs.getString(1); if (v != null) out.add(v); }
                }
            }
        }
        return out;
    }

    /**
     * Bind a key value using the declared JDBC type of the column it is compared with. Keys are carried as strings;
     * a character column must receive a string even when the value looks numeric (for example a business key
     * {@code "000123"} copied from another application), and a numeric column must receive a number. Falls back to
     * {@link #bindValue} when the column type could not be read.
     */
    static void bindTyped(PreparedStatement ps, int idx, String value, Integer sqlType) throws SQLException {
        if (value == null) { ps.setNull(idx, sqlType == null ? java.sql.Types.VARCHAR : sqlType); return; }
        if (sqlType == null) { bindValue(ps, idx, value); return; }
        switch (sqlType) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR ->
                    ps.setString(idx, value);
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> {
                try { ps.setLong(idx, Long.parseLong(value.trim())); }
                catch (NumberFormatException e) { ps.setString(idx, value); }
            }
            case Types.NUMERIC, Types.DECIMAL -> {
                try { ps.setBigDecimal(idx, new java.math.BigDecimal(value.trim())); }
                catch (NumberFormatException e) { ps.setString(idx, value); }
            }
            default -> bindValue(ps, idx, value);
        }
    }

    /**
     * Bind a string PK value with the correct JDBC type.
     * PK values are always stored as strings internally, but the actual column may be numeric.
     * Using setString() against an integer column causes PostgreSQL to reject the query with
     * "operator does not exist: integer = character varying". Parsing to Long first avoids this.
     */
    private static void bindValue(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) { ps.setNull(idx, java.sql.Types.VARCHAR); return; }
        try {
            ps.setLong(idx, Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            ps.setString(idx, value);
        }
    }

    // ------------------------------------------------------------------ frontier closure

    /** Whether a relationship may be followed in one direction (Q1 or Q2) right now. */
    @FunctionalInterface
    private interface EdgeRule {
        boolean test(FkEdge edge);
    }

    /**
     * Referential closure that expands each key once per relationship and direction.
     *
     * <p>Keys are only ever appended to a table's selection while the closure runs, so each table keeps an
     * insertion-ordered list of its keys and every relationship keeps a cursor per direction: the number of keys it
     * has already expanded. A pass expands only the keys after the cursor. The pass structure is the same as
     * re-running every relationship over every selected key (Q2 over all relationships, then Q1, repeated until
     * nothing is added), so the resulting selection and the guard behaviour are unchanged; the repeated queries are
     * gone. A cursor only moves when its relationship is actually followed, so a direction switched on later (Optim
     * DEFER) still expands every key.</p>
     */
    private final class Closure {
        private final Connection c;
        private final String schema;
        private final Catalog cat;
        private final SubsetPlan plan;
        private final List<FkEdge> edges;
        private final int[] q2Cursor;
        private final int[] q1Cursor;
        private final Map<String, ArrayList<String>> order = new HashMap<>();

        Closure(Connection c, String schema, Catalog cat, SubsetPlan plan, List<FkEdge> edges) {
            this.c = c;
            this.schema = schema;
            this.cat = cat;
            this.plan = plan;
            this.edges = edges;
            this.q2Cursor = new int[edges.size()];
            this.q1Cursor = new int[edges.size()];
        }

        private ArrayList<String> order(String table) {
            TableSlice slice = plan.slices.get(table);
            if (slice == null) return null;
            return order.computeIfAbsent(table, t -> new ArrayList<>(slice.pkValues()));
        }

        /** Forget cursors and key order, for example after seeding removed keys; every key becomes new. */
        void resetOrder() {
            order.clear();
            java.util.Arrays.fill(q2Cursor, 0);
            java.util.Arrays.fill(q1Cursor, 0);
        }

        /** Treat every key currently selected as already expanded along every relationship. */
        void markAllProcessed() {
            for (int i = 0; i < edges.size(); i++) {
                ArrayList<String> parents = order(edges.get(i).parentTable());
                ArrayList<String> children = order(edges.get(i).childTable());
                q2Cursor[i] = parents == null ? 0 : parents.size();
                q1Cursor[i] = children == null ? 0 : children.size();
            }
        }

        /** Add keys to a table's selection, keeping insertion order; true when anything was new. */
        boolean add(String table, String pk, Collection<String> keys) {
            TableSlice existing = plan.slices.get(table);
            if (existing == null) {
                existing = TableSlice.keyed(table, pk, new LinkedHashSet<>());
                plan.slices.put(table, existing);
            }
            ArrayList<String> list = order(table);
            boolean changed = false;
            for (String key : keys) {
                if (existing.pkValues().add(key)) {
                    list.add(key);
                    changed = true;
                }
            }
            enforceKeyBudget(plan);
            return changed;
        }

        /** @return true when the guard stopped the traversal while it was still adding keys */
        boolean run(EdgeRule q2Allowed, EdgeRule childEligible, EdgeRule q1Allowed, EdgeRule parentEligible,
                    int guardLimit, java.util.function.Function<String, String> childNoKeyWarning,
                    java.util.function.Function<String, String> parentNoKeyWarning) throws SQLException {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < guardLimit) {
                changed = false;

                // Q2: expand children of newly selected parent keys
                for (int i = 0; i < edges.size(); i++) {
                    FkEdge e = edges.get(i);
                    TableSlice parent = plan.slices.get(e.parentTable());
                    if (parent == null) continue;
                    ArrayList<String> parents = order(e.parentTable());
                    int from = q2Cursor[i];
                    int to = parents.size();
                    if (from >= to) continue;
                    if (!q2Allowed.test(e) || !childEligible.test(e)) continue;
                    Optional<String> childPk = cat.pk(e.childTable());
                    if (childPk.isEmpty()) {
                        warnOnce(plan, childNoKeyWarning.apply(e.childTable()));
                        continue;
                    }
                    q2Cursor[i] = to;
                    Set<String> front = new LinkedHashSet<>(parents.subList(from, to));
                    Set<String> parentValues = front;
                    if (!e.parentColumn().equalsIgnoreCase(parent.pkColumn())) {
                        parentValues = selectColumnIn(c, cat, schema, e.parentTable(), e.parentColumn(), parent.pkColumn(), front);
                    }
                    LinkedHashSet<String> childKeys = selectKeysIn(c, cat, schema, e.childTable(), childPk.get(), e.childColumn(), parentValues);
                    changed |= add(e.childTable(), childPk.get(), childKeys);
                }

                // Q1: pull parents of newly selected child keys
                for (int i = 0; i < edges.size(); i++) {
                    FkEdge e = edges.get(i);
                    TableSlice child = plan.slices.get(e.childTable());
                    if (child == null) continue;
                    ArrayList<String> children = order(e.childTable());
                    int from = q1Cursor[i];
                    int to = children.size();
                    if (from >= to) continue;
                    if (!q1Allowed.test(e) || !parentEligible.test(e)) continue;
                    Optional<String> parentPk = cat.pk(e.parentTable());
                    if (parentPk.isEmpty()) {
                        warnOnce(plan, parentNoKeyWarning.apply(e.parentTable()));
                        continue;
                    }
                    q1Cursor[i] = to;
                    Set<String> front = new LinkedHashSet<>(children.subList(from, to));
                    LinkedHashSet<String> fkValues = selectColumnIn(c, cat, schema, e.childTable(), e.childColumn(), child.pkColumn(), front);
                    LinkedHashSet<String> parentKeys = e.parentColumn().equalsIgnoreCase(parentPk.get())
                            ? fkValues
                            : selectKeysIn(c, cat, schema, e.parentTable(), parentPk.get(), e.parentColumn(), fkValues);
                    changed |= add(e.parentTable(), parentPk.get(), parentKeys);
                }
            }
            return changed;
        }
    }

    // ------------------------------------------------------------------ catalog cache

    /** Declared type of a key column. */
    record KeyColumn(int sqlType, String typeName) {}

    /** Catalog facts for one data source + schema, shared by planning calls until it expires. */
    private static final class CatalogCache {
        final long expiresAt;
        final Map<String, Optional<String>> primaryKeys = new ConcurrentHashMap<>();
        final Map<String, Map<String, KeyColumn>> columns = new ConcurrentHashMap<>();
        final Map<String, List<String[]>> importedKeys = new ConcurrentHashMap<>();
        volatile List<FkEdge> schemaEdges;

        CatalogCache(long expiresAt) {
            this.expiresAt = expiresAt;
        }
    }

    private Catalog catalog(Connection c, DataSourceEntity ds, String schema) {
        long now = System.currentTimeMillis();
        if (CATALOG_TTL_MILLIS <= 0 || ds == null) return new Catalog(c, schema, new CatalogCache(now));
        String key = ds.getId() + "|" + ds.getJdbcUrl() + "|" + String.valueOf(schema).toLowerCase(Locale.ROOT);
        CatalogCache cache = catalogs.compute(key, (k, existing) ->
                existing == null || existing.expiresAt < now ? new CatalogCache(now + CATALOG_TTL_MILLIS) : existing);
        return new Catalog(c, schema, cache);
    }

    /**
     * Drop cached catalog facts for a data source, for example after its schema changed. Entries also expire on
     * their own after {@code FORGETDM_SUBSET_CATALOG_CACHE_SECONDS} (default 120; 0 disables sharing between calls).
     */
    public void invalidateCatalog(Long dataSourceId) {
        if (dataSourceId == null) {
            catalogs.clear();
            return;
        }
        String prefix = dataSourceId + "|";
        catalogs.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** Keys above this count are joined through a session temp table instead of IN-lists (0 = never). */
    public void setKeyTableThreshold(int threshold) {
        this.keyTableThreshold = Math.max(0, threshold);
    }

    /** Primary keys, key-column types and foreign keys, read once per table and reused. */
    private final class Catalog {
        private final Connection c;
        private final String schema;
        private final CatalogCache cache;

        Catalog(Connection c, String schema, CatalogCache cache) {
            this.c = c;
            this.schema = schema;
            this.cache = cache;
        }

        Optional<String> pk(String table) throws SQLException {
            String key = metadataIdentifier(c, table);
            Optional<String> found = cache.primaryKeys.get(key);
            if (found == null) {
                found = primaryKeyOptional(c, schema, table);
                cache.primaryKeys.put(key, found);
            }
            return found;
        }

        /** Declared type of one column; all columns of a table are read in one catalog call and cached. */
        KeyColumn column(String table, String column) {
            String metadataTable;
            String metadataColumn;
            try {
                metadataTable = metadataIdentifier(c, table);
                metadataColumn = metadataIdentifier(c, column);
            } catch (SQLException e) {
                return null;
            }
            Map<String, KeyColumn> columns = cache.columns.get(metadataTable);
            if (columns == null) {
                columns = new HashMap<>();
                try (ResultSet rs = c.getMetaData().getColumns(null, schema, metadataTable, "%")) {
                    while (rs.next()) {
                        columns.put(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                                new KeyColumn(rs.getInt("DATA_TYPE"), rs.getString("TYPE_NAME")));
                    }
                } catch (SQLException ignored) {
                    // Fall back to the value-shape heuristic when binding.
                }
                cache.columns.put(metadataTable, Map.copyOf(columns));
            }
            return columns.get(metadataColumn.toLowerCase(Locale.ROOT));
        }

        private List<String[]> imported(String metadataTable) throws SQLException {
            List<String[]> rows = cache.importedKeys.get(metadataTable);
            if (rows == null) {
                rows = new ArrayList<>();
                try (ResultSet rs = c.getMetaData().getImportedKeys(null, schema, metadataTable)) {
                    while (rs.next()) {
                        rows.add(new String[]{rs.getString("FKTABLE_NAME"), rs.getString("FKCOLUMN_NAME"),
                                rs.getString("PKTABLE_NAME"), rs.getString("PKCOLUMN_NAME")});
                    }
                }
                cache.importedKeys.put(metadataTable, List.copyOf(rows));
            }
            return rows;
        }

        /** Same result as {@link #fkGraph(Connection, String, Collection)}, from cached catalog reads. */
        List<FkEdge> scopedGraph(Collection<String> scopeTables) throws SQLException {
            if (scopeTables == null || scopeTables.isEmpty()) return schemaGraph();
            List<FkEdge> edges = new ArrayList<>();
            Set<String> scopeLower = new LinkedHashSet<>();
            Map<String, String> requestedNames = new LinkedHashMap<>();
            List<String> tables = new ArrayList<>();
            for (String table : scopeTables) {
                if (table == null || table.isBlank()) continue;
                String lower = table.toLowerCase(Locale.ROOT);
                if (scopeLower.add(lower)) {
                    requestedNames.put(lower, table);
                    tables.add(metadataIdentifier(c, table));
                }
            }
            for (String t : tables) {
                for (String[] row : imported(t)) {
                    String childTable = row[0];
                    String parentTable = row[2];
                    if (!scopeLower.contains(childTable.toLowerCase(Locale.ROOT)) ||
                            !scopeLower.contains(parentTable.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    edges.add(new FkEdge(requestedNames.get(childTable.toLowerCase(Locale.ROOT)), row[1],
                            requestedNames.get(parentTable.toLowerCase(Locale.ROOT)), row[3]));
                }
            }
            return edges;
        }

        /** Same result as {@link #fkGraph(Connection, String)}, read once per cache lifetime. */
        List<FkEdge> schemaGraph() throws SQLException {
            List<FkEdge> edges = cache.schemaEdges;
            if (edges == null) {
                edges = List.copyOf(fkGraph(c, schema));
                cache.schemaEdges = edges;
            }
            return new ArrayList<>(edges);
        }
    }

    private LinkedHashSet<String> selectKeysIn(Connection c, Catalog cat, String schema, String table, String selectCol,
                                               String inCol, Set<String> values) throws SQLException {
        if (values == null || values.isEmpty()) return new LinkedHashSet<>();
        return inQuery(c, cat, schema, table, inCol,
                "SELECT " + q(c, selectCol) + " FROM " + q(c, schema, table) + " WHERE " + q(c, inCol), values);
    }

    private LinkedHashSet<String> selectColumnIn(Connection c, Catalog cat, String schema, String table, String selectCol,
                                                 String inCol, Set<String> values) throws SQLException {
        if (values == null || values.isEmpty()) return new LinkedHashSet<>();
        return inQuery(c, cat, schema, table, inCol,
                "SELECT DISTINCT " + q(c, selectCol) + " FROM " + q(c, schema, table) + " WHERE " + q(c, inCol), values);
    }

    /**
     * Run {@code prefix IN (...)} for a key set: one query joined to a session temp table above the threshold,
     * bound IN-lists otherwise (and whenever the temp table cannot be created).
     */
    private LinkedHashSet<String> inQuery(Connection c, Catalog cat, String schema, String table, String inCol,
                                          String prefix, Set<String> values) throws SQLException {
        KeyColumn type = cat.column(table, inCol);
        if (type != null && KeyTempTable.worthIt(values.size(), keyTableThreshold)) {
            KeyTempTable keys = KeyTempTable.open(c, q(c, schema, table), q(c, inCol),
                    new io.forgetdm.core.JdbcKeyBinder.KeyType(type.sqlType(), type.typeName()), values);
            if (keys != null) {
                try (keys; Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(prefix + " IN " + keys.inSubquery())) {
                    LinkedHashSet<String> out = new LinkedHashSet<>();
                    while (rs.next()) { String v = rs.getString(1); if (v != null) out.add(v); }
                    return out;
                } catch (SQLException joinFailed) {
                    // Fall through to bound IN-lists.
                }
            }
        }
        return chunkedIn(c, prefix, values, type == null ? null : type.sqlType());
    }

    private int countRows(Connection c, String table, String filter, int max) throws SQLException {
        return countRows(c, null, table, filter, max);
    }

    private int countRows(Connection c, String schema, String table, String filter, int max) throws SQLException {
        String sql = "SELECT 1 FROM " + q(c, schema, table) + where(filter);
        int rows = 0;
        try (Statement st = c.createStatement()) {
            st.setMaxRows(max);
            try (ResultSet rs = st.executeQuery(sql)) { while (rs.next()) rows++; }
        }
        return rows;
    }

    private static String where(String filter) {
        guardFilter(filter);
        return filter == null || filter.isBlank() ? "" : " WHERE " + filter;
    }

    /** Re-query to keep only PKs that satisfy an additional filterExpr for a FOLLOW_PARENT table. */
    private LinkedHashSet<String> filterKeys(Connection c, String schema, String table, String pkColumn,
                                              LinkedHashSet<String> existingKeys, String filterExpr) throws SQLException {
        if (existingKeys == null || existingKeys.isEmpty()) return existingKeys;
        LinkedHashSet<String> result = new LinkedHashSet<>();
        List<String> all = new ArrayList<>(existingKeys);
        int chunkLimit = keyChunkSize(c);
        for (int i = 0; i < all.size(); i += chunkLimit) {
            List<String> chunk = all.subList(i, Math.min(i + chunkLimit, all.size()));
            String sql = "SELECT " + q(c, pkColumn) + " FROM " + q(c, schema, table)
                    + " WHERE " + q(c, pkColumn) + " IN (" + String.join(",", Collections.nCopies(chunk.size(), "?")) + ")"
                    + " AND (" + filterExpr + ")";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int j = 0; j < chunk.size(); j++) bindValue(ps, j + 1, chunk.get(j));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) { String v = rs.getString(1); if (v != null) result.add(v); }
                }
            }
        }
        return result;
    }

    /** Effective Q1 for a child table in the given phase. DEFER counts as OFF during the
     *  primary closure and ON once all primary extraction paths have converged. */
    private static boolean resolveQ1(TableDirective dir, boolean globalQ1, boolean deferPhase) {
        return resolveQMode(dir == null ? null : dir.q1Mode(), globalQ1, deferPhase);
    }

    /** Effective Q2 for a parent table in the given phase (see {@link #resolveQ1}). */
    private static boolean resolveQ2(TableDirective dir, boolean globalQ2, boolean deferPhase) {
        return resolveQMode(dir == null ? null : dir.q2Mode(), globalQ2, deferPhase);
    }

    private static boolean resolveQMode(String mode, boolean globalDefault, boolean deferPhase) {
        if (mode == null || mode.isBlank()) return globalDefault;
        return switch (mode.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "YES" -> true;
            case "NO" -> false;
            case "DEFER" -> deferPhase;
            default -> globalDefault;
        };
    }

    /**
     * Select one concrete relationship for each parent/child pair. Explicit source-specific
     * rules win. Otherwise the catalog FK is preferred; when none exists, the tool-defined
     * relationship is selected automatically. NONE removes the edge from traversal and order.
     */
    static List<FkEdge> selectRelationshipEdges(List<FkEdge> edges, Map<String, String> directions) {
        if (edges == null || edges.isEmpty()) return List.of();
        Map<String, LinkedHashMap<String, List<FkEdge>>> grouped = new LinkedHashMap<>();
        for (FkEdge edge : edges) {
            grouped.computeIfAbsent(relationshipPairKey(edge), ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(relationshipRuleKey(edge), ignored -> new ArrayList<>())
                    .add(edge);
        }

        Map<String, String> configured = directions == null ? Map.of() : directions;
        List<FkEdge> selected = new ArrayList<>();
        for (Map.Entry<String, LinkedHashMap<String, List<FkEdge>>> pairEntry : grouped.entrySet()) {
            LinkedHashMap<String, List<FkEdge>> candidates = pairEntry.getValue();
            boolean hasSpecificChoice = candidates.keySet().stream().anyMatch(configured::containsKey);
            if (hasSpecificChoice) {
                for (Map.Entry<String, List<FkEdge>> candidate : candidates.entrySet()) {
                    String direction = configured.get(candidate.getKey());
                    if (direction != null && !"NONE".equalsIgnoreCase(direction)) selected.addAll(candidate.getValue());
                }
                continue;
            }

            if ("NONE".equalsIgnoreCase(configured.get(pairEntry.getKey()))) continue;
            List<FkEdge> preferred = candidates.entrySet().stream()
                    .filter(entry -> entry.getKey().contains(":DB"))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElseGet(() -> candidates.values().iterator().next());
            selected.addAll(preferred);
        }
        return selected;
    }

    private static String traversalDirection(Map<String, String> directions, FkEdge edge) {
        String direction = directions.get(relationshipRuleKey(edge));
        if (direction == null) direction = directions.get(relationshipPairKey(edge));
        return "INHERIT".equalsIgnoreCase(direction) ? null : direction;
    }

    private static String relationshipPairKey(FkEdge edge) {
        return edge.parentTable().toLowerCase(Locale.ROOT) + "->" + edge.childTable().toLowerCase(Locale.ROOT);
    }

    private static String relationshipRuleKey(FkEdge edge) {
        String source = edge.source() == null ? "DB" : edge.source().toUpperCase(Locale.ROOT);
        String key = relationshipPairKey(edge) + ":" + source;
        return edge.relRefId() == null ? key : key + ":" + edge.relRefId();
    }

    private static boolean hasDeferredDirectives(Collection<TableDirective> directives) {
        return directives.stream().anyMatch(d ->
                "DEFER".equalsIgnoreCase(String.valueOf(d.q1Mode())) || "DEFER".equalsIgnoreCase(String.valueOf(d.q2Mode())));
    }

    private static void warnOnce(SubsetPlan plan, String warning) {
        if (!plan.warnings.contains(warning)) plan.warnings.add(warning);
    }

    public static Integer normalizeRowLimit(int requested) {
        if (requested <= 0) return null;
        return Math.min(requested, MAX_DRIVER_ROWS);
    }

    public static String traversalMode(boolean includeRelated, boolean includeParents, boolean includeChildren) {
        if (!includeRelated || (!includeParents && !includeChildren)) return "DRIVER_ROW_LIMIT";
        if (includeParents && includeChildren) return "Q1_Q2_CYCLE_CLOSURE";
        if (includeParents) return "Q1_PARENT_CLOSURE";
        return "Q2_CHILD_CLOSURE";
    }

    private static List<TableCriterion> normalizeCriteria(List<TableCriterion> criteria) {
        if (criteria == null) return List.of();
        List<TableCriterion> out = new ArrayList<>();
        for (TableCriterion c : criteria) {
            if (c == null || c.table() == null || c.table().isBlank()) continue;
            guardFilter(c.filter());
            out.add(new TableCriterion(c.table().trim(), blankToNull(c.filter()),
                    c.rowLimit() == null || c.rowLimit() <= 0 ? null : Math.min(c.rowLimit(), MAX_DRIVER_ROWS)));
        }
        return out;
    }

    public static List<String> topoOrder(Set<String> tables, List<FkEdge> edges) {
        Map<String, Set<String>> deps = new HashMap<>(); // table -> parents it depends on
        for (String t : tables) deps.put(t, new HashSet<>());
        for (FkEdge e : edges)
            if (tables.contains(e.childTable()) && tables.contains(e.parentTable()) && !e.childTable().equals(e.parentTable()))
                deps.get(e.childTable()).add(e.parentTable());
        List<String> order = new ArrayList<>(); Set<String> done = new HashSet<>();
        int guard = 0;
        while (done.size() < tables.size() && guard++ <= tables.size() + 2) {
            for (String t : tables)
                if (!done.contains(t) && done.containsAll(deps.get(t))) { order.add(t); done.add(t); }
        }
        for (String t : tables) if (!done.contains(t)) order.add(t); // FK cycles: append; loader defers constraints
        return order;
    }

    /** Defense-in-depth: subset filters must be plain boolean expressions, not statements. */
    public static void guardFilter(String filter) {
        if (filter == null) return;
        String f = filter.toLowerCase();
        if (f.contains(";") || f.contains("--") || f.matches(".*\\b(insert|update|delete|drop|alter|grant|truncate)\\b.*"))
            throw ApiException.bad("Filter may only be a boolean WHERE expression");
    }

    static String q(String ident) {
        if (!ident.matches("[A-Za-z0-9_]+")) throw ApiException.bad("Illegal identifier: " + ident);
        return "\"" + ident + "\"";
    }

    static String q(String schema, String table) {
        return schema == null || schema.isBlank() ? q(table) : q(schema) + "." + q(table);
    }

    static String q(Connection connection, String ident) throws SQLException {
        if (ident == null || !ident.matches("[A-Za-z0-9_$#]+")) throw ApiException.bad("Illegal identifier: " + ident);
        String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        String normalized = product.contains("oracle") || product.contains("db2")
                ? ident.toUpperCase(Locale.ROOT) : ident;
        if (product.contains("mysql") || product.contains("mariadb")) return "`" + normalized + "`";
        if (product.contains("sql server") || product.contains("microsoft")) return "[" + normalized + "]";
        return "\"" + normalized + "\"";
    }

    static String q(Connection connection, String schema, String table) throws SQLException {
        return schema == null || schema.isBlank() ? q(connection, table)
                : q(connection, schema) + "." + q(connection, table);
    }

    private static String metadataIdentifier(Connection connection, String identifier) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        if (metadata.storesUpperCaseIdentifiers()) return identifier.toUpperCase(Locale.ROOT);
        if (metadata.storesLowerCaseIdentifiers()) return identifier.toLowerCase(Locale.ROOT);
        return identifier;
    }

    private static int keyChunkSize(Connection connection) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        if (product.contains("oracle") || product.contains("db2")) return 900;
        if (product.contains("sql server") || product.contains("microsoft")) return 1_800;
        return KEY_CHUNK_SIZE;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}

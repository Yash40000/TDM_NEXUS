package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.provision.CoordinatedKeyManifestRegistry;
import io.forgetdm.provision.ProvisioningService;
import io.forgetdm.subset.SubsetService;
import io.forgetdm.vault.MaskingSecretResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Coordinated cross-application extraction for a multi-application Business Entity.
 *
 * <p>Before any application job is submitted, the root application selects its business entities once (driver
 * table, approved filter, row limit). Their key values are pushed through every enabled cross-application
 * relationship into the linked applications, whose own closures run from those values. Keys that come back the
 * other way (a linked row that references a parent in an earlier application) are pushed again until nothing new
 * is selected. The resulting per-application plans are frozen in the {@link CoordinatedKeyManifestRegistry}; each
 * job loads its frozen plan instead of choosing its own driver rows.</p>
 *
 * <p>Linked key columns also receive one masking salt per cross-application key group, so a masked customer id in
 * core banking equals the masked id in cards.</p>
 */
@Service
public class CrossApplicationKeyCoordinator {

    /** How a run was coordinated. */
    public enum Mode { NOT_APPLICABLE, SALTS_ONLY, KEYS }

    /** One application (DataScope slice) of the run. {@code spec} is the job spec, mutated in place. */
    public record Unit(String sliceKey, Long datasetId, String label, Map<String, Object> spec, boolean inPlace) {}

    /** Result: mode, the frozen manifest id (KEYS only) and non-sensitive evidence for the execution record. */
    public record Outcome(Mode mode, String manifestId, Map<String, Object> evidence) {}

    /** Planning seam: production uses {@link ProvisioningService}; tests supply their own. */
    public interface ApplicationPlanner {
        SubsetService.SubsetPlan plan(Long datasetId, JsonNode spec, List<SubsetService.SeedKeys> seeds);

        /** Extend an already planned application with new linked values only. */
        SubsetService.SubsetPlan extend(Long datasetId, JsonNode spec, SubsetService.SubsetPlan base,
                                        List<SubsetService.SeedKeys> newSeeds);

        Set<String> columnValues(Long datasetId, JsonNode spec, SubsetService.SubsetPlan plan, String table, String column);
    }

    static final int MAX_PASSES = 12;

    private final ApplicationPlanner planner;
    private final CoordinatedKeyManifestRegistry registry;
    private final MaskingSecretResolver secrets;
    private final String fixedSecret;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Autowired
    public CrossApplicationKeyCoordinator(ProvisioningService provisioning,
                                          CoordinatedKeyManifestRegistry registry,
                                          MaskingSecretResolver secrets) {
        this(new ApplicationPlanner() {
            @Override
            public SubsetService.SubsetPlan plan(Long datasetId, JsonNode spec, List<SubsetService.SeedKeys> seeds) {
                return provisioning.planCoordinatedDataScope(datasetId, spec, seeds);
            }

            @Override
            public SubsetService.SubsetPlan extend(Long datasetId, JsonNode spec, SubsetService.SubsetPlan base,
                                                   List<SubsetService.SeedKeys> newSeeds) {
                return provisioning.extendCoordinatedDataScope(datasetId, spec, base, newSeeds);
            }

            @Override
            public Set<String> columnValues(Long datasetId, JsonNode spec, SubsetService.SubsetPlan plan,
                                            String table, String column) {
                return provisioning.coordinatedColumnValues(datasetId, spec, plan, table, column);
            }
        }, registry, secrets, null);
    }

    CrossApplicationKeyCoordinator(ApplicationPlanner planner, CoordinatedKeyManifestRegistry registry,
                                   MaskingSecretResolver secrets, String fixedSecret) {
        this.planner = planner;
        this.registry = registry;
        this.secrets = secrets;
        this.fixedSecret = fixedSecret;
    }

    /**
     * Coordinate one run. Mutates each unit's {@code spec}: adds {@code coordinatedKeySalts}, and in KEYS mode
     * {@code coordinatedKeyManifest}; linked applications lose their own row limit and exact-root assertion.
     *
     * @param rootApp    architecture application id of the root table
     * @param appToUnit  architecture application id → unit slice key
     * @param units      relational applications of this run, in launch order
     * @param links      frozen architecture relationships
     * @param fieldRules frozen, resolved field rules
     * @throws ApiException (conflict) when the run cannot be coordinated safely; nothing has been submitted yet
     */
    public Outcome coordinate(String rootApp, Map<String, String> appToUnit, List<Unit> units,
                              List<CrossApplicationTopology.Link> links, List<Map<String, Object>> fieldRules) {
        Map<String, Unit> bySlice = new LinkedHashMap<>();
        for (Unit unit : units == null ? List.<Unit>of() : units) bySlice.put(unit.sliceKey(), unit);
        Map<String, String> labels = new LinkedHashMap<>();
        bySlice.forEach((k, u) -> labels.put(k, u.label() == null ? k : u.label()));

        CrossApplicationTopology.Analysis analysis =
                CrossApplicationTopology.analyze(rootApp, appToUnit, bySlice.keySet(), links, labels);
        if (!analysis.crossApplication() || !analysis.linked()) {
            return new Outcome(Mode.NOT_APPLICABLE, null, Map.of());
        }
        if (!analysis.ready()) {
            throw ApiException.conflict("Cross-application extraction cannot be coordinated: "
                    + String.join(" ", analysis.blockers()));
        }
        List<String> conflicts = CrossApplicationTopology.maskingConflicts(analysis.crossLinks(), fieldRules);
        if (!conflicts.isEmpty()) {
            throw ApiException.conflict("Cross-application keys are transformed inconsistently: "
                    + String.join(" ", conflicts));
        }
        Map<String, Map<String, String>> salts =
                CrossApplicationTopology.keySalts(appToUnit, bySlice.keySet(), links);
        for (Unit unit : bySlice.values()) {
            unit.spec().put("coordinatedKeySalts", salts.getOrDefault(unit.sliceKey(), Map.of()));
        }

        long inPlace = bySlice.values().stream().filter(Unit::inPlace).count();
        if (inPlace > 0 && inPlace < bySlice.size()) {
            throw ApiException.conflict("This linked entity mixes in-place masking with copy/subset routes. Key "
                    + "coordination needs every application on a copy/subset route, or every application in place "
                    + "on whole tables.");
        }
        if (inPlace > 0) {
            for (Unit unit : bySlice.values()) unit.spec().put("coordinatedInPlaceFullTableOnly", true);
            Map<String, Object> evidence = baseEvidence(Mode.SALTS_ONLY, analysis, labels, salts);
            evidence.put("message", "All applications are masked in place on whole tables; linked key columns share "
                    + "one masking salt per cross-application key group.");
            return new Outcome(Mode.SALTS_ONLY, null, evidence);
        }
        return coordinateKeys(analysis, bySlice, labels, salts, appToUnit);
    }

    private Outcome coordinateKeys(CrossApplicationTopology.Analysis analysis, Map<String, Unit> bySlice,
                                   Map<String, String> labels, Map<String, Map<String, String>> salts,
                                   Map<String, String> appToUnit) {
        Map<String, String> appIndex = new LinkedHashMap<>();
        appToUnit.forEach((app, unit) -> { if (app != null && unit != null) appIndex.put(app.toLowerCase(java.util.Locale.ROOT), unit); });
        String secret = secret();
        Map<String, JsonNode> specs = new LinkedHashMap<>();
        bySlice.forEach((k, u) -> specs.put(k, json.valueToTree(u.spec())));

        Map<String, SubsetService.SubsetPlan> plans = new LinkedHashMap<>();
        Map<String, LinkedHashMap<String, LinkedHashSet<String>>> seeds = new LinkedHashMap<>();
        Map<String, String> seedOrigins = new LinkedHashMap<>();

        String rootSlice = analysis.rootUnit();
        Unit root = bySlice.get(rootSlice);
        SubsetService.SubsetPlan rootPlan = planner.plan(root.datasetId(), specs.get(rootSlice), List.of());
        SubsetService.TableSlice driver = findSlice(rootPlan, rootPlan.driverTable);
        if (driver == null || driver.keyless()) {
            throw ApiException.conflict("The root table " + rootPlan.driverTable + " in " + labels.get(rootSlice)
                    + " has no primary key, so its selected business entities cannot be passed to linked applications.");
        }
        plans.put(rootSlice, rootPlan);
        seeds.computeIfAbsent(rootSlice, k -> new LinkedHashMap<>())
                .put(seedKey(driver.table(), driver.pkColumn()), new LinkedHashSet<>(driver.pkValues()));
        seedOrigins.put(rootSlice + "|" + seedKey(driver.table(), driver.pkColumn()), "root selection");

        // Propagate to a fixpoint. Each pass reads linked values only for rows that have not been propagated along
        // that link yet, and extends an already planned application with the new values only.
        int passes = 0;
        Map<String, Integer> edgeValueCounts = new LinkedHashMap<>();
        List<CrossApplicationTopology.Propagation> propagations = analysis.propagations();
        List<Set<String>> propagatedKeys = new ArrayList<>();
        for (int i = 0; i < propagations.size(); i++) propagatedKeys.add(new java.util.HashSet<>());
        while (true) {
            if (++passes > MAX_PASSES) {
                throw ApiException.conflict("Cross-application key propagation did not settle after " + MAX_PASSES
                        + " passes. Review cycles between applications or turn off Q1/Q2 on relationships that "
                        + "keep pulling in more records.");
            }
            Map<String, LinkedHashMap<String, LinkedHashSet<String>>> fresh = new LinkedHashMap<>();
            for (int i = 0; i < propagations.size(); i++) {
                CrossApplicationTopology.Propagation p = propagations.get(i);
                SubsetService.SubsetPlan from = plans.get(p.fromUnit());
                if (from == null) continue;
                Set<String> values = Set.of();
                SubsetService.TableSlice source = findSlice(from, p.fromTable());
                if (source != null && !source.keyless()) {
                    Set<String> done = propagatedKeys.get(i);
                    LinkedHashSet<String> delta = new LinkedHashSet<>();
                    for (String key : source.pkValues()) if (!done.contains(key)) delta.add(key);
                    if (!delta.isEmpty()) {
                        SubsetService.SubsetPlan newRows = new SubsetService.SubsetPlan();
                        newRows.slices.put(source.table(), SubsetService.TableSlice.keyed(source.table(), source.pkColumn(), delta));
                        values = planner.columnValues(bySlice.get(p.fromUnit()).datasetId(), specs.get(p.fromUnit()),
                                newRows, source.table(), p.fromColumn());
                        done.addAll(delta);
                    }
                }
                String key = seedKey(p.toTable(), p.toColumn());
                LinkedHashSet<String> target = seeds.computeIfAbsent(p.toUnit(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(key, k -> new LinkedHashSet<>());
                seedOrigins.putIfAbsent(p.toUnit() + "|" + key, labels.get(p.fromUnit()) + "." + p.fromTable()
                        + "." + p.fromColumn());
                LinkedHashSet<String> added = new LinkedHashSet<>();
                for (String value : values) if (target.add(value)) added.add(value);
                edgeValueCounts.merge(edgeKey(p), target.size(), Math::max);
                if (!added.isEmpty()) {
                    fresh.computeIfAbsent(p.toUnit(), k -> new LinkedHashMap<>())
                            .computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(added);
                } else if (!plans.containsKey(p.toUnit())) {
                    fresh.computeIfAbsent(p.toUnit(), k -> new LinkedHashMap<>());
                }
            }
            if (fresh.isEmpty()) break;
            for (Map.Entry<String, LinkedHashMap<String, LinkedHashSet<String>>> entry : fresh.entrySet()) {
                String slice = entry.getKey();
                Unit unit = bySlice.get(slice);
                SubsetService.SubsetPlan existing = plans.get(slice);
                if (existing == null) {
                    plans.put(slice, planner.plan(unit.datasetId(), specs.get(slice),
                            seedList(slice, seeds.getOrDefault(slice, new LinkedHashMap<>()), seedOrigins)));
                } else if (!entry.getValue().isEmpty()) {
                    plans.put(slice, planner.extend(unit.datasetId(), specs.get(slice), existing,
                            seedList(slice, entry.getValue(), seedOrigins)));
                }
            }
        }

        // Coverage: after propagation, every linked child value should have its parent in the delivered data.
        for (CrossApplicationTopology.Link link : analysis.crossLinks()) {
            if ("SAME_AS".equalsIgnoreCase(link.kind())) continue;
            String parentSlice = link.parentApp() == null ? null : appIndex.get(link.parentApp().toLowerCase(java.util.Locale.ROOT));
            String childSlice = link.childApp() == null ? null : appIndex.get(link.childApp().toLowerCase(java.util.Locale.ROOT));
            if (parentSlice == null || childSlice == null || !plans.containsKey(parentSlice)
                    || !plans.containsKey(childSlice)) continue;
            Set<String> childValues = planner.columnValues(bySlice.get(childSlice).datasetId(), specs.get(childSlice),
                    plans.get(childSlice), link.childTable(), link.childColumn());
            if (childValues.isEmpty()) continue;
            Set<String> parentValues = planner.columnValues(bySlice.get(parentSlice).datasetId(), specs.get(parentSlice),
                    plans.get(parentSlice), link.parentTable(), link.parentColumn());
            long missing = childValues.stream().filter(v -> !parentValues.contains(v)).count();
            if (missing > 0) {
                String warning = missing + " value(s) of " + labels.get(childSlice) + "." + link.childTable() + "."
                        + link.childColumn() + " have no matching " + labels.get(parentSlice) + "." + link.parentTable()
                        + "." + link.parentColumn() + " row in the delivered data (orphans in the source, or Q1 is off "
                        + "on relationship " + link.relationshipId() + ").";
                if (!plans.get(childSlice).warnings.contains(warning)) plans.get(childSlice).warnings.add(warning);
            }
        }

        // Apply the jobs' own completeness gates now, before anything is submitted, so one application cannot load
        // data while another later refuses the same frozen selection.
        int rootSelected = driver.pkValues().size();
        SubsetService.TableSlice rootDriverAfter = findSlice(plans.get(rootSlice), driver.table());
        int rootDelivered = rootDriverAfter == null ? 0 : rootDriverAfter.pkValues().size();
        Map<String, Object> rootSpec = root.spec();
        long requestedRoots = rootSpec.get("maxDriverRows") instanceof Number n ? n.longValue() : 0L;
        if (Boolean.TRUE.equals(rootSpec.get("requireExactRootRows")) && requestedRoots > 0) {
            if (rootSelected != requestedRoots) {
                throw ApiException.conflict("Approved requirement requested exactly " + requestedRoots + " root records from "
                        + driver.table() + ", but only " + rootSelected + " matched the governed criteria. Nothing was "
                        + "submitted; broaden the approved criteria or lower the requested count.");
            }
            if (rootDelivered != requestedRoots) {
                throw ApiException.conflict("Approved requirement requested exactly " + requestedRoots + " root records from "
                        + driver.table() + ", but following the links between applications delivers " + rootDelivered
                        + " (records in linked applications reference more root records). Nothing was submitted; narrow "
                        + "the criteria or turn off Q1 on the relationships that pull in extra root records.");
            }
        }
        List<String> incomplete = new ArrayList<>();
        for (Map.Entry<String, SubsetService.SubsetPlan> entry : plans.entrySet()) {
            Unit unit = bySlice.get(entry.getKey());
            if (!Boolean.TRUE.equals(unit.spec().get("requireCompleteTraversal")) || entry.getValue().warnings.isEmpty()) continue;
            incomplete.add(labels.get(entry.getKey()) + ": " + String.join(" ", entry.getValue().warnings));
        }
        if (!incomplete.isEmpty()) {
            throw ApiException.conflict("The linked selection is incomplete, so nothing was submitted. "
                    + String.join(" ", incomplete));
        }

        String manifestId = "ckm-" + UUID.randomUUID();
        Map<String, String> digests = new LinkedHashMap<>();
        plans.forEach((slice, plan) -> digests.put(slice, CoordinatedKeyManifestRegistry.planDigest(secret, plan)));
        Map<String, Object> evidence = baseEvidence(Mode.KEYS, analysis, labels, salts);
        evidence.put("manifestId", manifestId);
        evidence.put("passes", passes);
        evidence.put("rootRecordsSelected", rootSelected);
        evidence.put("rootRecordsDelivered", rootDelivered);
        List<Map<String, Object>> applications = new ArrayList<>();
        for (Map.Entry<String, SubsetService.SubsetPlan> entry : plans.entrySet()) {
            String slice = entry.getKey();
            SubsetService.SubsetPlan plan = entry.getValue();
            Map<String, Object> app = new LinkedHashMap<>();
            app.put("sliceKey", slice);
            app.put("label", labels.get(slice));
            app.put("role", slice.equals(rootSlice) ? "ROOT" : "LINKED");
            app.put("plannedRows", plan.totalRows);
            app.put("tables", new LinkedHashMap<>(plan.rowCounts));
            List<Map<String, Object>> seedEvidence = new ArrayList<>();
            seeds.getOrDefault(slice, new LinkedHashMap<>()).forEach((key, values) -> {
                String[] parts = key.split("\u001f", 2);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("table", parts[0]);
                row.put("column", parts[1]);
                row.put("origin", seedOrigins.get(slice + "|" + key));
                row.put("valueCount", values.size());
                row.put("valuesDigest", CoordinatedKeyManifestRegistry.valuesDigest(secret, values));
                seedEvidence.add(row);
            });
            app.put("seeds", seedEvidence);
            app.put("planDigest", digests.get(slice));
            app.put("warnings", List.copyOf(plan.warnings));
            applications.add(app);
        }
        evidence.put("applications", applications);
        List<Map<String, Object>> edges = new ArrayList<>();
        edgeValueCounts.forEach((edge, count) -> edges.add(Map.of("propagation", edge, "valueCount", count)));
        evidence.put("propagations", edges);
        String manifestHash = sha256(canonical(evidence));
        evidence.put("manifestHash", manifestHash);

        registry.register(manifestId, plans, digests);
        for (Unit unit : bySlice.values()) {
            String slice = unit.sliceKey();
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("manifestId", manifestId);
            ref.put("sliceKey", slice);
            ref.put("planDigest", digests.get(slice));
            ref.put("manifestHash", manifestHash);
            ref.put("role", slice.equals(rootSlice) ? "ROOT" : "LINKED");
            unit.spec().put("coordinatedKeyManifest", ref);
            if (!slice.equals(rootSlice)) {
                // Linked applications deliver whatever the root selection implies; their own limit and exact-count
                // assertion no longer apply.
                unit.spec().put("maxDriverRows", 0);
                unit.spec().remove("requireExactRootRows");
            }
        }
        return new Outcome(Mode.KEYS, manifestId, evidence);
    }

    private Map<String, Object> baseEvidence(Mode mode, CrossApplicationTopology.Analysis analysis,
                                             Map<String, String> labels, Map<String, Map<String, String>> salts) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("mode", mode.name());
        evidence.put("rootApplication", labels.get(analysis.rootUnit()));
        evidence.put("applicationOrder", analysis.order().stream().map(u -> labels.getOrDefault(u, u)).toList());
        evidence.put("linkedRelationships", analysis.crossLinks().stream()
                .map(CrossApplicationTopology.Link::relationshipId).filter(Objects::nonNull).toList());
        int saltedColumns = salts.values().stream().mapToInt(Map::size).sum();
        evidence.put("sharedSaltColumns", saltedColumns);
        evidence.put("notes", analysis.notes());
        return evidence;
    }

    private static List<SubsetService.SeedKeys> seedList(String slice, Map<String, LinkedHashSet<String>> values,
                                                        Map<String, String> origins) {
        List<SubsetService.SeedKeys> out = new ArrayList<>();
        values.forEach((key, set) -> {
            String[] parts = key.split("\u001f", 2);
            out.add(new SubsetService.SeedKeys(parts[0], parts[1], set, origins.get(slice + "|" + key)));
        });
        return out;
    }

    private static SubsetService.TableSlice findSlice(SubsetService.SubsetPlan plan, String table) {
        if (plan == null || table == null) return null;
        SubsetService.TableSlice slice = plan.slices.get(table);
        if (slice != null) return slice;
        for (Map.Entry<String, SubsetService.TableSlice> e : plan.slices.entrySet()) {
            if (e.getKey().equalsIgnoreCase(table)) return e.getValue();
        }
        return null;
    }

    private static String seedKey(String table, String column) {
        return table + "\u001f" + column;
    }

    private static String edgeKey(CrossApplicationTopology.Propagation p) {
        return (p.link().relationshipId() == null ? "" : p.link().relationshipId() + ":")
                + (p.parentToChild() ? "parent->child" : "child->parent");
    }

    private String secret() {
        if (fixedSecret != null) return fixedSecret;
        try {
            return secrets == null ? null : secrets.resolve().secret();
        } catch (RuntimeException e) {
            throw ApiException.conflict("The masking secret could not be read, so the coordinated key manifest "
                    + "cannot be sealed: " + e.getMessage());
        }
    }

    private String canonical(Object value) {
        try {
            return json.writer()
                    .with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

package io.forgetdm.businessentity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure analysis of how keys flow between the applications of a published Entity Architecture.
 *
 * <p>An application is executed as its own DataScope ("unit"). A relationship whose parent and child sit in
 * different units is a cross-application link. This class decides, without touching any database:</p>
 * <ul>
 *   <li>in which directions each link may carry keys (parent → child when Q2 is on, child → parent when Q1 is on,
 *       both for {@code SAME_AS}, child → parent only for {@code REFERENCE});</li>
 *   <li>whether every unit in the run can be reached from the root application (unreachable units would select
 *       their own unrelated rows, so they block a coordinated run);</li>
 *   <li>which links cannot be coordinated yet (composite keys, identity-crosswalk translation);</li>
 *   <li>one masking salt per cross-application key group, so linked keys mask to the same value in every
 *       application;</li>
 *   <li>whether both sides of each link are masked the same way.</li>
 * </ul>
 */
public final class CrossApplicationTopology {

    private CrossApplicationTopology() {}

    /** One relationship from the architecture, reduced to what coordination needs. */
    public record Link(String relationshipId, String kind, String source, String preference, boolean enabled,
                       String parentApp, String parentTable, String parentColumn,
                       String childApp, String childTable, String childColumn,
                       boolean q1, boolean q2) {

        boolean active() {
            return enabled && !"NONE".equalsIgnoreCase(preference);
        }

        boolean composite() {
            return (parentColumn != null && parentColumn.contains(",")) || (childColumn != null && childColumn.contains(","));
        }

        String describe() {
            return (relationshipId == null ? "" : relationshipId + " (")
                    + parentApp + "." + parentTable + "." + parentColumn + " -> "
                    + childApp + "." + childTable + "." + childColumn
                    + (relationshipId == null ? "" : ")");
        }
    }

    /** One direction in which a cross-application link carries keys. */
    public record Propagation(Link link, String fromUnit, String fromTable, String fromColumn,
                              String toUnit, String toTable, String toColumn, boolean parentToChild) {}

    /** Result of {@link #analyze}. {@code ready()} is false when coordination must not run. */
    public record Analysis(String rootUnit, boolean crossApplication, List<String> order,
                           List<Propagation> propagations, List<Link> crossLinks,
                           Set<String> unreachable, List<String> blockers, List<String> notes) {
        public boolean ready() {
            return blockers.isEmpty();
        }

        /** True when there is at least one active link between two different units of the run. */
        public boolean linked() {
            return !crossLinks.isEmpty();
        }
    }

    // ------------------------------------------------------------------ inputs

    /** Links from the frozen plan's {@code relationships} list (JSON maps). */
    public static List<Link> linksFromMaps(Collection<Map<String, Object>> relationships) {
        List<Link> out = new ArrayList<>();
        if (relationships == null) return out;
        for (Map<String, Object> r : relationships) {
            if (r == null) continue;
            out.add(new Link(text(r.get("id")), upper(text(r.get("kind")), "PARENT_CHILD"),
                    upper(text(r.get("source")), "ENTITY_ARCHITECTURE"), upper(text(r.get("preference")), "AUTO"),
                    bool(r.get("enabled"), true),
                    text(r.get("parentSliceId")), text(r.get("parentTable")), text(r.get("parentColumn")),
                    text(r.get("childSliceId")), text(r.get("childTable")), text(r.get("childColumn")),
                    bool(r.get("q1"), true), bool(r.get("q2"), true)));
        }
        return out;
    }

    /** Links from a typed architecture workspace. */
    public static List<Link> linksFromRecords(Collection<EntityArchitectureService.Relationship> relationships) {
        List<Link> out = new ArrayList<>();
        if (relationships == null) return out;
        for (EntityArchitectureService.Relationship r : relationships) {
            if (r == null) continue;
            out.add(new Link(r.id(), upper(r.kind(), "PARENT_CHILD"), upper(r.source(), "ENTITY_ARCHITECTURE"),
                    upper(r.preference(), "AUTO"), r.enabled() == null || r.enabled(),
                    r.parentSliceId(), r.parentTable(), r.parentColumn(),
                    r.childSliceId(), r.childTable(), r.childColumn(),
                    r.q1() == null || r.q1(), r.q2() == null || r.q2()));
        }
        return out;
    }

    // ------------------------------------------------------------------ reachability

    /**
     * @param rootApp    architecture application id of the root table
     * @param appToUnit  architecture application id → execution unit (DataScope slice) key
     * @param units      units that take part in this run, in launch order
     * @param links      architecture relationships
     * @param unitLabels unit key → human label for messages (optional)
     */
    public static Analysis analyze(String rootApp, Map<String, String> appToUnit, Collection<String> units,
                                   List<Link> links, Map<String, String> unitLabels) {
        Map<String, String> appIndex = lowerKeys(appToUnit);
        LinkedHashSet<String> runUnits = new LinkedHashSet<>(units == null ? List.of() : units);
        Map<String, String> labels = unitLabels == null ? Map.of() : unitLabels;
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String rootUnit = rootApp == null ? null : appIndex.get(rootApp.toLowerCase(Locale.ROOT));
        boolean crossApplication = runUnits.size() > 1;

        List<Link> crossLinks = new ArrayList<>();
        List<Propagation> propagations = new ArrayList<>();
        for (Link link : links == null ? List.<Link>of() : links) {
            if (link == null || !link.active()) continue;
            String parentUnit = unitOf(appIndex, link.parentApp());
            String childUnit = unitOf(appIndex, link.childApp());
            if (parentUnit == null || childUnit == null || Objects.equals(parentUnit, childUnit)) continue;
            if (!runUnits.contains(parentUnit) || !runUnits.contains(childUnit)) {
                notes.add("Relationship " + link.describe() + " links to an application outside this relational run "
                        + "(for example a mainframe dataset); it is not key-coordinated.");
                continue;
            }
            crossLinks.add(link);
            if (link.composite()) {
                blockers.add("Relationship " + link.describe() + " links composite keys across applications. "
                        + "Coordinated extraction supports single-column cross-application keys.");
                continue;
            }
            if ("ENTITY_CROSSWALK".equalsIgnoreCase(link.source())) {
                blockers.add("Relationship " + link.describe() + " needs identity-crosswalk translation, which is not "
                        + "enabled for coordinated extraction yet. Link matching key columns directly.");
                continue;
            }
            boolean down = switch (link.kind()) {
                case "SAME_AS" -> true;
                case "REFERENCE" -> false;
                default -> link.q2();
            };
            boolean up = switch (link.kind()) {
                case "SAME_AS", "REFERENCE" -> true;
                default -> link.q1();
            };
            if (down) propagations.add(new Propagation(link, parentUnit, link.parentTable(), link.parentColumn(),
                    childUnit, link.childTable(), link.childColumn(), true));
            if (up) propagations.add(new Propagation(link, childUnit, link.childTable(), link.childColumn(),
                    parentUnit, link.parentTable(), link.parentColumn(), false));
            if (!down && !up) notes.add("Relationship " + link.describe() + " has Q1 and Q2 off; it carries no keys.");
        }

        List<String> order = new ArrayList<>();
        Set<String> unreachable = new LinkedHashSet<>();
        if (!crossApplication) {
            return new Analysis(rootUnit, false, rootUnit == null ? List.of() : List.of(rootUnit),
                    List.of(), List.copyOf(crossLinks), Set.of(), List.copyOf(blockers), List.copyOf(notes));
        }
        if (rootUnit == null || !runUnits.contains(rootUnit)) {
            blockers.add("The architecture root application is not part of this relational run, so no application "
                    + "can decide which business entities are in scope.");
            unreachable.addAll(runUnits);
        } else {
            Map<String, List<Propagation>> outgoing = new LinkedHashMap<>();
            for (Propagation p : propagations) outgoing.computeIfAbsent(p.fromUnit(), k -> new ArrayList<>()).add(p);
            Deque<String> queue = new ArrayDeque<>();
            Set<String> seen = new HashSet<>();
            queue.add(rootUnit);
            seen.add(rootUnit);
            while (!queue.isEmpty()) {
                String unit = queue.removeFirst();
                order.add(unit);
                for (Propagation p : outgoing.getOrDefault(unit, List.of())) {
                    if (seen.add(p.toUnit())) queue.addLast(p.toUnit());
                }
            }
            for (String unit : runUnits) if (!seen.contains(unit)) unreachable.add(unit);
            if (!unreachable.isEmpty()) {
                List<String> names = unreachable.stream().map(u -> labels.getOrDefault(u, u)).toList();
                blockers.add("Application(s) " + String.join(", ", names) + " have no enabled cross-application "
                        + "relationship path from the root application " + labels.getOrDefault(rootUnit, rootUnit)
                        + ". Each would select its own unrelated rows. Link them to the root entity (with Q1/Q2 on) "
                        + "or leave them out of this run.");
            }
        }
        // Stable propagation order: by the BFS position of the unit that sends the keys.
        Map<String, Integer> rank = new HashMap<>();
        for (int i = 0; i < order.size(); i++) rank.put(order.get(i), i);
        List<Propagation> ordered = new ArrayList<>(propagations);
        ordered.sort((a, b) -> Integer.compare(rank.getOrDefault(a.fromUnit(), Integer.MAX_VALUE),
                rank.getOrDefault(b.fromUnit(), Integer.MAX_VALUE)));
        return new Analysis(rootUnit, true, List.copyOf(order), List.copyOf(ordered), List.copyOf(crossLinks),
                Set.copyOf(unreachable), List.copyOf(blockers), List.copyOf(notes));
    }

    // ------------------------------------------------------------------ salts

    /**
     * One masking salt per key group that spans applications. Every active relationship whose two ends belong to
     * units of this run is unioned (composite keys pair columns by position). Groups that contain at least one
     * cross-application link get the salt {@code ri:x:<representative>}. Nodes are named by architecture
     * application id, table and column, and the representative is the smallest node name, so the salt stays the
     * same across runs, target routes and relationship order.
     *
     * @return unit → ({@code table.column} lower-cased → salt). Units without linked keys are absent.
     */
    public static Map<String, Map<String, String>> keySalts(Map<String, String> appToUnit, Collection<String> units,
                                                             List<Link> links) {
        Map<String, String> appIndex = lowerKeys(appToUnit);
        Set<String> runUnits = new HashSet<>(units == null ? List.of() : units);
        Map<String, String> parent = new HashMap<>();
        Map<String, String> nodeUnit = new HashMap<>();
        Set<String> crossNodes = new HashSet<>();
        for (Link link : links == null ? List.<Link>of() : links) {
            if (link == null || !link.active()) continue;
            String pu = unitOf(appIndex, link.parentApp());
            String cu = unitOf(appIndex, link.childApp());
            if (pu == null || cu == null || !runUnits.contains(pu) || !runUnits.contains(cu)) continue;
            List<String> pcs = columns(link.parentColumn());
            List<String> ccs = columns(link.childColumn());
            for (int i = 0; i < Math.min(pcs.size(), ccs.size()); i++) {
                String a = node(link.parentApp(), link.parentTable(), pcs.get(i));
                String b = node(link.childApp(), link.childTable(), ccs.get(i));
                nodeUnit.put(a, pu);
                nodeUnit.put(b, cu);
                union(parent, a, b);
                if (!pu.equals(cu)) { crossNodes.add(a); crossNodes.add(b); }
            }
        }
        Set<String> crossRoots = new HashSet<>();
        for (String n : crossNodes) crossRoots.add(find(parent, n));
        Map<String, Map<String, String>> out = new TreeMap<>();
        for (String n : new ArrayList<>(parent.keySet())) {
            String root = find(parent, n);
            if (!crossRoots.contains(root)) continue;
            String unit = nodeUnit.get(n);
            out.computeIfAbsent(unit, k -> new TreeMap<>()).put(n.substring(n.indexOf('|') + 1), "ri:x:" + root);
        }
        return out;
    }

    // ------------------------------------------------------------------ masking compatibility

    /**
     * Cross-application links whose two ends are not transformed identically. Masking one side and not the other,
     * or using different functions or parameters, makes the delivered keys stop matching.
     *
     * @param fieldRules the frozen plan's resolved field rules (maps with sliceId, table, column, executionAction,
     *                   maskFunction, maskParam1, maskParam2, fieldPath)
     */
    public static List<String> maskingConflicts(List<Link> crossLinks, Collection<Map<String, Object>> fieldRules) {
        List<String> conflicts = new ArrayList<>();
        if (crossLinks == null) return conflicts;
        for (Link link : crossLinks) {
            List<String> pcs = columns(link.parentColumn());
            List<String> ccs = columns(link.childColumn());
            for (int i = 0; i < Math.min(pcs.size(), ccs.size()); i++) {
                String ps = signature(fieldRules, link.parentApp(), link.parentTable(), pcs.get(i));
                String cs = signature(fieldRules, link.childApp(), link.childTable(), ccs.get(i));
                if (!ps.equals(cs)) {
                    conflicts.add("Linked key " + link.parentApp() + "." + link.parentTable() + "." + pcs.get(i)
                            + " is " + ps + " but " + link.childApp() + "." + link.childTable() + "." + ccs.get(i)
                            + " is " + cs + ". Transform both sides with the same action and function (or neither), "
                            + "or the keys stop matching across applications.");
                }
            }
        }
        return conflicts;
    }

    /** Field rules from a typed workspace, in the same map shape the frozen plan stores. */
    public static List<Map<String, Object>> fieldRuleMaps(Collection<EntityArchitectureService.FieldRule> rules) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rules == null) return out;
        for (EntityArchitectureService.FieldRule rule : rules) {
            if (rule == null) continue;
            Map<String, Object> row = new HashMap<>();
            row.put("sliceId", rule.sliceId());
            row.put("table", rule.table());
            row.put("column", rule.column());
            row.put("fieldPath", rule.fieldPath());
            row.put("executionAction", rule.executionAction());
            row.put("maskFunction", rule.maskFunction());
            row.put("maskParam1", rule.maskParam1());
            row.put("maskParam2", rule.maskParam2());
            out.add(row);
        }
        return out;
    }

    private static String signature(Collection<Map<String, Object>> rules, String app, String table, String column) {
        if (rules != null) {
            for (Map<String, Object> rule : rules) {
                if (rule == null) continue;
                if (!same(text(rule.get("sliceId")), app) || !same(text(rule.get("table")), table)
                        || !same(text(rule.get("column")), column)) continue;
                if (text(rule.get("fieldPath")) != null) continue;
                String action = upper(text(rule.get("executionAction")), "PASSTHROUGH");
                if (Set.of("MASK", "LOOKUP").contains(action)) {
                    return action + "/" + upper(text(rule.get("maskFunction")), "?")
                            + paramText(rule.get("maskParam1")) + paramText(rule.get("maskParam2"));
                }
                return action;
            }
        }
        return "PASSTHROUGH";
    }

    // ------------------------------------------------------------------ helpers

    private static String paramText(Object value) {
        String text = text(value);
        return text == null ? "" : "(" + text + ")";
    }

    private static String node(String app, String table, String column) {
        return String.valueOf(app).trim().toLowerCase(Locale.ROOT) + "|" + String.valueOf(table).trim().toLowerCase(Locale.ROOT)
                + "." + String.valueOf(column).trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> columns(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) return out;
        for (String part : value.split(",")) if (!part.isBlank()) out.add(part.trim());
        return out;
    }

    private static String find(Map<String, String> parent, String x) {
        parent.putIfAbsent(x, x);
        String r = x;
        while (!r.equals(parent.get(r))) r = parent.get(r);
        String cur = x;
        while (!cur.equals(r)) { String next = parent.get(cur); parent.put(cur, r); cur = next; }
        return r;
    }

    private static void union(Map<String, String> parent, String a, String b) {
        String ra = find(parent, a), rb = find(parent, b);
        if (ra.equals(rb)) return;
        String root = ra.compareTo(rb) <= 0 ? ra : rb;
        parent.put(root.equals(ra) ? rb : ra, root);
    }

    private static Map<String, String> lowerKeys(Map<String, String> map) {
        Map<String, String> out = new HashMap<>();
        if (map != null) map.forEach((k, v) -> { if (k != null && v != null) out.put(k.toLowerCase(Locale.ROOT), v); });
        return out;
    }

    private static String unitOf(Map<String, String> appIndex, String app) {
        return app == null ? null : appIndex.get(app.toLowerCase(Locale.ROOT));
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && a.equalsIgnoreCase(b.trim());
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() || "null".equals(s) ? null : s;
    }

    private static String upper(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value == null) return fallback;
        if (value instanceof Boolean b) return b;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? fallback : Boolean.parseBoolean(s);
    }
}

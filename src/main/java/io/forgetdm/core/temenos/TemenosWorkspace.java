package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.*;
import org.w3c.dom.*;
import javax.xml.xpath.*;
import java.util.*;

/** Bounded, explicit XML relationship closure. It never infers joins from names or samples. */
public final class TemenosWorkspace {
    public static final Set<String> FUNCTIONS = Set.of("PRESERVE", "FULL_NAME", "FIRST_NAME", "LAST_NAME", "EMAIL", "PHONE", "FIXED", "TOKENIZE", "REDACT", "FORMAT_PRESERVE", "IBAN", "BANK_ACCOUNT");
    public record Field(String name, String selector, String function, String domain, String param1, String param2) {}
    public record Table(String name, String schema, String physical, String key, String payload, String view,
                        String fingerprint, List<Field> fields, Field recordKeyRule) {
        public Table(String name, String schema, String physical, String key, String payload, String view, String fingerprint, List<Field> fields) {
            this(name, schema, physical, key, payload, view, fingerprint, fields, null);
        }
    }
    public record Relation(String parent, String parentField, String child, String childField, boolean q1, boolean q2, boolean required,
                           List<String> parentFields, List<String> childFields, String childValueMode) {
        public Relation(String parent, String parentField, String child, String childField, boolean q1, boolean q2, boolean required) {
            this(parent, parentField, child, childField, q1, q2, required, null, null, "SCALAR");
        }
        public Relation {
            parentFields = parentFields == null ? List.of() : List.copyOf(parentFields);
            childFields = childFields == null ? List.of() : List.copyOf(childFields);
            childValueMode = childValueMode == null || childValueMode.isBlank() ? "SCALAR" : childValueMode;
        }
    }
    /** SCC groups are export units, not proof that target constraints can be deferred. */
    public record LoadPlan(List<String> exportOrder, List<List<String>> cyclicGroups, boolean requiresDeferredConstraints) {}
    public record Definition(String name, Long dataSourceId, List<Table> tables, List<Relation> relationships,
                             String root, String filterField, String operator, String value, int rootLimit) {}
    public record Row(String recid, String xml) {}
    public record Output(String table, String recid, String maskedXml) {}
    public record Result(String status, Map<String, Integer> counts, List<String> loadOrder, List<String> steps,
                         List<Output> records, boolean sourceModified, String coverage, Map<String,String> checks, List<String> warnings) {}
    private TemenosWorkspace() {}
    public static Definition validate(Definition d) {
        if (d == null || d.name() == null || d.name().isBlank() || d.name().length() > 120 || d.dataSourceId() == null)
            throw new IllegalArgumentException("Workspace name and data source are required");
        if (d.tables() == null || d.tables().isEmpty() || d.tables().size() > 10 || d.relationships() == null || d.relationships().size() > 30)
            throw new IllegalArgumentException("Choose 1–10 tables and at most 30 relationships");
        if (d.rootLimit() < 1 || d.rootLimit() > 500)
            throw new IllegalArgumentException("Choose 1–500 driver records and a supported filter operator");
        TemenosFilter.validate(d.operator(), d.value());
        Map<String, Table> tables = new LinkedHashMap<>(); Set<String> physical = new HashSet<>();
        for (Table t : d.tables()) {
            if (t == null) throw new IllegalArgumentException("Missing table");
            for (String id : Arrays.asList(t.name(), t.schema(), t.physical(), t.key(), t.payload())) TemenosViewMappings.identifier(id);
            if (t.key().equals(t.payload()) || tables.put(t.name(), t) != null || !physical.add(t.schema() + "." + t.physical())) throw new IllegalArgumentException("Duplicate table or invalid key/payload columns");
            if (t.fields() == null || t.fields().isEmpty() || t.fields().size() > 100) throw new IllegalArgumentException("Each table needs 1–100 reviewed fields");
            if (t.recordKeyRule() != null) {
                Field keyRule = t.recordKeyRule();
                if (!"RECID".equals(keyRule.name()) || !"$RECID".equals(keyRule.selector())) throw new IllegalArgumentException("Record key rule must describe RECID / $RECID");
                validateKeyRule(keyRule);
            }
            Set<String> names = new HashSet<>(); Set<String> paths = new HashSet<>();
            for (Field f : t.fields()) {
                if (f == null || f.name() == null || !f.name().matches("[A-Za-z][A-Za-z0-9_.-]{0,127}") || f.name().equals("RECID") || !names.add(f.name()) || !paths.add(f.selector())) throw new IllegalArgumentException("Fields require unique names and selectors; RECID is reserved");
                selector(f.selector());
                if (!FUNCTIONS.contains(f.function() == null ? "" : f.function())) throw new IllegalArgumentException("This XML workspace requires a supported standalone masking function");
                if (!"PRESERVE".equals(f.function())) {
                    try { MaskFunction.valueOf(f.function()); } catch (Exception e) { throw new IllegalArgumentException("Choose a supported masking function"); }
                    if (f.domain() == null || f.domain().isBlank() || f.domain().length() > 160) throw new IllegalArgumentException("Masking domain required");
                }
                if (f.param1() != null && f.param1().length() > 500 || f.param2() != null && f.param2().length() > 500) throw new IllegalArgumentException("Masking parameter too long");
            }
        }
        if (!tables.containsKey(d.root())) throw new IllegalArgumentException("Choose a driver table");
        if (!"ALL".equals(d.operator())) field(tables.get(d.root()), d.filterField());
        Set<String> edges = new HashSet<>();
        for (Relation r : d.relationships()) {
            if (r == null || !tables.containsKey(r.parent()) || !tables.containsKey(r.child())) throw new IllegalArgumentException("Relationship endpoints must be included tables");
            List<String> parentFields = parentFields(r), childFields = childFields(r);
            if (parentFields.size() != childFields.size() || parentFields.isEmpty() || parentFields.size() > 8)
                throw new IllegalArgumentException("A relationship requires 1–8 ordered parent/child field pairs");
            if (!Set.of("SCALAR", "EACH_VALUE", "ALIGNED_MV").contains(r.childValueMode())) throw new IllegalArgumentException("Choose SCALAR, EACH_VALUE or ALIGNED_MV relationship semantics");
            if ("EACH_VALUE".equals(r.childValueMode()) && childFields.size() != 1)
                throw new IllegalArgumentException("Composite multivalue associations need an explicit association profile; Cartesian or positional joins are never inferred");
            if ("ALIGNED_MV".equals(r.childValueMode()) && childFields.contains("RECID"))
                throw new IllegalArgumentException("Aligned references require XML m/s coordinates on every child component; scalar RECID broadcasting is not supported");
            if (!edges.add(r.parent()+":"+parentFields+"->"+r.child()+":"+childFields)) throw new IllegalArgumentException("Duplicate relationship");
            for (int i = 0; i < parentFields.size(); i++) {
                Field parent = field(tables.get(r.parent()), parentFields.get(i)), child = field(tables.get(r.child()), childFields.get(i));
                validateKeyRule(parent); validateKeyRule(child);
                if (!sameKeyPolicy(parent, child)) throw new IllegalArgumentException("Relationship endpoints must share PRESERVE or TOKENIZE with the same identity domain and no parameters: " + r.parent() + " → " + r.child());
            }
        }
        return d;
    }
    public static List<String> parentFields(Relation r) { return endpointFields(r.parentField(), r.parentFields()); }
    public static List<String> childFields(Relation r) { return endpointFields(r.childField(), r.childFields()); }
    private static List<String> endpointFields(String legacy, List<String> fields) {
        List<String> result = fields.isEmpty() ? (legacy == null ? List.of() : List.of(legacy)) : fields;
        if (result.stream().anyMatch(name -> name == null || name.isBlank()) || new HashSet<>(result).size() != result.size())
            throw new IllegalArgumentException("Relationship endpoint fields must be distinct non-empty names");
        if (!fields.isEmpty() && legacy != null && !legacy.isBlank() && !legacy.equals(fields.get(0)))
            throw new IllegalArgumentException("Legacy relationship field must match the first explicit endpoint field");
        return result;
    }
    public static Field field(Table t, String name) {
        if ("RECID".equals(name)) return t.recordKeyRule() == null ? new Field("RECID", "$RECID", "PRESERVE", "", null, null) : t.recordKeyRule();
        return t.fields().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown relationship/filter field"));
    }
    private static void validateKeyRule(Field f) {
        if ("PRESERVE".equals(f.function())) return;
        // Avoid short/format-preserving key domains that can collide. Tokens are still
        // collision checked over the entire selected domain before releasing any output.
        if (!"TOKENIZE".equals(f.function()) || f.domain() == null || f.domain().isBlank() || f.domain().length() > 160 || f.param1() != null || f.param2() != null)
            throw new IllegalArgumentException("Relationship / record keys require PRESERVE or TOKENIZE with an explicit domain and no custom parameters");
    }
    private static boolean sameKeyPolicy(Field a, Field b) {
        return Objects.equals(a.function(), b.function()) && ("PRESERVE".equals(a.function()) || Objects.equals(a.domain(), b.domain()));
    }
    public static void selector(String path) {
        if (path == null || !path.matches("/row/c[0-9]+(?:\\[(?:[1-9][0-9]{0,5}|@[ms]='[0-9]{1,6}')])?"))
            throw new IllegalArgumentException("Workspace currently supports exact /row/cN paths, optional occurrence or m/s selector; namespaces need another profile");
    }
    record Occurrence(String multivalue, String subvalue, String value) {}
    record Coordinate(int multivalue, Integer subvalue) {}
    record ValueRow(Row source, Map<String, List<String>> values, Map<String, List<Occurrence>> occurrences) {}
    static ValueRow values(Table t, Row row) {
        Document doc = LogicalXmlMasker.parse(row.xml());
        if (!"row".equals(doc.getDocumentElement().getTagName()) || doc.getDocumentElement().getNamespaceURI() != null) throw new IllegalArgumentException("Unsupported XML record root or namespace");
        Map<String, List<String>> values = new HashMap<>(); values.put("RECID", List.of(row.recid()));
        Map<String, List<Occurrence>> occurrences = new HashMap<>();
        try {
            XPath xpath = XPathFactory.newInstance().newXPath();
            Set<Node> covered = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Field f : t.fields()) {
                var nodes = (NodeList) xpath.evaluate(f.selector(), doc, XPathConstants.NODESET); List<String> texts = new ArrayList<>();
                List<Occurrence> positions = new ArrayList<>();
                for (int i = 0; i < nodes.getLength(); i++) {
                    Node n = nodes.item(i);
                    covered.add(n);
                    for (Node child = n.getFirstChild(); child != null; child = child.getNextSibling()) if (child instanceof Element) throw new IllegalArgumentException("Mapped selector must identify a leaf");
                    texts.add(n.getTextContent());
                    Element element = (Element) n;
                    positions.add(new Occurrence(element.hasAttribute("m") ? element.getAttribute("m") : null,
                            element.hasAttribute("s") ? element.getAttribute("s") : null, n.getTextContent()));
                }
                values.put(f.name(), List.copyOf(texts));
                occurrences.put(f.name(), List.copyOf(positions));
            }
            // Scalar view projections often omit later occurrences. Never export those
            // silently as if the approved dictionary covered the whole payload.
            NodeList elements = doc.getElementsByTagName("*");
            for (int i = 0; i < elements.getLength(); i++) {
                Element element = (Element) elements.item(i);
                if (element == doc.getDocumentElement()) continue;
                if (!covered.contains(element)) throw new IllegalArgumentException("Unmapped XML element in " + t.name() + ": " + element.getTagName() + ". Review every occurrence in the dictionary before extraction.");
                NamedNodeMap attributes = element.getAttributes();
                for (int a = 0; a < attributes.getLength(); a++) {
                    Node attribute = attributes.item(a);
                    if (!Set.of("m", "s").contains(attribute.getNodeName()) || !attribute.getNodeValue().matches("[0-9]{1,6}"))
                        throw new IllegalArgumentException("Unsupported XML field attribute; review a richer dictionary profile");
                }
            }
            var rootAttributes = doc.getDocumentElement().getAttributes();
            for (int a = 0; a < rootAttributes.getLength(); a++)
                if (!"id".equals(rootAttributes.item(a).getNodeName())) throw new IllegalArgumentException("Unsupported XML record attribute; explicit mapping required");
        } catch (XPathExpressionException e) { throw new IllegalArgumentException("Invalid XML selector"); }
        return new ValueRow(row, values, occurrences);
    }
    static String scalar(ValueRow row, String name, boolean required) {
        List<String> values = row.values().get(name);
        if (values == null || values.size() > 1) throw new IllegalArgumentException("Relationship/filter field must be scalar; multivalue associations require an explicit richer profile");
        if (values.isEmpty() || values.get(0).isEmpty()) { if (required) throw new IllegalArgumentException("Required relationship/filter value missing"); return null; }
        return values.get(0);
    }
    /** Lists preserve component boundaries; delimiter concatenation can alias distinct composite keys. */
    record RelationshipKey(List<String> components) { RelationshipKey { components = List.copyOf(components); } }
    static RelationshipKey parentKey(Relation relation, ValueRow row) {
        return new RelationshipKey(parentFields(relation).stream().map(name -> scalar(row, name, true)).toList());
    }
    static List<RelationshipKey> childKeys(Relation relation, ValueRow row, boolean requireValues) {
        List<String> names = childFields(relation);
        if ("ALIGNED_MV".equals(relation.childValueMode())) return alignedKeys(names, row, requireValues);
        if ("EACH_VALUE".equals(relation.childValueMode())) {
            List<String> values = row.values().get(names.get(0));
            if (values == null) throw new IllegalArgumentException("Unknown multivalue relationship field");
            if (requireValues && (values.isEmpty() || values.stream().anyMatch(String::isEmpty)))
                throw new IllegalArgumentException("Required multivalue relationship reference missing");
            return values.stream().filter(value -> !value.isEmpty()).map(value -> new RelationshipKey(List.of(value))).distinct().toList();
        }
        List<String> components = names.stream().map(name -> scalar(row, name, false)).toList();
        long missing = components.stream().filter(Objects::isNull).count();
        if (missing == components.size()) {
            if (requireValues) throw new IllegalArgumentException("Required relationship value missing");
            return List.of();
        }
        if (missing != 0) throw new IllegalArgumentException("Partial composite relationship reference; every component must be present or the entire optional reference empty");
        return List.of(new RelationshipKey(components));
    }
    /** Explicit m/s association: never zip document order, broadcast scalar fields or form a Cartesian product. */
    private static List<RelationshipKey> alignedKeys(List<String> names, ValueRow row, boolean required) {
        List<Map<Coordinate, String>> components = new ArrayList<>();
        Set<Coordinate> coordinates = null;
        for (String name : names) {
            var occurrences = row.occurrences().get(name);
            if (occurrences == null) throw new IllegalArgumentException("Unknown aligned relationship field");
            Map<Coordinate, String> indexed = new LinkedHashMap<>();
            for (Occurrence occurrence : occurrences) {
                if (occurrence.multivalue() == null)
                    throw new IllegalArgumentException("Aligned relationship requires explicit m coordinates on every component; implicit occurrence order is not supported");
                Coordinate coordinate = new Coordinate(Integer.parseInt(occurrence.multivalue()),
                        occurrence.subvalue() == null ? null : Integer.valueOf(occurrence.subvalue()));
                if (indexed.putIfAbsent(coordinate, occurrence.value()) != null)
                    throw new IllegalArgumentException("Duplicate m/s coordinate in an aligned relationship field; output withheld");
            }
            if (coordinates == null) coordinates = indexed.keySet();
            else if (!coordinates.equals(indexed.keySet()))
                throw new IllegalArgumentException("Aligned relationship components have different m/s coordinates; missing components and scalar broadcasting are not inferred");
            components.add(indexed);
        }
        if (coordinates == null || coordinates.isEmpty()) {
            if (required) throw new IllegalArgumentException("Required aligned relationship reference missing");
            return List.of();
        }
        Set<RelationshipKey> keys = new LinkedHashSet<>();
        for (Coordinate coordinate : coordinates) {
            List<String> tuple = components.stream().map(component -> component.get(coordinate)).toList();
            long empty = tuple.stream().filter(String::isEmpty).count();
            if (empty == tuple.size() && !required) continue;
            if (empty != 0) throw new IllegalArgumentException("Missing or partial aligned relationship reference; all components must be present at each m/s coordinate");
            keys.add(new RelationshipKey(tuple));
        }
        return List.copyOf(keys);
    }
    static boolean matches(Definition d, ValueRow row) {
        if ("ALL".equals(d.operator())) return true;
        String value = scalar(row, d.filterField(), false);
        return TemenosFilter.matches(d.operator(), d.value(), value);
    }
    public static Result execute(Definition input, Map<String, List<Row>> data, MaskingEngine engine) {
        Definition d = validate(input); Map<String, Table> tables = new LinkedHashMap<>();
        Map<String, LinkedHashMap<String, ValueRow>> rows = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> selected = new LinkedHashMap<>(); int total = 0;
        for (Table t : d.tables()) {
            tables.put(t.name(), t); LinkedHashMap<String, ValueRow> indexed = new LinkedHashMap<>();
            List<Row> source = data.get(t.name());
            if (source == null || source.size() > 1000 || (total += source.size()) > 5000) throw new IllegalArgumentException("Source inventory incomplete or exceeds pilot limits; no truncated extraction is allowed");
            for (Row row : source) {
                if (row == null || row.recid() == null || row.recid().isBlank() || indexed.put(row.recid(), values(t, row)) != null) throw new IllegalArgumentException("Missing or duplicate record key");
            }
            rows.put(t.name(), indexed); selected.put(t.name(), new LinkedHashSet<>());
        }
        for (var entry : rows.get(d.root()).entrySet()) {
            boolean match = matches(d, entry.getValue());
            if (match && selected.get(d.root()).size() < d.rootLimit()) selected.get(d.root()).add(entry.getKey());
        }
        List<Map<RelationshipKey, String>> parentIndexes = new ArrayList<>();
        for (Relation r : d.relationships()) {
            Map<RelationshipKey, String> parents = new HashMap<>();
            for (var entry : rows.get(r.parent()).entrySet()) {
                RelationshipKey key = parentKey(r, entry.getValue());
                if (parents.put(key, entry.getKey()) != null) throw new IllegalArgumentException("Relationship parent field is not unique");
            }
            parentIndexes.add(parents);
        }
        List<String> steps = new ArrayList<>(); steps.add("Driver " + d.root() + ": " + selected.get(d.root()).size() + " records selected; limit applies to driver only");
        boolean changed;
        do {
            changed = false;
            for (int i = 0; i < d.relationships().size(); i++) {
                Relation r = d.relationships().get(i); Map<RelationshipKey,String> parents = parentIndexes.get(i); int q1 = 0, q2 = 0;
                for (var child : rows.get(r.child()).entrySet()) {
                    for (RelationshipKey fk : childKeys(r, child.getValue(), false)) {
                        String parentId = parents.get(fk);
                        if (r.q1() && selected.get(r.child()).contains(child.getKey()) && parentId != null && selected.get(r.parent()).add(parentId)) q1++;
                        if (r.q2() && parentId != null && selected.get(r.parent()).contains(parentId) && selected.get(r.child()).add(child.getKey())) q2++;
                    }
                }
                if (q1 > 0) steps.add("Q1 " + r.child() + " → " + r.parent() + ": included " + q1 + " required parents");
                if (q2 > 0) steps.add("Q2 " + r.parent() + " → " + r.child() + ": included " + q2 + " dependent children");
                changed |= q1 + q2 > 0;
            }
        } while (changed);
        // Disabling Q1 cannot silently produce orphaned output.
        for (int i = 0; i < d.relationships().size(); i++) {
            Relation r = d.relationships().get(i);
            for (String id : selected.get(r.child())) {
                for (RelationshipKey fk : childKeys(r, rows.get(r.child()).get(id), r.required()))
                    if (!selected.get(r.parent()).contains(parentIndexes.get(i).get(fk))) throw new IllegalArgumentException("Subset has an orphan on " + r.child() + " → " + r.parent() + "; enable Q1 or repair the relationship/data");
            }
        }
        Map<String, Integer> counts = new LinkedHashMap<>(); List<Output> output = new ArrayList<>();
        Map<String, Map<String,String>> tokenOwners = new HashMap<>();
        Map<String, LinkedHashMap<String,ValueRow>> maskedRows = new LinkedHashMap<>();
        LoadPlan loadPlan = loadPlan(d);
        for (String table : loadPlan.exportOrder()) {
            Table t = tables.get(table); counts.put(table, selected.get(table).size());
            maskedRows.put(table, new LinkedHashMap<>());
            var rules = t.fields().stream().filter(f -> !"PRESERVE".equals(f.function())).map(f -> new LogicalXmlMasker.Rule(f.name(), f.selector(), f.function(), f.domain(), f.param1(), f.param2(), 0, 5000)).toList();
            for (String id : selected.get(table)) {
                ValueRow original = rows.get(table).get(id);
                String masked = rules.isEmpty() ? original.source().xml() : LogicalXmlMasker.mask(original.source().xml(), rules, Map.of(), engine).xml();
                Field keyRule = field(t, "RECID");
                String outputId = id;
                if ("TOKENIZE".equals(keyRule.function())) {
                    outputId = engine.mask(MaskFunction.TOKENIZE, keyRule.domain(), id, null, null, new MaskContext(1));
                    Document document = LogicalXmlMasker.parse(masked);
                    Element root = document.getDocumentElement();
                    if (root.hasAttribute("id")) {
                        if (!id.equals(root.getAttribute("id"))) throw new IllegalArgumentException("XML row id differs from its physical key; an explicit identity mapping is required");
                        root.setAttribute("id", outputId);
                        masked = LogicalXmlMasker.serialize(document);
                    }
                }
                ValueRow after = values(t, new Row(outputId, masked));
                checkKeyToken(keyRule, id, outputId, tokenOwners);
                for (Field f : t.fields()) {
                    if ("PRESERVE".equals(f.function()) && !Objects.equals(original.values().get(f.name()), after.values().get(f.name())))
                        throw new IllegalArgumentException("Mask changed a preserved field through an overlapping selector: " + f.name());
                }
                for (Relation r : d.relationships()) {
                    Set<String> endpointNames = new LinkedHashSet<>();
                    if (table.equals(r.parent())) endpointNames.addAll(parentFields(r));
                    if (table.equals(r.child())) endpointNames.addAll(childFields(r));
                    for (String name : endpointNames) {
                        Field policy = field(t, name);
                        List<String> beforeValues = original.values().get(name), afterValues = after.values().get(name);
                        if (beforeValues.size() != afterValues.size()) throw new IllegalArgumentException("Mask changed relationship occurrence count");
                        if (!"RECID".equals(name)) {
                            var beforePositions = original.occurrences().get(name);
                            var afterPositions = after.occurrences().get(name);
                            for (int occurrence = 0; occurrence < beforePositions.size(); occurrence++)
                                if (!Objects.equals(beforePositions.get(occurrence).multivalue(), afterPositions.get(occurrence).multivalue())
                                        || !Objects.equals(beforePositions.get(occurrence).subvalue(), afterPositions.get(occurrence).subvalue()))
                                    throw new IllegalArgumentException("Mask changed relationship m/s coordinates");
                        }
                        if ("PRESERVE".equals(policy.function()) && !Objects.equals(beforeValues, afterValues)) throw new IllegalArgumentException("Mask changed a preserved relationship field through an overlapping selector");
                        for (int occurrence = 0; occurrence < beforeValues.size(); occurrence++) {
                            String beforeValue = beforeValues.get(occurrence), afterValue = afterValues.get(occurrence);
                            if (beforeValue.isEmpty()) {
                                if (!afterValue.isEmpty()) throw new IllegalArgumentException("Mask changed an empty relationship reference");
                            } else checkKeyToken(policy, beforeValue, afterValue, tokenOwners);
                        }
                    }
                }
                if (maskedRows.get(table).put(outputId, after) != null) throw new IllegalArgumentException("Masked record key collision; no output released");
                output.add(new Output(table, outputId, masked));
            }
        }
        // Validate again using transformed identifiers, not just the original source joins.
        for (Relation r : d.relationships()) {
            Set<RelationshipKey> parents = new HashSet<>();
            for (ValueRow parent : maskedRows.get(r.parent()).values())
                if (!parents.add(parentKey(r, parent))) throw new IllegalArgumentException("Masked parent key collision; no output released");
            for (ValueRow child : maskedRows.get(r.child()).values()) {
                for (RelationshipKey fk : childKeys(r, child, r.required()))
                    if (!parents.contains(fk)) throw new IllegalArgumentException("Masked relationship validation failed; no output released");
            }
        }
        List<String> warnings = new ArrayList<>();
        if (d.tables().stream().anyMatch(t -> "PRESERVE".equals(field(t,"RECID").function()))) warnings.add("Some physical record IDs are preserved and may contain sensitive identifiers.");
        if (d.tables().stream().anyMatch(t -> "TOKENIZE".equals(field(t,"RECID").function()))) warnings.add("Tokenized identifiers change length/format; validate target capacity and Temenos semantics before any application load.");
        if (d.relationships().isEmpty()) warnings.add("No relationships are declared. External or undeclared dependencies were not checked.");
        if (loadPlan.requiresDeferredConstraints()) {
            warnings.add("Cyclic relationship groups " + loadPlan.cyclicGroups() + " have export order only; a target loader must explicitly validate deferred constraints or a staged load strategy. No parent-first guarantee inside a cycle.");
            steps.add("Cyclic groups " + loadPlan.cyclicGroups() + ": closure and relationships validated; target loading requires an explicit deferred-constraint / staged-load policy.");
        }
        warnings.add("Privacy classification, undeclared dependencies and Temenos application behavior require separate acceptance.");
        Map<String,String> checks = new LinkedHashMap<>();
        checks.put("XML dictionary coverage", "PASSED"); checks.put("Preserved field integrity", "PASSED");
        checks.put("Exported record key uniqueness", "PASSED"); checks.put("Key token collisions", "PASSED_FOR_SELECTED_IDENTIFIERS");
        checks.put("Post-mask declared relationships", d.relationships().isEmpty() ? "NOT_CONFIGURED" : "PASSED");
        checks.put("Load ordering", loadPlan.requiresDeferredConstraints() ? "DEFERRED_LOAD_POLICY_REQUIRED" : "PARENT_FIRST_EXPORT_ORDER");
        checks.put("Temenos application / COB", "NOT_VERIFIED"); checks.put("Whole-estate PII coverage", "NOT_VERIFIED");
        return new Result("EXTRACTED_MASKED_RI_VALIDATED", counts, loadPlan.exportOrder(), List.copyOf(steps), List.copyOf(output), false,
                "Declared mappings and relationships only; not whole-estate PII or Temenos application certification", Collections.unmodifiableMap(checks), List.copyOf(warnings));
    }
    private static void checkKeyToken(Field rule, String before, String after, Map<String, Map<String,String>> owners) {
        if (!"TOKENIZE".equals(rule.function()) || before == null) return;
        if (after == null || after.isBlank() || after.equals(before)) throw new IllegalArgumentException("Key masking left an identifier unchanged or empty; no output released");
        String previous = owners.computeIfAbsent(rule.domain(), ignored -> new HashMap<>()).putIfAbsent(after, before);
        if (previous != null && !previous.equals(before)) throw new IllegalArgumentException("Masking collision in identity domain; no output released");
    }
    public static LoadPlan loadPlan(Definition d) {
        validate(d);
        // At most ten tables: transitive reachability gives simple deterministic SCCs.
        Map<String, Set<String>> reachable = new LinkedHashMap<>();
        d.tables().forEach(t -> reachable.put(t.name(), new LinkedHashSet<>(List.of(t.name()))));
        d.relationships().forEach(r -> reachable.get(r.parent()).add(r.child()));
        for (String via : reachable.keySet()) for (String from : reachable.keySet())
            if (reachable.get(from).contains(via)) reachable.get(from).addAll(reachable.get(via));
        List<List<String>> groups = new ArrayList<>(); Set<String> grouped = new HashSet<>();
        for (String table : reachable.keySet()) if (!grouped.contains(table)) {
            List<String> group = reachable.keySet().stream().filter(other -> reachable.get(table).contains(other) && reachable.get(other).contains(table)).toList();
            groups.add(group); grouped.addAll(group);
        }
        List<String> ordered = new ArrayList<>(); List<List<String>> cyclic = new ArrayList<>();
        Set<String> remaining = new LinkedHashSet<>(reachable.keySet());
        while (!groups.isEmpty()) {
            List<List<String>> ready = groups.stream().filter(group -> d.relationships().stream().noneMatch(r -> group.contains(r.child()) && !group.contains(r.parent()) && remaining.contains(r.parent()))).toList();
            if (ready.isEmpty()) throw new IllegalStateException("Relationship component order could not be established");
            for (List<String> group : ready) {
                ordered.addAll(group); remaining.removeAll(group);
                if (group.size() > 1 || d.relationships().stream().anyMatch(r -> r.parent().equals(group.get(0)) && r.child().equals(r.parent()))) cyclic.add(group);
            }
            groups.removeAll(ready);
        }
        return new LoadPlan(List.copyOf(ordered), List.copyOf(cyclic), !cyclic.isEmpty());
    }
}

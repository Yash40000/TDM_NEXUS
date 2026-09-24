package io.forgetdm.core.temenos;

import java.util.*;
import java.util.function.Consumer;
import static io.forgetdm.core.temenos.TemenosWorkspace.*;

/** Streams a consistent source snapshot; retains only the selected relationship closure.
 * This is a bounded scan fallback, not a promise of indexed production-scale extraction. */
public final class TemenosSubsetReader {
    @FunctionalInterface public interface Source {
        void scan(Table table, Consumer<Row> consume) throws Exception;
    }
    public static final int MAX_SELECTED_PER_TABLE = 1000, MAX_SELECTED_TOTAL = 5000;
    public static final long MAX_SCANNED_ROWS = 200_000, MAX_SCANNED_CHARACTERS = 128_000_000;
    private final Definition definition;
    private final Source source;
    private final Map<String,Table> tables = new LinkedHashMap<>();
    private final Map<String,LinkedHashMap<String,ValueRow>> selected = new LinkedHashMap<>();
    private long scanned, scannedCharacters, selectedCharacters;
    private int selectedCount;
    private final long deadline = System.nanoTime() + java.time.Duration.ofMinutes(2).toNanos();
    private TemenosSubsetReader(Definition definition, Source source) {
        this.definition = validate(definition); this.source = source;
        for (Table table : definition.tables()) { tables.put(table.name(), table); selected.put(table.name(), new LinkedHashMap<>()); }
    }
    public static Map<String,List<Row>> read(Definition definition, Source source) throws Exception {
        return new TemenosSubsetReader(definition, source).read();
    }
    private void scan(Table table, Consumer<ValueRow> consume) throws Exception {
        source.scan(table, row -> {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline) throw new IllegalArgumentException("Subset scan time budget exceeded; no partial extract was returned");
            if (row == null || row.recid() == null || row.recid().isBlank() || row.xml() == null) throw new IllegalArgumentException("Source row has a missing record key or XML payload");
            if (++scanned > MAX_SCANNED_ROWS || (scannedCharacters += row.xml().length()) > MAX_SCANNED_CHARACTERS)
                throw new IllegalArgumentException("Subset scan budget exceeded; narrow the workspace or use an indexed extraction adapter. No partial extract was returned.");
            consume.accept(values(table, row));
        });
    }
    private void add(String table, ValueRow value) {
        var rows = selected.get(table);
        ValueRow existing = rows.get(value.source().recid());
        if (existing != null) {
            if (!existing.source().equals(value.source())) throw new IllegalArgumentException("Source record changed inside extraction snapshot");
            return;
        }
        if (rows.size() >= MAX_SELECTED_PER_TABLE || selectedCount >= MAX_SELECTED_TOTAL || selectedCharacters + value.source().xml().length() > 16_000_000)
            throw new IllegalArgumentException("Selected relationship closure exceeds export limits; reduce driver count or Q2 scope. No partial extract was returned.");
        rows.put(value.source().recid(), value); selectedCount++; selectedCharacters += value.source().xml().length();
    }
    private Map<String,List<Row>> read() throws Exception {
        Table root = tables.get(definition.root());
        Set<String> rootSeen = new HashSet<>();
        scan(root, value -> {
            boolean match = matches(definition, value);
            if (selected.get(root.name()).containsKey(value.source().recid())) throw new IllegalArgumentException("Duplicate selected record key");
            if (match && selected.get(root.name()).size() < definition.rootLimit()) {
                if (!rootSeen.add(value.source().recid())) throw new IllegalArgumentException("Duplicate selected record key");
                add(root.name(), value);
            }
        });
        // Revisit only newly discovered reference values. This bounds repeated work and
        // reaches a fixed point without retaining every record in the source database.
        Map<Relation,Set<RelationshipKey>> walkedParents = new HashMap<>(), walkedChildren = new HashMap<>();
        boolean changed;
        do {
            int before = selectedCount;
            for (Relation relation : definition.relationships()) {
                {
                    Set<RelationshipKey> wanted = new HashSet<>();
                    // Check uniqueness of selected parents even when Q1 is disabled.
                    for (ValueRow parent : selected.get(relation.parent()).values()) wanted.add(parentKey(relation, parent));
                    if (relation.q1()) for (ValueRow child : selected.get(relation.child()).values()) {
                        wanted.addAll(childKeys(relation, child, relation.required()));
                    }
                    wanted.removeAll(walkedParents.computeIfAbsent(relation, ignored -> new HashSet<>()));
                    if (!wanted.isEmpty()) {
                        Set<RelationshipKey> found = new HashSet<>(); Set<String> ids = new HashSet<>();
                        scan(tables.get(relation.parent()), parent -> {
                            RelationshipKey key = parentKey(relation, parent);
                            if (wanted.contains(key)) {
                                if (!found.add(key) || !ids.add(parent.source().recid())) throw new IllegalArgumentException("Relationship parent field / record key is not unique");
                                add(relation.parent(), parent);
                            }
                        });
                        if (!found.containsAll(wanted)) throw new IllegalArgumentException("Subset has an orphan on " + relation.child() + " → " + relation.parent());
                        walkedParents.get(relation).addAll(wanted);
                    }
                }
                if (relation.q2()) {
                    Set<RelationshipKey> wanted = new HashSet<>();
                    for (ValueRow parent : selected.get(relation.parent()).values()) wanted.add(parentKey(relation, parent));
                    wanted.removeAll(walkedChildren.computeIfAbsent(relation, ignored -> new HashSet<>()));
                    if (!wanted.isEmpty()) {
                        Set<String> ids = new HashSet<>();
                        scan(tables.get(relation.child()), child -> {
                            if (childKeys(relation, child, false).stream().anyMatch(wanted::contains)) {
                                if (!ids.add(child.source().recid())) throw new IllegalArgumentException("Duplicate selected child record key");
                                add(relation.child(), child);
                            }
                        });
                        walkedChildren.get(relation).addAll(wanted);
                    }
                }
            }
            changed = before != selectedCount;
        } while (changed);
        Map<String,List<Row>> result = new LinkedHashMap<>();
        selected.forEach((table, rows) -> result.put(table, rows.values().stream().map(ValueRow::source).toList()));
        return result;
    }
}

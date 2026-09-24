package io.forgetdm.core.temenos;

import java.io.Reader;
import java.sql.*;
import java.util.*;

/** Reads catalog definitions only; never executes a view, supplied SQL, function or DDL. */
public final class OracleTafjViewAdapter {
    public record View(String owner, String name, TemenosViewMappings.Proposal proposal) {}
    public record Inventory(List<View> views, List<String> limitations) {}
    private OracleTafjViewAdapter() {}
    public static Inventory inspect(Connection c, String owner, String table, String payload, String key) throws Exception {
        for (String id : Arrays.asList(owner, table, payload, key)) TemenosViewMappings.identifier(id);
        if (!"Oracle".equalsIgnoreCase(c.getMetaData().getDatabaseProductName())) throw new IllegalArgumentException("Oracle connection required");
        List<String> names = new ArrayList<>();
        try (var s = c.prepareStatement("SELECT DISTINCT NAME FROM ALL_DEPENDENCIES WHERE OWNER=? AND TYPE='VIEW' AND REFERENCED_OWNER=? AND REFERENCED_NAME=? AND REFERENCED_TYPE='TABLE' AND REFERENCED_LINK_NAME IS NULL ORDER BY NAME")) {
            s.setString(1, owner); s.setString(2, owner); s.setString(3, table); s.setQueryTimeout(10); s.setMaxRows(21);
            try (var r = s.executeQuery()) { while (r.next()) names.add(r.getString(1)); }
        }
        List<View> views = new ArrayList<>();
        List<String> limits = new ArrayList<>(List.of("Visible direct dependencies in the same owner only; synonyms, cross-schema and nested views are not followed",
                "No client installation verified; mappings are non-executable review proposals"));
        if (names.size() > 20) limits.add("Inventory incomplete: only the first 20 views are inspected");
        if (names.isEmpty()) limits.add("No visible direct views; this does not prove the table has no views");
        for (String name : names.stream().limit(20).toList()) {
            try (var s = c.prepareStatement("SELECT TEXT_LENGTH, TEXT FROM ALL_VIEWS WHERE OWNER=? AND VIEW_NAME=?")) {
                s.setString(1, owner); s.setString(2, name); s.setQueryTimeout(10); s.setMaxRows(1);
                try (var r = s.executeQuery()) {
                    if (!r.next() || r.getInt(1) > TemenosViewMappings.MAX_TEXT) {
                        views.add(new View(owner, name, TemenosViewMappings.unresolved(null, "Definition unavailable or exceeds the inspection limit"))); continue;
                    }
                    // TEXT_VC truncates at 4000; stream the LONG TEXT instead, with a hard bound.
                    try (Reader reader = r.getCharacterStream(2)) {
                        if (reader == null) { views.add(new View(owner, name, TemenosViewMappings.unresolved(null, "Definition is not visible"))); continue; }
                        StringBuilder text = new StringBuilder(); char[] buffer = new char[2048]; int n;
                        while ((n = reader.read(buffer, 0, Math.min(buffer.length, TemenosViewMappings.MAX_TEXT + 1 - text.length()))) > 0) {
                            text.append(buffer, 0, n); if (text.length() > TemenosViewMappings.MAX_TEXT) break;
                        }
                        views.add(new View(owner, name, text.length() > TemenosViewMappings.MAX_TEXT
                                ? TemenosViewMappings.unresolved(null, "Definition exceeds the inspection limit")
                                : TemenosViewMappings.analyze(new TemenosViewMappings.Request(owner, table, payload, key, text.toString()))));
                    }
                }
            }
        }
        return new Inventory(List.copyOf(views), List.copyOf(limits));
    }
}

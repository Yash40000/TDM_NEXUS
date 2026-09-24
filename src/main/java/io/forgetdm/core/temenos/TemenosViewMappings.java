package io.forgetdm.core.temenos;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Conservative proposal parser, never an SQL executor or an approved masking dictionary. */
public final class TemenosViewMappings {
    public static final int MAX_TEXT = 65_536;
    private static final String ID = "(?:\"[^\"]{1,128}\"|[A-Za-z][A-Za-z0-9_$#]{0,127})";
    private static final String REF = "(" + ID + ")\\s*\\.\\s*(" + ID + ")";
    public record Request(String owner, String table, String payloadColumn, String keyColumn, String definition) {}
    public record Field(String column, String sourceColumn, String selector, String kind, String reason) {}
    public record Proposal(String fingerprint, String status, boolean executable, List<Field> fields, List<String> issues) {}
    private TemenosViewMappings() {}

    public static Proposal analyze(Request request) {
        if (request == null) throw new IllegalArgumentException("View definition and source identity are required");
        for (String id : Arrays.asList(request.owner(), request.table(), request.payloadColumn(), request.keyColumn())) identifier(id);
        String sql = request.definition();
        if (sql == null || sql.isBlank() || sql.length() > MAX_TEXT) throw new IllegalArgumentException("Provide a SELECT view definition up to 65,536 characters, not CREATE VIEW SQL");
        String fingerprint = hash(request.owner() + "\n" + request.table() + "\n" + request.payloadColumn() + "\n" + request.keyColumn() + "\n" + sql);
        String text = sql.trim();
        // Reject rather than rewriting comments, alternate literal syntax or multiple statements.
        if (text.contains("--") || text.contains("/*") || text.contains(";") || !text.matches("(?is)^SELECT\\s+.*"))
            return unresolved(fingerprint, "Only a plain SELECT body is supported; comments, DDL and multiple statements need manual review");
        int from;
        try { from = topLevelFrom(text); }
        catch (IllegalArgumentException e) { return unresolved(fingerprint, "Unbalanced SQL quoting or parentheses"); }
        if (from < 0) return unresolved(fingerprint, "No unambiguous top-level FROM clause");
        String source = text.substring(from + 4).trim();
        Matcher sourceMatch = Pattern.compile("^(?:(" + ID + ")\\s*\\.\\s*)?(" + ID + ")(?:\\s+(" + ID + "))?$", Pattern.CASE_INSENSITIVE).matcher(source);
        if (!sourceMatch.matches()) {
            Proposal xmlTable = xmlTable(request, text.substring(6, from), source, fingerprint);
            return xmlTable == null ? unresolved(fingerprint, "Complex joins, XMLTABLE expressions, filters, subqueries, database links and compound queries require manual lineage review") : xmlTable;
        }
        String owner = sourceMatch.group(1) == null ? request.owner() : name(sourceMatch.group(1));
        String table = name(sourceMatch.group(2));
        String alias = sourceMatch.group(3) == null ? table : name(sourceMatch.group(3));
        if (!owner.equals(request.owner()) || !table.equals(request.table())) return unresolved(fingerprint, "View source does not match the selected physical owner/table");
        List<String> projections;
        try { projections = split(text.substring(6, from)); }
        catch (IllegalArgumentException e) { return unresolved(fingerprint, "Unbalanced projection list"); }
        if (projections.isEmpty() || projections.size() > 256) return unresolved(fingerprint, "View must have 1 to 256 explicit projections");
        List<Field> fields = new ArrayList<>();
        Set<String> columns = new HashSet<>();
        for (String projection : projections) {
            Matcher aliased = Pattern.compile("(?is)^(.+?)\\s+(?:AS\\s+)?(" + ID + ")$").matcher(projection.trim());
            String expression = projection.trim(); String column = null;
            if (aliased.matches()) { expression = aliased.group(1).trim(); column = name(aliased.group(2)); }
            Matcher direct = Pattern.compile("^" + REF + "$", Pattern.CASE_INSENSITIVE).matcher(expression);
            Matcher extract = Pattern.compile("(?is)^(EXTRACTVALUE|EXTRACT)\\s*\\(\\s*" + REF + "\\s*,\\s*'((?:[^']|'')*)'\\s*\\)$").matcher(expression);
            Field field;
            if (direct.matches() && name(direct.group(1)).equals(alias)) {
                String physical = name(direct.group(2));
                if (column == null) column = physical;
                field = new Field(column, physical, null, physical.equals(request.keyColumn()) ? "RECORD_KEY"
                        : physical.equals(request.payloadColumn()) ? "WHOLE_PAYLOAD" : "UNRESOLVED",
                        "Direct physical column; not a logical XML field or an approved write target");
            } else if (extract.matches() && column != null && name(extract.group(2)).equals(alias)
                    && name(extract.group(3)).equals(request.payloadColumn())) {
                String path = extract.group(4).replace("''", "'").trim();
                String normalized = path.replaceAll("\\[\\s*position\\(\\)\\s*=\\s*([1-9][0-9]{0,5})\\s*]", "[$1]");
                normalized = normalized.replaceFirst("/text\\(\\)$", "");
                boolean supported = normalized.matches("/row/c[0-9]+(?:\\[(?:[1-9][0-9]{0,5}|@[ms]='[0-9]{1,6}')])?");
                field = new Field(column, request.payloadColumn(), supported ? normalized : null,
                        supported ? "CANDIDATE" : "UNRESOLVED", supported
                        ? (extract.group(1).equalsIgnoreCase("EXTRACT") ? "XML fragment: multivalue/subvalue associations require dictionary review"
                        : "Scalar read expression only; verify occurrence coverage, dictionary identity and type")
                        : "Unsupported XPath or namespace expression; no selector was inferred");
            } else {
                field = new Field(column == null ? "Projection " + (fields.size() + 1) : column, null, null,
                        "UNRESOLVED", "Custom function, transformation, wildcard or unsupported expression; no mapping inferred");
            }
            if (!columns.add(field.column())) return unresolved(fingerprint, "Duplicate projected column names require manual review");
            fields.add(field);
        }
        List<String> issues = new ArrayList<>();
        issues.add("Proposals only: validate against the installation dictionary and real payloads; no approval, masking or write-back is enabled");
        if (fields.stream().anyMatch(f -> f.kind().equals("UNRESOLVED"))) issues.add("One or more projections could not be resolved");
        Map<String, Long> repeats = fields.stream().filter(f -> f.selector() != null).collect(java.util.stream.Collectors.groupingBy(Field::selector, java.util.stream.Collectors.counting()));
        if (repeats.values().stream().anyMatch(n -> n > 1)) issues.add("Multiple columns reference the same selector; resolve overlapping rules before use");
        return new Proposal(fingerprint, "REVIEW_REQUIRED", false, List.copyOf(fields), List.copyOf(issues));
    }

    /** Exact direct XMLTABLE row projections only. See Oracle SQL Language Reference XMLTABLE.
     * XQuery, defaults, namespaces and row-expanding paths remain unresolved, never executed. */
    private static Proposal xmlTable(Request request, String projections, String source, String fingerprint) {
        Matcher from = Pattern.compile("(?is)^(?:(" + ID + ")\\s*\\.\\s*)?(" + ID + ")\\s+(" + ID + ")\\s*(?:,|CROSS\\s+JOIN)\\s*XMLTABLE\\s*\\(\\s*'/row'\\s+PASSING\\s+" + REF
                + "\\s+COLUMNS\\s+(.+)\\)\\s+(" + ID + ")$").matcher(source);
        if (!from.matches()) return null;
        String owner = from.group(1) == null ? request.owner() : name(from.group(1));
        String table = name(from.group(2)), alias = name(from.group(3)), xmlAlias = name(from.group(7));
        if (!owner.equals(request.owner()) || !table.equals(request.table()) || !alias.equals(name(from.group(4)))
                || !request.payloadColumn().equals(name(from.group(5))) || alias.equals(xmlAlias)) return null;
        Map<String,String> columns = new LinkedHashMap<>();
        List<String> declarations;
        try { declarations = split(from.group(6)); } catch (IllegalArgumentException e) { return null; }
        if (declarations.size() > 256) return null;
        for (String declaration : declarations) {
            Matcher column = Pattern.compile("(?is)^\\s*(" + ID + ")\\s+(?:VARCHAR2|VARCHAR|CHAR|NCHAR|NVARCHAR2|NUMBER|INTEGER|DECIMAL|DATE|TIMESTAMP|CLOB|XMLTYPE)(?:\\s*\\(\\s*[0-9]+(?:\\s*,\\s*[0-9]+)?(?:\\s+(?:CHAR|BYTE))?\\s*\\))?\\s+PATH\\s+'((?:[^']|'')*)'\\s*$").matcher(declaration);
            if (!column.matches()) return null;
            String relative = column.group(2).replace("''", "'").replaceFirst("/text\\(\\)$", "")
                    .replaceAll("\\[\\s*position\\(\\)\\s*=\\s*([1-9][0-9]{0,5})\\s*]", "[$1]");
            if (!relative.matches("c[0-9]+(?:\\[(?:[1-9][0-9]{0,5}|@[ms]='[0-9]{1,6}')])?")) return null;
            if (columns.put(name(column.group(1)), "/row/" + relative) != null) return null;
        }
        List<String> converted = new ArrayList<>();
        for (String projection : split(projections)) {
            Matcher direct = Pattern.compile("(?is)^\\s*" + REF + "(?:\\s+(?:AS\\s+)?(" + ID + "))?\\s*$").matcher(projection);
            if (direct.matches() && name(direct.group(1)).equals(xmlAlias)) {
                String path = columns.get(name(direct.group(2)));
                if (path == null) return null;
                String projectedName = direct.group(3) == null ? direct.group(2) : direct.group(3);
                converted.add("extractValue(" + from.group(3) + ".\"" + request.payloadColumn() + "\", '" + path.replace("'", "''") + "') AS " + projectedName);
            } else converted.add(projection);
        }
        Proposal normalized = analyze(new Request(request.owner(), request.table(), request.payloadColumn(), request.keyColumn(),
                "SELECT " + String.join(", ", converted) + " FROM \"" + request.owner() + "\".\"" + request.table() + "\" " + from.group(3)));
        List<String> issues = new ArrayList<>(normalized.issues());
        issues.add("Direct XMLTABLE /row projection: verify declared SQL types, repeated occurrence coverage and dictionary identity; no row expansion or namespace inference");
        return new Proposal(fingerprint, normalized.status(), false, normalized.fields(), List.copyOf(issues));
    }

    public static Request example() {
        return new Request("DEMO_BANK", "F_CUSTOMER", "XMLRECORD", "RECID", "SELECT a.RECID AS CUSTOMER_ID,\n"
                + "extractValue(a.XMLRECORD, '/row/c1[position()=1]') AS CUSTOMER_NAME,\n"
                + "extractValue(a.XMLRECORD, '/row/c2[1]') AS EMAIL_ADDRESS,\n"
                + "extract(a.XMLRECORD, '/row/c4') AS ADDRESSES,\n"
                + "LOCAL_FIELD(a.XMLRECORD) AS LOCAL_EXTENSION\nFROM DEMO_BANK.F_CUSTOMER a");
    }
    public static void identifier(String id) {
        if (id == null || !id.matches("[A-Za-z][A-Za-z0-9_$#]{0,127}")) throw new IllegalArgumentException("Provide exact simple Oracle identifiers without SQL");
    }
    static Proposal unresolved(String fingerprint, String reason) { return new Proposal(fingerprint, "UNRESOLVED", false, List.of(), List.of(reason)); }
    private static String name(String token) { return token.startsWith("\"") ? token.substring(1, token.length() - 1) : token.toUpperCase(Locale.ROOT); }
    private static String hash(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException("Fingerprint unavailable"); }
    }
    private static int topLevelFrom(String text) {
        int depth = 0, found = -1; char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) { if (c == quote) { if (i + 1 < text.length() && text.charAt(i + 1) == quote) i++; else quote = 0; } continue; }
            if (c == '\'' || c == '"') quote = c;
            else if (c == '(') { if (++depth > 32) throw new IllegalArgumentException(); }
            else if (c == ')') { if (--depth < 0) throw new IllegalArgumentException(); }
            else if (depth == 0 && i > 0 && Character.isWhitespace(text.charAt(i - 1)) && text.regionMatches(true, i, "FROM", 0, 4)
                    && i + 4 < text.length() && Character.isWhitespace(text.charAt(i + 4))) { if (found >= 0) throw new IllegalArgumentException(); found = i; }
        }
        if (depth != 0 || quote != 0) throw new IllegalArgumentException();
        return found;
    }
    private static List<String> split(String text) {
        List<String> parts = new ArrayList<>(); int depth = 0, start = 0; char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) { if (c == quote) { if (i + 1 < text.length() && text.charAt(i + 1) == quote) i++; else quote = 0; } continue; }
            if (c == '\'' || c == '"') quote = c;
            else if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) { parts.add(text.substring(start, i)); start = i + 1; }
        }
        if (depth != 0 || quote != 0) throw new IllegalArgumentException();
        parts.add(text.substring(start)); return parts;
    }
}

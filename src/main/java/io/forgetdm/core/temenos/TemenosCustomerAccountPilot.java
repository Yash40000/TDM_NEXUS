package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.MaskingEngine;
import org.w3c.dom.Document;
import java.util.*;

/** Fictional, reproducible fixtures only; does not connect to or update any application database. */
public final class TemenosCustomerAccountPilot {
    public record Record(String application, String recid, String before, String after,
                         List<LogicalXmlMasker.Evidence> evidence) {}
    public record Result(String status, boolean synthetic, boolean databaseWritten,
                         int customers, int accounts, List<Record> records, Map<String, String> checks,
                         List<String> limitations) {}
    public record Sample(String application, String recid, String xml) {}
    public record Mapping(String application, String logicalField, String selector, String action, String domain) {}
    public record Demo(String name, String version, String dictionaryNotice, List<Mapping> dictionary, List<Sample> samples) {}
    private TemenosCustomerAccountPilot() {}

    public static Demo demo() {
        List<Mapping> dictionary = new ArrayList<>();
        customerRules(1).forEach(r -> dictionary.add(new Mapping("CUSTOMER", r.field(), r.selector(), r.function(), r.domain())));
        accountRules().forEach(r -> dictionary.add(new Mapping("ACCOUNT", r.field(), r.selector(), r.function(), r.domain())));
        dictionary.addAll(List.of(new Mapping("CUSTOMER", "CUSTOMER.STATUS", "/row/c3", "PRESERVE", ""),
                new Mapping("ACCOUNT", "ACCOUNT.CUSTOMER.REFERENCE", "/row/c1", "PRESERVE RELATIONSHIP", ""),
                new Mapping("ACCOUNT", "ACCOUNT.BALANCE", "/row/c2", "PRESERVE", ""),
                new Mapping("ACCOUNT", "ACCOUNT.CURRENCY", "/row/c4", "PRESERVE", "")));
        List<Sample> samples = new ArrayList<>();
        for (int i = 1; i <= 2; i++) samples.add(new Sample("CUSTOMER", "00010" + i, customerXml(i)));
        for (int i = 1; i <= 3; i++) samples.add(new Sample("ACCOUNT", "00020" + i, accountXml(i)));
        return new Demo("Customer & Account positional XML demo", "fictional-v1",
                "Fictional dictionary bundled with this demo only. These positions are not official Temenos mappings and must not be applied to a real installation.",
                List.copyOf(dictionary), List.copyOf(samples));
    }

    private static List<LogicalXmlMasker.Rule> customerRules(int i) {
        return List.of(rule("CUSTOMER.NAME", "/row/c1", "FULL_NAME", "party.name", "FIRST LAST", "PROPER"),
                rule("CUSTOMER.EMAIL", "/row/c2", "FIXED", "party.email", "masked" + i + "@example.test", null),
                rule("CUSTOMER.ADDRESS", "/row/c4", "FIXED", "party.address", "Fictional test address", null));
    }
    private static List<LogicalXmlMasker.Rule> accountRules() {
        return List.of(rule("ACCOUNT.HOLDER", "/row/c3", "FULL_NAME", "party.name", "FIRST LAST", "PROPER"));
    }
    private static String customerXml(int i) {
        return "<row id=\"00010" + i + "\"><c1>" + (i == 1 ? "Jordan Mercer" : "Taylor Rowan")
                + "</c1><c2>person" + i + "@example.test</c2><c3>ACTIVE</c3><c4 m=\"1\">First address</c4><c4 m=\"2\">Second address</c4></row>";
    }
    private static String accountXml(int i) {
        return "<row id=\"00020" + i + "\"><c1>" + (i == 3 ? "000102" : "000101")
                + "</c1><c2>125000.50</c2><c3>" + (i == 3 ? "Taylor Rowan" : "Jordan Mercer") + "</c3><c4>USD</c4></row>";
    }

    public static Result run() {
        MaskingEngine engine = new MaskingEngine("public-fictional-fixture-key-not-for-real-data");
        List<Record> records = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>();
        for (int i = 1; i <= 2; i++) {
            String key = "00010" + i;
            String name = i == 1 ? "Jordan Mercer" : "Taylor Rowan";
            String xml = customerXml(i);
            var result = LogicalXmlMasker.mask(xml, customerRules(i), Map.of(), engine);
            Document after = LogicalXmlMasker.parse(result.xml());
            names.put(key, value(after, "c1"));
            check("ACTIVE".equals(value(after, "c3")), "Customer status changed");
            check(after.getElementsByTagName("c4").getLength() == 2, "Multivalue count changed");
            check("1".equals(((org.w3c.dom.Element) after.getElementsByTagName("c4").item(0)).getAttribute("m")), "Value association changed");
            check(!name.equals(value(after, "c1")), "Customer name was not transformed");
            check(key.equals(after.getDocumentElement().getAttribute("id")), "Record ID changed");
            records.add(new Record("CUSTOMER", key, xml, result.xml(), result.evidence()));
        }
        for (int i = 1; i <= 3; i++) {
            String customer = i == 3 ? "000102" : "000101";
            String key = "00020" + i;
            String xml = accountXml(i);
            var result = LogicalXmlMasker.mask(xml, accountRules(), Map.of(), engine);
            Document after = LogicalXmlMasker.parse(result.xml());
            check(names.containsKey(value(after, "c1")), "Orphaned account");
            check(names.get(customer).equals(value(after, "c3")), "Cross-record identity mismatch");
            check("125000.50".equals(value(after, "c2")) && "USD".equals(value(after, "c4")), "Financial values changed");
            check(key.equals(after.getDocumentElement().getAttribute("id")), "Account ID changed");
            records.add(new Record("ACCOUNT", key, xml, result.xml(), result.evidence()));
        }
        return new Result("SYNTHETIC_PILOT_PASSED", true, false, 2, 3, List.copyOf(records),
                Map.of("typedIdentifiers", "PRESERVED_WITH_LEADING_ZEROS", "relationships", "PASSED", "identityConsistency", "PASSED",
                        "financialValues", "UNCHANGED", "xmlStructure", "PASSED", "coverage", "ALL_DECLARED_FIXTURE_RULES_MATCHED"),
                List.of("Synthetic fixture, not a certified Temenos release or real Oracle run", "Field positions are fictional test mappings, not Temenos dictionaries",
                        "Fixture IDs are deliberately preserved; real sensitive IDs need an approved policy", "No hosted AI, production reads, database writes or application side effects"));
    }
    private static LogicalXmlMasker.Rule rule(String field, String selector, String function, String domain, String p1, String p2) {
        return new LogicalXmlMasker.Rule(field, selector, function, domain, p1, p2, 1, 10);
    }
    private static String value(Document doc, String tag) { return doc.getElementsByTagName(tag).item(0).getTextContent(); }
    private static void check(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
}

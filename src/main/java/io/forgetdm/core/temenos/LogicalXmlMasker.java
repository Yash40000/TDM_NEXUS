package io.forgetdm.core.temenos;

import io.forgetdm.core.mask.*;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.*;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded, strict logical XML selectors. No positional wildcard promotion or leaf-name fallback. */
public final class LogicalXmlMasker {
    public static final int MAX_CHARACTERS = 1_000_000;
    private static final String NAME = "[A-Za-z_][A-Za-z0-9_.-]*(?::[A-Za-z_][A-Za-z0-9_.-]*)?";
    private static final Pattern SELECTOR = Pattern.compile("(?:/" + NAME
            + "(?:\\[(?:[1-9][0-9]{0,5}|@" + NAME + "=(?:'[^'\\[\\]<>]{0,160}'|\"[^\"\\[\\]<>]{0,160}\"))\\])?)+");
    public record Rule(String field, String selector, String function, String domain,
                       String param1, String param2, int minMatches, int maxMatches) {}
    public record Evidence(String field, String selector, int matched, int changed) {}
    public record Result(String xml, List<Evidence> evidence, int elements, String status) {}
    private LogicalXmlMasker() {}

    public static Result mask(String xml, List<Rule> rules, Map<String, String> namespaces, MaskingEngine engine) {
        if (rules == null || rules.isEmpty() || rules.size() > 100) throw new IllegalArgumentException("Provide 1 to 100 reviewed field rules");
        Document document = parse(xml);
        int elements = validateTree(document.getDocumentElement(), 1, new int[]{0});
        try {
            XPathFactory factory = XPathFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            XPath xpath = factory.newXPath();
            Map<String, String> bindings = namespaces == null ? Map.of() : Map.copyOf(namespaces);
            if (bindings.size() > 20) throw new IllegalArgumentException("Too many namespace bindings");
            xpath.setNamespaceContext(new NamespaceContext() {
                public String getNamespaceURI(String prefix) { return "xml".equals(prefix) ? XMLConstants.XML_NS_URI : bindings.getOrDefault(prefix, XMLConstants.NULL_NS_URI); }
                public String getPrefix(String uri) { return bindings.entrySet().stream().filter(e -> e.getValue().equals(uri)).map(Map.Entry::getKey).findFirst().orElse(null); }
                public Iterator<String> getPrefixes(String uri) { return bindings.keySet().stream().filter(p -> bindings.get(p).equals(uri)).iterator(); }
            });
            Set<Node> assigned = Collections.newSetFromMap(new IdentityHashMap<>());
            List<List<Element>> selections = new ArrayList<>();
            Set<String> fields = new HashSet<>();
            for (Rule rule : rules) {
                if (rule == null || rule.field() == null || rule.field().isBlank() || !fields.add(rule.field()))
                    throw new IllegalArgumentException("Rules require unique logical field names");
                if (rule.selector() == null || rule.selector().length() > 600 || !SELECTOR.matcher(rule.selector()).matches())
                    throw new IllegalArgumentException("Use an absolute element path with optional exact position or attribute equality");
                if (rule.minMatches() < 0 || rule.maxMatches() < Math.max(1, rule.minMatches()) || rule.maxMatches() > 5_000)
                    throw new IllegalArgumentException("Invalid selector match bounds");
                if (rule.domain() == null || rule.domain().isBlank() || rule.domain().length() > 160)
                    throw new IllegalArgumentException("A reviewed masking domain is required");
                MaskFunction.valueOf(rule.function());
                NodeList nodes = (NodeList) xpath.evaluate(rule.selector(), document, XPathConstants.NODESET);
                if (nodes.getLength() < rule.minMatches() || nodes.getLength() > rule.maxMatches())
                    throw new IllegalArgumentException("Selector match count is outside approved bounds for " + rule.field());
                List<Element> selected = new ArrayList<>();
                for (int i = 0; i < nodes.getLength(); i++) {
                    Element element = (Element) nodes.item(i);
                    if (!assigned.add(element)) throw new IllegalArgumentException("Rules overlap on a logical value");
                    for (Node c = element.getFirstChild(); c != null; c = c.getNextSibling()) {
                        if (c instanceof Element) throw new IllegalArgumentException("Mask a leaf value, not its containing record");
                        if (c.getNodeType() != Node.TEXT_NODE && c.getNodeType() != Node.CDATA_SECTION_NODE)
                            throw new IllegalArgumentException("Mixed-content leaf requires an explicit supported profile");
                    }
                    selected.add(element);
                }
                selections.add(selected);
            }
            List<Evidence> evidence = new ArrayList<>();
            for (int r = 0; r < rules.size(); r++) {
                Rule rule = rules.get(r);
                int changed = 0;
                for (Element element : selections.get(r)) {
                    String before = element.getTextContent();
                    if (before.isEmpty()) continue;
                    if (TemenosCodec.hasMarkers(before)) throw new IllegalArgumentException("Nested marker values need a dedicated profile");
                    String after = engine.mask(MaskFunction.valueOf(rule.function()), rule.domain(), before,
                            rule.param1(), rule.param2(), new MaskContext(1));
                    if (after == null) throw new IllegalArgumentException("Masking cannot silently remove a logical value");
                    if (!before.equals(after)) changed++;
                    element.setTextContent(after);
                }
                evidence.add(new Evidence(rule.field(), rule.selector(), selections.get(r).size(), changed));
            }
            String result = serialize(document);
            parse(result); // Output must also satisfy the bounded well-formedness contract.
            return new Result(result, List.copyOf(evidence), elements, "STRUCTURE_VALIDATED_NOT_APPLICATION_CERTIFIED");
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("Logical XML validation or masking failed; inspect the reviewed selectors"); }
    }

    public static Document parse(String xml) {
        if (xml == null || xml.length() > MAX_CHARACTERS) throw new IllegalArgumentException("XML payload exceeds the 1,000,000-character limit");
        String upper = xml.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) throw new IllegalArgumentException("DTD and entity declarations are not allowed");
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true); f.setXIncludeAware(false); f.setExpandEntityReferences(false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = f.newDocumentBuilder(); builder.setErrorHandler(new DefaultHandler());
            Document document = builder.parse(new InputSource(new StringReader(xml)));
            validateTree(document.getDocumentElement(), 1, new int[]{0});
            return document;
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("Malformed or unsupported XML payload"); }
    }

    private static int validateTree(Element element, int depth, int[] count) {
        if (depth > 64 || ++count[0] > 20_000) throw new IllegalArgumentException("XML exceeds depth or element limits; coverage is incomplete");
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element child) validateTree(child, depth + 1, count);
        return count[0];
    }

    static String serialize(Document document) {
        try {
        TransformerFactory f = TransformerFactory.newInstance(); f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); f.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        Transformer t = f.newTransformer(); t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
        StringWriter output = new StringWriter(); t.transform(new DOMSource(document), new StreamResult(output));
        return output.toString();
        } catch (Exception e) { throw new IllegalArgumentException("Could not serialize masked XML"); }
    }
}

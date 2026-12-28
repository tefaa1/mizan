package app.mizan.tax.internal;

import app.mizan.platform.web.DomainException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * XXE-safe UBL 2.1 reader (r2c 7.2): a namespace-aware StAX reader with DTD support and external entities off; any
 * DOCTYPE refuses the upload (400 {@code xml_doctype_forbidden}); element depth is capped at 64. The document is read
 * into a small element tree that the checks walk by local names.
 */
public final class UblParser {

    public static final String INVOICE_NS = "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
    static final int MAX_DEPTH = 64;
    private static final Pattern DOCTYPE = Pattern.compile("<!DOCTYPE", Pattern.CASE_INSENSITIVE);

    /** One element: local name, attributes, text and children. */
    public record Node(String name, String namespace, Map<String, String> attributes, StringBuilder text,
            List<Node> children) {

        /** The first child with this local name, or null. */
        public Node child(String local) {
            for (Node c : children) {
                if (c.name().equals(local)) {
                    return c;
                }
            }
            return null;
        }

        /** Every child with this local name. */
        public List<Node> all(String local) {
            return children.stream().filter(c -> c.name().equals(local)).toList();
        }

        /** The node at a path of local names, or null. */
        public Node at(String... path) {
            Node n = this;
            for (String p : path) {
                n = n == null ? null : n.child(p);
            }
            return n;
        }

        /** The trimmed text at a path, or null. */
        public String text(String... path) {
            Node n = at(path);
            if (n == null) {
                return null;
            }
            String t = n.text().toString().strip();
            return t.isEmpty() ? null : t;
        }
    }

    private UblParser() {
    }

    /**
     * Parses the bytes into the root element.
     *
     * @throws DomainException 400 {@code xml_doctype_forbidden}, 400 {@code not_a_ubl_invoice}
     */
    public static Node parse(byte[] xml) {
        String head = new String(xml, StandardCharsets.UTF_8);
        if (DOCTYPE.matcher(head).find()) {
            throw DomainException.badRequest("xml_doctype_forbidden",
                    "The XML declares a DOCTYPE; Mizan refuses DTDs and entities in uploads.");
        }
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        List<Node> stack = new ArrayList<>();
        Node root = null;
        try {
            XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
            while (r.hasNext()) {
                int event = r.next();
                switch (event) {
                    case XMLStreamConstants.DTD -> throw DomainException.badRequest("xml_doctype_forbidden",
                            "The XML declares a DOCTYPE; Mizan refuses DTDs and entities in uploads.");
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (stack.size() >= MAX_DEPTH) {
                            throw notUbl();
                        }
                        Map<String, String> attrs = new LinkedHashMap<>();
                        for (int i = 0; i < r.getAttributeCount(); i++) {
                            attrs.put(r.getAttributeLocalName(i), r.getAttributeValue(i));
                        }
                        Node node = new Node(r.getLocalName(), r.getNamespaceURI(), attrs, new StringBuilder(),
                                new ArrayList<>());
                        if (stack.isEmpty()) {
                            root = node;
                        } else {
                            stack.getLast().children().add(node);
                        }
                        stack.add(node);
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (!stack.isEmpty()) {
                            stack.getLast().text().append(r.getText());
                        }
                    }
                    case XMLStreamConstants.ENTITY_REFERENCE -> throw DomainException.badRequest(
                            "xml_doctype_forbidden", "The XML uses an entity reference; Mizan refuses entities.");
                    case XMLStreamConstants.END_ELEMENT -> stack.removeLast();
                    default -> {
                        // comments, processing instructions, whitespace
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw notUbl();
        }
        if (root == null || !"Invoice".equals(root.name()) || !INVOICE_NS.equals(root.namespace())) {
            throw notUbl();
        }
        return root;
    }

    static DomainException notUbl() {
        return DomainException.badRequest("not_a_ubl_invoice", "The file is not a UBL 2.1 Invoice document.");
    }

    static String upper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }
}

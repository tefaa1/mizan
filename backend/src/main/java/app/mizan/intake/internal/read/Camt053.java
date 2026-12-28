package app.mizan.intake.internal.read;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * ISO 20022 camt.053 bank-to-customer statements, versions {@code .001.02} and {@code .001.08} (docs/spec/r2b.md 11.5),
 * read into the {@link Mt940.Statement} shape so the bank pipeline treats both formats alike. One statement per file
 * (the first {@code Stmt}); {@code Bal} OPBD/CLBD give the opening and closing balances; each {@code Ntry} gives a
 * line: {@code BookgDt}, {@code ValDt}, {@code Amt} signed by {@code CdtDbtInd}, narration from
 * {@code NtryDtls/TxDtls/RmtInf/Ustrd} else {@code AddtlNtryInf}, bank reference {@code AcctSvcrRef}. The account
 * ({@code Acct/Id/IBAN} or {@code Othr/Id}) routes the statement like MT940's {@code :25:}. DTDs and external entities
 * are disabled.
 */
public final class Camt053 {

    public static final String NAMESPACE_PREFIX = "urn:iso:std:iso:20022:tech:xsd:camt.053";

    private Camt053() {
    }

    /** Whether the text is a camt.053 document (sniffing by namespace). */
    public static boolean looksLike(String text) {
        return text.stripLeading().startsWith("<") && text.contains(NAMESPACE_PREFIX);
    }

    public static Mt940.Statement parse(byte[] bytes) {
        Document doc;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            doc = builder.parse(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            throw ReadFailure.unsupported("The camt.053 file is not well-formed XML: " + e.getMessage());
        }
        Element root = doc.getDocumentElement();
        if (root.getNamespaceURI() == null || !root.getNamespaceURI().startsWith(NAMESPACE_PREFIX)) {
            throw ReadFailure.unsupported("Not a camt.053 document");
        }
        Element stmt = first(root, "Stmt");
        if (stmt == null) {
            throw ReadFailure.unsupported("The camt.053 document has no Stmt");
        }
        String reference = text(first(stmt, "Id"));
        String number = text(first(stmt, "ElctrncSeqNb"));
        Element acct = first(stmt, "Acct");
        Element acctId = acct == null ? null : first(acct, "Id");
        String account = acctId == null ? null
                : firstNonNull(text(first(acctId, "IBAN")), text(path(acctId, "Othr", "Id")));
        String bic = acct == null ? null
                : firstNonNull(text(path(acct, "Svcr", "FinInstnId", "BICFI")),
                text(path(acct, "Svcr", "FinInstnId", "BIC")));
        Mt940.Balance opening = null;
        Mt940.Balance closing = null;
        for (Element bal : children(stmt, "Bal")) {
            String code = text(path(bal, "Tp", "CdOrPrtry", "Cd"));
            Mt940.Balance balance = balance(bal);
            if ("OPBD".equals(code) || "PRCD".equals(code)) {
                opening = opening == null ? balance : opening;
            } else if ("CLBD".equals(code)) {
                closing = balance;
            }
        }
        if (opening == null || closing == null) {
            throw ReadFailure.unsupported("The camt.053 statement has no OPBD and CLBD balances");
        }
        List<Mt940.Entry> entries = new ArrayList<>();
        int ordinal = 0;
        for (Element ntry : children(stmt, "Ntry")) {
            ordinal++;
            Element amt = first(ntry, "Amt");
            BigDecimal amount = new BigDecimal(text(amt).strip());
            if ("DBIT".equals(text(first(ntry, "CdtDbtInd")))) {
                amount = amount.negate();
            }
            LocalDate booking = date(first(ntry, "BookgDt"));
            LocalDate value = date(first(ntry, "ValDt"));
            String narration = firstNonNull(text(path(ntry, "NtryDtls", "TxDtls", "RmtInf", "Ustrd")),
                    text(first(ntry, "AddtlNtryInf")));
            String endToEnd = text(path(ntry, "NtryDtls", "TxDtls", "Refs", "EndToEndId"));
            entries.add(new Mt940.Entry(ordinal, value != null ? value : booking, booking != null ? booking : value,
                    amount, text(path(ntry, "BkTxCd", "Prtry", "Cd")),
                    endToEnd == null || "NOTPROVIDED".equals(endToEnd) ? null : endToEnd,
                    text(first(ntry, "AcctSvcrRef")), narration));
        }
        return new Mt940.Statement(firstNonNull(reference, number), account, number, bic, opening, closing, entries);
    }

    private static Mt940.Balance balance(Element bal) {
        Element amt = first(bal, "Amt");
        BigDecimal amount = new BigDecimal(text(amt).strip());
        if ("DBIT".equals(text(first(bal, "CdtDbtInd")))) {
            amount = amount.negate();
        }
        return new Mt940.Balance(date(first(bal, "Dt")), amt.getAttribute("Ccy"), amount);
    }

    private static LocalDate date(Element holder) {
        if (holder == null) {
            return null;
        }
        String d = firstNonNull(text(first(holder, "Dt")), text(first(holder, "DtTm")));
        return d == null ? null : LocalDate.parse(d.substring(0, 10));
    }

    private static Element path(Element from, String... names) {
        Element current = from;
        for (String name : names) {
            if (current == null) {
                return null;
            }
            current = first(current, name);
        }
        return current;
    }

    /** The first direct child element with this local name. */
    private static Element first(Element parent, String name) {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        if (parent == null) {
            return out;
        }
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n instanceof Element e && name.equals(e.getLocalName())) {
                out.add(e);
            }
        }
        if (out.isEmpty() && parent.getParentNode() instanceof Document) {
            // the root (Document) wraps BkToCstmrStmt: search one level down
            for (int i = 0; i < nodes.getLength(); i++) {
                if (nodes.item(i) instanceof Element e) {
                    out.addAll(children(e, name));
                }
            }
        }
        return out;
    }

    private static String text(Element e) {
        if (e == null) {
            return null;
        }
        String t = e.getTextContent();
        return t == null || t.isBlank() ? null : t.strip();
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}

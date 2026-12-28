package app.mizan.payables.internal;

import app.mizan.platform.text.CsvSafe;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.springframework.http.HttpStatus;
import app.mizan.platform.web.DomainException;

/**
 * Payment files of a run (r2a 5.3): pain.001.001.09 validated against the shipped XSD, the bank CSV and the cheque
 * list. Pure functions of their input, so the bytes (and their SHA-256) are reproducible for the same data and time.
 */
public final class PaymentFiles {

    public static final String PAIN_NS = "urn:iso:std:iso:20022:tech:xsd:pain.001.001.09";
    static final String XSD = "/app/mizan/payables/files/pain.001.001.09.xsd";

    private static volatile Schema schema;

    private PaymentFiles() {
    }

    /** The debtor side of a run file. */
    public record Debtor(String entityName, String iban, String bic, String accountName) {
    }

    /** One payment of a file. */
    public record Line(String paymentNumber, String payeeName, String iban, String bic, long amountMinor,
            String currency, String reference, String chequeNumber, LocalDate chequeDate) {
    }

    // --- pain.001 ---------------------------------------------------------------------------------------------------

    public static byte[] pain001(String runNumber, int fileVersion, OffsetDateTime createdAt, LocalDate valueDate,
            Debtor debtor, List<Line> transfers) {
        long ctrl = transfers.stream().mapToLong(Line::amountMinor).sum();
        StringWriter out = new StringWriter();
        try {
            XMLStreamWriter w = XMLOutputFactory.newFactory().createXMLStreamWriter(out);
            w.writeStartDocument("UTF-8", "1.0");
            w.writeStartElement("Document");
            w.writeDefaultNamespace(PAIN_NS);
            w.writeStartElement("CstmrCdtTrfInitn");
            w.writeStartElement("GrpHdr");
            text(w, "MsgId", runNumber + "-v" + fileVersion);
            text(w, "CreDtTm", createdAt.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            text(w, "NbOfTxs", Integer.toString(transfers.size()));
            text(w, "CtrlSum", amount(ctrl));
            w.writeStartElement("InitgPty");
            text(w, "Nm", clip(debtor.entityName(), 140));
            w.writeEndElement();
            w.writeEndElement();
            w.writeStartElement("PmtInf");
            text(w, "PmtInfId", runNumber);
            text(w, "PmtMtd", "TRF");
            text(w, "BtchBookg", "true");
            text(w, "NbOfTxs", Integer.toString(transfers.size()));
            text(w, "CtrlSum", amount(ctrl));
            w.writeStartElement("ReqdExctnDt");
            text(w, "Dt", valueDate.toString());
            w.writeEndElement();
            w.writeStartElement("Dbtr");
            text(w, "Nm", clip(debtor.entityName(), 140));
            w.writeEndElement();
            account(w, "DbtrAcct", debtor.iban());
            agent(w, "DbtrAgt", debtor.bic());
            for (Line t : transfers) {
                w.writeStartElement("CdtTrfTxInf");
                w.writeStartElement("PmtId");
                text(w, "EndToEndId", t.paymentNumber());
                w.writeEndElement();
                w.writeStartElement("Amt");
                w.writeStartElement("InstdAmt");
                w.writeAttribute("Ccy", t.currency());
                w.writeCharacters(amount(t.amountMinor()));
                w.writeEndElement();
                w.writeEndElement();
                if (t.bic() != null && !t.bic().isBlank()) {
                    agent(w, "CdtrAgt", t.bic());
                }
                w.writeStartElement("Cdtr");
                text(w, "Nm", clip(t.payeeName(), 140));
                w.writeEndElement();
                account(w, "CdtrAcct", t.iban());
                if (t.reference() != null && !t.reference().isBlank()) {
                    w.writeStartElement("RmtInf");
                    text(w, "Ustrd", clip(t.reference(), 140));
                    w.writeEndElement();
                }
                w.writeEndElement();
            }
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndDocument();
            w.close();
        } catch (XMLStreamException e) {
            throw new IllegalStateException(e);
        }
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        validate(bytes);
        return bytes;
    }

    /** Validates against the shipped XSD; a failure is a 500 {@code payment_file_invalid} (it means a bug). */
    public static void validate(byte[] xml) {
        try {
            Validator v = schema().newValidator();
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            v.validate(new StreamSource(new ByteArrayInputStream(xml)));
        } catch (Exception e) {
            throw new DomainException("payment_file_invalid", "The payment file failed XSD validation: "
                    + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static Schema schema() throws Exception {
        if (schema == null) {
            synchronized (PaymentFiles.class) {
                if (schema == null) {
                    SchemaFactory f = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
                    f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                    f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                    schema = f.newSchema(new StreamSource(PaymentFiles.class.getResourceAsStream(XSD)));
                }
            }
        }
        return schema;
    }

    private static void text(XMLStreamWriter w, String name, String value) throws XMLStreamException {
        w.writeStartElement(name);
        w.writeCharacters(value);
        w.writeEndElement();
    }

    private static void account(XMLStreamWriter w, String name, String iban) throws XMLStreamException {
        w.writeStartElement(name);
        w.writeStartElement("Id");
        text(w, "IBAN", iban.replace(" ", ""));
        w.writeEndElement();
        w.writeEndElement();
    }

    private static void agent(XMLStreamWriter w, String name, String bic) throws XMLStreamException {
        w.writeStartElement(name);
        w.writeStartElement("FinInstnId");
        if (bic != null && !bic.isBlank()) {
            text(w, "BICFI", bic);
        }
        w.writeEndElement();
        w.writeEndElement();
    }

    // --- CSV files --------------------------------------------------------------------------------------------------

    /** PCB's bank CSV template: UTF-8 with BOM, CRLF, amounts {@code 1234.50}. */
    public static byte[] bankCsv(LocalDate valueDate, Debtor debtor, List<Line> transfers) {
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("value_date,debit_iban,beneficiary_name,beneficiary_iban_or_wallet,beneficiary_bank_bic,amount,"
                + "currency,reference,narrative\r\n");
        for (Line t : transfers) {
            sb.append(valueDate).append(',').append(csv(debtor.iban())).append(',').append(csv(t.payeeName()))
                    .append(',').append(csv(t.iban())).append(',').append(csv(t.bic())).append(',')
                    .append(amount(t.amountMinor())).append(',').append(t.currency()).append(',')
                    .append(csv(t.paymentNumber())).append(',').append(csv(clip(t.reference(), 140))).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Cheque list CSV (amount in words is out of scope). */
    public static byte[] chequeList(List<Line> cheques) {
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("cheque_number,cheque_date,payee_name,amount,currency,payment_number,invoices\r\n");
        for (Line c : cheques) {
            sb.append(csv(c.chequeNumber())).append(',').append(c.chequeDate()).append(',')
                    .append(csv(c.payeeName())).append(',').append(amount(c.amountMinor())).append(',')
                    .append(c.currency()).append(',').append(csv(c.paymentNumber())).append(',')
                    .append(csv(c.reference())).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** A text cell that cannot start a formula, whatever the vendor's own text begins with (tab, CR, spaces too). */
    static String csv(String value) {
        return CsvSafe.text(value);
    }

    static String amount(long minor) {
        return BigDecimal.valueOf(minor, 2).toPlainString();
    }

    static String clip(String value, int max) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

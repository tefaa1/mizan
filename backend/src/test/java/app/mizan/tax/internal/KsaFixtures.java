package app.mizan.tax.internal;

/** A KSA UBL 2.1 invoice for tests (RSF-INV-2026-1187 of r2c 10 step 2: net 5,450.00, VAT 817.50). */
public final class KsaFixtures {

    private KsaFixtures() {
    }

    public static String ubl(String number, String net, boolean withQr) {
        java.math.BigDecimal n = new java.math.BigDecimal(net);
        String vat = n.multiply(new java.math.BigDecimal("0.15")).setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();
        String total = n.add(new java.math.BigDecimal(vat)).toPlainString();
        String qr = QrTlv.encode("Red Sea Freight", "300000000000003", "2026-11-29T10:15:00Z", total, vat);
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                         xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
                         xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
                  <cbc:ProfileID>reporting:1.0</cbc:ProfileID>
                  <cbc:ID>%1$s</cbc:ID>
                  <cbc:UUID>uuid-%1$s</cbc:UUID>
                  <cbc:IssueDate>2026-11-29</cbc:IssueDate>
                  <cbc:IssueTime>13:15:00</cbc:IssueTime>
                  <cbc:InvoiceTypeCode name="0100000">388</cbc:InvoiceTypeCode>
                  <cbc:DocumentCurrencyCode>SAR</cbc:DocumentCurrencyCode>
                  <cac:OrderReference><cbc:ID>CN-SA-2026-007</cbc:ID></cac:OrderReference>
                  %5$s
                  <cac:AccountingSupplierParty><cac:Party>
                    <cac:PartyTaxScheme><cbc:CompanyID>300000000000003</cbc:CompanyID></cac:PartyTaxScheme>
                    <cac:PartyLegalEntity><cbc:RegistrationName>Red Sea Freight</cbc:RegistrationName></cac:PartyLegalEntity>
                  </cac:Party></cac:AccountingSupplierParty>
                  <cac:AccountingCustomerParty><cac:Party>
                    <cac:PartyTaxScheme><cbc:CompanyID>311111111111113</cbc:CompanyID></cac:PartyTaxScheme>
                    <cac:PartyLegalEntity><cbc:RegistrationName>Souq Bazaar KSA</cbc:RegistrationName></cac:PartyLegalEntity>
                  </cac:Party></cac:AccountingCustomerParty>
                  <cac:TaxTotal>
                    <cbc:TaxAmount currencyID="SAR">%3$s</cbc:TaxAmount>
                    <cac:TaxSubtotal>
                      <cbc:TaxableAmount currencyID="SAR">%2$s</cbc:TaxableAmount>
                      <cbc:TaxAmount currencyID="SAR">%3$s</cbc:TaxAmount>
                      <cac:TaxCategory><cbc:ID>S</cbc:ID><cbc:Percent>15</cbc:Percent></cac:TaxCategory>
                    </cac:TaxSubtotal>
                  </cac:TaxTotal>
                  <cac:LegalMonetaryTotal>
                    <cbc:LineExtensionAmount currencyID="SAR">%2$s</cbc:LineExtensionAmount>
                    <cbc:TaxExclusiveAmount currencyID="SAR">%2$s</cbc:TaxExclusiveAmount>
                    <cbc:TaxInclusiveAmount currencyID="SAR">%4$s</cbc:TaxInclusiveAmount>
                    <cbc:PayableAmount currencyID="SAR">%4$s</cbc:PayableAmount>
                  </cac:LegalMonetaryTotal>
                  <cac:InvoiceLine>
                    <cbc:ID>1</cbc:ID>
                    <cbc:InvoicedQuantity unitCode="C62">1</cbc:InvoicedQuantity>
                    <cbc:LineExtensionAmount currencyID="SAR">%2$s</cbc:LineExtensionAmount>
                    <cac:TaxTotal><cbc:TaxAmount currencyID="SAR">%3$s</cbc:TaxAmount></cac:TaxTotal>
                    <cac:Item><cbc:Name>Sea freight Jeddah</cbc:Name>
                      <cac:SellersItemIdentification><cbc:ID>FRT-SEA</cbc:ID></cac:SellersItemIdentification>
                      <cac:ClassifiedTaxCategory><cbc:ID>S</cbc:ID><cbc:Percent>15</cbc:Percent></cac:ClassifiedTaxCategory>
                    </cac:Item>
                    <cac:Price><cbc:PriceAmount currencyID="SAR">%2$s</cbc:PriceAmount></cac:Price>
                  </cac:InvoiceLine>
                </Invoice>
                """.formatted(number, net, vat, total, withQr
                ? "<cac:AdditionalDocumentReference><cbc:ID>QR</cbc:ID><cac:Attachment>"
                + "<cbc:EmbeddedDocumentBinaryObject mimeCode=\"text/plain\">" + qr
                + "</cbc:EmbeddedDocumentBinaryObject></cac:Attachment></cac:AdditionalDocumentReference>" : "");
    }
}

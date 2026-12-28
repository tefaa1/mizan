package app.mizan.intake.internal.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.intake.internal.template.FileFormat;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** camt.053 sniffing and reading (docs/spec/r2b.md 11.5), including the XXE guard. */
class Camt053Test {

    static final String DOC = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
              <BkToCstmrStmt>
                <GrpHdr><MsgId>MSG-1</MsgId><CreDtTm>2026-12-01T06:00:00</CreDtTm></GrpHdr>
                <Stmt>
                  <Id>STMT-2026-11</Id>
                  <ElctrncSeqNb>11</ElctrncSeqNb>
                  <Acct><Id><IBAN>EG380019000500000000263180002</IBAN></Id>
                    <Svcr><FinInstnId><BICFI>NBEGEGCX</BICFI></FinInstnId></Svcr></Acct>
                  <Bal><Tp><CdOrPrtry><Cd>OPBD</Cd></CdOrPrtry></Tp><Amt Ccy="EGP">1000.00</Amt>
                    <CdtDbtInd>CRDT</CdtDbtInd><Dt><Dt>2026-10-31</Dt></Dt></Bal>
                  <Bal><Tp><CdOrPrtry><Cd>CLBD</Cd></CdOrPrtry></Tp><Amt Ccy="EGP">1150.50</Amt>
                    <CdtDbtInd>CRDT</CdtDbtInd><Dt><Dt>2026-11-30</Dt></Dt></Bal>
                  <Ntry><Amt Ccy="EGP">200.50</Amt><CdtDbtInd>CRDT</CdtDbtInd>
                    <BookgDt><Dt>2026-11-03</Dt></BookgDt><ValDt><Dt>2026-11-04</Dt></ValDt>
                    <AcctSvcrRef>BNK-1</AcctSvcrRef>
                    <NtryDtls><TxDtls><RmtInf><Ustrd>SWIFT REMITTANCE SWF-2026-10</Ustrd></RmtInf></TxDtls></NtryDtls>
                  </Ntry>
                  <Ntry><Amt Ccy="EGP">50.00</Amt><CdtDbtInd>DBIT</CdtDbtInd>
                    <BookgDt><Dt>2026-11-05</Dt></BookgDt><ValDt><Dt>2026-11-05</Dt></ValDt>
                    <AddtlNtryInf>BANK CHARGES</AddtlNtryInf>
                  </Ntry>
                </Stmt>
              </BkToCstmrStmt>
            </Document>
            """;

    @Test
    void readsBalancesAndSignedEntries() {
        byte[] bytes = DOC.getBytes(StandardCharsets.UTF_8);
        assertThat(RawFiles.sniff(bytes)).isEqualTo(FileFormat.CAMT053);
        Mt940.Statement s = Camt053.parse(bytes);
        assertThat(s.reference()).isEqualTo("STMT-2026-11");
        assertThat(s.accountRef()).isEqualTo("EG380019000500000000263180002");
        assertThat(s.bic()).isEqualTo("NBEGEGCX");
        assertThat(s.opening().amount()).isEqualByComparingTo("1000.00");
        assertThat(s.closing().amount()).isEqualByComparingTo("1150.50");
        assertThat(s.entries()).hasSize(2);
        assertThat(s.entries().get(0).amount()).isEqualByComparingTo(new BigDecimal("200.50"));
        assertThat(s.entries().get(0).narration()).isEqualTo("SWIFT REMITTANCE SWF-2026-10");
        assertThat(s.entries().get(0).bankRef()).isEqualTo("BNK-1");
        assertThat(s.entries().get(1).amount()).isEqualByComparingTo(new BigDecimal("-50.00"));
        assertThat(s.entries().get(1).narration()).isEqualTo("BANK CHARGES");
        assertThat(RawFiles.read(bytes).mt940().entries()).hasSize(2);
    }

    @Test
    void refusesADoctype() {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<Document xmlns=\"urn:iso:std:iso:20022:tech:xsd:camt.053.001.02\"><x>&e;</x></Document>";
        assertThatThrownBy(() -> Camt053.parse(evil.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ReadFailure.class);
    }
}

package app.mizan.payables.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaymentFilesTest {

    static final PaymentFiles.Debtor DEBTOR =
            new PaymentFiles.Debtor("Mizan Demo Egypt", "EG380019000500000000263180002", "NBEGEGCX", "PCB EGP");

    @Test
    void pain001ValidatesAgainstTheSubsetSchemaAndCarriesTheControlSum() {
        var lines = List.of(
                new PaymentFiles.Line("PAY-EG01-2026-000001", "Delta Packaging", "EG800002000156789012345180002",
                        "CIBEEGCX", 2994500, "EGP", "INV 4471, INV 4472", null, null),
                new PaymentFiles.Line("PAY-EG01-2026-000002", "Nile & Sons <Co>", "EG800002000156789012345180003",
                        null, 100, "EGP", null, null, null));
        String xml = new String(PaymentFiles.pain001("RUN-EG01-2026-000001", 2,
                OffsetDateTime.of(2026, 12, 8, 10, 0, 0, 0, ZoneOffset.ofHours(2)), LocalDate.of(2026, 12, 8),
                DEBTOR, lines), StandardCharsets.UTF_8);

        assertThat(xml).contains("<MsgId>RUN-EG01-2026-000001-v2</MsgId>").contains("<NbOfTxs>2</NbOfTxs>")
                .contains("<CtrlSum>29946.00</CtrlSum>").contains("Nile &amp; Sons &lt;Co&gt;");
    }

    @Test
    void csvNeutralizesFormulasAndQuotes() {
        assertThat(PaymentFiles.csv("=SUM(A1)")).isEqualTo("'=SUM(A1)");
        for (String start : new String[] {"\t=1", "\r=1", " =1", "@a", "-1+1"}) {
            assertThat(PaymentFiles.csv(start)).as(start).doesNotStartWith(start.substring(0, 1)).contains("'");
        }
        assertThat(PaymentFiles.csv("a,b")).isEqualTo("\"a,b\"");
        assertThat(PaymentFiles.amount(15255000)).isEqualTo("152550.00");
        String list = new String(PaymentFiles.chequeList(List.of(new PaymentFiles.Line("PAY-1", "Alex Glass", null,
                null, 15255000, "EGP", "AG-7781", "100241", LocalDate.of(2026, 12, 8)))), StandardCharsets.UTF_8);
        assertThat(list).startsWith("﻿cheque_number,").contains("100241,2026-12-08,Alex Glass,152550.00,EGP");
    }

    @Test
    void bankCsvHasOneRowPerTransfer() {
        String csv = new String(PaymentFiles.bankCsv(LocalDate.of(2026, 12, 8), DEBTOR,
                List.of(new PaymentFiles.Line("PAY-1", "Delta", "EG800002000156789012345180002", "CIBEEGCX",
                        2994500, "EGP", "INV 4471", null, null))), StandardCharsets.UTF_8);
        assertThat(csv.split("\r\n")).hasSize(2);
        assertThat(csv).contains("2026-12-08,EG380019000500000000263180002,Delta,");
    }
}

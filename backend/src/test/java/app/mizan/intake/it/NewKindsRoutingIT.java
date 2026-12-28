package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeJobs;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The R2 statement kinds through the pipeline (docs/spec/r2a.md 12.2 NewKindsRoutingIT): the built-in templates,
 * the COMPUTED oracle, cash-count numbering and counted total, and the consumer job of each kind.
 */
@PlatformServicesTest
class NewKindsRoutingIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    IntakeTestKit kit;

    @BeforeEach
    void sandboxWithTheBuiltIns() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        kit.installSeedTemplates();
    }

    @Test
    void aCashCountIsNumberedVerifiedByComputationAndRoutedToBanking() {
        String csv = """
                money_account,counted_at,denomination_minor,quantity
                CASH-HO,2026-12-02T16:00:00+02:00,20000,40
                CASH-HO,2026-12-02T16:00:00+02:00,5000,2
                CASH-HO,2026-12-02T16:00:00+02:00,25,4
                """;
        FileRow file = kit.process("count-1.csv", csv.getBytes(StandardCharsets.UTF_8), StatementKind.CASH_COUNT,
                null);
        assertThat(file.state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(file.oracleMethod()).isEqualTo(OracleMethod.COMPUTED);
        StatementRow count = kit.statement(file.statementId());
        assertThat(count.statementRef()).matches("CNT-[A-Z0-9]+-2026-000001");
        assertThat(count.accountRef()).isEqualTo("CASH-HO");
        assertThat(count.computedNetMinor()).isEqualTo(810_100L);
        JsonNode totals = json.readTree(count.computedTotals());
        assertThat(totals.path("countedMinor").asLong()).isEqualTo(810_100L);
        assertThat(totals.path("countedAt").asString()).isEqualTo("2026-12-02T16:00:00+02:00");
        assertThat(consumerJobs(IntakeJobs.BANKING_PROCESS_STATEMENT, count.id())).isEqualTo(1);

        String second = csv.replace("20000,40", "20000,41");
        FileRow next = kit.process("count-2.csv", second.getBytes(StandardCharsets.UTF_8), StatementKind.CASH_COUNT,
                null);
        assertThat(kit.statement(next.statementId()).statementRef()).endsWith("-2026-000002");
    }

    @Test
    void anUnknownDenominationIsRefused() {
        String csv = """
                money_account,counted_at,denomination_minor,quantity
                CASH-HO,2026-12-02T16:00:00+02:00,30000,1
                """;
        FileRow file = kit.process("count-bad.csv", csv.getBytes(StandardCharsets.UTF_8), StatementKind.CASH_COUNT,
                null);
        assertThat(file.state()).isEqualTo(ImportFileState.REJECTED);
    }

    @Test
    void stockSnapshotsAndIssuedDocumentsReachCloseAndTax() {
        String stock = "sku,location,qty_on_hand\nGLW-SER-30,TRANSIT-WH,120\nGLW-CLN-150,TRANSIT-WH,0\n";
        FileRow snapshot = kit.process("stock-snapshot-2026-11-30.csv", stock.getBytes(StandardCharsets.UTF_8),
                StatementKind.STOCK_SNAPSHOT, null);
        assertThat(snapshot.state()).isEqualTo(ImportFileState.PUBLISHED);
        StatementRow s = kit.statement(snapshot.statementId());
        assertThat(s.periodEnd()).hasToString("2026-11-30");
        assertThat(kit.lines(s.id())).hasSize(2);
        assertThat(json.readTree(kit.lines(s.id()).getFirst().payload()).path("qtyOnHand").asLong()).isEqualTo(120);
        assertThat(consumerJobs(IntakeJobs.CLOSE_PROCESS_STOCK_SNAPSHOT, s.id())).isEqualTo(1);

        String receipts = """
                receipt_uuid,receipt_number,issued_at,order_reference,type,net,vat,total,status
                aa2a6e1c-1111-4c5d-9e0a-000000000001,R-1,2026-11-03T23:30:00+00:00,#SB7510,SALE,500.00,70.00,570.00,VALID
                aa2a6e1c-1111-4c5d-9e0a-000000000002,R-2,2026-11-20T09:00:00+02:00,SB7511,RETURN,100.00,14.00,114.00,VALID
                """;
        FileRow docs = kit.process("ereceipts-2026-11.csv", receipts.getBytes(StandardCharsets.UTF_8),
                StatementKind.ISSUED_DOCUMENTS, null);
        assertThat(docs.state()).isEqualTo(ImportFileState.PUBLISHED);
        StatementRow d = kit.statement(docs.statementId());
        assertThat(d.computedNetMinor()).isEqualTo(57_000L - 11_400L);
        JsonNode first = json.readTree(kit.lines(d.id()).getFirst().payload());
        assertThat(first.path("issuedOn").asString()).isEqualTo("2026-11-04");
        assertThat(first.path("type").asString()).isEqualTo("SALE");
        assertThat(consumerJobs(IntakeJobs.TAX_PROCESS_ISSUED_DOCUMENTS, d.id())).isEqualTo(1);
        assertThat(d.state()).isEqualTo(StatementState.PUBLISHED);
    }

    long consumerJobs(String type, UUID statementId) {
        return owner().sql("select count(*) from work_item where tenant_id = :t and type = :type"
                        + " and payload ->> 'statementId' = :id")
                .param("t", kit.tenant()).param("type", type).param("id", statementId.toString())
                .query(Long.class).single();
    }
}

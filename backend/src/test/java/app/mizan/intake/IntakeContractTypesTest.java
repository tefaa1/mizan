package app.mizan.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The public API's routing rules: which kinds R1 processes and which consumer each published statement reaches. */
class IntakeContractTypesTest {

    @Test
    void releaseTwoProcessesEveryKindAndRoutesItsConsumer() {
        assertThat(Arrays.stream(StatementKind.values()).filter(StatementKind::supportedInR1))
                .containsExactlyInAnyOrder(StatementKind.values());
        assertThat(StatementKind.CARD.publishJobType()).contains(IntakeJobs.BANKING_PROCESS_STATEMENT);
        assertThat(StatementKind.CASH_COUNT.publishJobType()).contains(IntakeJobs.BANKING_PROCESS_STATEMENT);
        assertThat(StatementKind.PAYROLL.publishJobType()).contains(IntakeJobs.PAYABLES_PROCESS_PAYROLL);
        assertThat(StatementKind.STOCK_SNAPSHOT.publishJobType()).contains(IntakeJobs.CLOSE_PROCESS_STOCK_SNAPSHOT);
        assertThat(StatementKind.ISSUED_DOCUMENTS.publishJobType()).contains(IntakeJobs.TAX_PROCESS_ISSUED_DOCUMENTS);
        assertThat(StatementKind.AD_SPEND.publishJobType()).contains(IntakeJobs.PROFITABILITY_PROCESS_AD_SPEND);
        assertThat(StatementKind.PAYOUT.publishJobType()).contains(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT);
        assertThat(StatementKind.MARKETPLACE.publishJobType()).contains(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT);
        assertThat(StatementKind.BALANCE_REPORT.publishJobType()).isEmpty();
        assertThat(StatementKind.REMITTANCE.publishJobType()).contains(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT);
        assertThat(StatementKind.WALLET.publishJobType()).contains(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT);
        assertThat(StatementKind.BANK.publishJobType()).contains(IntakeJobs.BANKING_PROCESS_STATEMENT);
        assertThat(StatementKind.COURIER_RESPONSE.publishJobType()).contains(IntakeJobs.DISPUTES_PROCESS_RESPONSE);
        assertThat(StatementKind.OPENING_TB.publishJobType()).contains(IntakeJobs.LEDGER_GOLIVE_FILE_PUBLISHED);
        assertThat(StatementKind.OPENING_ITEMS.publishJobType()).contains(IntakeJobs.LEDGER_GOLIVE_FILE_PUBLISHED);
    }

    @Test
    void everyKindHasLineTypesAndTheCounterpartyRule() {
        assertThat(Arrays.stream(StatementKind.values()))
                .allMatch(kind -> !kind.lineTypes().isEmpty());
        assertThat(StatementKind.REMITTANCE.lineTypes())
                .containsExactlyInAnyOrder(LineType.PARCEL, LineType.ADJUSTMENT);
        assertThat(StatementKind.BANK.lineTypes()).containsExactlyInAnyOrder(LineType.CREDIT, LineType.DEBIT);
        // A go-live item's type is its line type (docs/spec/ledger.md 11.1).
        assertThat(Arrays.stream(OpenItemType.values()).map(OpenItemType::lineType))
                .containsExactlyInAnyOrderElementsOf(StatementKind.OPENING_ITEMS.lineTypes());
        assertThat(StatementKind.OPENING_TB.lineTypes()).containsExactly(LineType.TB);
        assertThat(EnumSet.allOf(StatementKind.class).stream().filter(kind -> !kind.requiresCounterparty()))
                .containsExactlyInAnyOrder(StatementKind.OPENING_TB, StatementKind.OPENING_ITEMS,
                        StatementKind.CASH_COUNT, StatementKind.PAYROLL, StatementKind.STOCK_SNAPSHOT,
                        StatementKind.ISSUED_DOCUMENTS);
    }

    @Test
    void aPublishedStatementNamesItsConsumer() {
        UUID statement = UUID.randomUUID();
        UUID entity = UUID.randomUUID();
        UUID swift = UUID.randomUUID();
        StatementPublished first = new StatementPublished(statement, entity, StatementKind.REMITTANCE, swift, 1, null);
        assertThat(first.consumerJobType()).isEqualTo(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT);
        assertThat(new StatementPublished(UUID.randomUUID(), entity, StatementKind.REMITTANCE, swift, 2, statement)
                .supersedesStatementId()).isEqualTo(statement);
        assertThatThrownBy(() -> new StatementPublished(statement, entity, StatementKind.REMITTANCE, swift, 2, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StatementPublished(statement, entity, StatementKind.BALANCE_REPORT, null, 1, null)
                .consumerJobType()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyTheRowIdentityTierNeedsASpotCheck() {
        assertThat(Arrays.stream(OracleMethod.values()).filter(OracleMethod::requiresSpotCheck))
                .containsExactly(OracleMethod.ROW_IDENTITY);
    }
}

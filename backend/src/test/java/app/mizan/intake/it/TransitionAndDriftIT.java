package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.StatementState;
import app.mizan.intake.TransitionStatement;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.parse.OracleTest;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.TransitionStatementJob;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;

/** intake.transition-statement (order tolerant) and template drift (docs/spec/intake.md 8.8, 8.11). */
@PlatformServicesTest
class TransitionAndDriftIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    IntakeTestKit kit;
    UUID swiftTemplate;

    @BeforeEach
    void sandboxWithTheSeedTemplates() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        swiftTemplate = kit.installSeedTemplates().getFirst().templateId();
    }

    @Test
    void transitionsAreAppliedInOrderEvenWhenTheyArriveOutOfOrder() {
        UUID statement = kit.process("swift-statement-2026-10.csv").statementId();
        // POSTED -> BANKED arrives before PUBLISHED -> MATCHED -> POSTED: the handler throws (the queue retries)
        TransitionStatementJob handler = context.getBean(TransitionStatementJob.class);
        JsonNode banked = json.valueToTree(new TransitionStatement(statement, StatementState.POSTED,
                StatementState.BANKED, "SYSTEM", "banked"));
        assertThatThrownBy(() -> kit.system(() -> {
            try {
                handler.handle(banked);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return null;
        })).isInstanceOf(RuntimeException.class);
        assertThat(kit.statement(statement).state()).isEqualTo(StatementState.PUBLISHED);
        kit.transition(statement, StatementState.PUBLISHED, StatementState.MATCHED);
        kit.transition(statement, StatementState.MATCHED, StatementState.POSTED);
        kit.system(() -> {
            try {
                handler.handle(banked);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        assertThat(kit.statement(statement).state()).isEqualTo(StatementState.BANKED);
        // a late duplicate is a no-op, an impossible one is ignored with an audit
        kit.transition(statement, StatementState.MATCHED, StatementState.POSTED);
        assertThat(kit.statement(statement).state()).isEqualTo(StatementState.BANKED);
        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t and subject_id = :s"
                        + " and action = 'statement.state_changed'")
                .param("t", kit.tenant()).param("s", statement.toString()).query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void aParseErrorRejectsTheFileAndSuspendsTheActiveTemplate() {
        String text = new String(GoldenFiles.file("swift-statement-2026-10.csv"), StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        String[] cells = lines[3].split(",", -1);
        cells[8] = "abc";
        lines[3] = String.join(",", cells);
        FileRow file = kit.process("swift-statement-2026-10-broken.csv", String.join("\n", lines).getBytes(StandardCharsets.UTF_8),
                null, null);
        assertThat(file.state()).isEqualTo(ImportFileState.REJECTED);
        assertThat(file.rejectReason()).isEqualTo(RejectReason.PARSE_ERRORS);
        assertThat(file.errorCount()).isPositive();
        assertThat(file.errors()).contains("\"row\": 4");
        assertThat(file.statementId()).isNull();
        assertThat(kit.template(swiftTemplate).state()).isEqualTo(TemplateState.SUSPENDED);
        assertThat(kit.template(swiftTemplate).suspendedByFileId()).isEqualTo(file.id());

        // while SUSPENDED the layout goes to the mapper
        FileRow next = kit.process("swift-statement-2026-10.csv");
        assertThat(next.state()).isEqualTo(ImportFileState.NEEDS_MAPPING);
    }

    @Test
    void aFailedOracleRejectsAndSuspends() {
        FileRow file = kit.process("swift-statement-2026-10-tampered.csv", OracleTest.tamperedSwift("10.00", true), null, null);
        assertThat(file.state()).isEqualTo(ImportFileState.REJECTED);
        assertThat(file.rejectReason()).isEqualTo(RejectReason.ORACLE_FAILED);
        assertThat(file.oracleReport()).contains("ROW_IDENTITY");
        assertThat(kit.template(swiftTemplate).state()).isEqualTo(TemplateState.SUSPENDED);
    }
}

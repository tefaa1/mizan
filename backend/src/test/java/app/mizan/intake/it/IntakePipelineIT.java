package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import app.mizan.intake.CourierResponseLine;
import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeJobs;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.ResponseDecision;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.LineRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.read.HardeningTest;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.security.DemoBrowser;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/** Every generator file through intake.process-file with the shipped templates (docs/spec/intake.md 13.2). */
@PlatformServicesTest
class IntakePipelineIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    IntakeTestKit kit;

    @BeforeEach
    void sandboxWithTheSeedTemplates() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        assertThat(kit.installSeedTemplates()).hasSize(13);
        assertThat(kit.installSeedTemplates()).hasSize(13);
    }

    @Test
    void everyKnownLayoutIsPublishedThroughItsTemplate() {
        FileRow swift = kit.process("swift-statement-2026-10.csv");
        assertThat(swift.state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(swift.oracleMethod()).isEqualTo(OracleMethod.SUMMARY_TOTALS);
        StatementRow october = kit.statement(swift.statementId());
        assertThat(october.statementKey()).isEqualTo("SWIFT:SWF-2026-10");
        assertThat(october.lineCount()).isEqualTo(172);
        assertThat(october.computedNetMinor()).isEqualTo(7_580_097L);
        assertThat(october.declaredNetMinor()).isEqualTo(7_580_097L);
        assertThat(october.state()).isEqualTo(StatementState.PUBLISHED);
        assertThat(october.revision()).isEqualTo(1);
        assertThat(consumerJobs(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT, october.id())).isEqualTo(1);

        for (String nile : List.of("nile-statement-2026-11-01.xlsx", "nile-statement-2026-11-08.xlsx")) {
            assertThat(kit.process(nile).state()).as(nile).isEqualTo(ImportFileState.PUBLISHED);
        }
        FileRow shiphub = kit.process("shiphub-statement-2026-11-01.xlsx");
        assertThat(shiphub.state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(kit.lines(shiphub.statementId())).anySatisfy(line -> assertThat(line.carrierCode()).isNotNull());

        FileRow pcb = kit.process("pcb-statement-2026-11.xlsx");
        assertThat(pcb.state()).isEqualTo(ImportFileState.PUBLISHED);
        StatementRow pcbStatement = kit.statement(pcb.statementId());
        assertThat(pcbStatement.openingBalanceMinor()).isEqualTo(38_002_509L);
        assertThat(pcbStatement.closingBalanceMinor()).isEqualTo(45_142_245L);
        assertThat(pcbStatement.accountRef()).isNotBlank();
        assertThat(consumerJobs(IntakeJobs.BANKING_PROCESS_STATEMENT, pcbStatement.id())).isEqualTo(1);

        FileRow dtb = kit.process("dtb-statement-2026-11.mt940");
        assertThat(dtb.state()).isEqualTo(ImportFileState.PUBLISHED);
        StatementRow dtbStatement = kit.statement(dtb.statementId());
        assertThat(dtbStatement.openingBalanceMinor()).isEqualTo(13_440_235L);
        assertThat(dtbStatement.closingBalanceMinor()).isEqualTo(32_596_586L);

        FileRow response = kit.process("swift-claim-response.csv");
        assertThat(response.state()).isEqualTo(ImportFileState.PUBLISHED);
        List<LineRow> responses = kit.lines(response.statementId());
        assertThat(responses).hasSize(3);
        List<CourierResponseLine> decisions = responses.stream()
                .map(line -> json.readValue(line.payload(), CourierResponseLine.class)).toList();
        assertThat(decisions).filteredOn(d -> d.decision() == ResponseDecision.ACCEPTED).hasSize(2);
        assertThat(decisions).filteredOn(d -> d.decision() == ResponseDecision.REJECTED)
                .singleElement().extracting(CourierResponseLine::reasonCode).isEqualTo("RTS-CONFIRMED");
        assertThat(consumerJobs(IntakeJobs.DISPUTES_PROCESS_RESPONSE, response.statementId())).isEqualTo(1);

        for (String golive : List.of("opening-tb.csv", "opening-items-swift-pending-cod.csv",
                "opening-items-swift-remittance-in-transit.csv", "opening-items-bank-balances.csv")) {
            FileRow file = kit.process(golive);
            assertThat(file.state()).as(golive).isEqualTo(ImportFileState.PUBLISHED);
            assertThat(file.oracleMethod()).as(golive).isEqualTo(OracleMethod.GOLIVE_TIE_OUT);
            assertThat(consumerJobs(IntakeJobs.LEDGER_GOLIVE_FILE_PUBLISHED, file.statementId())).isEqualTo(1);
        }

        FileRow nileNew = kit.process("nile-statement-2026-11-26.xlsx");
        assertThat(nileNew.state()).isEqualTo(ImportFileState.NEEDS_MAPPING);
        assertThat(nileNew.statementId()).isNull();
        assertThat(audit("import_file.needs_mapping", nileNew.id())).isEqualTo(1);
        assertThat(audit("import_file.published", swift.id())).isEqualTo(1);
    }

    @Test
    void unsafeAndUnsupportedFilesAreRejectedAtTheScan() {
        Map<String, RejectReason> cases = Map.of(
                "bomb.xlsx", RejectReason.UNSAFE_CONTENT,
                "xxe.xlsx", RejectReason.UNSAFE_CONTENT,
                "macro.xlsx", RejectReason.UNSAFE_CONTENT,
                "statement.pdf", RejectReason.UNSUPPORTED_FORMAT);
        Map<String, byte[]> bytes = Map.of("bomb.xlsx", HardeningTest.zipBomb(), "xxe.xlsx", HardeningTest.xxe(),
                "macro.xlsx", HardeningTest.macroWorkbook(), "statement.pdf", "%PDF-1.7\n".getBytes());
        cases.forEach((name, reason) -> {
            FileRow file = kit.process(name, bytes.get(name), null, null);
            assertThat(file.state()).as(name).isEqualTo(ImportFileState.REJECTED);
            assertThat(file.rejectReason()).as(name).isEqualTo(reason);
            assertThat(file.format()).as(name).isNull();
        });
        assertThatThrownBy(() -> kit.upload("huge.csv", new byte[25 * 1024 * 1024 + 1], null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theSameBytesTwiceAnswerTheExistingFile() throws Exception {
        byte[] bytes = GoldenFiles.file("pcb-statement-2026-11.xlsx");
        MvcResult first = upload("pcb-statement-2026-11.xlsx", bytes);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        UUID id = UUID.fromString(json.readTree(DemoBrowser.body(first)).at("/file/id").asString());
        MvcResult second = upload("copy.xlsx", bytes);
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(DemoBrowser.body(second)).contains("\"duplicateOf\":\"" + id + "\"");
        kit.runJobs();
        assertThat(kit.file(id).state()).isEqualTo(ImportFileState.PUBLISHED);

        MvcResult detail = mvc.perform(get("/api/import-files/{id}", id)
                .with(kit.sandbox.as(TestSandbox.ACCOUNTANT, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(detail.getResponse().getStatus()).isEqualTo(200);
        assertThat(detail.getResponse().getHeader("ETag")).isNotBlank();
        assertThat(DemoBrowser.body(detail)).contains("SUMMARY_TOTALS");

        MvcResult tooBig = mvc.perform(multipart("/api/import-files")
                        .file(new MockMultipartFile("file", "big.csv", "text/csv", new byte[25 * 1024 * 1024 + 1]))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .with(kit.sandbox.as(TestSandbox.ACCOUNTANT, IntakePermissions.INTAKE_UPLOAD)).with(xsrf()))
                .andReturn();
        assertThat(tooBig.getResponse().getStatus()).isEqualTo(413);
        MvcResult empty = mvc.perform(multipart("/api/import-files")
                        .file(new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .with(kit.sandbox.as(TestSandbox.ACCOUNTANT, IntakePermissions.INTAKE_UPLOAD)).with(xsrf()))
                .andReturn();
        assertThat(empty.getResponse().getStatus()).isEqualTo(400);
        assertThat(DemoBrowser.body(empty)).contains("empty_file");
        MvcResult badKind = mvc.perform(multipart("/api/import-files")
                        .file(new MockMultipartFile("file", "w.csv", "text/csv", "a,b\n1,2\n".getBytes()))
                        .param("kind", StatementKind.WALLET.name())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .with(kit.sandbox.as(TestSandbox.ACCOUNTANT, IntakePermissions.INTAKE_UPLOAD)).with(xsrf()))
                .andReturn();
        // R2 reads every kind: a WALLET hint is accepted (r2c 2.x)
        assertThat(badKind.getResponse().getStatus()).isEqualTo(201);
    }

    MvcResult upload(String name, byte[] bytes) throws Exception {
        return mvc.perform(multipart("/api/import-files")
                        .file(new MockMultipartFile("file", name, "application/octet-stream", bytes))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .with(kit.sandbox.as(TestSandbox.ACCOUNTANT, IntakePermissions.INTAKE_UPLOAD)).with(xsrf()))
                .andReturn();
    }

    long consumerJobs(String type, UUID statementId) {
        return owner().sql("select count(*) from work_item where tenant_id = :t and type = :type"
                        + " and payload ->> 'statementId' = :id")
                .param("t", kit.tenant()).param("type", type).param("id", statementId.toString())
                .query(Long.class).single();
    }

    long audit(String action, UUID subjectId) {
        return owner().sql("select count(*) from audit_event where tenant_id = :t and action = :a and subject_id = :s")
                .param("t", kit.tenant()).param("a", action).param("s", subjectId.toString())
                .query(Long.class).single();
    }
}

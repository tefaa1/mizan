package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.security.DemoBrowser;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Intake rows are tenant-isolated by RLS (docs/spec/intake.md 4.7). */
@PlatformServicesTest
class IntakeRlsIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Test
    void everyIntakeTableForcesRowLevelSecurity() {
        List<String> open = owner().sql("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace"
                        + " where n.nspname = 'intake' and c.relkind = 'r'"
                        + " and not (c.relrowsecurity and c.relforcerowsecurity)")
                .query(String.class).list();
        assertThat(open).isEmpty();
    }

    @Test
    void anotherTenantSeesNothing() throws Exception {
        IntakeTestKit a = new IntakeTestKit(context, TestSandbox.create(mvc));
        a.installSeedTemplates();
        FileRow file = a.process("pcb-statement-2026-11.xlsx");
        IntakeTestKit b = new IntakeTestKit(context, TestSandbox.create(mvc));

        MvcResult mine = mvc.perform(get("/api/import-files/{id}", file.id())
                .with(a.sandbox.as(TestSandbox.ANALYST, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(mine.getResponse().getStatus()).isEqualTo(200);
        MvcResult theirs = mvc.perform(get("/api/import-files/{id}", file.id())
                .with(b.sandbox.as(TestSandbox.ANALYST, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(theirs.getResponse().getStatus()).isEqualTo(404);
        assertThat(DemoBrowser.body(theirs)).contains("import_file_not_found");
        MvcResult statement = mvc.perform(get("/api/statements/{id}", file.statementId())
                .with(b.sandbox.as(TestSandbox.ANALYST, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(statement.getResponse().getStatus()).isEqualTo(404);
        MvcResult list = mvc.perform(get("/api/statements")
                .with(b.sandbox.as(TestSandbox.ANALYST, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(DemoBrowser.body(list)).contains("\"total\":0");
        MvcResult templates = mvc.perform(get("/api/templates")
                .with(b.sandbox.as(TestSandbox.ANALYST, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(DemoBrowser.body(templates)).contains("\"total\":0");
        assertThat(b.system(() -> context.getBean(app.mizan.intake.internal.pipeline.IntakeStore.class)
                .findFile(file.id()))).isEmpty();
    }
}

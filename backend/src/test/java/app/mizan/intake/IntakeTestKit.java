package app.mizan.intake;

import static app.mizan.platform.tenancy.TestTenants.asSystem;

import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.pipeline.IntakePipeline;
import app.mizan.intake.internal.pipeline.IntakeStore;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.pipeline.ProcessFileJob;
import app.mizan.intake.internal.pipeline.ResumeWaitingFilesJob;
import app.mizan.intake.internal.pipeline.TransitionStatementJob;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.jobs.TestJobRunners;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Intake fixtures for the integration tests: a sandbox with the seed templates, uploads and job runs. */
public final class IntakeTestKit {

    private final ApplicationContext context;
    private final TransactionTemplate transactions;
    private final IntakeStore store;
    public final TestSandbox sandbox;

    public IntakeTestKit(ApplicationContext context, TestSandbox sandbox) {
        this.context = context;
        this.sandbox = sandbox;
        this.transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        this.store = context.getBean(IntakeStore.class);
    }

    public UUID tenant() {
        return sandbox.tenantId();
    }

    /** Installs the shipped templates with {@code seedInstalls} (all but Nile V2). */
    public List<IntakeApi.InstalledTemplate> installSeedTemplates() {
        return system(() -> context.getBean(IntakeSeedApi.class).installSeedTemplates(GoldenFiles.files()::get));
    }

    /** Uploads through the Java API as the system and runs the pipeline to its stop. */
    public FileRow process(String fileName) {
        return process(fileName, GoldenFiles.file(fileName), null, null);
    }

    public FileRow process(String fileName, byte[] bytes, StatementKind kind, UUID counterparty) {
        IntakeApi.UploadOutcome outcome = upload(fileName, bytes, kind, counterparty);
        runJobs();
        return file(outcome.importFileId());
    }

    public IntakeApi.UploadOutcome upload(String fileName, byte[] bytes, StatementKind kind, UUID counterparty) {
        return system(() -> context.getBean(IntakeApi.class).upload(new IntakeApi.FileUpload(sandbox.entityId(),
                fileName, "application/octet-stream", bytes, kind, counterparty)));
    }

    /** Runs intake's jobs until none is due. */
    public int runJobs() {
        int total = 0;
        for (int i = 0; i < 50; i++) {
            int ran = TestJobRunners.runDue(context, java.util.stream.Stream.concat(
                    java.util.stream.Stream.of(context.getBean(ProcessFileJob.class),
                            context.getBean(TransitionStatementJob.class),
                            context.getBean(ResumeWaitingFilesJob.class)),
                    context.getBeanProvider(app.mizan.intake.ai.DraftTemplateJob.class).stream())
                    .toArray(app.mizan.platform.jobs.JobHandler[]::new));
            total += ran;
            if (ran == 0) {
                break;
            }
        }
        return total;
    }

    public FileRow file(UUID id) {
        return system(() -> store.findFile(id).orElseThrow());
    }

    public StatementRow statement(UUID id) {
        return system(() -> store.findStatement(id).orElseThrow());
    }

    public TemplateRow template(UUID id) {
        return system(() -> store.findTemplate(id).orElseThrow());
    }

    public List<IntakeStore.LineRow> lines(UUID statementId) {
        return system(() -> store.allLines(statementId));
    }

    public UUID party(String code) {
        return system(() -> context.getBean(app.mizan.platform.party.Parties.class).findByCode(code).orElseThrow()
                .id());
    }

    /** Moves a statement through intake's transition job, as a consumer would. */
    public void transition(UUID statementId, StatementState from, StatementState to) {
        system(() -> context.getBean(app.mizan.platform.jobs.JobQueue.class).enqueue(IntakeJobs.TRANSITION_STATEMENT,
                new TransitionStatement(statementId, from, to, "SYSTEM", "test")));
        runJobs();
    }

    public <T> T system(java.util.function.Supplier<T> work) {
        return asSystem(transactions, sandbox.tenantId(), status -> work.get());
    }

    public static String fileEntity() {
        return IntakePipeline.FILE;
    }
}

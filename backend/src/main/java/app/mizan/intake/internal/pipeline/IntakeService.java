package app.mizan.intake.internal.pipeline;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeApi;
import app.mizan.intake.IntakeJobs;
import app.mizan.intake.ProcessFile;
import app.mizan.intake.internal.parse.LayoutFingerprint;
import app.mizan.intake.internal.parse.LineIdentity;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.read.ReadFailure;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateDslRules;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.IngestionProgress;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.text.ArabicText;
import app.mizan.platform.time.AppClock;
import app.mizan.intake.StatementKind;
import app.mizan.platform.party.Parties;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** {@link IntakeApi}: uploads (HTTP and in-process) and the seed's template installs (docs/spec/intake.md 8.1, 9.1). */
@Service
public class IntakeService implements IntakeApi {

    /** An upload and whether it was a duplicate of a live file. */
    public record Uploaded(FileRow file, boolean duplicate) {
    }

    private final IntakePipeline pipeline;
    private final IntakeStore store;
    private final Documents documents;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final AppClock clock;
    private final SystemUsers systemUsers;
    private final CurrentUser currentUser;
    private final app.mizan.platform.entity.LegalEntities entities;
    private final Parties parties;
    private final SyntheticFiles syntheticFiles;

    public IntakeService(IntakePipeline pipeline, IntakeStore store, Documents documents, AuditLog audit, JobQueue jobs,
            AppClock clock, SystemUsers systemUsers, CurrentUser currentUser,
            app.mizan.platform.entity.LegalEntities entities, Parties parties,
            SyntheticFiles syntheticFiles) {
        this.syntheticFiles = syntheticFiles;
        this.parties = parties;
        this.entities = entities;
        this.pipeline = pipeline;
        this.store = store;
        this.documents = documents;
        this.audit = audit;
        this.jobs = jobs;
        this.clock = clock;
        this.systemUsers = systemUsers;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public UploadOutcome upload(FileUpload upload) {
        Uploaded uploaded = store(upload);
        return new UploadOutcome(uploaded.file().id(), uploaded.file().state(), uploaded.duplicate());
    }

    /** The HTTP upload (8.1): request checks with problem codes, then {@link #store}. */
    @Transactional
    public Uploaded uploadOverHttp(UUID entityId, MultipartFile file, StatementKind kind, UUID counterparty) {
        if (file == null) {
            throw IntakeWorkbench.validation("file", "A file part is required");
        }
        if (file.isEmpty() || file.getSize() == 0) {
            throw DomainException.badRequest("empty_file", "The file is empty");
        }
        if (file.getSize() > RawFiles.MAX_BYTES) {
            throw new DomainException("payload_too_large", "The file is larger than 25 MB",
                    HttpStatus.PAYLOAD_TOO_LARGE);
        }
        if (kind != null && !kind.supportedInR1()) {
            throw new DomainException("kind_not_supported", kind + " statements are not supported in this release",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        if (counterparty != null && parties.find(counterparty).isEmpty()) {
            throw new DomainException("counterparty_unknown", "No party " + counterparty + " in the tenant",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        syntheticFiles.check(bytes);
        String name = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String type = file.getContentType() == null ? "application/octet-stream" : file.getContentType();
        return store(new FileUpload(entityId, name, type, bytes, kind, counterparty));
    }

    /** Dedupe, store, insert UPLOADED, queue process-file (8.1 steps 2-3). */
    @Transactional
    public Uploaded store(FileUpload upload) {
        byte[] bytes = upload.content();
        if (bytes.length == 0) {
            throw new IllegalArgumentException("The file is empty");
        }
        if (bytes.length > RawFiles.MAX_BYTES) {
            throw new IllegalArgumentException("The file is larger than 25 MB");
        }
        byte[] sha = sha256(bytes);
        Optional<FileRow> existing = store.findLiveFileBySha(upload.entityId(), sha);
        if (existing.isPresent()) {
            return new Uploaded(existing.get(), true);
        }
        Instant now = clock.instant();
        UUID fileId = Ids.newId();
        String fileName = cleanFileName(upload.fileName());
        String contentType = upload.contentType().isBlank() ? "application/octet-stream" : upload.contentType();
        DocumentRef document = documents.store(new NewDocument(upload.entityId(), DocumentKind.UPLOAD,
                IntakePipeline.FILE, fileId, null, fileName, contentType, null), bytes);
        UUID uploader = currentUser.isAuthenticated() ? currentUser.userId() : systemUsers.id();
        store.insertFile(fileId, upload.entityId(), fileName, contentType, bytes.length, sha, document.id(),
                upload.kindHint(), upload.counterpartyHint(), uploader, now);
        jobs.enqueueOnce(IntakeJobs.PROCESS_FILE, fileId + ":" + ImportFileState.UPLOADED, new ProcessFile(fileId));
        audit.recordForEntity(upload.entityId(), "import_file.uploaded", IntakePipeline.FILE, fileId.toString(),
                "Uploaded " + fileName, IntakePipeline.data("fileName", fileName, "sizeBytes", bytes.length, "sha256",
                        HexFormat.of().formatHex(sha), "kind", upload.kindHint(), "counterpartyPartyId",
                        upload.counterpartyHint()));
        pipeline.progress(fileId, ImportFileState.UPLOADED, IngestionProgress.Step.UPLOAD, 5);
        return new Uploaded(store.findFile(fileId).orElseThrow(), false);
    }

    @Override
    @Transactional
    public InstalledTemplate installActiveTemplate(TemplateInstall install) {
        TemplateDsl dsl = TemplateDslCodec.read(install.dsl());
        List<TemplateDslRules.Problem> problems = TemplateDslRules.check(install.kind(), dsl);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Template " + install.name() + " is invalid: " + problems);
        }
        FileFormat format;
        String fingerprint;
        try {
            format = RawFiles.sniff(install.sample());
            RawBook book = RawFiles.read(install.sample(), format, null);
            fingerprint = LayoutFingerprint.of(book).fingerprint();
        } catch (ReadFailure failure) {
            throw new IllegalArgumentException("Sample " + install.sampleFileName() + " is unreadable: "
                    + failure.getMessage(), failure);
        }
        UUID entityId = app.mizan.platform.tenancy.EntityScope.current().isEmpty() ? entities.primary().id()
                : app.mizan.platform.tenancy.EntityScope.current().getFirst();
        FileRow sample = new FileRow(Ids.newId(), entityId, install.sampleFileName(), "application/octet-stream",
                install.sample().length, LineIdentity.sha256(install.sample()), null, format, install.kind(),
                install.counterpartyPartyId(), fingerprint, ImportFileState.SCANNED, null, null, null, null, null, 0,
                null, null, null, null, null, null, null, 0, null, null);
        IntakePipeline.Evaluation e = pipeline.evaluate(sample, install.sample(), dsl, install.kind(),
                install.counterpartyPartyId());
        if (e.reject() != null || e.oracle() == null || e.oracle().outcome() != ImportFileState.VERIFIED) {
            throw new IllegalArgumentException("Sample " + install.sampleFileName() + " does not verify with "
                    + install.name() + ": " + (e.reject() != null ? e.reject() + " " + e.rejectDetail()
                    : e.oracle().report().badge()));
        }
        Optional<TemplateRow> active = store.activeByFingerprint(fingerprint);
        if (active.isPresent()) {
            TemplateRow t = active.get();
            return new InstalledTemplate(t.id(), t.familyId(), t.templateVersion(), t.fingerprint(),
                    e.oracle().method());
        }
        Instant now = clock.instant();
        UUID id = Ids.newId();
        UUID system = systemUsers.id();
        store.insertTemplate(id, id, 1, install.name(), install.kind(), install.counterpartyPartyId(), format,
                fingerprint, TemplateDslCodec.write(dsl).toString(), TemplateState.ACTIVE, TemplateSource.SEED, system,
                system, now);
        audit.record(Actor.system(), "template.installed", IntakePipeline.TEMPLATE, id.toString(),
                "Installed " + install.name(), IntakePipeline.data("familyId", id, "templateVersion", 1, "source",
                        TemplateSource.SEED, "fingerprint", fingerprint));
        return new InstalledTemplate(id, id, 1, fingerprint, e.oracle().method());
    }

    static String cleanFileName(String raw) {
        String name = raw == null ? "" : raw;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        name = ArabicText.canonicalize(name.substring(slash + 1)).strip();
        StringBuilder clean = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            clean.append(Character.isISOControl(c) ? '_' : c);
        }
        name = clean.toString();
        if (name.isBlank()) {
            name = "upload";
        }
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

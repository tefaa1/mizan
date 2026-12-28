package app.mizan.intake.internal.pipeline;

import app.mizan.intake.CanonicalLine;
import app.mizan.intake.ImportFileState;
import app.mizan.intake.internal.pipeline.IntakePipeline.Evaluation;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.LineRow;
import app.mizan.intake.internal.pipeline.IntakeStore.NewLine;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.web.ImportFileDtos.ImportFileView;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.intake.web.StatementDtos.StatementLineView;
import app.mizan.intake.web.StatementDtos.StatementView;
import app.mizan.intake.web.TemplateDtos.ImportTemplateView;
import app.mizan.intake.web.TemplateDtos.TemplatePreviewView;
import app.mizan.intake.web.TemplateDtos.TemplateRefView;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Rows to REST views. */
public final class Views {

    static final int PREVIEW_ERRORS = 50;
    static final int PREVIEW_LINES = 20;

    private Views() {
    }

    public static ImportFileView file(FileRow f) {
        return new ImportFileView(f.id(), f.entityId(), f.fileName(), f.sha256Hex(), f.sizeBytes(), f.format(),
                f.kind(), f.counterpartyPartyId(), f.state(), f.rejectReason(), f.templateId(), f.templateVersion(),
                f.oracleMethod(), f.rowCount(), f.errorCount(), f.statementId(), f.documentId(), f.uploadedBy(),
                f.uploadedAt(), f.stateChangedAt());
    }

    public static ImportTemplateView template(TemplateRow t) {
        return new ImportTemplateView(t.id(), t.familyId(), t.templateVersion(), t.name(), t.kind(),
                t.counterpartyPartyId(), t.format(), t.fingerprint(), t.state(), t.source(), t.authorId(),
                t.activatedBy(), t.activatedAt(), t.suspendedAt(), t.suspendedReason(), t.previewImportFileId(),
                t.previewOutcome(), t.previewOracleMethod(), t.previewedAt(), t.spotCheckPassedAt() != null,
                t.version(), t.createdAt(), t.updatedAt(), TemplateDslCodec.read(t.dsl()), t.aiCorrelationId());
    }

    public static TemplateRefView ref(TemplateRow t) {
        return new TemplateRefView(t.id(), t.familyId(), t.templateVersion(), t.name(), t.state(), t.source());
    }

    public static StatementView statement(StatementRow s) {
        return new StatementView(s.id(), s.entityId(), s.importFileId(), s.kind(), s.counterpartyPartyId(),
                s.statementRef(), s.statementKey(), s.periodStart(), s.periodEnd(), s.statementDate(), s.accountRef(),
                s.revision(), s.supersedesStatementId(), s.supersededByStatementId(), s.state(), s.oracleMethod(),
                s.currency(), s.openingBalanceMinor(), s.closingBalanceMinor(), s.declaredNetMinor(),
                s.computedNetMinor(), s.lineCount(), s.linesHash(), s.publishedAt(), s.stateChangedAt());
    }

    public static StatementLineView line(LineRow l, JsonMapper json) {
        return new StatementLineView(l.id(), l.lineNo(), l.lineType(), l.lineKey(), l.sourceRow(), l.txnDate(),
                l.valueDate(), l.reference(), l.awb(), l.carrierCode(), l.amountMinor(), l.currency(), l.description(),
                json.readValue(l.payload(), CanonicalLine.class));
    }

    static StatementLineView line(NewLine l, CanonicalLine line) {
        return new StatementLineView(null, l.lineNo(), l.lineType(), l.lineKey(), l.sourceRow(), l.txnDate(),
                l.valueDate(), l.reference(), l.awb(), l.carrierCode(), l.amountMinor(), l.currency(), l.description(),
                line);
    }

    /** The stored preview (D5: no ids in jsonb). */
    static TemplatePreviewView storedPreview(Evaluation e, ImportFileState outcome, Instant now) {
        List<RowErrorView> errors = e.parse().errors();
        List<StatementLineView> sample = new ArrayList<>();
        List<CanonicalLine> canonical = e.parse().canonicalLines();
        for (int i = 0; i < Math.min(PREVIEW_LINES, e.lines().size()); i++) {
            sample.add(line(e.lines().get(i), canonical.get(i)));
        }
        return new TemplatePreviewView(null, null, 0, outcome, e.reject(), e.oracle() == null ? null
                : e.oracle().report(), e.header(), e.parse().lines().size(), errors.size(),
                errors.subList(0, Math.min(PREVIEW_ERRORS, errors.size())), sample, e.linesHash(),
                e.parse().warnings(), now, null, e.canonicalLinesSha256(), e.bindings());
    }

    /** The stored preview of a template with its ids. */
    public static TemplatePreviewView preview(TemplateRow t, JsonMapper json) {
        if (t.previewReport() == null) {
            return null;
        }
        TemplatePreviewView p = json.readValue(t.previewReport(), TemplatePreviewView.class);
        return new TemplatePreviewView(t.previewImportFileId(), t.id(), t.templateVersion(), p.outcome(),
                p.rejectReason(), p.oracle(), p.header(), p.rowCount(), p.errorCount(), p.errors(), p.sampleLines(),
                p.linesHash(), p.warnings(), p.previewedAt(), t.aiCorrelationId(), p.canonicalLinesSha256(),
                p.bindings() == null ? List.of() : p.bindings());
    }

    static Map<DeclaredTotal, Long> totals(String jsonText, JsonMapper json) {
        Map<DeclaredTotal, Long> totals = new EnumMap<>(DeclaredTotal.class);
        if (jsonText == null) {
            return totals;
        }
        JsonNode node = json.readTree(jsonText);
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            totals.put(DeclaredTotal.valueOf(entry.getKey()), entry.getValue().asLong());
        }
        return totals;
    }

    static String cursor(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    static String decodeCursor(String cursor) {
        try {
            return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw app.mizan.platform.web.DomainException.badRequest("invalid_cursor", "The cursor is not valid");
        }
    }
}

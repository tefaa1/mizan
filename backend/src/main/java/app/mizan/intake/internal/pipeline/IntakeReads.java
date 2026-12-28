package app.mizan.intake.internal.pipeline;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.LineRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.read.CellRange;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.read.ReadFailure;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.ImportFileDtos.AiDraftView;
import app.mizan.intake.web.ImportFileDtos.CellType;
import app.mizan.intake.web.ImportFileDtos.GridCellView;
import app.mizan.intake.web.ImportFileDtos.GridRowView;
import app.mizan.intake.web.ImportFileDtos.GridSheetView;
import app.mizan.intake.web.ImportFileDtos.ImportFileDetail;
import app.mizan.intake.web.ImportFileDtos.ImportFileGrid;
import app.mizan.intake.web.ImportFileDtos.ImportFileView;
import app.mizan.intake.web.ImportFileDtos.OracleReportView;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.intake.web.ImportFileDtos.SpotCheckView;
import app.mizan.intake.web.StatementDtos.ChangeType;
import app.mizan.intake.web.StatementDtos.LineChangeView;
import app.mizan.intake.web.StatementDtos.StatementDetail;
import app.mizan.intake.web.StatementDtos.StatementDiffView;
import app.mizan.intake.web.StatementDtos.StatementLineView;
import app.mizan.intake.web.StatementDtos.StatementView;
import app.mizan.intake.web.TemplateDtos.ImportTemplateView;
import app.mizan.intake.web.TemplateDtos.TemplatePreviewView;
import app.mizan.intake.web.TemplateDtos.TemplateRefView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.text.ArabicText;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The read endpoints (docs/spec/intake.md 8.13), all in the current entity. */
@Service
@Transactional(readOnly = true)
public class IntakeReads {

    static final int GRID_ROWS = 200;
    static final int GRID_COLUMNS = 100;

    private final IntakeStore store;
    private final Documents documents;
    private final Approvals approvals;
    private final EntityContext entityContext;
    private final JsonMapper json;

    public IntakeReads(IntakeStore store, Documents documents, Approvals approvals, EntityContext entityContext,
            JsonMapper json) {
        this.store = store;
        this.documents = documents;
        this.approvals = approvals;
        this.entityContext = entityContext;
        this.json = json;
    }

    // --- files -------------------------------------------------------------------------------------------------------

    /** The file if it belongs to the current entity (and RLS lets the caller see it), else 404. */
    public FileRow visibleFile(UUID id) {
        UUID entityId = entityContext.requireEntityId();
        return store.findFile(id).filter(f -> f.entityId().equals(entityId)).orElseThrow(() -> new DomainException(
                "import_file_not_found", "Import file " + id + " was not found", HttpStatus.NOT_FOUND));
    }

    public PageResponse<ImportFileView> files(List<ImportFileState> states, StatementKind kind, UUID counterparty,
            String q, int page, int size) {
        StringBuilder where = new StringBuilder("f.entity_id = :entityId");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("entityId", entityContext.requireEntityId());
        if (states != null && !states.isEmpty()) {
            where.append(" and f.state in (:states)");
            params.put("states", states.stream().map(Enum::name).toList());
        }
        if (kind != null) {
            where.append(" and f.kind = :kind");
            params.put("kind", kind.name());
        }
        if (counterparty != null) {
            where.append(" and f.counterparty_party_id = :cp");
            params.put("cp", counterparty);
        }
        if (q != null && !q.isBlank()) {
            where.append(" and lower(f.file_name) like :q escape '\\'");
            params.put("q", "%" + like(ArabicText.canonicalize(q).strip().toLowerCase(java.util.Locale.ROOT)) + "%");
        }
        var count = store.jdbc().sql("select count(*) from intake.import_file f where " + where);
        params.forEach(count::param);
        long total = count.query(Long.class).single();
        var list = store.jdbc().sql("select " + IntakeStore.FILE_COLUMNS + " from intake.import_file f where " + where
                + " order by f.uploaded_at desc, f.id desc limit :limit offset :offset");
        params.forEach(list::param);
        List<ImportFileView> items = list.param("limit", size).param("offset", PageResponse.offset(page, size))
                .query(IntakeStore::file).list().stream().map(Views::file).toList();
        return PageResponse.of(items, page, size, total);
    }

    public ImportFileDetail detail(UUID id) {
        FileRow file = visibleFile(id);
        OracleReportView oracle = file.oracleReport() == null ? null
                : json.readValue(file.oracleReport(), OracleReportView.class);
        List<RowErrorView> errors = file.errors() == null ? List.of()
                : json.readValue(file.errors(), new TypeReference<List<RowErrorView>>() { });
        TemplateRefView template = file.templateId() == null ? null
                : store.findTemplate(file.templateId()).map(Views::ref).orElse(null);
        List<TemplateRow> drafts = store.draftsFor(file.fingerprint(), file.id());
        TemplatePreviewView lastPreview = drafts.stream().filter(t -> file.id().equals(t.previewImportFileId()))
                .filter(t -> t.previewedAt() != null)
                .max(java.util.Comparator.comparing(TemplateRow::previewedAt))
                .map(t -> Views.preview(t, json)).orElse(null);
        SpotCheckView spotCheck = approvals.findPending(ApprovalSubjectTypes.SPOT_CHECK, file.id())
                .map(request -> new SpotCheckView(request.id(), request.state(), file.id(), file.templateId(),
                        file.templateVersion() == null ? 0 : file.templateVersion(),
                        request.makerId(), List.of()))
                .orElse(null);
        return new ImportFileDetail(Views.file(file), oracle, errors, template,
                drafts.stream().map(Views::ref).toList(), spotCheck, lastPreview,
                file.aiDraft() == null ? null : new AiDraftView(file.aiDraft().correlationId(), file.aiDraft().state(),
                        file.aiDraft().failure(), file.aiDraft().attempts(), file.aiDraft().provenance()));
    }

    public ImportFileGrid grid(UUID id, String sheetName, int fromRow) {
        FileRow file = visibleFile(id);
        if (file.format() == null) {
            throw DomainException.conflict("file_unreadable", "The file could not be read: " + file.rejectReason());
        }
        RawBook book;
        try {
            book = RawFiles.read(documents.read(file.documentId()), file.format(), null);
        } catch (ReadFailure e) {
            throw DomainException.conflict("file_unreadable", e.getMessage());
        }
        RawSheet sheet = sheetName == null ? book.firstVisible() : book.sheet(sheetName);
        if (sheet == null) {
            throw new DomainException("sheet_not_found", "The file has no sheet '" + sheetName + "'",
                    HttpStatus.NOT_FOUND);
        }
        List<GridSheetView> sheets = book.sheets().stream()
                .map(s -> new GridSheetView(s.name(), s.position(), s.hidden())).toList();
        int last = sheet.lastRow();
        int to = Math.min(last, fromRow + GRID_ROWS - 1);
        List<GridRowView> rows = new ArrayList<>();
        for (int row = fromRow; row <= to; row++) {
            if (!sheet.isBlank(row)) {
                rows.add(new GridRowView(row, cells(sheet, row, GRID_COLUMNS)));
            }
        }
        List<String> merged = sheet.merged().stream().map(CellRange::toString).toList();
        boolean truncated = to < last || sheet.columnCount() > GRID_COLUMNS;
        return new ImportFileGrid(file.id(), file.format(), sheets, sheet.name(), last, truncated, merged, rows);
    }

    static List<GridCellView> cells(RawSheet sheet, int row, int maxColumns) {
        List<GridCellView> cells = new ArrayList<>();
        for (RawCell cell : sheet.cells(row)) {
            if (cell.column() >= maxColumns) {
                break;
            }
            String raw = cell.text();
            cells.add(new GridCellView(Columns.letter(cell.column()), raw,
                    raw == null ? null : ArabicText.canonicalize(raw).strip(), CellType.valueOf(cell.kind().name())));
        }
        return cells;
    }

    // --- templates -----------------------------------------------------------------------------------------------------

    public PageResponse<ImportTemplateView> templates(List<TemplateState> states, StatementKind kind,
            UUID counterparty, UUID familyId, int page, int size) {
        StringBuilder where = new StringBuilder("true");
        Map<String, Object> params = new LinkedHashMap<>();
        if (states != null && !states.isEmpty()) {
            where.append(" and t.state in (:states)");
            params.put("states", states.stream().map(Enum::name).toList());
        }
        if (kind != null) {
            where.append(" and t.kind = :kind");
            params.put("kind", kind.name());
        }
        if (counterparty != null) {
            where.append(" and t.counterparty_party_id = :cp");
            params.put("cp", counterparty);
        }
        if (familyId != null) {
            where.append(" and t.family_id = :family");
            params.put("family", familyId);
        }
        long total = store.countTemplates(where.toString(), params);
        List<ImportTemplateView> items = store.listTemplates(where.toString(), params, size,
                PageResponse.offset(page, size)).stream().map(Views::template).toList();
        return PageResponse.of(items, page, size, total);
    }

    // --- statements ----------------------------------------------------------------------------------------------------

    StatementRow visibleStatement(UUID id) {
        UUID entityId = entityContext.requireEntityId();
        return store.findStatement(id).filter(s -> s.entityId().equals(entityId)).orElseThrow(() ->
                new DomainException("statement_not_found", "Statement " + id + " was not found",
                        HttpStatus.NOT_FOUND));
    }

    public PageResponse<StatementView> statements(StatementKind kind, UUID counterparty, List<StatementState> states,
            LocalDate from, LocalDate to, String q, boolean includePending, int page, int size) {
        StringBuilder where = new StringBuilder("s.entity_id = :entityId");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("entityId", entityContext.requireEntityId());
        if (!includePending) {
            where.append(" and s.state not in ('PENDING', 'REJECTED')");
        }
        if (kind != null) {
            where.append(" and s.kind = :kind");
            params.put("kind", kind.name());
        }
        if (counterparty != null) {
            where.append(" and s.counterparty_party_id = :cp");
            params.put("cp", counterparty);
        }
        if (states != null && !states.isEmpty()) {
            where.append(" and s.state in (:states)");
            params.put("states", states.stream().map(Enum::name).toList());
        }
        if (from != null) {
            where.append(" and s.statement_date >= :from");
            params.put("from", from);
        }
        if (to != null) {
            where.append(" and s.statement_date <= :to");
            params.put("to", to);
        }
        if (q != null && !q.isBlank()) {
            where.append(" and (upper(s.statement_ref) like :q escape '\\' or upper(s.statement_key) like :q"
                    + " escape '\\')");
            params.put("q", like(q.strip().toUpperCase(java.util.Locale.ROOT)) + "%");
        }
        var count = store.jdbc().sql("select count(*) from intake.statement s where " + where);
        params.forEach(count::param);
        long total = count.query(Long.class).single();
        var list = store.jdbc().sql("select " + IntakeStore.STATEMENT_COLUMNS + " from intake.statement s where "
                + where + " order by s.statement_date desc, s.id desc limit :limit offset :offset");
        params.forEach(list::param);
        List<StatementView> items = list.param("limit", size).param("offset", PageResponse.offset(page, size))
                .query(IntakeStore::statement).list().stream().map(Views::statement).toList();
        return PageResponse.of(items, page, size, total);
    }

    public StatementDetail statement(UUID id, String cursor, int limit) {
        StatementRow statement = visibleStatement(id);
        int after = 0;
        if (cursor != null) {
            try {
                after = Integer.parseInt(Views.decodeCursor(cursor));
            } catch (NumberFormatException e) {
                throw DomainException.badRequest("invalid_cursor", "The cursor is not valid");
            }
        }
        List<LineRow> rows = store.lines(statement.id(), after, limit + 1);
        boolean more = rows.size() > limit;
        List<StatementLineView> lines = rows.subList(0, Math.min(limit, rows.size())).stream()
                .map(l -> Views.line(l, json)).toList();
        CursorPage<StatementLineView> page = more
                ? CursorPage.of(lines, Views.cursor(Integer.toString(lines.getLast().lineNo())))
                : CursorPage.last(lines);
        return new StatementDetail(Views.statement(statement), Views.totals(statement.declaredTotals(), json),
                Views.totals(statement.computedTotals(), json), page);
    }

    public int statementVersion(UUID id) {
        return visibleStatement(id).version();
    }

    public int fileVersion(UUID id) {
        return visibleFile(id).version();
    }

    public StatementDiffView diff(UUID id, UUID against, List<ChangeType> change, String cursor, int limit) {
        StatementRow statement = visibleStatement(id);
        StatementRow previous;
        if (against != null) {
            previous = visibleStatement(against);
            Set<UUID> chain = new HashSet<>();
            store.chainOf(statement).forEach(s -> chain.add(s.id()));
            if (!chain.contains(previous.id()) || previous.id().equals(statement.id())) {
                throw DomainException.conflict("not_a_revision", "Statement " + against
                        + " is not another revision of " + statement.statementKey());
            }
        } else {
            if (statement.supersedesStatementId() == null) {
                throw DomainException.conflict("no_previous_revision", statement.statementKey()
                        + " revision 1 has no previous revision");
            }
            previous = store.findStatement(statement.supersedesStatementId()).orElseThrow();
        }
        if (cursor != null) {
            Views.decodeCursor(cursor);
        }
        List<StatementDiffs.Change> changes = StatementDiffs.changes(store, statement, previous);
        CursorPage<LineChangeView> page = StatementDiffs.page(changes,
                change == null ? null : new HashSet<>(change), cursor, limit, json);
        return new StatementDiffView(Views.statement(statement), Views.statement(previous),
                StatementDiffs.summary(changes, statement, previous), page);
    }

    private static String like(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}

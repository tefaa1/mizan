package app.mizan.reporting.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.text.CsvSafe;
import app.mizan.reporting.CashAtCourierAging;
import app.mizan.reporting.ReconciliationStatus;
import app.mizan.reporting.StatementOfAccount;
import app.mizan.reporting.StatementOfAccountLine;
import app.mizan.reporting.WaterfallReport;
import app.mizan.platform.money.Currencies;
import app.mizan.reporting.internal.PartyStatements;
import app.mizan.reporting.internal.ReportQueries;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import org.springframework.security.access.AccessDeniedException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The reports hub (screen 20): waterfall, aging, statement of account, reconciliation status. */
@RestController
@Tag(name = ReportingApiDocs.TAG, description = ReportingApiDocs.TAG_DESCRIPTION)
public class ReportsController {

    private final ReportQueries queries;
    private final EntityContext entities;
    private final PartyStatements parties;
    private final CurrentUser user;

    ReportsController(ReportQueries queries, EntityContext entities, PartyStatements parties, CurrentUser user) {
        this.queries = queries;
        this.entities = entities;
        this.parties = parties;
        this.user = user;
    }

    @GetMapping("/api/reports/waterfall")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "The COD money waterfall of a fiscal period, or to date",
            description = """
                    period: a fiscal period code (2026-11 or OPENING); without it, the to-date waterfall up to the \
                    business date (its unexplained band is the cockpit's gap). The bands sum to totalMinor. \
                    Band keys: exchanges, return-pickups, exchange-netting, fees, banked, recovered, written-off, \
                    unexplained. 404 period_not_found.""")
    public WaterfallReport waterfall(
            @RequestParam(name = "period", required = false) @Pattern(regexp = ReportingApiDocs.PERIOD_PATTERN)
            String period) {
        java.util.UUID entityId = entities.requireEntityId();
        return period == null ? queries.waterfall(entityId, null, null) : queries.periodWaterfall(entityId, period);
    }

    @GetMapping("/api/reports/cash-at-courier-aging")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "Open cash-at-courier items by business-day age (0-7, 8-14, 15-30, 30+)",
            description = "As of the business date, per provider; totalMinor equals the cockpit's cash-at-couriers.")
    public CashAtCourierAging cashAtCourierAging(
            @RequestParam(name = "providerPartyId", required = false) UUID providerPartyId) {
        return queries.cashAtCourierAging(entities.requireEntityId(), null, providerPartyId);
    }

    @GetMapping(value = "/api/reports/statement-of-account", produces = {MediaType.APPLICATION_JSON_VALUE, "text/csv"})
    @PreAuthorize("hasAnyAuthority('reports:read', 'payables:read')")
    @Operation(summary = "Statement of account of a courier, supplier or employee (كشف حساب): opening, movements, running and closing balance",
            description = """
                    from defaults to the first day of the business month, to to the business date. format=csv \
                    answers a CSV (UTF-8 with BOM, injection-safe). Couriers need reports:read; suppliers and employees \
                    (payables keys BILL, EMP, ADV, SUPADV) reports:read or payables:read. 400 invalid_range, \
                    403, 404 party_not_found.""",
            responses = @ApiResponse(responseCode = "200", content = {
                    @Content(mediaType = "application/json", schema = @Schema(implementation = StatementOfAccount.class)),
                    @Content(mediaType = "text/csv", schema = @Schema(type = "string"))}))
    public ResponseEntity<?> statementOfAccount(
            @RequestParam(name = "partyId") UUID partyId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "format", defaultValue = "json") @Pattern(regexp = "^(json|csv)$") String format) {
        String kind = parties.partyKind(partyId);
        boolean payablesParty = kind.equals("SUPPLIER") || kind.equals("EMPLOYEE");
        if (!payablesParty && !user.has(Permission.REPORTS_READ)) {
            throw new AccessDeniedException("reports:read is needed for this party");
        }
        StatementOfAccount statement = payablesParty
                ? parties.statement(entities.requireEntityId(), partyId, from, to)
                : queries.statementOfAccount(entities.requireEntityId(), partyId, from, to);
        if (!format.equals("csv")) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(statement);
        }
        byte[] csv = statementCsv(statement).getBytes(StandardCharsets.UTF_8);
        String fileName = "statement-of-account-" + (statement.partyCode() == null ? "party" : statement.partyCode())
                + "-" + statement.from() + "-" + statement.to() + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(fileName, StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .cacheControl(CacheControl.noStore())
                .body(csv);
    }

    /** The statement as a spreadsheet CSV: BOM, header, opening row, one row per movement, closing row. */
    static String statementCsv(StatementOfAccount statement) {
        int scale = Currencies.minorUnits(statement.currency());
        StringBuilder csv = new StringBuilder(CsvSafe.BOM);
        csv.append(CsvSafe.textRow("date", "document_type", "document_ref", "description", "journal_number",
                "debit", "credit", "balance", "currency"));
        csv.append(CsvSafe.row(CsvSafe.date(statement.from()), CsvSafe.text("OPENING_BALANCE"), "", "", "", "", "",
                CsvSafe.amount(statement.openingBalanceMinor(), scale), CsvSafe.text(statement.currency())));
        for (StatementOfAccountLine line : statement.lines()) {
            csv.append(CsvSafe.row(CsvSafe.date(line.date()), CsvSafe.text(line.documentType()),
                    CsvSafe.text(line.documentRef()), CsvSafe.text(line.description()),
                    CsvSafe.text(line.journalNumber()), CsvSafe.amount(line.debitMinor(), scale),
                    CsvSafe.amount(line.creditMinor(), scale), CsvSafe.amount(line.balanceMinor(), scale),
                    CsvSafe.text(statement.currency())));
        }
        csv.append(CsvSafe.row(CsvSafe.date(statement.to()), CsvSafe.text("CLOSING_BALANCE"), "", "", "",
                CsvSafe.amount(statement.totalDebitMinor(), scale), CsvSafe.amount(statement.totalCreditMinor(), scale),
                CsvSafe.amount(statement.closingBalanceMinor(), scale), CsvSafe.text(statement.currency())));
        return csv.toString();
    }

    @GetMapping("/api/reports/reconciliation-status")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "Auto-match rate by source and strategy, leftover aging and the review queue",
            description = "Rows from GROUPING SETS ((source, strategy), (source), ()). 404 money_account_not_found.")
    public ReconciliationStatus reconciliationStatus(
            @RequestParam(name = "moneyAccountId", required = false) UUID moneyAccountId) {
        return queries.reconciliationStatus(entities.requireEntityId(), moneyAccountId);
    }
}

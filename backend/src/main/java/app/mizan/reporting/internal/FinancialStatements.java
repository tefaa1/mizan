package app.mizan.reporting.internal;

import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.reporting.web.FinancialStatement;
import app.mizan.reporting.web.FinancialStatement.FsAccount;
import app.mizan.reporting.web.FinancialStatement.FsAmounts;
import app.mizan.reporting.web.FinancialStatement.FsColumn;
import app.mizan.reporting.web.FinancialStatement.FsLine;
import app.mizan.reporting.web.FinancialStatement.FsSection;
import app.mizan.reporting.web.FinancialStatement.FsTotals;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Financial statements of Books-mode entities (r2b 3.4, 4.7, 6.5 R1) over {@code reporting.fn_statement_amounts}. */
@Service
public class FinancialStatements {

    public static final Set<String> STATEMENTS = Set.of("PL", "BS", "CF");
    public static final Set<String> COMPARES = Set.of("PRIOR_PERIOD", "PRIOR_YEAR", "NONE");
    static final String CATALOG = "reporting/lines/EG-v1.json";

    /** A catalog line or section. */
    record CatalogItem(String code, String statement, String section, int ordinal, String nameEn, String nameAr,
            int sign) {
    }

    record Catalog(List<CatalogItem> sections, List<CatalogItem> lines) {
    }

    record Period(UUID id, String code, String kind, LocalDate start, LocalDate end, String status) {
    }

    record Account(UUID id, String code, String nameEn, String nameAr, String type, String reportLine) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final ReportQueries queries;
    private final Catalog catalog;

    FinancialStatements(JdbcClient jdbc, JsonMapper json, AppClock clock, ReportQueries queries) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.queries = queries;
        this.catalog = loadCatalog(json);
    }

    static Catalog loadCatalog(JsonMapper json) {
        try (InputStream in = new ClassPathResource(CATALOG).getInputStream()) {
            JsonNode root = json.readTree(in);
            List<CatalogItem> sections = new ArrayList<>();
            for (JsonNode s : root.get("sections")) {
                sections.add(new CatalogItem(s.get("code").asString(), s.get("statement").asString(), null, 0,
                        s.get("nameEn").asString(), s.get("nameAr").asString(), 1));
            }
            List<CatalogItem> lines = new ArrayList<>();
            for (JsonNode l : root.get("lines")) {
                lines.add(new CatalogItem(l.get("code").asString(), l.get("statement").asString(),
                        l.get("section").asString(), l.get("ordinal").asInt(), l.get("nameEn").asString(),
                        l.get("nameAr").asString(), l.get("sign").asInt()));
            }
            return new Catalog(List.copyOf(sections), List.copyOf(lines));
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + CATALOG, e);
        }
    }

    Catalog catalog() {
        return catalog;
    }

    /** The fallback line of an account without a report line (r2b 3.4). */
    static String fallbackLine(String type) {
        return switch (type) {
            case "ASSET" -> "BS.CA.OTHER";
            case "LIABILITY" -> "BS.CL.OTHER";
            case "EQUITY" -> "BS.EQ.CLEARING";
            case "INCOME" -> "PL.REV.OTHER";
            default -> "PL.OPEX.GENERAL";
        };
    }

    @Transactional(readOnly = true)
    public FinancialStatement statement(UUID entityId, String statement, UUID fromPeriodId, UUID toPeriodId,
            UUID periodId, String compare, String lang) {
        LegalEntity entity = queries.entity(entityId);
        if (entity.mode() != EntityMode.BOOKS) {
            throw new DomainException("books_mode_required", "Financial statements are available in Books mode.",
                    HttpStatus.NOT_FOUND, Map.of("mode", entity.mode().name()));
        }
        if (statement == null || !STATEMENTS.contains(statement)) {
            throw new DomainException("statement_required", "statement must be PL, BS or CF.",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("allowed", List.of("PL", "BS", "CF")));
        }
        String cmp = compare == null || statement.equals("CF") ? "NONE" : compare;
        if (!COMPARES.contains(cmp)) {
            throw new DomainException("invalid_compare", "compare must be PRIOR_PERIOD, PRIOR_YEAR or NONE.",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("compare", cmp));
        }
        List<Period> regular = jdbc.sql("""
                        select fp.id, fp.code, fp.kind, fp.start_date, fp.end_date, fp.status
                        from ledger.v_fiscal_period fp
                        where fp.entity_id = :entity and fp.kind = 'REGULAR'
                        order by fp.start_date
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new Period(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("kind"), rs.getObject("start_date", LocalDate.class),
                        rs.getObject("end_date", LocalDate.class), rs.getString("status")))
                .list();
        if (regular.isEmpty()) {
            throw new DomainException("period_not_found", "The entity has no regular fiscal period.",
                    HttpStatus.NOT_FOUND, Map.of());
        }
        LocalDate today = clock.today();
        Period defaultPeriod = regular.stream()
                .filter(p -> !p.start().isAfter(today) && !p.end().isBefore(today))
                .findFirst()
                .orElse(regular.get(regular.size() - 1));
        Period to = statement.equals("BS")
                ? find(regular, periodId != null ? periodId : toPeriodId, defaultPeriod)
                : find(regular, toPeriodId, defaultPeriod);
        Period from = statement.equals("BS") ? to : find(regular, fromPeriodId, to);
        if (from.start().isAfter(to.start())) {
            throw new DomainException("invalid_range", "fromPeriodId must not be after toPeriodId.",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("from", from.code(), "to", to.code()));
        }
        int fromIndex = regular.indexOf(from);
        int toIndex = regular.indexOf(to);
        Period cmpFrom = null;
        Period cmpTo = null;
        if (cmp.equals("PRIOR_PERIOD")) {
            int n = toIndex - fromIndex + 1;
            if (fromIndex - n >= 0) {
                cmpFrom = regular.get(fromIndex - n);
                cmpTo = regular.get(toIndex - n);
            }
        } else if (cmp.equals("PRIOR_YEAR")) {
            cmpFrom = byStart(regular, from.start().minusYears(1));
            cmpTo = byStart(regular, to.start().minusYears(1));
            if (cmpFrom == null || cmpTo == null) {
                cmpFrom = null;
                cmpTo = null;
            }
        }

        Map<String, Long> current = amounts(entityId, statement, from.id(), to.id());
        Map<String, Long> comparative = cmpTo == null ? null : amounts(entityId, statement, cmpFrom.id(), cmpTo.id());

        // accounts per line (drill-down) and the unmapped ones
        List<Account> accounts = jdbc.sql("""
                        select a.id, a.code, a.name_en, a.name_ar, a.type, a.report_line
                        from ledger.v_account a
                        where a.entity_id = :entity and a.is_postable
                        order by a.code
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new Account(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name_en"), rs.getString("name_ar"), rs.getString("type"),
                        rs.getString("report_line")))
                .list();
        Map<String, List<FsAccount>> byLine = new HashMap<>();
        List<JsonNode> unmapped = new ArrayList<>();
        for (Account a : accounts) {
            String line = a.reportLine() != null ? a.reportLine() : fallbackLine(a.type());
            byLine.computeIfAbsent(line, k -> new ArrayList<>())
                    .add(new FsAccount(a.id(), a.code(), a.nameEn(), a.nameAr()));
            if (a.reportLine() == null) {
                ObjectNode node = json.createObjectNode();
                node.put("accountId", a.id().toString());
                node.put("code", a.code());
                node.put("nameEn", a.nameEn());
                node.put("nameAr", a.nameAr());
                node.put("type", a.type());
                node.put("reportedUnder", line);
                unmapped.add(node);
            }
        }

        List<FsSection> sections = new ArrayList<>();
        List<JsonNode> flat = new ArrayList<>();
        Map<String, FsAmounts> sectionTotals = new LinkedHashMap<>();
        for (CatalogItem section : catalog.sections()) {
            if (!section.statement().equals(statement)) {
                continue;
            }
            List<FsLine> lines = new ArrayList<>();
            long sub = 0;
            long subCmp = 0;
            for (CatalogItem item : catalog.lines()) {
                if (!item.section().equals(section.code())) {
                    continue;
                }
                long cur = current.getOrDefault(item.code(), 0L);
                Long prev = comparative == null ? null : comparative.getOrDefault(item.code(), 0L);
                FsLine line = new FsLine(item.code(), item.nameEn(), item.nameAr(), new FsAmounts(cur, prev),
                        byLine.getOrDefault(item.code(), List.of()));
                lines.add(line);
                flat.add(json.valueToTree(line));
                sub += cur;
                subCmp += prev == null ? 0 : prev;
            }
            FsAmounts subtotal = section.code().equals("CF.CASH") ? null
                    : new FsAmounts(sub, comparative == null ? null : subCmp);
            sectionTotals.put(section.code(), subtotal);
            sections.add(new FsSection(section.code(), section.nameEn(), section.nameAr(), lines, subtotal));
        }

        FsTotals totals;
        Boolean balanced = null;
        Long clearing = null;
        Long unreconciled = null;
        switch (statement) {
            case "PL" -> totals = new FsTotals(netIncome(current, comparative), null, null, null);
            case "BS" -> {
                FsAmounts assets = sum(sectionTotals, comparative != null, "BS.CA", "BS.NCA");
                FsAmounts le = sum(sectionTotals, comparative != null, "BS.CL", "BS.EQ");
                totals = new FsTotals(null, assets, le, null);
                balanced = assets.current() == le.current();
                clearing = jdbc.sql("""
                                select coalesce(sum(b.balance_minor), 0)::bigint
                                from ledger.fn_account_balances(:entity, :asOf) b
                                where b.account_system_key = 'OPENING_BALANCE_CLEARING'
                                """)
                        .param("entity", entityId)
                        .param("asOf", to.end())
                        .query(Long.class)
                        .single();
            }
            default -> {
                totals = new FsTotals(null, null, null, new FsAmounts(current.getOrDefault("CF.NET", 0L), null));
                unreconciled = current.getOrDefault("CF.UNRECONCILED", 0L);
            }
        }

        List<FsColumn> columns = new ArrayList<>();
        columns.add(new FsColumn("current", from.id(), from.code(), to.id(), to.code(),
                frozen(regular, fromIndex, toIndex)));
        if (cmpTo != null) {
            columns.add(new FsColumn("comparative", cmpFrom.id(), cmpFrom.code(), cmpTo.id(), cmpTo.code(),
                    frozen(regular, regular.indexOf(cmpFrom), regular.indexOf(cmpTo))));
        }
        ObjectNode entityNode = json.createObjectNode();
        entityNode.put("id", entity.id().toString());
        entityNode.put("code", entity.code());
        entityNode.put("nameEn", entity.nameEn());
        entityNode.put("nameAr", entity.nameAr());
        String language = lang == null || !Set.of("en", "ar", "bilingual").contains(lang) ? "en" : lang;
        return new FinancialStatement(statement, entityNode, entity.functionalCurrency(), cmp,
                json.valueToTree(columns), flat, unmapped, language, columns, sections, totals, today, balanced,
                clearing, unreconciled);
    }

    Map<String, Long> amounts(UUID entityId, String statement, UUID from, UUID to) {
        Map<String, Long> amounts = new HashMap<>();
        jdbc.sql("select report_line, amount_minor from reporting.fn_statement_amounts(:entity, :statement, :from, :to)")
                .param("entity", entityId)
                .param("statement", statement)
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> amounts.merge(rs.getString(1), rs.getLong(2), Long::sum))
                .list();
        return amounts;
    }

    private FsAmounts netIncome(Map<String, Long> current, Map<String, Long> comparative) {
        long cur = 0;
        long prev = 0;
        for (CatalogItem item : catalog.lines()) {
            if (item.statement().equals("PL")) {
                cur += item.sign() * current.getOrDefault(item.code(), 0L);
                prev += comparative == null ? 0 : item.sign() * comparative.getOrDefault(item.code(), 0L);
            }
        }
        return new FsAmounts(cur, comparative == null ? null : prev);
    }

    private static FsAmounts sum(Map<String, FsAmounts> sections, boolean withComparative, String... codes) {
        long cur = 0;
        long prev = 0;
        for (String code : codes) {
            FsAmounts a = sections.get(code);
            if (a != null) {
                cur += a.current();
                prev += a.comparative() == null ? 0 : a.comparative();
            }
        }
        return new FsAmounts(cur, withComparative ? prev : null);
    }

    private static boolean frozen(List<Period> regular, int from, int to) {
        for (int i = from; i <= to; i++) {
            if (!"CLOSED".equals(regular.get(i).status())) {
                return false;
            }
        }
        return true;
    }

    private static Period byStart(List<Period> regular, LocalDate start) {
        return regular.stream().filter(p -> p.start().equals(start)).findFirst().orElse(null);
    }

    private static Period find(List<Period> regular, UUID id, Period fallback) {
        if (id == null) {
            return fallback;
        }
        return regular.stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new DomainException("period_not_found", "There is no regular period " + id + ".",
                        HttpStatus.NOT_FOUND, Map.of("periodId", id.toString())));
    }
}

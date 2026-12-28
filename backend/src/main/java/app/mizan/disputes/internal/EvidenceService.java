package app.mizan.disputes.internal;

import app.mizan.disputes.internal.Rows.ClaimRow;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.disputes.internal.Rows.LineRow;
import app.mizan.disputes.web.EvidenceDigits;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.money.Money;
import app.mizan.platform.party.Party;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Builds the evidence documents of a claim from the database (docs/spec/disputes.md 9.5): the claim, its lines, their
 * exceptions and the cited statement lines ({@code intake.v_statement_line}). DRAFT claims are previews; submitted
 * claims serve the stored documents.
 */
@Service
public class EvidenceService {

    /** A rendered document. */
    public record Rendered(byte[] content, String fileName, String etag) {
    }

    private final DisputesStore store;
    private final Support support;
    private final LegalEntities entities;
    private final Documents documents;

    EvidenceService(DisputesStore store, Support support, LegalEntities entities, Documents documents) {
        this.store = store;
        this.support = support;
        this.entities = entities;
        this.documents = documents;
    }

    /** {@code GET /api/claims/{id}/evidence-pack}. */
    @Transactional(readOnly = true)
    public Rendered pack(UUID claimId, UUID entityId, EvidenceDigits requested) {
        ClaimRow claim = store.requireClaim(claimId, entityId, false);
        EvidenceDigits stored = EvidenceDigits.valueOf(claim.digits());
        if (claim.evidencePackDocumentId() != null) {
            byte[] content = documents.read(claim.evidencePackDocumentId());
            return new Rendered(content, claim.number() + "-evidence.html", "\"" + claim.evidencePackDocumentId() + "\"");
        }
        EvidenceDigits digits = requested != null ? requested : stored;
        String html = EvidencePack.html(packClaim(claim, claim.submittedOn(), claim.responseDueOn()), packLines(claim),
                digits);
        return new Rendered(html.getBytes(StandardCharsets.UTF_8), claim.number() + "-evidence.html", null);
    }

    /** {@code GET /api/claims/{id}/evidence.csv}. */
    @Transactional(readOnly = true)
    public Rendered csv(UUID claimId, UUID entityId) {
        ClaimRow claim = store.requireClaim(claimId, entityId, false);
        if (claim.evidenceCsvDocumentId() != null) {
            return new Rendered(documents.read(claim.evidenceCsvDocumentId()), claim.number() + "-evidence.csv",
                    "\"" + claim.evidenceCsvDocumentId() + "\"");
        }
        return new Rendered(EvidencePack.csv(packClaim(claim, null, null), packLines(claim)),
                claim.number() + "-evidence.csv", null);
    }

    EvidencePack.Claim packClaim(ClaimRow claim, LocalDate submittedOn, LocalDate responseDueOn) {
        LegalEntity entity = entities.find(claim.entityId()).orElseThrow();
        Party provider = support.provider(claim.providerPartyId());
        return new EvidencePack.Claim(claim.number(), submittedOn == null, entity.nameEn(), entity.nameAr(),
                provider.code(), provider.nameEn(), provider.nameAr(), claim.currency(), claim.createdOn(),
                submittedOn, responseDueOn, claim.periodStart(), claim.periodEnd(), claim.responseTimeBd(),
                claim.note());
    }

    /** The lines the claim holds (or held when it was withdrawn), in line order, with their cited rows. */
    List<EvidencePack.Line> packLines(ClaimRow claim) {
        List<LineRow> lines = store.lines(claim.id()).stream()
                .filter(l -> l.released() == null || "WITHDRAWN".equals(l.released())).toList();
        Map<UUID, ExceptionRow> exceptions = new LinkedHashMap<>();
        for (LineRow line : lines) {
            store.exception(line.exceptionId(), false).ifPresent(e -> exceptions.put(e.id(), e));
        }
        List<UUID> cited = exceptions.values().stream().flatMap(e -> e.statementLineIds().stream()).distinct().toList();
        Map<UUID, EvidencePack.Row> statementRows = statementRows(cited);
        List<EvidencePack.Line> out = new ArrayList<>();
        for (LineRow line : lines) {
            ExceptionRow e = exceptions.get(line.exceptionId());
            Long cap = Liability.capOf(e.liabilityRule());
            List<EvidencePack.Row> rows = rows(e.evidence());
            if (rows.isEmpty()) {
                rows = e.statementLineIds().stream().map(statementRows::get).filter(java.util.Objects::nonNull)
                        .toList();
            }
            out.add(new EvidencePack.Line(line.lineNo(), e.awb(), e.evidenceKey(), e.type(), e.component().name(),
                    e.feeType(), e.triggerDate(), e.deadlineDate(), e.exposureMinor(), line.claimedMinor(),
                    e.claimableMinor() < e.exposureMinor(), cap, Liability.nameOf(e.liabilityRule()),
                    e.claimWindowBd(), text(e.evidence(), "summaryEn"), text(e.evidence(), "summaryAr"), rows));
        }
        return out;
    }

    static List<EvidencePack.Row> rows(JsonNode evidence) {
        List<EvidencePack.Row> rows = new ArrayList<>();
        JsonNode array = evidence == null ? null : evidence.get("rows");
        if (array == null || !array.isArray()) {
            return rows;
        }
        for (JsonNode row : array) {
            Map<String, String> fields = new LinkedHashMap<>();
            JsonNode f = row.get("fields");
            if (f != null && f.isObject()) {
                for (Map.Entry<String, JsonNode> entry : f.properties()) {
                    fields.put(entry.getKey(), entry.getValue().isValueNode() ? entry.getValue().asString()
                            : entry.getValue().toString());
                }
            }
            rows.add(new EvidencePack.Row(row.path("source").asString(""), row.path("reference").asString(""),
                    fields));
        }
        return rows;
    }

    private Map<UUID, EvidencePack.Row> statementRows(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return store.jdbc().sql("""
                        select l.id, s.statement_ref, l.line_no, l.txn_date, l.awb, l.reference, l.amount_minor,
                               l.currency, l.description
                        from intake.v_statement_line l
                        join intake.v_statement s on s.id = l.statement_id
                        where l.id = any(:ids)
                        """)
                .param("ids", ids.toArray(UUID[]::new))
                .query((rs, n) -> {
                    Map<String, String> fields = new LinkedHashMap<>();
                    if (rs.getString("awb") != null) {
                        fields.put("AWB", rs.getString("awb"));
                    }
                    LocalDate date = rs.getObject("txn_date", LocalDate.class);
                    if (date != null) {
                        fields.put("Date", date.toString());
                    }
                    fields.put("Amount", Money.of(rs.getLong("amount_minor"), rs.getString("currency")).toMajor()
                            .toPlainString());
                    if (rs.getString("reference") != null) {
                        fields.put("Reference", rs.getString("reference"));
                    }
                    if (rs.getString("description") != null) {
                        fields.put("Description", rs.getString("description"));
                    }
                    return Map.entry(rs.getObject("id", UUID.class), new EvidencePack.Row("STATEMENT_LINE",
                            rs.getString("statement_ref") + "#" + rs.getInt("line_no"), fields));
                })
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a,
                        LinkedHashMap::new));
    }

    static String text(JsonNode evidence, String member) {
        JsonNode value = evidence == null ? null : evidence.get(member);
        return value == null || value.isNull() ? null : value.asString();
    }
}

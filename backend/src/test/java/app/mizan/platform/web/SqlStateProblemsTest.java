package app.mizan.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.UncategorizedSQLException;

/** The custom SQLSTATEs and named constraints of SPEC 2.5 as problem responses; the database's text never leaks. */
class SqlStateProblemsTest {

    static final String DB_MESSAGE = "internal: tenant 6f9c secret row 42 violated";

    @Test
    void everyCustomSqlStateHasItsProblem() {
        Map<String, String> codes = Map.of(
                "MZ001", "period_closed",
                "MZ002", "unbalanced_journal",
                "MZ003", "open_item_would_cross_zero",
                "MZ004", "segregation_of_duties",
                "MZ005", "journal_generation",
                "MZ006", "already_reversed",
                "MZ007", "over_recovery",
                "MZ008", "immutable",
                "MZ009", "allocation_exceeds_open_amount");

        codes.forEach((sqlState, code) -> {
            ProblemDetail problem = SqlStateProblems.problemFor(serverError(sqlState, null, null)).orElseThrow();
            assertThat(problem.getStatus()).as(sqlState).isEqualTo(409);
            assertThat(problem.getProperties()).as(sqlState).containsEntry(Problems.CODE, code);
            assertThat(problem.getType()).isEqualTo(URI.create("/problems/" + code.replace('_', '-')));
            assertThat(problem.getDetail()).isNotBlank().doesNotContain(DB_MESSAGE);
        });
    }

    @Test
    void membersComeFromTheDetailJsonAndOnlyTheListedOnes() {
        String detail = """
                {"rule": "maker_cannot_decide", "requestId": "0b1c", "secret": "do not echo", "detail": "x"}""";

        ProblemDetail problem = SqlStateProblems.problemFor(serverError("MZ004", detail, null)).orElseThrow();

        assertThat(problem.getProperties()).containsEntry("rule", "maker_cannot_decide")
                .doesNotContainKeys("requestId", "secret");
        assertThat(problem.getDetail()).isEqualTo("The same person cannot perform both steps of this control.");
        assertThat(String.valueOf(problem.getProperties())).doesNotContain("do not echo", DB_MESSAGE);
    }

    @Test
    void numbersAndBooleansStayTyped() {
        ProblemDetail problem = SqlStateProblems.problemFor("MZ001", null, "{\"periodId\": 202612}").orElseThrow();
        ProblemDetail reversed = SqlStateProblems.problemFor("MZ006", null, "{\"journalId\": \"J-1\"}").orElseThrow();

        assertThat(problem.getProperties().get("periodId")).isInstanceOf(Number.class);
        assertThat(((Number) problem.getProperties().get("periodId")).longValue()).isEqualTo(202612);
        assertThat(reversed.getProperties()).containsEntry("journalId", "J-1");
    }

    @Test
    void aDetailThatIsNotJsonGivesNoMembers() {
        for (String detail : new String[] {"Key (id)=(1) already exists.", "{not json", "", null}) {
            ProblemDetail problem = SqlStateProblems.problemFor("MZ001", null, detail).orElseThrow();
            assertThat(problem.getProperties()).as(String.valueOf(detail)).containsOnlyKeys(Problems.CODE);
        }
    }

    @Test
    void namedConstraintsMapLikeTheirSqlState() {
        ProblemDetail selfGrant = SqlStateProblems.problemFor(serverError("23514", "Failing row contains (secret)",
                "role_grant_no_self_grant")).orElseThrow();
        ProblemDetail selfApproval = SqlStateProblems.problemFor("23514", "approval_policy_no_self_approval", null)
                .orElseThrow();
        ProblemDetail reversed = SqlStateProblems.problemFor("23505", "journal_reverses_journal_id_key",
                "Key (reverses_journal_id)=(42) already exists.").orElseThrow();

        assertThat(selfGrant.getProperties()).containsEntry(Problems.CODE, "segregation_of_duties")
                .containsEntry("rule", "self_grant");
        assertThat(String.valueOf(selfGrant.getProperties())).doesNotContain("secret");
        assertThat(selfApproval.getProperties()).containsEntry("rule", "policy_self_approval");
        assertThat(reversed.getProperties()).containsEntry(Problems.CODE, "already_reversed")
                .containsEntry("constraint", "journal_reverses_journal_id_key")
                .doesNotContainKey("journalId");
    }

    @Test
    void moduleConstraintsMapToTheirSpecProblems() {
        ProblemDetail generation = SqlStateProblems.problemFor("23505", "journal_event_generation_key",
                "Key (business_event_id, generation)=(1, 1) already exists.").orElseThrow();
        ProblemDetail selfMatch = SqlStateProblems.problemFor("23514", "match_group_no_self_approval", null)
                .orElseThrow();

        assertThat(generation.getStatus()).isEqualTo(409);
        assertThat(generation.getProperties()).containsEntry(Problems.CODE, "journal_generation")
                .containsEntry("constraint", "journal_event_generation_key");
        assertThat(selfMatch.getStatus()).as("segregation of duties is 409 (SPEC 2.5)").isEqualTo(409);
        assertThat(selfMatch.getProperties()).containsEntry(Problems.CODE, "segregation_of_duties")
                .containsEntry("rule", "match_self_approval");
    }

    @Test
    void otherDatabaseErrorsAreNotMapped() {
        assertThat(SqlStateProblems.problemFor(serverError("23505", "Key (code)=(X) already exists.",
                "party_tenant_id_code_key"))).isEmpty();
        assertThat(SqlStateProblems.problemFor(serverError("42501", null, null))).isEmpty();
        assertThat(SqlStateProblems.problemFor(new SQLException("plain", "MZ999"))).isEmpty();
        assertThat(SqlStateProblems.problemFor(new IllegalStateException("no database here"))).isEmpty();
        assertThat(SqlStateProblems.problemFor((Throwable) null)).isEmpty();
        assertThat(SqlStateProblems.mappingFor(null, null)).isEmpty();
    }

    @Test
    void theErrorIsFoundAnywhereInTheCauseAndNextExceptionChains() {
        PSQLException server = serverError("MZ002", "{\"journalId\": \"J-7\"}", null);
        DataIntegrityViolationException wrapped = new DataIntegrityViolationException("could not execute",
                new RuntimeException("middle", server));
        BatchUpdateException batch = new BatchUpdateException("Batch entry 3 was aborted", (String) null, new int[0]);
        batch.setNextException(server);
        UncategorizedSQLException translated = new UncategorizedSQLException("batch", "insert ...", batch);

        assertThat(SqlStateProblems.problemFor(wrapped)).get()
                .satisfies(p -> assertThat(p.getProperties()).containsEntry("journalId", "J-7"));
        assertThat(SqlStateProblems.problemFor(translated)).get()
                .satisfies(p -> assertThat(p.getProperties()).containsEntry(Problems.CODE, "unbalanced_journal")
                        .containsEntry("journalId", "J-7"));
    }

    @Test
    void aCyclicCauseChainEnds() {
        RuntimeException first = new RuntimeException("first");
        RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);

        Optional<ProblemDetail> problem = SqlStateProblems.problemFor(first);

        assertThat(problem).isEmpty();
    }

    @Test
    void theMappingTableIsReadable() {
        SqlStateProblems.Mapping mapping = SqlStateProblems.mappingFor("MZ003", null).orElseThrow();

        assertThat(mapping.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mapping.code()).isEqualTo("open_item_would_cross_zero");
        assertThat(mapping.members()).containsExactly("openItemKey");
        assertThat(SqlStateProblems.mappingFor("23514", "open_item_side_check")).get()
                .satisfies(m -> assertThat(m.fixedMembers()).containsEntry("constraint", "open_item_side_check"));
    }

    /** A driver exception as Postgres sends it: severity, SQLSTATE, message, detail and constraint fields. */
    static PSQLException serverError(String sqlState, String detail, String constraint) {
        StringBuilder fields = new StringBuilder("SERROR\0VERROR\0C").append(sqlState).append('\0')
                .append('M').append(DB_MESSAGE).append('\0');
        if (detail != null) {
            fields.append('D').append(detail).append('\0');
        }
        if (constraint != null) {
            fields.append('n').append(constraint).append('\0');
        }
        return new PSQLException(new ServerErrorMessage(fields.toString()));
    }
}

package app.mizan.postingrules;

/** Codes and resources of the system rulesets installed for every entity (docs/spec/ledger.md 9.4). */
public final class SystemRulesets {

    /** The EG country-pack ruleset: every business event of SPEC 4.3 except GoLiveApproved. */
    public static final String EG_SYSTEM = "EG-SYSTEM";
    /** The go-live ruleset: posts GoLiveApproved lines against OPENING_BALANCE_CLEARING. */
    public static final String OPENING = "OPENING";

    /** The KSA country-pack ruleset (r2c 2.3): the merged EG rule text, code KSA-SYSTEM, effective 2026-09-01. */
    public static final String KSA_SYSTEM = "KSA-SYSTEM";

    /**
     * Rule files appended, in name order, to the STANDARD system ruleset text (r2-integration 9): JSON arrays of
     * rules in the R1 format.
     */
    public static final java.util.List<String> EXTENSIONS = java.util.List.of("postingrules/r2a.json",
            "postingrules/r2c.json");

    /** Classpath resource of a system ruleset definition ({@code postingrules/eg-system.json}). */
    public static String resource(String code) {
        return "postingrules/" + code.toLowerCase(java.util.Locale.ROOT) + ".json";
    }

    private SystemRulesets() {
    }
}

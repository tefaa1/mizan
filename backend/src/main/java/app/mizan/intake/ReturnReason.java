package app.mizan.intake;

/**
 * Why a returned parcel came back ({@link RemittanceLine#returnReason()}), from a return-reason column or implied by
 * the printed status (a template's STATUS value map may name {@code RETURNED_REFUSED} or {@code RETURNED_UNREACHABLE},
 * docs/spec/intake.md section 6.4).
 */
public enum ReturnReason {
    /** The customer refused the parcel (the courier may charge a refusal fee, and the customer may have paid one). */
    REFUSED,
    /** The customer could not be reached. */
    UNREACHABLE
}

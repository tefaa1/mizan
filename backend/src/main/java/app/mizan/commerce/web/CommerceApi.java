package app.mizan.commerce.web;

/** Shared constants of the commerce REST controllers. */
final class CommerceApi {

    /** Every commerce endpoint of R1 is a read under {@code commerce:read} (SPEC 3.4). */
    static final String READ = "hasAuthority('commerce:read')";

    /** The OpenAPI tag of the module. */
    static final String TAG = "Commerce";

    static final String TAG_DESCRIPTION =
            "Orders and shipments mirrored from the store and the courier feeds, with each shipment's money journey";

    /** Opaque keyset cursor: base64url without padding. */
    static final String CURSOR_PATTERN = "^[A-Za-z0-9_-]*$";

    static final String ENTITY_HEADER_DESCRIPTION =
            "Legal entity of the request (UUID); default: the tenant's primary entity when in scope";

    private CommerceApi() {
    }
}

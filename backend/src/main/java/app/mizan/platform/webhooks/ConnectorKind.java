package app.mizan.platform.webhooks;

/** The connectors of release 1 ({@code connector.kind}); all are local mocks. */
public enum ConnectorKind {
    SHOPIFY_MOCK,
    COURIER_FEED_MOCK,
    FX_MOCK,
    /** r2a: the Egyptian Tax Authority e-invoicing mock. */
    ETA_MOCK,
    /** r2c: the Salla-shaped store mock (KSA). */
    SALLA_MOCK
}

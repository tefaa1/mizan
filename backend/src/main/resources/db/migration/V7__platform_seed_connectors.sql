-- =====================================================================================================================
-- V7: the seed company's connectors (SPEC 6.1 "Store connector"): the Shopify-shaped store mock that delivers orders
-- and fulfillments, and the courier status feed mock. Ids 00000000-0000-0000-0007-0000000000NN.
--
-- The webhook secret is not seeded: migrations cannot encrypt with the data key (MIZAN_DATA_KEY lives in the
-- application). The platform generates and encrypts a connector's secret the first time something signs for it
-- (Connectors.sign: the seed builder's replay, the /mock endpoints) or an admin rotates it; until then the connector
-- rejects every delivery as unsigned. Sandboxes clone the seed's connectors with their (encrypted) secret.
-- =====================================================================================================================

insert into connector (id, tenant_id, kind, code, name, state, config, created_at)
values ('00000000-0000-0000-0007-000000000001', '00000000-0000-0000-0000-000000000001', 'SHOPIFY_MOCK', 'SAHRA-STORE',
        'Sahra store (Shopify-shaped mock)', 'ACTIVE',
        '{"shopDomain": "sahra-botanicals.example", "currency": "EGP", "apiVersion": "2026-10"}',
        '2026-01-04 08:10:00+02'),
       ('00000000-0000-0000-0007-000000000002', '00000000-0000-0000-0000-000000000001', 'COURIER_FEED_MOCK',
        'COURIER-FEED', 'Courier status feed (mock)', 'ACTIVE',
        '{"providers": ["SWIFT", "NILE", "SHIPHUB"]}',
        '2026-01-04 08:10:01+02');

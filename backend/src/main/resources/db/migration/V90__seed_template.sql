-- V90: the seed builder's bookkeeping (SPEC 6.2, docs/spec/seed.md). One row per SEED tenant that the builder
-- (app.mizan.seed.SeedBuilder) has built through the real services: its state, the generator seed and version it was
-- built from, timings, and the content fingerprint and invariant report taken when it was frozen. The builder reads it
-- on startup: a READY row of the current version means the template is complete and only needs cloning.
--
-- Not cloned (no tenant_clone_step): it describes the template, not the sandbox. Timestamps are real time from Java.

create schema if not exists seed;
comment on schema seed is 'Seed builder bookkeeping (docs/spec/seed.md).';
grant usage on schema seed to mizan_app;

create table seed.template_build (
    tenant_id      uuid        primary key references tenant (id) on delete cascade,
    version        text        not null check (btrim(version) <> ''),
    generator_seed bigint      not null,
    state          text        not null check (state in ('BUILDING', 'READY', 'FAILED')),
    started_at     timestamptz not null,
    finished_at    timestamptz null,
    build_ms       bigint      null check (build_ms is null or build_ms >= 0),
    fingerprint    jsonb       not null default '{}'::jsonb check (jsonb_typeof(fingerprint) = 'object'),
    invariants     jsonb       not null default '[]'::jsonb check (jsonb_typeof(invariants) = 'array'),
    last_error     text        null
);
comment on table seed.template_build is
    'Seed builder state per SEED tenant: BUILDING -> READY (frozen, cloned by the warm pool) or FAILED.';

select platform_enable_rls('seed.template_build');
grant select, insert, update on seed.template_build to mizan_app;

-- V170: the AI module (docs/spec/r3.md 3.10): metered calls and their traces. Nothing is written while AI is off.

create schema ai;
grant usage on schema ai to mizan_app;
alter default privileges in schema ai grant select, insert on tables to mizan_app;

create table ai.ai_call (
    id                  uuid primary key,
    tenant_id           uuid not null references tenant (id) on delete cascade,
    entity_id           uuid references legal_entity (id),
    use_case            text not null check (use_case in ('template-draft', 'match-suggest')),
    turn                smallint not null check (turn between 1 and 2),
    prompt_version      text not null,
    correlation_id      uuid not null,
    subject_type        text not null check (subject_type in ('IMPORT_FILE', 'BANK_LINE_BATCH')),
    subject_id          uuid,
    requested_by        uuid not null references app_user (id),
    mode                text not null check (mode in ('LIVE', 'MOCK')),
    provenance          text not null check (provenance in ('live', 'recorded', 'authored', 'baseline')),
    scenario_key        text not null,
    fixture_set_version text,
    requested_model     text not null,
    answered_model      text,
    fallback            boolean not null default false,
    effort              text not null check (effort in ('low', 'medium', 'high')),
    input_tokens        bigint, output_tokens bigint, thinking_tokens bigint,
    cache_read_tokens   bigint, cache_write_tokens bigint,
    image_count         integer not null default 0 check (image_count = 0),
    latency_ms          integer not null check (latency_ms >= 0),
    stop_reason         text,
    refusal_category    text,
    outcome             text not null check (outcome in ('OK', 'REJECTED_BY_VALIDATOR', 'REFUSED', 'MAX_TOKENS',
                                                         'ERROR', 'FALLBACK_PATH')),
    detail              text,
    proposals           integer not null default 0 check (proposals >= 0),
    accepted            integer not null default 0 check (accepted between 0 and proposals),
    cost_usd_micros     bigint check (cost_usd_micros >= 0),
    created_at          timestamptz not null,
    check (mode = 'MOCK' or provenance = 'live')
);
create index ai_call_tenant_time on ai.ai_call (tenant_id, created_at desc);
create index ai_call_correlation on ai.ai_call (tenant_id, correlation_id, turn);
select platform_enable_rls('ai.ai_call');
select platform_enable_entity_rls('ai.ai_call');
-- the verdict is the only update the app role can make
grant update (outcome, detail, proposals, accepted) on ai.ai_call to mizan_app;

create table ai.ai_trace_event (
    id             uuid primary key,
    tenant_id      uuid not null references tenant (id) on delete cascade,
    entity_id      uuid references legal_entity (id),
    correlation_id uuid not null,
    call_id        uuid references ai.ai_call (id),
    seq            integer not null check (seq > 0),
    at             timestamptz not null,
    kind           text not null check (kind in ('INPUT_RECEIVED', 'PROMPT_BUILT', 'MODEL_TURN_STARTED',
                       'TOOL_CALLED', 'TOOL_RESULT', 'MODEL_OUTPUT', 'VALIDATOR', 'REJECTED', 'STATE_TRANSITION',
                       'REFUSAL', 'FALLBACK_PATH', 'PROGRESS_NOTE')),
    actor          text not null check (actor in ('HUMAN', 'RULE', 'AI', 'SYSTEM')),
    payload        jsonb not null,
    unique (tenant_id, correlation_id, seq)
);
select platform_enable_rls('ai.ai_trace_event');
select platform_enable_entity_rls('ai.ai_trace_event');   -- append-only: no update or delete grant

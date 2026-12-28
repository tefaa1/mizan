-- V49_9: intake R3 (docs/spec/r3.md 4.6): the state of the AI template draft of a file. Null everywhere in the seed, so
-- the clone steps 4000 and 4010 stay as they are; the table grants of V40 cover the new columns.

alter table intake.import_file
    add column ai_draft_correlation_id uuid,
    add column ai_draft_state text check (ai_draft_state in ('QUEUED', 'RUNNING', 'DRAFTED', 'FAILED')),
    add column ai_draft_failure text,
    add column ai_draft_provenance text check (ai_draft_provenance in ('LIVE', 'RECORDED', 'AUTHORED', 'BASELINE')),
    add column ai_draft_attempts smallint not null default 0 check (ai_draft_attempts between 0 and 3);

comment on column intake.import_file.ai_draft_correlation_id is
    'Correlation id of the last AI draft: its ai.ai_call rows and trace (no foreign key: ai owns its tables).';
comment on column intake.import_file.ai_draft_state is 'QUEUED -> RUNNING -> DRAFTED | FAILED; null = never asked.';
comment on column intake.import_file.ai_draft_failure is 'Reason key of a FAILED draft (r3.md 4.4), else null.';
comment on column intake.import_file.ai_draft_provenance is 'Provenance of the last answer (never LIVE for a replay).';
comment on column intake.import_file.ai_draft_attempts is 'Drafts asked for this file, at most 3.';

alter table intake.import_template add column ai_correlation_id uuid;

comment on column intake.import_template.ai_correlation_id is
    'Correlation id of the AI draft this version started from; kept when a person edits it (source becomes MAPPER).';

create or replace view intake.v_import_file with (security_invoker = true) as
select f.id,
       f.tenant_id,
       f.entity_id,
       f.file_name,
       encode(f.sha256, 'hex') as sha256_hex,
       f.kind,
       f.counterparty_party_id,
       f.state,
       f.template_id,
       f.template_version,
       f.oracle_method,
       f.row_count,
       f.uploaded_by,
       f.uploaded_at,
       f.document_id,
       f.ai_draft_state
from intake.import_file f;

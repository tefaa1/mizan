-- V168: connector kinds as a pattern (docs/spec/r2c.md 2.1): every connector stays a mock.
alter table connector drop constraint connector_kind_check;
alter table connector add constraint connector_kind_check check (kind ~ '^[A-Z][A-Z0-9_]*_MOCK$');

-- V49_5: ISO 20022 camt.053 bank statements (docs/spec/r2b.md 11.5).
alter table intake.import_template drop constraint import_template_format_check,
    add constraint import_template_format_check check (format in ('CSV', 'XLSX', 'MT940', 'CAMT053'));
alter table intake.import_file drop constraint import_file_format_check,
    add constraint import_file_format_check check (format in ('CSV', 'XLSX', 'MT940', 'CAMT053'));

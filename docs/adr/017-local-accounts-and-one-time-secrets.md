# ADR-017: Local accounts and one-time secrets

- Status: accepted (R2a; amended by the R2 review). Replaces the password hash named in ADR-015.

## Context
`APP_AUTH_MODE=prod` needs accounts of its own: invitation, password, second factor. Mizan sends no real mail; the
outbox is a screen that everybody in the back office can read, which would turn an invitation link in it into a login.

## Decision
- An invitation is a random token stored as SHA-256, valid 72 hours, used once. Login needs a password and a TOTP code;
  money-critical commands need a TOTP step-up not older than 5 minutes.
- Passwords are PBKDF2-HMAC-SHA256 with 600,000 iterations and a format prefix, not Argon2id: the JDK has no Argon2id and
  R2 adds no cryptography dependency. The prefix lets a later version rehash at the next login.
- **A secret never enters the outbox.** `Outbox.queueSecretEmail` stores the message with the secret left out and writes
  the full message to a spool directory on the server (`MIZAN_OUTBOX_SPOOL_DIR`, default `{java.io.tmpdir}/mizan-outbox`)
  before the transaction commits. If the spool cannot be written the invitation is not created. The token is not logged.
- Mail about user accounts is listed and downloaded only with `admin:users`.

## Consequences
- The operator hands the invitation over from the spool directory and deletes the file; it is on the server's disk until
  then, so the directory needs the same protection as the environment file.
- Login and enrolment challenges live in memory: one API instance.

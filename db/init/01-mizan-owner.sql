-- Runs once, when the db container initialises an empty data volume (/docker-entrypoint-initdb.d), as POSTGRES_USER.
--
-- Creates the migration owner as an ordinary role instead of using the bootstrap superuser: mizan_owner owns the mizan
-- database and everything Flyway creates in it, may create the application role (CREATEROLE) and bypasses row-level
-- security (the SECURITY DEFINER sandbox functions read one tenant and write another), but it is not a superuser, so
-- its credentials give no control over the server itself (no COPY ... PROGRAM, no server files, no other databases).
-- The superuser is used by nothing but this script and the container's own tooling.
--
-- The other two roles are created by the migrations, as mizan_owner (which therefore administers them): mizan_app,
-- the API's role (V1, password from MIZAN_APP_DB_PASSWORD), and mizan_cloner, the sandbox pool worker's role and the
-- only one that may clone or delete tenants (V1 + V6, password from MIZAN_CLONER_DB_PASSWORD). Both are NOSUPERUSER
-- and NOBYPASSRLS. Their passwords reach the migration as Flyway placeholders, so the API and the migration step must
-- be given the same values.
\getenv owner_password MIZAN_OWNER_PASSWORD
\getenv db POSTGRES_DB

create role mizan_owner with login nosuperuser nocreatedb createrole bypassrls password :'owner_password';
alter database :"db" owner to mizan_owner;

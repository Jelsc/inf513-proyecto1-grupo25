# P1: local email-driven academic repository

This independent PHP service/PostgreSQL application now processes bounded JSON email
fixtures into authorized Subject commands, an idempotent ledger, and a durable
local reply outbox. It is a **first vertical slice**, not a complete P1 or an
institutional deployment. Local delivery is the default; SMTP is optional.

See [EMAIL_COMMANDS.md](EMAIL_COMMANDS.md) for the exact command/CU inventory,
fixture format, trust model, and local end-to-end walkthrough.

CU5 includes signed-local editorial transitions, file metadata operations, and a
single-attachment fixture upload into the existing private-storage volume, with
tracked rollback compensation. CU7 adds a published primary-file reference to
the outbox; SMTP re-checks publication and active-primary state before reading
private bytes. Production mailbox verification and SMTP delivery remain pending.
User accounts/signing keys are provisioned out-of-band; command enrollment does
not verify mailbox ownership. See the CU-by-CU status table in
[EMAIL_COMMANDS.md](EMAIL_COMMANDS.md).

## Quick start

Run all commands from `inf513-proyecto1/` in PowerShell with Docker Desktop running.
Create `.env` from `.env.example` if you do not already have one, then edit it
with your local values. Set `DB_DATABASE`, `DB_USERNAME`, `DB_PASSWORD`, and
`P1_INBOUND_QUEUE_KEY` (a base64-encoded 32-byte key).
Keep `.env` private; it is ignored by Git.

```powershell
Test-Path -LiteralPath "."
if (-not (Test-Path -LiteralPath ".env")) { Copy-Item .env.example .env }
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env config --quiet
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env up -d --build --wait
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php tools/migrate.php
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api composer test
Invoke-RestMethod http://127.0.0.1:8082/api/health
```

Expected health response: `status: ok`, `service: academic-repository-api`.
The inherited service identifier is retained for compatibility. `/up` is the
PHP service health endpoint. Neither HTTP probe verifies database readiness; use
the guarded migration command and `artisan migrate:status` for that boundary.

## Java migration status

The existing PHP service remains available alongside Java. Java implements a
**partial email-ingress slice**: validated JSON envelopes,
origin/loop checks, RFC2047 Subject decoding, public `AYUDA[]`, `BUSCAR[...]`, and
`DETALLE[...]`, plus local signed `MISPRODUCTOS[]`. The signed-local path uses
sender-bound HMAC identity, active academic accounts, replay protection, and
own-product scoping. The transactional idempotency ledger/audit/reply outbox,
admission limits, and retryable local-only delivery remain in place.

The local ingress accepts a JSON envelope:

```powershell
$message = @{ from='reader@example.invalid'; to='repository@p1.invalid'
  message_id='<fixture-001@example.invalid>'; subject='AYUDA[]' } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8083/email/ingest `
  -ContentType application/json -Body $message
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8083/email/drain `
  -ContentType application/json -Body '{}'
```

This does not constitute CU1-CU8 parity. Signed-local upload accepts exactly one
PDF/DOC/DOCX attachment (maximum 5 MiB) and stores it under a generated private
key in the existing storage volume. CU7 creates an outbox reference only for a
published active primary file. Signed requests are available only at
`POST /email/ingest/signed-local` when `APP_ENV` is `local` or `testing`; provision
`P1_EMAIL_TRUST_KEYS` as a private JSON map of normalized sender addresses to
independent secrets (at least 32 bytes). It is empty by default. Do not put keys
in committed files or logs. Keep the existing service and `postgres_data` volume
until the remaining behavior is implemented and parity is verified. Java uses
the existing local `.env` credentials and schema; it does not run migrations.
Do not use `down -v`.

When PostgreSQL is unavailable, Java first attempts normal transactional
ingestion. If the database connection fails, it encrypts the envelope into the
bounded `inbound_queue` volume and responds `202 queued`; a background worker
replays pending records after recovery. The spool is capped at 1,000 records/
64 MiB and retries with persisted exponential backoff (5 seconds to 1 hour).
If the spool is full or cannot be written, the endpoint returns `503`. The
encryption key must be supplied externally as `P1_INBOUND_QUEUE_KEY`: base64
encoding of 32 random bytes. Never store it in the spool volume or commit it.
Signed envelopes retain the existing five-minute timestamp limit, so signatures
that expire while waiting are rejected during replay. Database idempotency
prevents duplicate command execution when a commit succeeds but its response is
lost; external email delivery remains at-least-once, not exactly-once.

With Docker Desktop running and the project `.env` already initialized, verify
the Java build/tests, Compose healthcheck, and database connection:

```powershell
.\tools\verify-java.ps1
```

Port `8082` binds to loopback only. Change `P1_JAVA_HTTP_PORT` in P1's `.env` if occupied.
No PostgreSQL host port is published. For a custom database name, retain the
`inf513_proyecto1` prefix followed only by underscore-separated lowercase
alphanumeric segments; the migration guard rejects other names.

Java tests can run in Docker without installing Maven locally:

```powershell
docker run --rm --mount "type=bind,source=$((Get-Location).Path)\java-backend,target=/workspace" `
  -w /workspace maven:3.9.9-eclipse-temurin-17-alpine mvn test
```

## What is reused

| Source from `../backend/` | P1 use |
|---|---|
| 11 `app/Services` classes | Academic products, editorial workflow/files, taxonomy, research, extension, users, news, navigation, metrics |
| 9 `app/Repositories` classes and 17 models | Existing persistence/query behavior and relationships |
| 11 `database/migrations` | Fresh schema, including PostgreSQL metric triggers; no copied database or records |
| HTTP controllers, middleware, API routes, Sanctum | Internal/debug compatibility surface; not a P1 email deliverable |
| Composer manifest/lock, Artisan, bootstrap, config, Spanish validation | Independent framework boot and locked dependencies |
| Health and PostgreSQL-trigger tests | Reused checks; new schema/service check exercises the isolated copy |

Example reuse: `AcademicProductService::searchPublished()` resolves the copied
`AcademicProductRepository`; `ReusedBackendTest` executes that path after applying
the copied migrations to SQLite. Services still include some HTTP-oriented
exceptions; the email adapter maps them to safe Spanish results.

No React, vendor tree, cache output, `.env`, logs, uploaded documents, SQLite files,
demo seeder, user factories, credential-bearing test fixtures, Git metadata, or
existing PostgreSQL data were copied. The default P1 seeder does nothing. No
administrator or sample password is provisioned.

## Isolation and editing

| Resource | Name / behavior |
|---|---|
| Compose project | `inf513-proyecto1` (also pass `-p` explicitly) |
| Services / containers | `api`, `db`, `java-api` / `inf513-proyecto1-api-1`, `inf513-proyecto1-db-1`, `inf513-proyecto1-java-api-1` |
| Database | `inf513_proyecto1` by default; credentials generated locally |
| Network | `inf513-proyecto1_default`; no P2 network attachment |
| PostgreSQL volume | `inf513-proyecto1_postgres_data` |
| PHP service storage volume | `inf513-proyecto1_PHP service_storage` |
| Dependencies volume | `inf513-proyecto1_vendor_data` |
| Source | `./backend` bind-mounted at `/var/www/html` for local editing |
| Runtime | Official `php:8.4-fpm-alpine3.22` base reused from P2's Dockerfile, plus PDO PostgreSQL/SQLite; official cached `postgres:17.6-alpine3.22` |

Composer runs inside the P1 image/container. After changing dependencies, run
`docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api composer install`.
The named vendor volume persists across image rebuilds, so rebuild alone does not
refresh an already populated vendor volume. No Node build is required.
Bootstrap/Composer paths are relative to P1's own backend; they never reference P2.

## Tests and database commands

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php tools/test.php
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php artisan migrate:status
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php artisan about --only=environment
```

`composer test` calls `tools/test.php`, which forces in-memory SQLite before
bootstrapping. PHPUnit's bootstrap independently forces the same values, clears
database URL/credentials, and bypasses the normal configuration cache. The shared
TestCase asserts SQLite and `:memory:` **before** `RefreshDatabase`, then removes
all other configured connections. PHPUnit XML also uses `force="true"` for database
settings. This protects against inherited Compose PostgreSQL settings.

The PostgreSQL-only trigger test is skipped in this SQLite suite. Applying all
migrations to P1 PostgreSQL verifies PostgreSQL schema creation, but does not
replace a future dedicated PostgreSQL test suite. Do not point tests at P2 or
the persistent local P1 database. Use `tools/migrate.php` for local migrations:
it checks environment, driver, host, database-name prefix, URL, and the server's
actual database name before migrating. It does not seed.

## Logs and local diagnostics

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env logs -f --tail 100 api
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env logs -f --tail 100 db
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env logs -f --tail 100
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php artisan p1:log-smoke
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env ps
```

PHP service's default channel is `stderr`; server access/startup output also appears
in Compose logs. The synthetic command emits a fixed diagnostic in the exec
output (exec streams are not retained by `docker compose logs`). No request-body
or authentication-content logging was added. Avoid recording passwords, tokens,
mail subjects/bodies, attachments, or real authentication payloads in diagnostics.
PHP service file logging is available through the inherited `single` channel at
`storage/logs/PHP service.log` if deliberately selected, backed by the P1 storage volume.

`MAIL_MAILER=log` is wired for initial synthetic smoke use only. Its dedicated
`mail_preview` channel uses a null handler, so full mail bodies and authentication
content are discarded rather than exposed in diagnostics. No SMTP catcher or
mailbox credentials are needed at this stage; no messages are actually delivered.

To stop P1 while retaining its data:

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env down
```

## Email slice and remaining work

The JSON ingress, strict Subject parser, CU1–CU8 service-backed command adapters,
development HMAC identity, transactional idempotent ledger, Spanish results, local
outbox/retries and protected audit are implemented. Run `docker compose -p
inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php artisan p1:email-ingest
< examples/email-help.json` for the local demo; inspect and drain only the local
outbox as shown in [EMAIL_COMMANDS.md](EMAIL_COMMANDS.md).

POP3/POP3S polling is implemented but disabled by default. It requires stable
server UIDL support, a configured mailbox, and trusted sender HMAC keys. Messages
are opened read-only and never deleted; a UID is checkpointed only after database
handling or encrypted-spool persistence. Only valid signed messages are accepted
from the mailbox, preventing a forged `From` header from becoming an account
identity. Poll intervals below 10 seconds are rejected. The application has not
been connected to a real mailbox or SMTP provider; configure TLS and credentials
before deployment. Account provisioning and production key distribution remain
operator responsibilities.

## Fresh PostgreSQL initialization

`database/init/001_initial_schema.sql` is the complete fresh-database bootstrap,
including the application tables, constraints, indexes, metrics trigger, reference
data, and schema-history rows. It creates no database or login role and contains
no destructive statements. It must be applied once, by a database owner, to an
empty target database. It intentionally creates no application user or default
administrator; provision the first account through the approved operator process.
Do not run it against an existing or non-empty database.

For a new Docker PostgreSQL data directory, Compose mounts this script into the
database image's initialization directory. The image runs it only on first
initialization of an empty data directory; an existing volume is left alone. For
a new VM database, copy the SQL file to the VM and use the VM's approved secure
administrative connection method:

```sh
psql --set=ON_ERROR_STOP=1 --dbname="$PGDATABASE" \
  --file=database/init/001_initial_schema.sql
```

Before that command, verify with the database administrator that the target is
new and empty. Never pass a password as a command-line argument. No VM connection
was made as part of this change.

## Java configuration and mailbox polling

Java reads optional `java-backend/config.properties` and then applies matching
environment variables as overrides. Copy
`java-backend/config.properties.example` to the ignored
`java-backend/config.properties` for direct local runs; replace all `CHANGE_ME`
values. In Compose, Java receives its configuration through the project `.env`.
The existing local `.env` was not read or modified.

Required Java runtime settings are `DB_HOST`, `DB_PORT`, `DB_DATABASE`,
`DB_USERNAME`, `DB_PASSWORD`, and `P1_INBOUND_QUEUE_KEY`. SMTP requires
`P1_EMAIL_TRANSPORT=smtp`, `P1_EMAIL_SMTP_HOST`, and `P1_EMAIL_SMTP_FROM`;
username/password are optional as a pair. POP3 requires `P1_POP_ENABLED=true`,
`P1_POP_HOST`, `P1_POP_USERNAME`, `P1_POP_PASSWORD`, and a non-empty
`P1_EMAIL_TRUST_KEYS` JSON map. Configure `P1_POP_PORT`, `P1_POP_SSL`,
`P1_POP_STARTTLS`, `P1_POP_TIMEOUT_MS`, and
`P1_POP_POLL_INTERVAL_SECONDS` as needed; the interval minimum is 10 seconds.
Also configure `P1_EMAIL_RECIPIENT` and `P1_EMAIL_ORIGIN_DOMAINS` for the actual
mailbox address and permitted sender domains. The queue key must be base64 for
32 random bytes and must remain outside the queue volume and source control.
`DB_CONNECT_TIMEOUT_SECONDS` and `DB_SOCKET_TIMEOUT_SECONDS` have bounded
non-secret defaults and can be overridden independently.

Messages received through POP3 must carry `X-P1-Timestamp`, `X-P1-Nonce`, and
`X-P1-Signature` headers matching the existing signed-envelope HMAC protocol.
Unsigned or invalidly signed mail is rejected and audited, never treated as a
trusted account. The local fake-mailbox test exercises acceptance, UID
checkpointing, and a forged sender rejection without contacting a mail server.

The previous application/runtime remains in Compose and in the repository. This
change does not claim full behavioral parity or remove it; no active data,
database volume, or server was modified.
HTTP/Sanctum endpoints remain inherited internal/debug utilities, not the email CU
acceptance path.

## Scaffold verification and rollback boundary

See `VERIFICATION.md` for the checks actually executed. This scaffold is one
self-contained work unit: its rollback boundary is the `inf513-proyecto1/` tree
and resources whose Compose project is `inf513-proyecto1`. P2 source and runtime
are outside that boundary. No Git initialization, staging, or commits are required
by this setup.

# P1 verification evidence

## Current schema baseline, configuration, and mailbox polling — November 20, 2026

The user confirmed that `database/init/001_initial_schema.sql` has already been
applied to the VM's new database. Treat it as a fixed deployed baseline: do not
rerun or rewrite it there. No VM, mail provider, existing `.env`, active container,
or persistent data volume was accessed. No incremental schema script was needed.
The previous application/runtime remains because full replacement parity has not
been proven.

Java now loads optional `config.properties`, with environment variables taking
precedence and no credential defaults or secret logging. POP3/POP3S is opt-in,
TLS-verified, read-only, UIDL-based, and accepts only signed messages. UID
checkpointing occurs after DB persistence or durable encrypted-spool persistence.
The configured poll interval rejects values below 10 seconds. The POP3 adapter
was exercised using a loopback fake POP3 server; no external mailbox was contacted.

| Actual check | Result |
|---|---|
| Full Java suite, from `java-backend/`: `docker run --rm -v "$(Get-Location):/workspace" -w /workspace maven:3.9.9-eclipse-temurin-17-alpine mvn -q test` | Passed: **51 tests, 0 failures, 0 errors**; the opt-in PostgreSQL test is skipped in this standalone run. |
| `Pop3MailboxSourceTest` within the full suite | Passed against a loopback fake POP3 server; verified UIDL retrieval and no `DELE` command. |
| Fresh PostgreSQL bootstrap + Java JDBC integration | Passed against a disposable PostgreSQL 17.6 container with no persistent volume or published port: 35 tables, all 27 FKs, required indexes, trigger, seed rows, no default user, and Java `AYUDA[]` ledger/outbox ingestion. |
| Schema safety scan | No executable `DROP`, `TRUNCATE`, `DELETE FROM`, or system-altering statement in the initialization script. |
| VM / real mail connectivity | Not attempted, as directed. SMTP/POP credentials and remote connectivity remain unverified. |

The only failure during the test iteration was an incorrect test expectation of
26 foreign keys; inspection showed the schema contains 27, including the
`email_messages.actor_id` relation. Correcting that assertion made the disposable
PostgreSQL integration pass; it did not require any schema change.

The SQL bootstrap intentionally creates no application users or administrator.
Provisioning the initial account remains an operator action through the approved
account-creation process; no default password or user was added.

## Java private attachment continuation - November 20, 2026

Added the Java private-storage adapter using the existing academic private-disk
root at `storage/app/private/academic`, mounted from the already-defined storage
volume. The Java container runs with UID/GID 82 to match the PHP service's storage
permissions. Uploads use generated `email-imports/<UUID>/<UUID>.<ext>` keys, strict
filename/MIME/content checks, 5 MiB maximum, idempotency before writes, exact-key
compensation on database failure, and the existing aged-orphan reconciliation.
CU7 now inserts its file reference/snapshots into the transactional outbox.
Optional SMTP locks and re-checks published/active/primary state and verifies
storage key, file size, and SHA-256 before reading bytes. No migration or volume
replacement was made.

| Actual check | Result |
|---|---|
| Docker Maven suite | `docker run --rm --mount "type=bind,source=$((Get-Location).Path)\java-backend,target=/workspace" -w /workspace --entrypoint mvn maven:3.9.9-eclipse-temurin-17-alpine -B -ntp test` — **49 tests, 0 failures, 0 errors, 0 skipped** on H2/temp filesystem. |
| `docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env config --quiet` | Passed; no expanded settings/secrets printed. |
| Read-only `docker ps` inspection | Existing API, Java API, and PostgreSQL containers remained healthy; active mappings unchanged. |
| PostgreSQL attachment write/read test | Not run: it would require changing persistent user data or adding a database/service. No user rows were touched. |
| Rebuild/restart/live SMTP | Not run by design; user requested active containers remain untouched and no SMTP service credentials/test recipient were supplied. |

Production prerequisites: provision verified mailbox identity, SMTP credentials and
TLS policy; define handling for ambiguous SMTP acceptance (duplicate delivery can
occur); run a disposable PostgreSQL integration test for generated-key inserts,
outbox relation and row-lock behavior; and exercise shared-volume ownership and
reconciliation in a deployment-like environment. Current live containers are
still running the previously built image; the code changes have not been deployed.


## Java email ingress/idempotency slice - November 20, 2026

Historical checkpoint, superseded by the private-attachment continuation above.
This was a bounded Java implementation milestone, **not CU1-CU8 parity**. PHP service
remains the behavior reference and its Compose service is retained. Java accepts
bounded JSON email envelopes, validates origins/loop headers and RFC2047 Subjects,
and runs only public `AYUDA[]`/`BUSCAR[...]`. It persists idempotency, admission
limits, audit and reply outbox state in the existing PostgreSQL schema; delivery
is local-only with retry/dead-letter handling. No migration or volume reset ran.

| Actual check | Result |
|---|---|
| Docker Maven test suite | **16 tests, 0 failures, 0 errors, 0 skipped** |
| `.\tools\verify-java.ps1` | Java 17 image rebuilt; `java-api` healthy and connected to local PostgreSQL |
| POST `AYUDA[]` JSON envelope to `/email/ingest` | `completed / ok`; replay returned `duplicate` with the same ID |
| POST `/email/drain` twice | First drain processed 2 queued local replies; second processed 0 |
| Read-only PostgreSQL status counts | 4 completed/ok and 1 prior forbidden message; 5 outbox entries delivered; no pending entries |
| Compose container | `inf513-proyecto1-java-api-1` healthy; PostgreSQL healthy; PHP service was not started by Java-only verification |

The H2 suite covers envelope validation, canonical ledger hashing, duplicate and
collision behavior, sender quota, audit/outbox creation, local delivery retries
and dead-letter handling, plus public command parsing/search. The first live
PostgreSQL exercise exposed UUID parameters bound as `varchar`; bindings were
corrected to UUID objects and the full test/build/healthcheck plus live ingest,
duplicate and drain checks then passed. The PostgreSQL exercise created two Java
test messages, replayed one as a duplicate and drained both replies locally. No
schema changes, real email, credentials output, or VM access occurred.

## Java published-detail parity increment — November 20, 2026

Added Java `DETALLE["AP-…"]` for published products only. The response contains
code, title, year, authors, and summary; it deliberately excludes owner/private
state, file metadata, storage paths, and download URLs. Missing and unpublished
codes use the same generic not-found result. Parser and command tests cover valid
detail, parameter arity, author output, and unpublished denial.

This is a bounded public CU3/CU7 read increment, **not full CU parity**. Signed
identity and private CU commands remain unimplemented.

| Actual check | Result |
|---|---|
| Docker Maven test suite after this increment | **16 tests, 0 failures, 0 errors, 0 skipped** |
| `docker compose ... config --quiet` | Passed |
| `docker compose ... up -d --build --wait java-api` | Passed; Java API and PostgreSQL healthy |
| PostgreSQL host mapping | `127.0.0.1:5432->5432/tcp`; no wildcard host binding |

Remaining before runtime migration: raw RFC822/MIME and attachment ingestion,
signed identity/authentication, public CU2/CU3/CU6/CU7 command parity, private
CU1/CU2/CU3/CU4/CU5/CU8 commands, production transport/mailbox integration, and
dedicated PostgreSQL concurrency/parity testing. Keep PHP service until those gaps
are closed and verified.

## Java signed identity and own-products increment — November 20, 2026

Added a separate `/email/ingest/signed-local` route, gated to `APP_ENV=local` or
`testing`. It verifies sender-specific HMAC-SHA256 signatures over the canonical
PHP service payload, ±300-second timestamps, lowercase nonce format, active
administrator/teacher/student identity under row lock, and nonce replay prevention.
The new `MISPRODUCTOS[]` command returns at most 10 products owned by that identity,
including drafts; administrators are intentionally scoped to their own products.
Unsigned requests cannot invoke private behavior. `P1_EMAIL_TRUST_KEYS` is empty
by default and is passed only to Java by Compose.

The H2 suite now covers canonical payload ordering, successful own-only results,
unsigned and invalid/inactive identities, tampering, expiry/future timestamps,
exact idempotent retry, and nonce replay. These tests verify the local Java slice;
they do not replace PHP service parity or production security review.

| Actual check | Result |
|---|---|
| Docker Maven suite | **22 tests, 0 failures, 0 errors, 0 skipped** |
| `docker compose ... config --quiet` | Passed |
| `docker compose ... up -d --build --wait java-api` | Passed; rebuilt Java API and PostgreSQL dependencies healthy |
| Live signed-ingress request | Not run; no local account/key fixture was provisioned. HMAC/private behavior is verified in isolated H2 tests. |

No database volume was removed, no migration was run, no trust key was configured,
and PHP service was not stopped or deactivated.

### Paths changed in this milestone

```text
README.md
EMAIL_COMMANDS.md
VERIFICATION.md
compose.yaml
java-backend/src/main/java/local/inf513/Application.java
java-backend/src/main/java/local/inf513/EmailEnvelopeDecoder.java
java-backend/src/main/java/local/inf513/EmailPipeline.java
java-backend/src/main/java/local/inf513/EnvelopeAuthenticator.java
java-backend/src/test/java/local/inf513/EmailPipelineTest.java
```

## CU1/CU5/CU7 command continuation — November 16, 2026

Changes stayed within P1. No SDD, Git operations, reset/drop commands, P2 database
access, secret output, or real email sends were used. The new migration was applied
only through the guarded P1 `tools/migrate.php` after verifying its environment,
driver, host, database-name-prefix, URL, and actual-database checks.

| Actual check | Result |
|---|---|
| `docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php tools/migrate.php` | Passed; additive outbox-attachment relation migration applied to guarded P1 PostgreSQL. |
| `docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T api php tools/test.php` | **83 tests, 347 assertions, 1 skipped**; all executed tests passed via the SQLite-forcing wrapper. |
| P1 Docker Pint `--test` on `app/Email/CommandRegistry.php` and `tests/Feature/EmailPipelineTest.php` | Passed: 2 files. |

The CU8 continuation adds administrator-only `REPORTE_NEGOCIO[]` and
`REPORTE_ACCESO[]`, both backed by `RepositoryMetricsService::reports()`. Feature
coverage checks teacher/student denial, aggregate output, no IP exposure, the
20,000-character response ceiling, and exact-message idempotency. CU1–CU8 command
status and remaining acceptance boundaries are summarized in `EMAIL_COMMANDS.md`.
The file commands are local signed-JSON fixture adapters: upload ingests one
base64 fixture attachment, while download records only an outbox metadata
reference. No SMTP/IMAP/raw EML or real attachment-byte delivery is implemented;
account/signing identity is provisioned out-of-band and mailbox ownership is not
verified by command enrollment.

Implemented CU1 `USUARIO_ACTIVAR["id"]` and `USUARIO_DESACTIVAR["id"]`.
CU5 includes the existing signed owner/admin editorial workflow, bounded
`ARCHIVOS_PRODUCTO["code"]`, `ARCHIVO_PRINCIPAL["code","file_id"]`,
`ARCHIVO_ARCHIVAR["code","file_id"]`, and enabled local/testing-only
`ARCHIVO_SUBIR["code","true_or_false"]`. Upload requires signed-local identity,
one exact fixture attachment, product owner/admin permission, and draft/observed
state. Responses expose file metadata only. CU7
`ARCHIVO_DESCARGAR["published_product_code"]` is anonymous-only and creates a
same-transaction outbox relation/snapshot for a published active primary file.

The suite verifies attachment HMAC tampering (bytes/name/MIME), duplicate
idempotency before writes, owner/admin/other-owner behavior, private/unpublished,
archived and secondary-only download denial, metadata/path non-disclosure, a forced
post-store outbox failure with exact journaled-key cleanup, and orphan pruning that
preserves recent/referenced/unrelated files. Handled failures compensate immediately.
A process crash can still leave a file between private storage and SQL commit; only
`p1:email-reconcile-attachments` removes generated, unreferenced
`email-imports/` keys older than 24 hours. The local transport remains DB-only and
does not deliver attachment bytes. A future SMTP adapter must re-check current
published/active-primary state and resolve bytes via `AcademicProductFileService`.
Real RFC822/MIME, IMAP mailbox identity, production authentication, and SMTP remain
pending. See `EMAIL_COMMANDS.md` for exact fixture shape and recovery command.

### Paths changed in this continuation

```text
README.md
EMAIL_COMMANDS.md
VERIFICATION.md
backend/config/email_commands.php
backend/app/Email/CommandRegistry.php
backend/app/Email/EmailProcessor.php
backend/app/Email/JsonIngress.php
backend/app/Email/LocalEnvelopeAuthenticator.php
backend/app/Console/Commands/InspectEmailOutbox.php
backend/app/Console/Commands/ReconcileEmailAttachments.php
backend/app/Services/AcademicProductFileService.php
backend/app/Repositories/AcademicProductFileRepository.php
backend/database/migrations/2026_11_16_000001_create_email_outbox_attachments.php
backend/tests/Feature/EmailPipelineTest.php
```

### skill_resolution

- `work-unit-commits`: required file read before edits; Git remains user-owned.
- `cognitive-doc-design`: required file read before documentation edits; updated the
  quick context, command access, fixture contract, recovery boundary, and verification.
- No SDD or delegation used. CodeGraph index was absent; directed file inspection used.

## Email vertical slice — November 15, 2026

All commands below ran from `inf513-proyecto1/`. Compose prefix:
`docker compose -p inf513-proyecto1 -f compose.yaml` (P1 `.env` is loaded by default;
expanded configuration/secrets were never printed). No Git operations, SDD,
subagents, CodeGraph initialization, dependency installation, P2 commands, or
development-database test resets were performed.

| Actual check | Result |
|---|---|
| `config --quiet` | Passed, including final environment wiring |
| Initial `exec -T api php tools/test.php --filter EmailPipelineTest` | Could not start: P1 api service was stopped; no test executed on that attempt |
| `up -d --build`, later `up -d --build --wait` | Succeeded; explicit P1 api/db services healthy; no volumes removed |
| Focused `exec -T api php tools/test.php --filter EmailPipelineTest` | Initial implementation: 56 tests, 205 assertions passed |
| Final `exec -T api php tools/test.php` | **66 tests, 238 assertions, 1 skipped; 65 passed** on PHP 8.4.22 / PHPUnit 12.5.43 |
| `exec -T api composer validate --strict` | `./composer.json is valid`; manifest and lock unchanged |
| `exec -T api php vendor/bin/pint --test app/Email app/Console/Commands app/Services/AcademicProductService.php app/Services/RepositoryMetricsService.php config/email_commands.php database/migrations/2026_11_14_000001_create_email_pipeline.php tests/Feature/EmailPipelineTest.php` | PASS, 18 files, including final code/test changes |
| `exec -T api php tools/migrate.php` | Guard accepted P1 PostgreSQL; additive `2026_11_14_000001_create_email_pipeline` applied; no seeding/reset |
| `exec -T api sh -c 'php artisan p1:email-ingest < examples/email-help.json'` | `completed / ok`, reference `1a4f22e3-bf42-4c2e-bf75-e43af33f24e0` |
| Repeat exact help ingestion | `duplicate / ok`, same reference; no second reply |
| Search fixture ingestion | `completed / ok`; Spanish result: zero published products, page 1 |
| Own-products fixture through **public** ingestion | `error / forbidden`; generic Spanish access denial, no inferred user identity |
| `exec -T api php artisan p1:email-outbox --show-body` | Three protected Spanish replies visible; no body/Subject/secret in ordinary application logs |
| `exec -T api php artisan p1:email-drain --limit=20` | First run processed 3 replies into local DB sink; second run processed 0 |
| `exec -T api php artisan p1:email-outbox --audit` | Persistent success, duplicate, forbidden and delivery events with correlation IDs |
| `Invoke-RestMethod http://127.0.0.1:8082/api/health` | `status=ok`, `service=academic-repository-api` |
| Read-only P1 database counts **after final isolated suite** | `inf513_proyecto1`: 12 migrations, 0 users, 0 academic products, 3 ledger messages, 3 local delivery markers, all 3 outbox rows attempted once |

The one skipped test is the inherited PostgreSQL-only metric-trigger test. All
automated tests run through the existing SQLite-forcing wrapper; the signer
subprocess test also explicitly forces SQLite `:memory:` and never migrates or
accesses development PostgreSQL. Signed account/key/product fixtures exist only
in SQLite. The actual PostgreSQL walkthrough created only the three non-mutating
message/result/audit records above; it sent no real email.

### Tested behavior

- Parser: escaped quotes/backslashes, UTF-8, whitespace, MIME B/Q Subject decoding,
  lowercase/unknown commands, malformed JSON, arrays/objects/nonstrings/null,
  CRLF/control injection, invalid UTF-8, parameter/Subject/message size bounds,
  strict command arities, page/code semantics and SQL payload treated as data.
- Visibility/authorization: published-only search/detail; unpublished and missing
  detail indistinguishable; registered administrator From spoof denied; no user
  mutation command; signed Student/Teacher/Administrator own-only reads;
  administrator-only aggregate report; inactive/missing identities denied.
- Development trust: successful CLI signer → verified envelope; signature covers
  sender/recipient/message ID/raw Subject/body; bad signature, tampering,
  expired/future timestamp, reused nonce, unsigned auth field and production
  mode denied; unknown accounts receive no existence-revealing error.
- Durability: exact duplicate/same correlation; changed payload conflict;
  one unique reply; business savepoint rollback with safe Spanish errors;
  transient delivery failure/backoff/recovery without re-execution (dispatcher
  expected exactly once); five-attempt dead letter; repeated drain is a no-op.
- Guards/logs: self/no-reply/auto-submitted/bulk/list/return-path/domain/header
  rejection with no reply; sender quota/pending-capacity limits; exception
  messages, raw Subjects, bodies, credentials and paths absent from audit/ledger;
  body inspection explicit and local-only; production signer/drainer denied.

PostgreSQL concurrent-worker contention is not covered by SQLite. Concurrency
is addressed in code with admission/user/outbox row locks and unique keys, but a
dedicated disposable PostgreSQL concurrency suite is still pending. No SMTP
exactly-once or production mailbox authentication claim is made.

### Changed source/documentation paths

All paths are relative to `inf513-proyecto1/`:

```text
compose.yaml
README.md
EMAIL_COMMANDS.md
VERIFICATION.md
backend/config/email_commands.php
backend/database/migrations/2026_11_14_000001_create_email_pipeline.php
backend/app/Email/CommandParser.php
backend/app/Email/CommandRegistry.php
backend/app/Email/EmailAudit.php
backend/app/Email/EmailProcessor.php
backend/app/Email/EmailRejection.php
backend/app/Email/JsonIngress.php
backend/app/Email/LocalEnvelopeAuthenticator.php
backend/app/Email/LocalReplyTransport.php
backend/app/Email/OutboxDrainer.php
backend/app/Console/Commands/IngestEmail.php
backend/app/Console/Commands/InspectEmailOutbox.php
backend/app/Console/Commands/DrainEmailOutbox.php
backend/app/Console/Commands/SignLocalEmail.php
backend/app/Services/AcademicProductService.php
backend/app/Services/RepositoryMetricsService.php
backend/examples/email-help.json
backend/examples/email-search.json
backend/examples/email-own-products.json
backend/tests/Feature/EmailPipelineTest.php
```

Normal P1 runtime/bootstrap/test caches may be regenerated by the build/tests;
they are not feature source. No environment files, Composer manifest/lock, PDFs,
`.agents/`, `.atl/`, or P2 source/resources were edited.

### Work unit / skill_resolution

- `work-unit-commits`: read from the exact requested global path before work and
  again on retry. Applied as one deliverable behavior with tests, docs, runtime
  evidence and a P1-only non-destructive rollback boundary in `EMAIL_COMMANDS.md`.
  User owns all Git; none was invoked.
- `cognitive-doc-design`: read from the exact requested global path before work
  and again on retry. Applied quick path first, exact command/CU tables, followed
  by format, trust, durability and protected diagnostics details.
- No SDD/subagent skills or delegation used. No P1 CodeGraph index existed;
  ordinary inspection was used without initializing one. PHP service 13 database
  transaction/locking/testing documentation was consulted through Context7.

## Historical scaffold verification — November 14, 2026

The following is retained as the original scaffold evidence, not the current
email-slice acceptance status. See the section above for current results.

Verified on November 14, 2026, from `inf513-proyecto1/` using Docker Desktop.
All Compose operations used `-p inf513-proyecto1 -f compose.yaml --env-file .env`.

## Results

| Check actually executed | Result |
|---|---|
| `docker run --rm --mount "type=bind,source=$($PWD.Path),target=/workspace" -w /workspace composer:2 php tools/init-env.php` | Generated only P1 `.env`; fresh credentials/key hidden from output |
| `docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env config --quiet` | Passed; expanded secrets were not printed |
| `docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env up -d --build --wait` | Image built; both P1 services healthy; repeated after final runtime/script changes |
| `exec -T api composer validate --strict` | `./composer.json is valid` |
| `exec -T api php tools/migrate.php` | All 11 copied migrations applied to P1 PostgreSQL; subsequent invocation: `Nothing to migrate` |
| `exec -T api composer test` | 4 tests: 3 passed, 1 skipped; 11 assertions; PHP 8.4.22 / PHPUnit 12.5.43 |
| Direct PHPUnit with conflicting inherited PostgreSQL settings | Same 4 tests / 11 assertions / 1 skip; SQLite isolation held |
| `exec -T -e DB_DATABASE=invalid_non_p1 api php tools/migrate.php` | Rejected before database connection, explicit exit code 1 |
| `exec -T api php artisan about --only=environment` | Independent INF513Project1 app; PHP service 13.40.0; local environment; Spanish locale |
| `exec -T api vendor/bin/pint --test tools tests/TestCase.php tests/bootstrap.php tests/Feature/ReusedBackendTest.php routes/console.php routes/web.php config/logging.php database/seeders/DatabaseSeeder.php` | PASS: 9 files |
| `Invoke-RestMethod http://127.0.0.1:8082/api/health` | `status=ok`, `service=academic-repository-api` |
| `exec -T api php artisan p1:log-smoke` | Fixed synthetic info message emitted to stderr; no authentication content |
| `logs --tail 12 api db` | API access/startup logs and PostgreSQL readiness visible |
| Docker mount/network inspection | P1 source bind, P1 vendor/storage volumes, only `inf513-proyecto1_default` network |
| Running-container inspection | P1 healthy at loopback port 8082; existing P2 containers remained running at their original ports |

The `exec ...` and `logs ...` rows use the full Compose prefix stated above.

The intentionally skipped test is `PostgresMetricTriggerTest`, which requires a
PostgreSQL test database. This scaffold forces SQLite, rather than exposing a
persistent database to `RefreshDatabase`.

## Isolation probes

The direct PHPUnit check used unreachable, synthetic database settings:

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml --env-file .env exec -T -e DB_CONNECTION=pgsql -e DB_DATABASE=unsafe_persistent_database -e DB_HOST=invalid.test -e DB_URL=pgsql://invalid.test/unsafe_persistent_database api php vendor/bin/phpunit
```

After this check, a read-only SQL query executed only through P1's `db` service:

```sql
SELECT current_database(),
       (SELECT count(*) FROM migrations) AS migrations,
       (SELECT count(*) FROM users) AS users,
       (SELECT count(*) FROM pg_trigger
        WHERE tgname = 'repository_metric_events_increment_counter'
          AND NOT tgisinternal) AS metric_triggers;
```

Result: `inf513_proyecto1 | 11 | 0 | 1`. No accounts were seeded; the persistent
P1 database retained its migrations after the isolated tests. This confirms
trigger creation, not PostgreSQL trigger execution semantics.

The migration guard initially exposed a standalone PHP service bootstrap gotcha:
an uncaught exception was rendered but the process exited zero. The tool now
uses explicit rejection exits and a caught failure path. Its rejection was
rechecked and returned exit 1.

## Copy evidence and boundaries

A byte-comparison audit against the existing backend confirmed identical copies
of all 11 services, 9 repositories, 17 models, 11 migrations, and `composer.lock`.
`ReusedBackendTest` applies the schema and executes the copied published-product
search service/repository path on SQLite. This is scaffold coverage, not a claim
that all inherited business workflows were retested.

The allowlisted copy omitted dependencies, runtime caches, logs, uploads, database
files, environment files, demo seeders, factories, and credential-bearing test
fixtures. Storage/cache `.gitignore` scaffolding was retained. P1 modifications
are limited to bootstrap tooling, test isolation, local configuration, an empty
seeder, a diagnostic command, and an internal JSON root route. P2 source files,
containers, networks, and volumes were not modified by this work.

## skill_resolution

- `work-unit-commits`: loaded from the exact requested global path. Applied one
  independent scaffold work unit with verification/docs and a P1-only rollback
  boundary. Git management remains with the user; no staging/commits/nested Git.
- `cognitive-doc-design`: loaded from the exact requested global path. README
  leads with the quick path, then reuse/isolation, tests/logs, and remaining work.
- No SDD or subagents used. No CodeGraph index existed; ordinary exploration was
  used without initializing an index.

## Remaining acceptance boundary

No mailbox polling, parser, mail-command authentication, dispatcher, message
idempotency, or automatic replies were implemented or tested. No SMTP catcher
was needed. HTTP/Sanctum endpoints are inherited internal/debug utilities.
## Java CU1–CU8 integration checkpoint — November 20, 2026

Integrated the isolated CU1–CU8 command handlers with the Java subject parser,
signed-actor routing, bounded RFC822/MIME adapter, and configurable SMTP transport.
Public read commands remain unauthenticated; administrative commands and reports
require a signed active administrator; owner-scoped operations receive the signed
actor. Outbox retries use the delivery transport and do not re-run command
execution.

Verification: `docker compose -p p1-java-parity-check build java-api` passed,
including `mvn package` and the full Maven test suite in the Docker build stage.
The isolated Compose `run` attempt could not start its database because the
existing local PostgreSQL already owns loopback port 5432; the Java image build
was then completed without starting Compose dependencies. No active runtime was
changed. The existing `inf513-proyecto1-java-api-1`, `inf513-proyecto1-api-1`,
and `inf513-proyecto1-db-1` containers remained healthy.

At that checkpoint, parity or production readiness was not established. No PostgreSQL
command/authorization exercise or end-to-end ingress-to-outbox runtime test was
performed. Attachments were then parsed and bounded but rejected because safe
private storage had not yet been integrated; the continuation above records the
current implementation. SMTP remains optional, unconfigured, and unverified
against a live server. Keep the current application/runtime active until
operational checks are resolved.

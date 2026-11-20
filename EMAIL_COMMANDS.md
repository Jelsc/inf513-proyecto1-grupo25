# Process a local email fixture safely

P1 now implements a first email-processing vertical slice: JSON ingress → strict
Subject parser → authorized service adapter → transactional ledger and reply
outbox → durable **local-only** delivery. The JSON fixture supports one bounded
signed-local upload and metadata-only CU7 outbox references; real SMTP/IMAP and
attachment-byte delivery remain pending.

## Java parity progress

Laravel remains the complete email-command implementation. The Java service now
accepts bounded JSON envelopes at `POST /email/ingest`,
validates sender/recipient/origin and loop headers, decodes RFC2047 Subject words,
and runs only public `AYUDA[]`, published-only `BUSCAR[...]`, and
published-metadata-only `DETALLE[...]`. A separate
`POST /email/ingest/signed-local` route supports development-only HMAC identity and
`MISPRODUCTOS[]` for the active sender account, returning at most 10 own products
(including drafts). Trust keys are per normalized sender, at least 32 bytes, and
provided through `P1_EMAIL_TRUST_KEYS`, which defaults empty. It persists
idempotency/collision state, admission checks, audit events and a reply outbox in
the existing schema. `POST /email/drain` writes to a local-only delivery sink with
retry/backoff and dead-letter behavior. `POST /commands/public` remains a
subject-only local adapter.

This is not raw RFC822/MIME parsing: attachments must be absent or empty, and the
public/private command sets are incomplete. Signed identity is gated to local or
testing environments and the outbox does not send real email. Do not switch off
Laravel until the remaining commands and operational behavior have equivalent
tests and PostgreSQL verification.

## Quick path

Run from `inf513-proyecto1/` in PowerShell. Existing P1 `.env` stays private.
For a new installation, first follow the README initializer instructions.

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml config --quiet
docker compose -p inf513-proyecto1 -f compose.yaml up -d --build --wait
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php tools/migrate.php
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php tools/test.php
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api sh -c 'php artisan p1:email-ingest < examples/email-help.json'
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api sh -c 'php artisan p1:email-ingest < examples/email-help.json'
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php artisan p1:email-outbox --show-body
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php artisan p1:email-drain --limit=20
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php artisan p1:email-outbox --audit
```

The first ingestion returns JSON with `id`, `status: completed`, `result_code: ok`.
Repeating the same fixture returns `status: duplicate` with the same correlation
ID and creates no extra reply. If already processed, both runs return `duplicate`.
The outbox initially contains a Spanish success body and `pending`; after drain
it is `delivered` to `email_local_deliveries`, **not to an email server**.
An empty database is sufficient for help and an empty search. No sample accounts
or products are seeded into development PostgreSQL.

To try search, substitute `examples/email-search.json`. Change `message_id` for a
new message, not for a delivery retry. An ingest exit code of 0 means the envelope
was accepted (including a command-level `error`); inspect `status/result_code`.
An envelope rejection or service outage exits 1 without exposing exception data.

## Implemented command inventory (P1 local adapter)

Command names are uppercase and allowlisted. Every parameter is a JSON **string**.
Square brackets are required, including for zero-parameter commands.

| Subject | Identity | Behavior / service | CU coverage |
|---|---|---|---|
| `AYUDA[]` | Public | Lists supported commands and partial scope | Cross-cutting help |
| `BUSCAR["text","page","year","product_type_id","research_line_id","subject_area_id"]` | Public | Published products only; bounded search and optional filters through `AcademicProductService::searchPublished()`; 10 results/page | CU6 search/filter command |
| `DETALLE["AP-…"]` | Public | Published metadata only through `AcademicProductService::publicByCode()`; no private ownership, storage path, or download URL | CU7 detail; CU3 metadata read only |
| `NOTICIAS[]` | Public | At most 10 published news titles, slugs and summaries; no body | CU2 public portal/news read |
| `BUSCAR_NOTICIAS["text"]` | Public | Same published-only bounded fields, filtered through `NewsService::listPublished()` | CU2 public portal/news search |
| `NOTICIA_DETALLE["slug"]` | Public | Published-only title, summary, date | CU2 |
| `MISPRODUCTOS[]` | Signed active Administrator / Teacher / Student | First 10 **own** products, including drafts, through `AcademicProductService::ownFirstPage()`; administrators also see only their own | CU3 authenticated catalog read; CU1 role enforcement only |
| `REPORTE[]` | Signed active Administrator | Four quick totals through `RepositoryMetricsService::summary()` | CU8 summary |
| `REPORTE_NEGOCIO[]` | Signed active Administrator | Aggregate status/type/year and business totals through `RepositoryMetricsService::reports()`; capped rows and strings | CU8 business report |
| `REPORTE_ACCESO[]` | Signed active Administrator | Aggregate login/page counts and top 10 published product views/downloads; no PII/IP, capped output | CU8 access report |
| `USUARIOS_LISTAR[]`, `USUARIO_CREAR["{...}"]`, `USUARIO_ACTUALIZAR["id","{...}"]`, `USUARIO_ACTIVAR["id"]`, `USUARIO_DESACTIVAR["id"]` | Signed active Administrator | List 20; create teacher/student with internal random secret; update or toggle account status | CU1 |
| `NOTICIAS_BORRADORES[]`, `NOTICIA_CREAR["{...}"]`, `NOTICIA_ACTUALIZAR["id","{...}"]`, `NOTICIA_PUBLICAR["id"]` | Signed active Administrator | Draft operations; list 10; service-mediated publish | CU2 administration |
| `PRODUCTO_CREAR["{...}"]`, `PRODUCTO_ACTUALIZAR["id","{...}"]` | Signed active Administrator / Teacher / Student | Create/update draft metadata, bounded authors/keywords; generated product code | CU3 |
| `CLASIFICACIONES[]` | Signed active Administrator / Teacher / Student | Active taxonomy lookup, 20 per group | CU3 |
| `TIPO_PRODUCTO_CREAR/ACTUALIZAR`, `LINEA_INVESTIGACION_CREAR/ACTUALIZAR`, `AREA_TEMATICA_CREAR/ACTUALIZAR` | Signed active Administrator | Allowlisted taxonomy fields; update can deactivate | CU3 |
| `MIS_PROYECTOS[]`, `PROYECTO_CREAR["{...}"]`, `PROYECTO_ACTUALIZAR["id","{...}"]` | Signed active Administrator / Teacher / Student | Owner/admin-scoped research list and draft mutations; product codes validated then resolved to IDs | CU4 research |
| `MIS_EXTENSIONES[]`, `EXTENSION_CREAR["{...}"]`, `EXTENSION_ACTUALIZAR["id","{...}"]` | Signed active Administrator / Teacher / Student | Owner/admin-scoped extension list and mutations | CU4 extension |
| `TIPOS_EXTENSION[]`, `TIPO_EXTENSION_CREAR["{...}"]`, `TIPO_EXTENSION_ACTUALIZAR["id","{...}"]` | Lookup: signed academic role; mutations: signed active Administrator | Active type list and admin maintenance | CU4 |
| `PRODUCTO_ENVIAR_REVISION["code"]`, `PRODUCTO_HISTORIAL["code"]` | Signed active owner/Administrator | Uses editorial service owner policy; submit follows service transitions; history is owner/admin scoped | CU5 editorial commands |
| `PRODUCTO_REVISAR_COLA[]`, `PRODUCTO_OBSERVAR["code","note"]`, `PRODUCTO_RECHAZAR["code","note"]`, `PRODUCTO_APROBAR["code"]`, `PRODUCTO_PUBLICAR["code"]` | Signed active Administrator | Existing editorial service transition and primary-file policies | CU5 editorial commands |
| `ARCHIVOS_PRODUCTO["code"]`, `ARCHIVO_PRINCIPAL["code","file_id"]`, `ARCHIVO_ARCHIVAR["code","file_id"]` | Signed active owner/Administrator | Existing file service authorization and editable-state rules | CU5 file-management commands |
| `ARCHIVO_SUBIR["code","true_or_false"]` | Signed active owner/Administrator, local/testing only | Exactly one attachment encoded in signed JSON fixture; service validates/stores under generated private `email-imports/`; metadata-only response | CU5 local upload adapter |
| `ARCHIVO_DESCARGAR["published_product_code"]` | Anonymous public ingress only | Published product's active primary file; transaction stores an outbox relation/snapshots, never bytes/path/URL; local reply does not attach content | CU7 download request only |

`BUSCAR` accepts an empty search string to browse published products. Optional
`page` defaults to `"1"`, must be decimal `"1"`–`"999"` without leading zeros.
Following optional positions are year, product type ID, research line ID, and
subject area ID. Use empty strings to skip an earlier filter. Year is bounded to
1900–current year; IDs must be positive bounded integers.
The search uses existing parameterized LIKE queries; `%` and `_` retain LIKE
wildcard semantics. They do not become executable SQL. `DETALLE` requires `AP-`
followed by exactly 26 uppercase alphanumeric characters. Unknown/unpublished
codes return the same not-found response. Parameter counts are exact; extras,
non-string values, nested values, and unknown command names fail safely.

### Mutation payload fields

Each `{...}` is one JSON object encoded as a **string** inside the outer Subject
parameter array. Fields outside these allowlists are rejected.

| Commands | Accepted fields |
|---|---|
| `USUARIO_CREAR` | Required `name`, `email`, `role` (`teacher` or `student`). No password, admin role, or verification flag. |
| `USUARIO_ACTUALIZAR` | Non-empty subset of `name`, `email`, `role` (`teacher`/`student`), `is_active` (boolean). |
| `NOTICIA_CREAR` | Required `title`, `body`; optional nullable `summary`. |
| `NOTICIA_ACTUALIZAR` | Non-empty subset of `title`, nullable `summary`, `body`; drafts only. Publish separately. |
| `PRODUCTO_CREAR` | Required `title`, `product_type_id`, `research_line_id`, `subject_area_id`, `authors` (1–10 strings), `career_unit`, `production_year`, `summary`, `keywords` (up to 10 strings). |
| `PRODUCTO_ACTUALIZAR` | Non-empty subset of those product fields; owner/admin and editable-status rules apply. |
| Product type/line/area create or update | Required `name`; optional `group` (product type only) and boolean `is_active`. Updates can deactivate. |
| `PROYECTO_CREAR` | Required `research_line_id`, `title`, `researchers` (up to 10 `{name, career_unit?}` objects), `start_date` (`YYYY-MM-DD`), `summary`; optional `end_date`, `product_codes` (up to 10 generated AP codes). |
| `PROYECTO_ACTUALIZAR` | Non-empty subset of project fields. Product codes resolve to IDs and the service checks ownership/availability. |
| `EXTENSION_CREAR` | Required `extension_type_id`, `title`, `organization_name`, `start_date` (`YYYY-MM-DD`), `summary`; optional `end_date`, `participants` (up to 15 strings). |
| `EXTENSION_ACTUALIZAR` | Non-empty subset of extension fields; owner/admin service policy applies. |
| `TIPO_EXTENSION_CREAR/ACTUALIZAR` | Required `name`; optional boolean `is_active`. |

Text lengths and IDs are validated per field (text limits range from 60 to 4,000
characters). Mutation output never includes account secrets, file internals, or
private news bodies in public commands.

| Approved use case | Command-adapter coverage and remaining email acceptance work |
|---|---|
| CU1 users | User operations implemented. New-user password is random, hash-only and never returned/mailed. Provision login/signing identity out-of-band; account email is not verified. Production identity/mailbox verification remain pending. |
| CU2 portal/news | Public published list/search/detail and administrator draft/create/update/publish command adapters implemented for the local envelope. Production mail transport remains pending. |
| CU3 catalog/classification/metadata/code | Own-product management and classification administration command adapters implemented through existing services. |
| CU4 research/extension/linkage | Owner/admin project and extension operations plus extension-type administration implemented through existing services. |
| CU5 files/editorial workflow | Editorial transitions/history and file list/primary/archive/upload command adapters work in the local signed JSON fixture. Raw RFC822/MIME attachment intake remains pending. |
| CU6 search/filter/keywords | Published text/keyword search, pagination, and year/type/line/area filters supported by the local command adapter. |
| CU7 detail/download | Published metadata plus active-primary download request/outbox reference supported locally. The database-only transport does not deliver file bytes; real email attachments remain pending. |
| CU8 reports/stats | Quick totals plus bounded business and access aggregate commands implemented. Export formats are not included in the approved CU scope here. |

Complex mutations take one string parameter containing a JSON object. Objects reject unknown top-level keys and are type/count/field-length validated. The parser allows at most six parameters; ordinary values are capped at 512 bytes and JSON-object values at 6,000 bytes. Subject is capped at 8,192 bytes and replies at 20,000 bytes. `AYUDA[]` lists every grammar, role and CU mapping; this guide defines exact mutation fields.

LISPER/INSPER are not commands here: the handout's persona examples do not justify
adding patient/person-domain tables. The command adapters cover the approved CU1–CU8
business operations available through the copied services, but this is not a complete
deployed email system: real mailbox identity, IMAP/RFC822 parsing, SMTP delivery and
file-byte delivery are still pending.

## JSON envelope contract

`p1:email-ingest` reads **one UTF-8 JSON object from standard input**, bounded at
32,768 bytes. It never opens an operator-supplied application path or fetches a URL.
This adapter does not parse raw `.eml` or MIME messages. A local/testing JSON fixture
can represent one already-extracted attachment using the bounded contract below.

```json
{
  "from": "reader@example.invalid",
  "to": "repository@p1.invalid",
  "message_id": "<unique-fixture-001@example.invalid>",
  "subject": "BUSCAR[\"Economía y \\\"docencia\\\"\",\"1\"]",
  "body": "",
  "attachments": []
}
```

| Field | Contract |
|---|---|
| `from`, `to` | Required plain ASCII email addresses, no display name/header list; validated then lowercased; maximum 254 bytes |
| `message_id` | Required opaque `<local@domain>` identifier; local part 1–100 ASCII letters/digits/`.`/`_`/`+`/`-`, domain 1–100 ASCII letters/digits/dots/hyphens |
| `subject` | Required UTF-8 string, maximum 2,048 raw **and decoded** bytes; RFC 2047 B/Q encoded-word decoding via strict PHP iconv; no CR/LF or control characters |
| `body` | Optional string, default empty; ignored by commands, signed when present, never persisted |
| `attachments` | Optional empty list or exactly one signed-local object: `{"filename":"study.pdf","mime_type":"application/pdf","content_base64":"<strict base64>"}`; local/testing only, decoded maximum 5 MiB |
| `auto_submitted` | Optional, default `no`; only `no` accepted, case-insensitive |
| `precedence` | Optional, default empty; only empty/`normal` accepted, case-insensitive |
| `reply_to`, `return_path` | Optional, each defaults to normalized `from`; if supplied must exactly equal it; empty bounce paths and redirected replies rejected |
| `auth` | Forbidden on public ingest; required by `--signed-local`, shape below |

Unknown envelope/attachment fields, wrong types (including explicit null), malformed JSON, invalid
UTF-8, CR/LF/header injection, or malformed attachments are rejected. A nonempty attachment list
is accepted only for a signed-local `ARCHIVO_SUBIR` command in local/testing and must contain exactly
one bounded validated file. Header folding is deliberately not accepted in JSON: a future real
ingress must parse headers before producing this contract. Leading/trailing whitespace around the command
and spaces around JSON tokens are accepted; parameter text/UTF-8/escaped quotes
and backslashes are preserved. Raw control characters and JSON-escaped control
characters inside parameters are rejected. Attachments reject controls, path separators, `..`, unsupported types, malformed/non-canonical base64, empty content and files above 5 MiB. The complete JSON is bounded at 7.1 MB. At most six parameters are parsed,
each at most 512 UTF-8 bytes; Subject is capped at 2,048 bytes and command
arities/field lengths are independently bounded.

### Origin and loop policy

Defaults are reserved fixture identities: recipient `repository@p1.invalid` and
origin domain `example.invalid`. Override only through `P1_EMAIL_RECIPIENT` and
comma-separated `P1_EMAIL_ORIGIN_DOMAINS` (normalized lowercase domains, no spaces).
These are placeholders, not invented institutional credentials.

Only the configured recipient and allowlisted sender domains are admitted.
Messages from self, no-reply/mailer-daemon/postmaster senders, auto-submitted mail,
bulk/list/junk precedence, or differing return/reply paths are rejected **without
a reply**. Public origin checks are routing/backscatter guards, not authentication:
a sender can spoof an address even in an allowlisted domain. The local sink sends
nothing externally. Do not connect it to SMTP on the assumption that this policy
alone makes return paths trusted; a real transport must verify origin/return-path
trust and loop headers before admission and delivery.

## Development-only signed identity

`From` matching a registered user is never sufficient. Normal ingestion executes
only public commands; private requests get a generic Spanish denial regardless of
whether the sender's account exists.

The separate `--signed-local` mode requires all of:

1. Laravel environment `local` or `testing`.
2. `P1_EMAIL_TRUST_KEYS`: a private JSON object mapping each exact normalized
   sender to its own independent random secret of at least 32 bytes. Compose
   passes it to P1 only; it defaults to empty, so signed mode is disabled by default.
3. An active existing user with that exact email and role `administrator`,
   `teacher`, or `student`; there is no automatic account creation or promotion.
4. A valid HMAC-SHA256, constant-time `hash_equals` comparison, timestamp within
   ±300 seconds, and a 32–64 lowercase hexadecimal nonce not consumed by a different
   accepted message from that sender. Invalid identity is rejected without a reply.

Do not place keys or signatures in Subjects, sample files, logs, or committed
configuration. Supply keys through a local secret/environment mechanism and
recreate **only P1 api** after configuration changes. No keys are generated or
accounts provisioned by this feature. Tests create academic accounts/keys only in
isolated in-memory SQLite.

For a deliberately provisioned local account/key, the helper signs a fixture
without printing its key. Pipe the signed payload directly into ingestion:

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml up -d api
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api sh -c 'php artisan p1:email-sign-local < examples/email-own-products.json | php artisan p1:email-ingest --signed-local'
```

The fixture `from` must match the deliberately configured active account. With
the defaults this fails safely. The signer itself is a privileged local operator
tool: anyone able to run code/read environment in the container is inside the
development trust boundary. It is not a public signing service or production
proof of email ownership.

### Signing wire format

`auth` contains exactly `timestamp` (integer Unix seconds), `nonce` (hex string),
`signature` (64 lowercase hex characters). The canonical string is compact PHP
`json_encode` with `JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES`, using this
fixed object key order:

```text
from, to, message_id, subject, body, attachments, auto_submitted, precedence,
reply_to, return_path, timestamp, nonce
```

Use the normalized/default-filled envelope, the **raw undecoded Subject**, and
timestamp/nonce from `auth`. Signature is hex `hash_hmac('sha256', canonical,
sender_key)`; the signature field is excluded. Sender/recipient, ID, Subject,
body, attachment SHA-256/decoded size/safe filename/MIME, and loop/return-path metadata are all bound. The helper
and `LocalEnvelopeAuthenticator::canonical()` are the executable specification.
Replay protection persists nonce hashes, not signatures or key material. A valid,
unexpired exact message retry returns its existing result; a changed message ID
using the same nonce is rejected. Expired signed envelopes are rejected even when
previously processed; outbox retries do not re-authenticate or re-execute them.

## File journal, recovery, and transport boundary

The JSON fixture is not MIME parsing. Uploads require a verified signed-local
identity and use a safe temporary file removed in `finally` after private storage
accepts the content. Files are stored only beneath P1's dedicated
`email-imports/<generated-uuid>/` namespace. The processor journals the exact disk
and key immediately after storage, then compensates that exact key if command,
outbox insertion, or the enclosing SQL transaction fails. Duplicate detection and
payload validation precede every storage write.

Filesystem and SQL commits cannot be atomic. A process crash between private-file
write and database commit can leave an orphan. Run
`php artisan p1:email-reconcile-attachments` in local/testing to scan **only** the
dedicated namespace; it deletes only generated-name keys older than 24 hours with
no matching `AcademicProductFile` disk/path reference. Newer files, referenced
files, and all unrelated private-storage keys are untouched. A crash orphan may
remain until this command runs.

CU7 inserts an outbox relation to the existing `AcademicProductFile` row plus
filename/MIME/size/checksum snapshots in the same SQL transaction as its success
response. Inspection reveals only those metadata snapshots. The current transport
is database-only and delivers neither bytes nor URL. A future SMTP adapter MUST
re-check that the product is still published and the file is active/primary, then
resolve private bytes through the file service before attaching them. SMTP/IMAP,
verified mailbox identity, and real email delivery remain pending.

## Durability, bounds, and concurrency

| Boundary | Implementation |
|---|---|
| Admission | Transaction takes the singleton `email_admission` row lock; serializes duplicate checks, nonce consumption, hourly quota and pending-capacity checks; authenticated user row is locked through authorization/execution |
| Message identity | Unique SHA-256 of ingest mode + normalized sender + recipient + message ID; public/signed modes have separate namespaces |
| Payload collision | A changed Subject/body/attachments with the same message identity is rejected; exact retries reuse the stored correlation ID |
| Command work | Ledger state starts `processing` inside the transaction; nested transaction/savepoint protects business work; ledger result, audit and one unique outbox reply commit together |
| Failure/crash | SQL rolls back and handled failures compensate the exact journaled file; duplicates cannot execute again after commit. A process crash can leave an orphan until the 24-hour reconciliation runs. |
| Quota | At most 30 admitted messages per normalized sender per UTC application clock hour, shared across modes; duplicates do not consume quota |
| Queue | At most 1,000 pending replies; admission failure creates no new reply; each drain handles 1–100 due entries (default 20) |
| Delivery | Locked outbox row; local sink has unique outbox ID; delivery marker and status commit together |
| Retry | Up to 5 attempts, exponential delay 60/120/240/480 seconds between retries (cap 3,600); attempt 5 becomes `dead`; no automatic dead-letter reset |

Errors in valid admitted commands create one Spanish error reply. Untrusted or
malformed envelopes, origin/loop failures, auth failures, replay conflicts, rate
and capacity rejection get a generic CLI rejection and protected audit event only.
No stack trace, exception message, SQL, credential, or internal path is rendered
to the sender. Queries use existing ORM/bound parameters, never user SQL.

The current transport is database-only and participates in the transaction.
**Exactly-once SMTP is not claimed.** A future SMTP adapter needs leases/send
timeouts, a stable outbound message ID, ambiguous-send handling and an operator
policy: retrying after an SMTP timeout can duplicate mail, while refusing retries
can lose mail. It must never retry by rerunning the inbound command.

SQLite tests verify state, authorization, savepoint rollback, replay and retries;
they do not prove PostgreSQL multi-process lock contention behavior. The guarded
P1 migration and real local CLI walkthrough exercise PostgreSQL schema/runtime.

## Protected logs and local inspection

```powershell
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php artisan p1:email-outbox
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php artisan p1:email-outbox --show-body
docker compose -p inf513-proyecto1 -f compose.yaml exec -T api php artisan p1:email-outbox --audit
docker compose -p inf513-proyecto1 -f compose.yaml logs --tail 100 api db
```

Both inspection modes show only the last 20 rows and refuse environments other
than local/testing. Outbox bodies require explicit `--show-body`; recipient
addresses are not included in inspection output. JSON output escapes terminal
control characters. Keep this local console access restricted: private command
results can contain unpublished product titles.

`email_messages` records correlation, actor ID, sender/envelope/payload hashes,
allowlisted command, terminal status/result and timestamp. It does not retain
raw Subjects, bodies, signatures or secrets. `email_audit_events` records event,
correlation, timestamp and exception class/code only; exception messages/traces
are deliberately not serialized because they may contain bound SQL or secrets.
Outbox retains the validated response destination and bounded response content.
Success, error, duplicate, denial, admission rejection and delivery events are
persistent access/processing diagnostics. They are not public API endpoints.

The pipeline does not use `Mail` or `MAIL_MAILER=log`. The inherited mail-preview
null handler therefore cannot hide its outbox results. Exec output is not
retained by `docker compose logs`; use the audit inspection for pipeline events.
Historical ledger/outbox/audit rows currently require an operator retention policy;
automatic pruning is deferred so deduplication/replay records are not silently lost.

## Review and rollback boundary

This work unit includes the email classes/commands/config, one additive migration,
two small P1-only service read adapters, examples, tests, Compose environment wiring
and these docs. Review the tests with the corresponding behavior, then the quick
path. No dependency or lockfile changes were needed.

Disable the CLI ingress/drain to stop processing. Reverting this slice means
removing its email entry points and service adapters/config/docs/tests; existing
academic schema/data and the original scaffold remain independent. Preserve the
new ledger/outbox tables and P1 volumes until their records are intentionally
archived; do not use destructive rollback/down-volume commands to undo source.
No Git, SDD, subagents, P2 edits, or database test resets are part of this unit.

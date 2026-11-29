# Live Sports Match Data Aggregator — Design

## Scope and assumptions

The aggregator is deliberately a modular monolith. Provider adapters, ingestion, match configuration and client reads are separate packages deployed in one Spring Boot process backed by PostgreSQL. This keeps local operation simple and puts receipt and fact writes inside one transaction. The assignment profile maps A’s `a-match-1001` and B’s `b-match-1001` to `match-1001`, initially with A primary. The scoreboard comes from provider snapshots. We preserve `overs` and commentary text as supplied. Provider timestamps play no role in ordering and are absent from the fact tables. [Local setup and mock commands](README.md)

## System boundary

```mermaid
flowchart LR
    subgraph Providers[Mock providers]
        direction TB
        A[Mock A: one-shot sender]
        B[Mock B: HTTP server]
    end

    subgraph App[One Spring Boot process]
        W[Webhook adapter] -->|Normalized delivery| U[Match ingestion]
        P[Scheduled B poller] -->|Normalized fetch| U
        R[Read controller and queries]
    end

    subgraph ClientSide[Client access]
        C[Clients]
    end

    A -->|POST delivery| W
    B -->|Score and commentary in response to GETs| P
    U -->|One transaction per update| D[(PostgreSQL)]
    R -->|Query primary provider| D
    R -->|Match data in response to GET| C
```

## Database choice and data model

PostgreSQL provides atomic receipt-and-fact transactions, conditional upserts, row locks and indexed reads in one local dependency. A NoSQL store could work with suitable transaction support and a read-oriented layout. Here, a relational database keeps mappings and provider selection explicit. Reads and writes share its capacity and availability.

| Table | Stored state | Primary key |
|---|---|---|
| `matches` | Canonical match ID and persisted primary provider | `match_id` |
| `provider_match` | External provider match ID mapped to canonical match | `(provider, provider_match_id)` |
| `push_receipt` | Delivery ID, canonical match ID and normalized facts digest | `(provider, delivery_id)` |
| `score` | Current sequence, revision, status, innings, runs, wickets and overs | `(match_id, provider)` |
| `commentary` | Current sequence, revision, innings, over, ball and text | `(match_id, provider, ball_id)` |

The [schema migration](src/main/resources/db/migration/V1__create_match_storage.sql) uses non-null columns and `BIGINT` sequences. Indexes support match-based mapping and receipt lookups, and commentary reads by `(match_id, provider, sequence, ball_id)`. The fact tables keep one current score per provider and match, and one current row per provider ball. A receipt contains a digest, so it cannot reconstruct an overwritten revision.

## Ordering, conflicts and provider precedence

A score replaces the same provider's stored snapshot only when `(sequence, revision)` is lexicographically greater. An unseen ball is inserted regardless of the current score sequence; an existing ball changes only on a higher commentary revision. Thus a delayed snapshot can lose while its late ball is stored immediately. Missing commentary sequences never block a score. If different deliveries disagree at the same version, the first value stored at that version wins. In the demo, delayed delivery `d3` carries score `(3,1)` and unseen ball `b3`. After `d4`, processing `d3` keeps the score at 10/1 and inserts `b3` between `b2` and `b4`.

Ingestion compares versions only within each provider. Both public resources use the persisted primary provider, even if the secondary is fresher. Score and commentary availability are independent; an empty primary does not fall back to the secondary. This keeps the public view on one source but can expose stale or unavailable data.

Each read resolves the primary and its facts in one SQL statement. Commentary pages read current state, so a correction can move a ball across a page boundary. A token records the match and ordering boundary only. After a primary switch the API accepts the old token and applies its boundary to the new feed. For example, an A token requesting sequences below 3 returns an empty page even when B has balls 76–78. Clients that know a switch occurred should restart from the first page. The response has no provider identifier to alert other clients to the switch.

## Concurrency

Ingestion locks the canonical `matches` row with `FOR NO KEY UPDATE` before claiming a receipt or changing facts. Reset takes the same lock. Changing the primary updates that row. This orders all three operations for one match, including the case where a reset would otherwise race the first insert of a ball. Conditional upserts enforce the version comparisons. Ordinary reads can see the previously committed state while a writer holds the lock. [PostgreSQL row locks](https://www.postgresql.org/docs/17/explicit-locking.html#LOCKING-ROWS)

The cost is one writer at a time per match across both feeds. Different matches use different row locks but share a connection pool. Reusing a push delivery ID across matches can also contend on the provider-wide receipt key.

## Idempotency and webhook acknowledgements

Push claims `(provider, delivery_id)` using `INSERT … ON CONFLICT DO NOTHING` in the same transaction as eligible facts. A committed receipt with the same match and SHA-256 facts digest is a duplicate. The digest uses normalized facts, excluding transport timestamps, unknown metadata and JSON field order. Receipts also persist for valid deliveries whose facts are stale.

- `200`: receipt and eligible facts committed, or an identical committed delivery was replayed. No retry is needed.
- `400`: malformed input, invalid facts or unknown mapping; fix the request before resending. A delivery containing neither snapshot nor commentary is invalid and does not reserve its ID.
- `409`: a committed delivery ID was reused with different facts. Use a new delivery ID for changed facts. To replace a ball, increase its revision. To correct the current score at the same sequence, increase the snapshot revision.
- `503`: database or transaction failure, with `Retry-After: 1`. Retry the identical delivery ID and facts when the outcome is uncertain. The handler also uses this status for permanent storage errors, such as a string containing a null character that PostgreSQL cannot store. A sender should bound retries and surface a repeatedly failing delivery for investigation.

A crash before commit rolls back both receipt and facts. If commit succeeds but the acknowledgement is lost, the provider must retry the identical delivery; its receipt prevents applying it again. Each attempt has an `X-Attempt-Id` and a structured decision log without raw payloads. Durable receipts grow with accepted deliveries; retention would need a defined provider replay window.

## Push versus poll and failure recovery

Push carries one delivery ID and a snapshot, commentary item, or both. The service evaluates the two facts independently, then commits the receipt and all accepted changes together. The mock exits on a failed send, so replaying a scenario or delivery is the local retry mechanism.

The poller fetches and processes Provider B’s score first, then fetches its full commentary list. The default five-second wait starts when the cycle finishes. Each valid endpoint response goes through its own transaction. An omitted ball stays stored because the poller only inserts or updates returned items. Unchanged polls rely on version checks rather than receipts. Score and commentary can therefore have different ages, and commentary can advance while score fetches fail.

The B client configures two-second connect and read timeouts by default. Each GET can retry once after 200 ms on HTTP 502, 503, 504 or eligible I/O failures. The timeout settings cover individual HTTP operations. Fetching both endpoints, retrying and committing data all contribute to cycle duration. Failed polls preserve committed data; later cycles recover the latest available state but may miss intermediate revisions. Restarting against the same database retains scores, status, commentary, receipts and provider selection. No in-memory replay is needed.

## Observability

- **Provider A webhooks.** The aggregator writes a JSON log event for each attempt with an attempt ID, provider, HTTP status, and delivery outcome. When available, the event also includes the delivery ID, provider and canonical match IDs, and the decisions for score and commentary.
- **Provider B polling.** The aggregator logs fetch and persistence failures with the endpoint and provider match ID. It also logs stale facts and equal-version conflicts with both match IDs and the version comparison.

For a durable audit trail, add PostgreSQL tables for ingestion attempts and per-fact decisions. Record timestamps, provider and match IDs, the delivery ID or poll endpoint, fact identifiers, compared versions, and outcomes. Record committed decisions in the same transaction as the fact updates and capture failed attempts separately so a rollback preserves the failure record. The existing webhook receipts serve delivery deduplication.

## Client API

The README includes curl commands and expected results for score and commentary. [Verify the match](README.md#verify-the-match)

Match and score responses include `status`, `score` and `scoreAvailable`. Before the primary supplies a snapshot, status and score are null and availability is false. Commentary reports `commentaryAvailable`, `items` and `nextPageToken`.

Match lists sort by match ID. The optional `status` filter accepts `scheduled`, `live`, `innings_break`, `completed` or `abandoned` and excludes matches awaiting a score. Both lists accept `pageSize` from 1 to 100 (default 50). Pass `nextPageToken` back as `pageToken` with the same filter or commentary match. Null marks the end.

Commentary starts with the newest page and returns each page in ascending `(sequence, ballId)` order. After A’s full timeline from a clean state, `pageSize=2` returns `[b3, b4]` then `[b1, b2]`, including corrected `b2`. Prepend each older page to assemble `[b1, b2, b3, b4]`. An empty search returns 200. An invalid status, page size or token returns 400 (`invalid_query`). An unknown match on an individual read returns 404 (`match_not_found`). Both errors use `application/problem+json`.

## Administrative and operational APIs

### Select the primary provider

This persisted change selects B for both resources. After B’s recovered fixture is ingested, the public score is 100/2 at `13.0` with three commentary balls.

```sh
curl -fsS -X PUT http://localhost:8080/matches/match-1001/primary-provider \
  -H 'Content-Type: application/json' -d '{"primaryProvider":"provider-b"}'
```

Compose checks `GET /actuator/health` for service health. For replay, the assignment profile exposes `DELETE /matches/{id}/providers/{provider}/data`. It clears that feed’s score, commentary and receipts together and preserves the primary selection. A later delivery or poll can repopulate it. These local endpoints have no authentication.

## Deterministic mocks

A uses ordered fixture deliveries; B uses complete score/commentary fixtures with endpoint-specific status overrides. Neither graded timeline depends on randomness. Mock endpoints, scenario controls and run commands are documented in [README.md](README.md#run-provider-b-on-its-own).

## Caching and first bottleneck

There is no application cache: public reads query PostgreSQL, making committed corrections visible on subsequent reads. Popular matches consequently generate repeated database work.

Full-commentary polling is the first ingestion bottleneck I would test. For a valid response containing N balls, the client downloads and decodes the body before acquiring the match lock. The transaction then issues one lookup and one conditional upsert per item, including unchanged revisions. A 300-ball response therefore costs 600 per-ball SQL statements plus fixed work per transaction. A push for the same match can wait behind that batch. Measure payload size, cycle duration, lock waits and database read load before adding infrastructure.

## Current limitations

- **Manual provider switching.** The selected provider stays primary during an outage or stale feed. Switching is explicit and can expose older or unavailable data if the alternate feed is behind.
- **One primary provider per match.** All current match resources use the same primary provider. Future provider selection should keep score and commentary together for a consistent match view while allowing batting and bowling statistics to each use the provider with the best coverage for that resource.
- **Commentary pagination after a switch.** Page tokens are scoped to the match. Provider sequences are independent, so clients should discard the old token and request the first page again after switching providers.
- **Polling and revision history.** Provider B polls full commentary and fetches score and commentary separately. The two views can have different ages, and updates between polls can be missed. Storage keeps the latest accepted revision of each fact.
- **Database load.** Public reads go directly to PostgreSQL. Full commentary polls perform per-ball database work even for unchanged items and can delay concurrent writes for the same match.
- **Local operation.** Administrative endpoints are unauthenticated. Webhook storage failures share a `503` response, so senders need bounded retries when a delivery keeps failing.

## Hundreds of live matches and heavy read traffic

- **Deployment and multiple instances.** Keep the modular monolith until reads and polling need independent capacity. Then extract them as microservices, keeping receipt and fact writes in one ingestion transaction. Stagger polls and assign one worker per provider match.
- **Cache behavior under load.** Use a CDN for public reads. After commit, invalidate affected views, including older commentary pages after a correction and cached score, match detail and commentary after a primary switch. Refresh match-list summaries when a score changes. A status change also affects pagination in both the old and new status lists. Prewarm hot scores and coalesce simultaneous cache misses when popular matches start together.
- **Database scaling.** Batch commentary writes to shorten lock holds. Add read replicas where lag is acceptable and retain receipts for the agreed provider replay window.
- **Automatic failover.** A successful poll can return a frozen scoreboard. Before switching, require evidence that the alternate provider is covering the current match, such as a fresh provider heartbeat confirming its current snapshot. Require sustained recovery before switching back.
- **Historical corrections.** Append accepted revisions when audit or reconstruction is required. Recover missed revisions through provider replay.
- **Subscriber fan-out.** Commit a versioned public update to an outbox alongside the facts. A relay publishes it to a broker topic. Gateways serving that match subscribe and broadcast to their connected clients, so ingestion never waits for individual spectators. Reconnecting clients fetch the current view.
- **Ingestion bursts.** If push traffic briefly exceeds database write capacity, a durable queue can buffer deliveries while workers drain the backlog. A webhook that acknowledges durable enqueue would return `202 Accepted`. Workers would still deduplicate deliveries and enforce fact versions when committing to PostgreSQL.
- **Production observability.** Track provider freshness, match lock waits, cache misses reaching the origin and the delay from commit to public visibility.

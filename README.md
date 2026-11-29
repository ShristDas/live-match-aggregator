# Live Sports Match Data Aggregator

Two mock providers cover the same cricket match, `match-1001`. **Provider A pushes** one JSON delivery to the aggregator’s webhook. **Provider B serves** score and commentary JSON that the aggregator polls every five seconds by default. The public API shows the match’s selected primary provider, initially A. See [DESIGN.md](DESIGN.md) for client and administrative APIs, architecture, correctness rules, failure recovery and scaling tradeoffs.

For a first run, start the aggregator using either setup below, then [run both providers](#run-both-providers-simultaneously) and [verify the match](#verify-the-match). The default commentary response fits the whole demo match. For longer feeds, the API serves the newest page first. Prepend each older page to display the match in chronological order, and start a fresh read after switching providers.

## Setup

Run commands from the repository root. The aggregator listens on port 8080. The assignment profile creates the tables and seeds the match. Poll warnings are expected while Provider B is offline.

### Direct run

Install JDK 25, Maven 3.6.3 or newer, PostgreSQL 17 and curl. Check that `mvn --version` reports Java 25.

1. Start PostgreSQL. On first setup, run the following in `psql` as a database administrator. Skip any object that already exists.

   ```sql
   CREATE USER aggregator WITH PASSWORD 'aggregator';
   CREATE DATABASE aggregator OWNER aggregator;
   ```

2. Start the aggregator and leave it running.

   ```sh
   mvn spring-boot:run -Dspring-boot.run.profiles=assignment
   ```

3. Once the log shows `Started AggregatorApplication`, open another terminal for the provider commands.

### Docker

With Docker and Compose v2 running, start PostgreSQL and the aggregator:

```sh
docker compose up --build --wait aggregator
```

Use `docker compose logs aggregator` to inspect logs and `docker compose down` to stop the stack. The `match-data` volume persists across normal shutdowns. To verify persistence, restart the stack and read the match before replaying A. [Client API examples](DESIGN.md#client-api)

## Run Provider A on its own

Provider A sends JSON fixtures to `/webhooks/provider-a`. The default `full-timeline` sends `d1, d2, d2, d4, d3, d5` and demonstrates a duplicate, a late delivery and a commentary correction. Other scenarios are `ordered`, `duplicate`, `out-of-order`, `delayed-snapshot` and `commentary-correction`.

Choose a named scenario or add your own in [Provider A’s scenarios.properties](src/main/resources/fixtures/provider-a/scenarios.properties). Each step gives the delay before sending, in milliseconds, followed by the fixture filename. For example, this sends `d1.json` immediately and repeats it after five seconds:

```properties
my-retry=0:d1.json, 5000:d1.json
```

Pass `my-retry` as the scenario name in either run mode below.

### Direct run

Run the full timeline or replace `full-timeline` with another scenario name:

```sh
mvn compile exec:java -Dexec.mainClass=com.fancode.aggregator.assignment.mock.ProviderAMock -Dexec.args="full-timeline"
```

For manual playback, use `-Dexec.args="full-timeline --manual"` and press Enter for each delivery. To send a single delivery:

```sh
mvn compile exec:java -Dexec.mainClass=com.fancode.aggregator.assignment.mock.ProviderAMock -Dexec.args="src/main/resources/fixtures/provider-a/d1.json"
```

To target a different aggregator, put its full webhook URL before the scenario or file path inside `-Dexec.args`. [Local webhook configuration](src/main/resources/application-assignment.yml)

### Docker

Choose one command for the default timeline, a named scenario, manual playback, or a single delivery:

```sh
docker compose run --rm provider-a
docker compose run --rm provider-a duplicate
docker compose run --rm provider-a full-timeline --manual
docker compose run --rm provider-a src/main/resources/fixtures/provider-a/d1.json
```

In manual mode, press Enter for each delivery. To target a different aggregator, pass its full webhook URL before the scenario or file path.

## Run Provider B on its own

Provider B exposes `GET /provider/matches/b-match-1001/score` and `GET /provider/matches/b-match-1001/commentary` on port 8082. The aggregator polls both every five seconds by default.

| Scenario | What the aggregator sees on a fresh run |
|---|---|
| `ordered` | `initial → newer → recovered`. The score progresses from 98/2 at 12.4 to 100/2 at 12.5, then 100/2 at 13.0. Commentary grows from one ball to three. |
| `outage` | `newer → score-unavailable → recovered`. Score returns HTTP 503 during the outage. The aggregator keeps the last score and continues ingesting commentary. |
| `full-timeline` | `initial → newer → stale → score-unavailable → recovered`. The older snapshot at `stale` leaves the newer score in place. |

Choose a named scenario or add your own in [Provider B’s scenarios.properties](src/main/resources/fixtures/provider-b/scenarios.properties). Each step gives the duration to serve the stage, in milliseconds, followed by its directory name. For example, this serves a newer snapshot, then a stale one, then recovers:

```properties
my-stale-check=10000:newer, 10000:stale, 10000:recovered
```

Pass `my-stale-check` as the scenario name in either run mode below.

Choose a timed or manual run and substitute any scenario name. The built-in timed scenarios advance every ten seconds and keep serving the final stage until you press Ctrl+C.

### Direct run

```sh
java src/main/java/com/fancode/aggregator/assignment/mock/ProviderBMock.java ordered
java src/main/java/com/fancode/aggregator/assignment/mock/ProviderBMock.java ordered --manual
```

### Docker

```sh
docker compose run --rm --use-aliases --service-ports provider-b ordered
docker compose run --rm --use-aliases --service-ports provider-b ordered --manual
```

### Manual stage controls

Run these from another terminal with either setup. The first command shows the current stage. The second advances one stage and returns its name. Give the aggregator a poll cycle to pick up each stage before advancing again.

```sh
curl -fsS http://localhost:8082/scenario
curl -fsS -X POST http://localhost:8082/scenario/advance
```

To see B’s data through the aggregator, select B as the primary provider. [Provider selection](DESIGN.md#select-the-primary-provider)

## Run both providers simultaneously

The combined runner starts both full timelines by default. A sends deliveries while B serves polls. B waits for each stage’s duration and for both endpoints to receive requests before advancing. The default run takes about 50 seconds. The completion message confirms playback. The public reads below verify what the aggregator committed. Stop any standalone B mock before starting the combined run, since both use port 8082 locally or the same network alias in Compose.

The combined runner accepts built-in and custom scenario names from the two properties files, with A’s name first and B’s second.

### Direct run

```sh
mvn compile exec:java -Dexec.mainClass=com.fancode.aggregator.assignment.mock.ProviderSimulation
```

To choose different timelines, append `-Dexec.args="duplicate outage"`, with A’s scenario first and B’s second.

### Docker

```sh
docker compose run --rm --use-aliases provider-simulation
docker compose run --rm --use-aliases provider-simulation duplicate outage
```

The second command chooses A’s scenario first and B’s second.

### Verify the match

After both mocks finish on fresh data, Provider A is primary.

```sh
curl -fsS http://localhost:8080/matches/match-1001/score
curl -fsS http://localhost:8080/matches/match-1001/commentary
```

Expect **10/1 in 1.1 overs** and balls `b1` through `b4` in order, including the late `b3`. Ball `b2` appears once at revision 2 (“out, review stays out”).

Switch to Provider B.

```sh
curl -fsS -X PUT http://localhost:8080/matches/match-1001/primary-provider \
  -H 'Content-Type: application/json' -d '{"primaryProvider":"provider-b"}'
curl -fsS http://localhost:8080/matches/match-1001/score
curl -fsS http://localhost:8080/matches/match-1001/commentary
```

Expect **100/2 in 13.0 overs** and balls with sequences 76, 77, and 78.

Restart the app with the same database and rerun the score and commentary requests before replaying the mocks. Both should still show Provider B’s data. To switch back, use `provider-a` in the PUT request.

## Replay from a clean state

Keep the data between steps so you can see retries, stale updates and corrections. If you want to see a scenario from its first insert again, stop the relevant mock, leave the aggregator running, and run **only the reset for the feed you want to clear**. Then restart that mock.

```sh
curl -i -X DELETE http://localhost:8080/matches/match-1001/providers/provider-a/data
```

```sh
curl -i -X DELETE http://localhost:8080/matches/match-1001/providers/provider-b/data
```

HTTP 204 confirms the reset. The match keeps its primary-provider selection.

## Automated tests

With local PostgreSQL running:

```sh
mvn test
```

Or with Docker Compose:

```sh
docker compose --profile test run --build --rm tests
```

Tests cover ordered ingestion, duplicate push delivery, delayed snapshots with late balls, commentary corrections, identical polls, stale polls, provider errors and restart persistence. Each integration test harness creates its own schema in the configured database, runs Flyway there, and drops the schema during teardown. Application match data stays intact.

## Configuration

| Spring profile | Purpose |
|---|---|
| No profile | Core schema; requires explicit application credentials and independently provisioned match mappings. |
| `assignment` | Demo database defaults, the seeded match and provider mappings. |
| `test` | Uses the application database settings and a long poll delay for repeatable tests. Available only on the test classpath. |

Continue using `assignment` with a database containing its seed migration so Flyway can validate that migration’s history.

| Setting | Default |
|---|---|
| `DATABASE_URL` | Required normally; `jdbc:postgresql://localhost:5432/aggregator` with `assignment`. |
| `DATABASE_USERNAME` / `DATABASE_PASSWORD` | Required normally; both `aggregator` with `assignment`. |
| `PORT` | `8080`. |
| `PROVIDER_B_POLL_BASE_URL` | `http://127.0.0.1:8082` with `assignment`; unset normally (polling disabled). |
| `PROVIDER_B_POLL_MATCH_ID` | `b-match-1001` with `assignment`; required when polling is enabled. |
| `PROVIDER_B_POLL_FIXED_DELAY` | `5s` between cycles. |
| `PROVIDER_B_POLL_REQUEST_TIMEOUT` | `2s` each for connect and read timeouts. |

## Send a webhook directly

```sh
curl -i -X POST http://localhost:8080/webhooks/provider-a \
  -H 'Content-Type: application/json' \
  --data-binary @src/main/resources/fixtures/provider-a/d1.json
```

See [webhook acknowledgements in DESIGN.md](DESIGN.md#idempotency-and-webhook-acknowledgements) for response codes and retry semantics. For a fresh scenario replay, follow [Replay from a clean state](#replay-from-a-clean-state).

## Inspect stored application data

For Compose, open `docker compose exec db psql -U aggregator -d aggregator`.
For local PostgreSQL, connect to `localhost:5432/aggregator` as `aggregator`.

```sql
SELECT provider, sequence, revision, runs, wickets, overs
FROM score WHERE match_id = 'match-1001' ORDER BY provider;

SELECT provider, ball_id, sequence, revision, text
FROM commentary WHERE match_id = 'match-1001'
ORDER BY provider, sequence, ball_id;
```

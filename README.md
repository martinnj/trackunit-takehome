# trackunit-takehome
Takehome for Trackunit


## How to run it (and how to run the tests)

Everything in Docker:

```bash
docker compose up --build
```

Then open GraphiQL at <http://localhost:8090/graphiql>.

With Java 21 and Maven on the host, run only the database in Docker:

```bash
docker compose up -d db
mvn spring-boot:run
```

Run the tests with `mvn test`. Docker must be running, because they start their own temporary Postgres.
`docker compose down` stops everything; add `-v` to also delete the database.

## Example GraphQL requests

Every request needs the account header. In GraphiQL, add it in the **Headers** tab at the bottom:

```json
{ "X-Account-Id": "acc_nordbyg" }
```

### Create a bulk update

```graphql
mutation {
  createBulkUpdate(input: {
    settingKey: "operatingMode"
    value: "POWER_SAVE"
    serialNumbers: ["3416459", "3458520", "3558895", "0000000"]
  }) {
    bulkUpdate { id status }
    errors { code message }
  }
}
```

The first two devices are queued. The third is a GW200, which has no `operatingMode`, and the fourth doesn't exist, so
those two are left out.

### Query a bulk update

Use the id from the previous request:

```graphql
{
  bulkUpdate(id: "1") {
    status
    counts { total inProgress applied appliedWithDifferentValue failed timedOut skipped }
    devices { serialNumber state requestedValue reportedValue previousValue reason updatedAt }
  }
}
```

## What I built

Work in progress; [plan.md](docs/plan.md) lists what is done.

- **Create a bulk update:** validated and stored with one row per device. Nothing is sent to devices yet, so accepted
  devices stay `PENDING`.
- **Query a bulk update:** its status, counts per outcome, and what happened to each device.

## Data model

The schema is in [V1__create_bulk_update_tables.sql](src/main/resources/db/migration/V1__create_bulk_update_tables.sql).
`device_ack` is not used yet.

- `bulk_update`: what Anna creates, queries and reverts.
- `device_change`: one row per device in an update. It is both the list of work to send and the history.
  A partial unique index allows only one open change per device and setting, because overlapping changes could be
  applied in either order.
- `device_ack`: raw answers. There is no foreign key, because an answer can arrive before its command id is stored.

The [architecture document](docs/architecture.md#data-model) has the full reasoning.

## States and transitions

A bulk update's status is calculated from its devices:

- `IN_PROGRESS`: at least one device is `PENDING` or `SENT`.
- `COMPLETED`: every device applied the requested value, so there is nothing to look into.
- `COMPLETED_WITH_ISSUES`: finished, but at least one device ended in another state. Skipped devices count as issues.

The [architecture document](docs/architecture.md#states) has the device states and a diagram. The transitions are not
built yet, because nothing is sent.

## Decisions I made and why

(validation, async handling, timeouts, revert rules, anything you weighed up)

**Libraries**

- `spring-boot-starter-web`: the HTTP server that GraphQL runs on.
- `spring-boot-starter-graphql`: Spring for GraphQL, required by the brief.
- `spring-boot-starter-jdbc`: connection pool, transactions and plain SQL access.
- `postgresql`: the Postgres JDBC driver.
- `flyway-core`: creates the schema from versioned SQL files at startup, so its evolution is visible in the repo.
- `flyway-database-postgresql`: Flyway's Postgres support, which is a separate module since Flyway 10.
- `spring-boot-starter-test`: JUnit, AssertJ and Spring test support.
- `spring-graphql-test`: a GraphQL test client that can send the account header without adding WebFlux.
- `spring-boot-testcontainers`: points the application at the test database without extra configuration.
- `testcontainers` `postgresql`: starts a real Postgres for the tests. H2 doesn't support the partial unique index.

**Validation**

- A problem with the request (unknown setting, invalid value, no devices) rejects all of it, and nothing is stored.
- A problem with a device leaves out only that device, with a reason. One mistyped serial number shouldn't stop 199
  other machines from getting ready for winter.
- Another account's device is reported as `UNKNOWN_DEVICE`, so the API doesn't reveal that it exists.
- The firmware rule for `DEEP_SLEEP` is not checked up front. The device is the authority, and its own rejection
  reason will be shown.
- Integers are normalised (`060` becomes `60`) and values are trimmed. Values are compared as text, and a device
  may report `60` when sent `060` (a GW200 does), so a successful update would look like it applied a different value.

**Creating an update**

- A device with an open change for the same setting is left out as `CHANGE_IN_PROGRESS`. The database index decides
  this during the insert, because checking first would let two simultaneous requests both get through.
- Devices are inserted in serial number order, so simultaneous requests can't deadlock.
- The old value is saved when the update is created, before anything is sent. A crash and resend can then never replace
  it with the new value.

**GraphQL schema** (changes to the starter kit's sketch)

- It contains only what is implemented. Revert is added back when it works, so GraphiQL never offers an operation
  that fails.
- `serialNumber` was removed from `UserError`. Problems with a device are stored with that device, so it would always be
  null.

**Status and counts**

- They are calculated when queried rather than stored, so they can't drift from the devices.
- The status is derived from the same counts Anna sees, so it can't say "completed" next to a device in progress.
- Another account's update returns null, the same as one that doesn't exist.

**Account header**

- The check for `X-Account-Id` is in each operation, not in the interceptor. GraphiQL loads the schema without the
  header, so rejecting every request without it would break its documentation and autocomplete.
- The weakness is that a new operation could forget the check. To limit that, every service method the controller calls
  takes the account id, so an operation can't reach any data without one. A global check was left out: it would only
  prove that the header exists, not that the data belongs to that account.

**Build and runtime**

- Postgres rather than H2, so development uses a real production-grade database, allows for easy
  data inspection even when the app is running.
- Postgres 17 rather than 18, because the Flyway version managed by Spring Boot 3.5 predates 18.
- Two-stage Dockerfile: the first stage builds with the JDK and Maven, the final image has only a
  JRE.
- Port 8090, because 8080 is often taken, but you can pick whatever in the docker-compose.

**Assumptions**

- Command ids are unique across all devices. The gateway interface doesn't promise this, and in real life they might
  only be unique per device. The simulator uses random UUIDs, so a clash is extremely unlikely, and I accepted the
  risk to save time. The fix would be to include the serial number in the key.
- A serial number belongs to one physical device, never changes and is never reused, so it is used in our keys.

**Git history**

- Each pull request is squash-merged, so `main` has one commit per finished change, without the
  detours and overwritten attempts along the way.
- I read "please don't squash your commits" as being about flattening the whole project. `main` is
  never squashed or rewritten, so it still shows how the work grew.
- The original commits stay available: pull requests are kept on GH, not deleted after merging.
- One exception: `e25fa5d` (creating a bulk update, tasks 1.3 and 1.4) was pushed straight to `main` by accident, so it
  has no pull request. I left it there, because fixing it would mean rewriting pushed history, which was discouraged in
  the brief.

## What I cut, and why

- An id that isn't a number, such as `bulkUpdate(id: "abc")`, gives a generic `INTERNAL_ERROR` instead of null. Ids come
  from the API itself, so I left it.

## Things that surprised me

## Testing: what I tested and why

- `SettingTest`: the limits of each setting. A wrong limit would either block a valid update or send one that every
  device rejects. It also covers normalisation, because results are decided by comparing values as text.
- `AccountHeaderTest`: a missing header gives a clear error, and GraphiQL still loads. It uses real HTTP, because that
  is where the header and the GraphiQL page exist.
- `CreateBulkUpdateTest`: a rejected request stores nothing, a bad device doesn't stop the good ones, input is cleaned
  up, and a device has only one open change per setting. These rules decide what is sent to real machines.
- `QueryBulkUpdateTest`: each device state leads to the right status, the counts add up, and another account can't see
  the update. Anna relies on these for "Did it work?". It inserts the states directly, because nothing sends yet.
- Not covered by an automated test: simultaneous requests. I checked it by hand with 8 requests at once for the same 260
  devices. Each device got one open change, and nothing deadlocked.
- `ApplicationTest`: the application starts with its schema in place, the test client sends the account header, and the
  simulator is fast. The other tests build on this setup, so a broken setup shows up here first.

## How I used AI

## If this went to production: what I'd do next

- **Real authentication that denies by default**, for example with Spring Security, instead of trusting a header. A new
  operation would then be protected even if its author forgets about it. Filtering data by account is still needed.

## Time spent

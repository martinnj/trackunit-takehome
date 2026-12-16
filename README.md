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

The time limits and the simulator's speed are in [application.yaml](src/main/resources/application.yaml). To try other
values without editing it, for example a shorter answer timeout:

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--bulk-update.answer-timeout=10s
```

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
those two are left out. The update is sent in the background, so the status starts as `IN_PROGRESS`.

### Query a bulk update

Use the id from the previous request, and repeat it to follow the progress. Most devices answer within 4 seconds:

```graphql
{
  bulkUpdate(id: "1") {
    status
    counts { total inProgress applied appliedWithDifferentValue failed timedOut skipped }
    devices { serialNumber state requestedValue reportedValue previousValue reason updatedAt }
  }
}
```

### Revert a bulk update

This works once the update has finished, so not while its status is `IN_PROGRESS`:

```graphql
mutation {
  revertBulkUpdate(id: "1") {
    bulkUpdate {
      id
      reverts { id }
      devices { serialNumber state requestedValue reason }
    }
    errors { code message }
  }
}
```

The revert is a new bulk update with its own id, so follow it with the query above. Devices that can't or shouldn't be
restored are `SKIPPED`, with a reason.

### Demo: 200 devices at normal speed

With everything running in Docker, this sets the first 200 devices of `acc_nordbyg` to `POWER_SAVE`. Run it from the
root of the repo:

```bash
SERIALS=$(awk -F, '$2 == "acc_nordbyg" { print "\"" $1 "\"" }' src/main/resources/devices.csv | head -200 | paste -sd,)

curl -s http://localhost:8090/graphql \
  -H 'Content-Type: application/json' -H 'X-Account-Id: acc_nordbyg' \
  -d '{
    "query": "mutation ($input: CreateBulkUpdateInput!) { createBulkUpdate(input: $input) { bulkUpdate { id status } errors { code message } } }",
    "variables": { "input": { "settingKey": "operatingMode", "value": "POWER_SAVE", "serialNumbers": ['"$SERIALS"'] } }
  }'
```

Then follow it, and revert it, with the two requests above. This is what one run gave. The number of busy devices
differs per run, because it is random:

| Step | Result |
|---|---|
| Update, right after creating it | 167 in progress, 33 skipped (GW200s, which have no `operatingMode`). Reverting it now is refused. |
| Update, after 6 seconds | 143 applied, 11 busy, 13 not answered yet |
| Update, after 2 minutes | The last 13 are timed out, so the update is finished |
| Newer update: 3 of the devices to `DEEP_SLEEP` | 3 applied |
| First revert | 81 restored, 10 busy, 109 skipped. The 3 newer changes are skipped as `CHANGED_SINCE`. |
| Update, after almost 6 minutes | 5 of the 13 timed-out devices have answered after all |
| Second revert | 10 restored: the ones that were busy. 4 of the 5 late devices needed restoring, and timed out again. |
| Second revert, after 5 minutes | Those 4 have answered too, so 14 restored |

The update really changed 98 devices. Of those, 95 got their old value back and 3 kept their newer one. A technician's
change can't be shown this way, because only the tests can simulate one; the newer update stands in for it.

## What I built

- **Create a bulk update:** validated and stored with one row per device.
- **Send it and handle the answers:** a scheduled worker sends the changes, matches the answers to them, and times out
  devices that stay silent.
- **Query a bulk update:** its status, counts per outcome, and what happened to each device.
- **Revert a bulk update:** a new bulk update that restores the old values, and says which devices it left out and why.

## Data model

The schema is in [V1__create_bulk_update_tables.sql](src/main/resources/db/migration/V1__create_bulk_update_tables.sql).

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

A device goes from `PENDING` to `SENT`, and then to the state that says what happened:

- `APPLIED`, or `APPLIED_WITH_DIFFERENT_VALUE` when the device chose another value than requested.
- `FAILED`: the device refused, or the gateway stayed unavailable. The reason says which.
- `TIMED_OUT`: no answer in time. This is the only finished state that can still change, when a late answer arrives.

A device that was left out is `SKIPPED` from the start. The [architecture document](docs/architecture.md#states) has a
diagram and all the reasons.

## Decisions I made and why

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

**Sending and answers**

- The request only stores the work, and one scheduled worker does the sending. Anna doesn't wait for 200 devices, and
  an accepted update survives a restart.
- The listener only stores answers, and the worker applies them. An answer can arrive before its command id is stored,
  so it has to be kept somewhere until it can be matched. It also leaves one place that changes a device's state after
  creation.
- A late answer replaces `TIMED_OUT`. The device really did change, so ignoring the answer would tell Anna something
  untrue, and a revert would miss the device.
- The answer timeout (2 minutes, configurable) starts when the command is sent, not when the update is created. A
  device shouldn't lose time because the gateway was unavailable.
- If the gateway is unavailable, the change is tried again on every run for 2 minutes (configurable), and then becomes
  `FAILED`. Without a limit, an outage would keep the update `IN_PROGRESS` forever.
- If the application crashes between sending a command and storing its id, the command is sent again. Setting the same
  value twice is harmless; losing the change is not.
- `DEVICE_BUSY` is not retried. Anna sees the reason and can send a new update for those devices.

**Reverting**

- A revert lists every device of the original. The ones it leaves out are `SKIPPED` with a reason, so Anna never has to
  work out which machines are missing.
- A device is left out if the original didn't change it, if its old value is unknown, or if its setting was changed
  since. Sending a guess, or undoing a technician's work, is worse than leaving a device as it is.
- A skipped device still shows its old value as `requestedValue`, although nothing was sent. If a technician switched a
  machine to `DEEP_SLEEP`, Anna sees that the revert would have set `ALWAYS_ON`, and can still send that in a
  new update. The row doesn't show the value the technician chose, only `CHANGED_SINCE`.
- "Changed since" compares the device's current value with what it *reported* after the original, not with what was
  requested. A GW200 asked for 30 seconds reports 60, and would otherwise look changed.
- The comparison is on the value, so a setting that was changed and then changed back isn't noticed. The gateway gives
  no history to detect that with.
- A device that never answered the original is left out as `ORIGINAL_TIMED_OUT`, because we don't know if it changed.
  If it answers late, reverting again restores it.
- **Reverting a running update** is refused. We don't know yet what it changed, and the timeouts limit the wait.
- **Reverting twice** is allowed, and skips the devices that were already restored. It is how Anna retries devices that
  were busy or silent the first time.
- **Reverting a revert** is allowed and follows the same rules. It is a redo: the update's value comes back. The
  original still counts as reverted after that, so undoing the redo means reverting the redo.
- An unknown update and another account's update both give `NOT_FOUND`, so the API doesn't reveal which ids exist.

**GraphQL schema** (changes to the starter kit's sketch)

- It contains only what is implemented, so GraphiQL never offers an operation that fails.
- `revertedBy` is a list, because an update can be reverted more than once.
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
- If a device disappears from the directory between creating and sending, `send()` throws on every run, and the changes
  queued after it are never sent. The simulator's device list is fixed, so this can't happen here.
- A revert doesn't check again that its devices still belong to the account. In real life a machine could have been sold
  since the original update. Accounts are fixed in the simulator.
- If an update is reverted twice in quick succession, the second revert can give `CHANGED_SINCE` as the reason where
  `CHANGE_IN_PROGRESS` would be more accurate. This happens when a device has applied the first revert, but the worker
  hasn't processed its answer yet, usually within half a second. The device is still correctly left out, so I left it.

## Things that surprised me

- I spent more time doing the 'show how you work' portion than I did on actual code. The AI can bang
  out the feature code so fast the slowest portion was often the overhead of me testing, reviewing,
  and documenting/taking notes.
- I suspect Claude could probably have one-shotted the task itself.
- When applying changes to devices, ones that time out can still apply the updates at a later date.
  Which is a thing that could be picked up by doing patrol sweeps, but that is also a lot of work
  for what is hopefully a small subset of devices. I would talk that over with a product manager
  once I had a better idea of how often devices timed out to see if it's a business problem or not.
- This turned out to be remarkably similar to incident handling at my last position, where I would
  have an agent act as sparring partner (and googler), taking notes of all information gathered and
  all decisions made, so a comprehensive report can be written after the fact.

## Testing: what I tested and why

- `SettingTest`: the limits of each setting. A wrong limit would either block a valid update or send one that every
  device rejects. It also covers normalisation, because results are decided by comparing values as text.
- `AccountHeaderTest`: a missing header gives a clear error, and GraphiQL still loads. It uses real HTTP, because that
  is where the header and the GraphiQL page exist.
- `CreateBulkUpdateTest`: a rejected request stores nothing, a bad device doesn't stop the good ones, input is cleaned
  up, and a device has only one open change per setting. These rules decide what is sent to real machines.
- `QueryBulkUpdateTest`: each device state leads to the right status, the counts add up, and another account can't see
  the update. Anna relies on these for "Did it work?". It inserts the states directly, to control them.
- `DidItWorkTest`: the end-to-end test of the asynchronous flow. One update through GraphQL covers a normal device, one
  that refuses, one that answers twice, one that never answers, one that answers after the timeout and one that is left
  out. A second one covers a device that applies another value than requested.
- `RevertBulkUpdateTest`: which devices a revert restores and why it leaves out the others, the refusals, reverting
  twice and reverting a revert. A wrong rule here would overwrite a technician's change or leave a machine in the wrong
  mode. The updates and reverts really run on the simulator, so the old values come from the devices. Only the busy
  device in the second revert is faked, because the test simulator is never busy.
- `UndoItTest`: the end-to-end test of a revert. It updates six devices, changes one on site, reverts, and then checks
  what the machines are really set to. One device answers so late that only a second revert can restore it.
- `BulkUpdateWorkerTest`: an unavailable gateway is retried until the limit, and an answer that arrives before its
  command id is stored still counts. The simulator can't produce either on demand.
- Not covered by an automated test: a restart. I checked it by hand by killing the application right after it had sent
  an update to 260 devices. After starting again, stored answers were kept and the other devices timed out.
- Not covered by an automated test: simultaneous requests. I checked it by hand with 8 requests at once for the same 260
  devices. Each device got one open change, and nothing deadlocked.
- `ApplicationTest`: the application starts with its schema in place, the test client sends the account header, and the
  simulator is fast. The other tests build on this setup, so a broken setup shows up here first.

## How I used AI

I think the easiest way to explain this is probably with a timeline of sorts:
1. After extracting the starterkit I had Claude give me an overview of the contents and code, see the
   [docs](docs/handout-architecture.md)
2. Got Claude to draft its own guardrails in [CLAUDE.md](CLAUDE.md), then had it adjust them to taste.
   It was asked to use the takehome PDF as the source for hard-rules, which I supplemented with my
   own.
3. Merged in some generalist skills from Matt Pocock (grilling, hand-off, and wait-what), along with
   my own for craft PR titles and descriptions (commit-pr).
   They where used to stress-test plans, designs and to catch up on what I thought was weird about
   either implementations or suggestions.
4. Had Claude create all the minimal glue, like Dockerfile, docker-compose, etc. So the project
   compiles into a single image with a java application that starts but does nothing.
5. Created the first drafts of the [Architecture](docs/architecture.md) and [Plan](docs/plan.md)
   documents by ping-ponging with the AI.
6. Incrementally implemented the plan by starting fresh Claude Code sessions for each major section of
   the plan. This ensures its context window stays tidy and prevents context bloat, which is both
   expensive and (in my subjective experience) causes most models to perform substantially worse.
7. Tons of proofreading the README.

The choice to use an agent for all the code is twofold:
1. The brief made it clear it was expected, and the interviews mentioned Trackunit being AI-first,
   so my ability to type Java didn't seem relevant. Instead I opted to let the LLM do the work I
   would be bad at, and assumed a design and supervisor role where it could be used as a rubberduck
   and reviewer of ideas.
2. I haven't written Java in more than a decade, 4 hours is not enough to relearn. :)


### Where I overruled it

Rarely during implementation, and that was the point. Most disagreements came up while planning,
which was always meant to be a back-and-forth. By the time code was written, the design was settled
and each step was small, so the agent had little room to run off and need reining in.

What was left was mostly steering: Deciding what went into each step, and questioning choices I
didn't follow. For example, I asked why a skipped device in a revert still shows a requestedValue.
I kept the behaviour, but had the reasoning and its downside written down.
It is the same approach mentioned in "Things that surprised me", about how it reminds me a bit of
incident handling in my last position.


## If this went to production: what I'd do next

- More robust authentication, for example with Spring Security, instead of trusting a header. A new
  operation would then be protected even if its author forgets about it. Filtering data by account
  is still needed.
- More durable database design, like replication, HAProxy, etc, but maybe that is an ops issue.
  Probably wrap the database connection in a way that lets us handle failover neatly.
- Depending on how long bulk updates should be stored for, either partition the tables, or create a
  worker that runs on some fixed schedule and deletes all updates older than some interval.
- There are some holes with regards to "devices that were changed on site" for instance. For reverts,
  it would be useful if devices included their **old** value in the ack message.
- Depending on business needs caching could be added, either in-process or via memcached or redis or
  similar.
- I would physically separate the workers from the API. We can't do this right now because the
  simulator lives in-process, but in real life, I would host the API in one place, and the workers
  in another.
- Spend more time on debugging tools. I have given no thought to debugging, trace collection,
  performance measurements, etc.
- Create a skill for feature development. Something that reflects the team's conventions more
  concretely, and can help with 'gotchas' in testing, so the agent can always lean on knowledge from
  prior sessions. Something AI agents struggle with, a new run is often a completely clean context.
- Spend time cleaning up/reorganizing. Right now everything is just sitting in a single `bulkupdate`
  folder.
- Test closer to reality. `DidItWorkTest` and `UndoItTest` already run the whole flow, from GraphQL to
  the simulator, but always with simulated devices and a database that starts out empty. I would add
  tests against real hardware, and run migrations against a copy of realistic data.
- All the regular gitops and CI/CD stuff, build, test, staging pipelines, automatic agent reviews, etc.
- Create a harness/script for the end-to-end testing so it doesn't have to be hand-fed in a
  terminal/graphiql.

## Time spent

Somewhere between 4-4.5 hours. Personal life had me pause this a couple of times.

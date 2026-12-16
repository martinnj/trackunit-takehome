# Implementation plan

How the design in [architecture.md](architecture.md) gets built, in steps small enough to test and commit separately.

**Keeping it current:** tick a task in the same commit that finishes it. If a task changes or is dropped, edit it here
and note the reason in the README.

**A task is done when** its tests pass, `mvn test` is green, and the README and architecture document match the code.

## Build order

The sections below follow the brief's six goals, but storage has to come first and tests come with each feature.
Each row is one pull request.

| # | Pull request | Tasks | Afterwards you can | Done |
|---|---|---|---|---|
| 1 | Database and test setup | 5.1, 5.2, 6.1 | Start the app with its schema in place | [x] |
| 2 | Create and query | 1.1 to 1.4, 3.1, 3.2 | Create an update in GraphiQL and see its pending devices | [x] |
| 3 | Send and receive | 2.1 to 2.5, 6.2 | Answer **"Did it work?"** | [x] |
| 4 | Revert | 4.1 to 4.4, 6.3 | Answer **"Undo it."** | [x] |
| 5 | Hand-in | 6.4, 6.5 | Submit | [ ] |

## 1. Create a bulk update

- [x] **1.1 Settings.** `Setting` enum with allowed values, supported models and value normalisation.
  - *Test:* limits of each range, an unknown mode, and `060` becoming `60`.
- [x] **1.2 Account header.** `AccountInterceptor` passes `X-Account-Id` on. A missing header gives a clear error, and
  GraphiQL still loads without one.
- [x] **1.3 Create.** Rename the schema sketch to `schema.graphqls`, and add the mutation, service and inserts.
  The schema contains only what works; later tasks add their own fields.
  Includes the simulator bean, which has to give way to the one in `TestSetup` during tests.
  - Service methods take the account id, so an operation can't skip the account check unnoticed.
  - *Test:* an invalid value stores nothing.
  - *Test:* a mix of good, unknown, other-account and unsupported devices skips only the bad ones.
- [x] **1.4 One open change per device.** `ON CONFLICT` insert, with `CHANGE_IN_PROGRESS` as the fallback.
  - *Test:* a second update of the same device and setting skips it; another setting on that device is accepted.

## 2. Send it and handle answers

- [x] **2.1 Configuration.** `BulkUpdateProperties`, `simulator.time-scale`, scheduling enabled, and an empty
  worker.
- [x] **2.2 Send.** Send `PENDING` rows and store the command id. Retry while the gateway is unavailable, up to the limit.
  - *Test:* with `gatewayFailureRate(1)`, a row stays `PENDING` until the limit and then becomes `FAILED`.
- [x] **2.3 Store answers.** `AckListener`, registered before the worker's first run.
- [x] **2.4 Apply answers.** The update statement from the architecture document.
  - *Test:* an answer stored before its command id is still applied.
- [x] **2.5 Time out.**
  - *Test:* covered by 6.2.

## 3. Show the result

- [x] **3.1 Query.** `bulkUpdate` with its devices, limited to the caller's account. Adds `devices` to the schema.
  - *Test:* another account gets null.
- [x] **3.2 Status and counts.** Calculated with one grouped query. Adds `status` and `counts` to the schema.
  - *Test:* each status, and the counts adding up to the total.

## 4. Revert

- [x] **4.1 Basic revert.** Mutation, checks 1 to 4, and the `reverts` and `revertedBy` links.
  - *Test:* a device goes back to its old value.
  - *Test:* devices that were unchanged, or whose old value is unknown, are skipped with the right reason.
- [x] **4.2 Changed since.** Checks 6 and 7.
  - *Test:* a technician's change, made with `simulateLocalChange()`, survives a revert.
  - *Test:* a GW200 that applied a different value is restored and not mistaken for changed.
- [x] **4.3 Refusals.** `ORIGINAL_IN_PROGRESS` and `NOT_FOUND`.
  - *Test:* reverting a running update stores nothing.
- [x] **4.4 Revert twice, and revert a revert.** Check 5.
  - *Test:* a second revert skips restored devices and retries a failed one.
  - *Test:* reverting a revert brings the update's value back.

## 5. Store it in a relational database

- [x] **5.1 Flyway.** Add `flyway-core` and `flyway-database-postgresql`, with their reasons in the README.
- [x] **5.2 Schema.** `V1__create_bulk_update_tables.sql`, as in the architecture document.
  - *Test:* 6.1 starts the application, which runs the migration.

## 6. Test it

Most tests are listed with their feature. This section covers the shared setup and the tests that span features.

- [x] **6.1 Test setup.** Testcontainers with Postgres 17, because H2 doesn't support the partial unique index.
  - Everything shared is in `TestSetup`. Test classes also share the running application, so a test must not assume
    an empty database or an untouched device.
  - The simulator runs with a `timeScale` of 0.01 and no random failures. Our own timeouts are scaled
    to match in `src/test/resources/config/application.yaml`.
  - GraphQL client: `WebGraphQlTester`. It can send headers, and unlike `HttpGraphQlTester` it doesn't need WebFlux.
  - *Test:* the application starts.
- [x] **6.2 End-to-end: "Did it work?"** One update through GraphQL, with the device mix below, checked until it finishes.
  - Use a 1 second answer timeout: normal devices answer within 40 ms, slow ones after 1.5 to 3 seconds.
  - Check that the slow device is first `TIMED_OUT` and then `APPLIED`.
- [x] **6.3 End-to-end: "Undo it."** Update, local change on one device, revert, then compare the simulator's values.
  - Includes a device that answers after the first revert, and is restored by a second one.
- [x] **6.4 Demo run.** The full flow in Docker at normal speed with 200 devices. Save the requests in the README.
- [ ] **6.5 README.** Every section filled in, and checked against the code. The author writes *Time spent*,
  *Things that surprised me* and *How I used AI*.

### Devices for tests

All belong to `acc_nordbyg` unless noted.

| Serial number | Model, firmware | Useful for |
|---|---|---|
| `3416459` | TU600, 65.12 | Normal device, `ALWAYS_ON` |
| `3470762` | TU700, 25.4 | Already `POWER_SAVE`, so the update changes nothing |
| `3458520` | TU700, 26.1 | Unknown `operatingMode` |
| `3456281` | TU600, 64.8 | Rejects `DEEP_SLEEP` because of its firmware |
| `3558895` | GW200, 3.4 | Doesn't support `operatingMode`; raises an interval of 30 to 60 |
| `3469324` | TU700, 26.1 | Answers twice, `ALWAYS_ON` |
| `3433545` | TU600, 65.12 | Never answers |
| `3503279` | TU600, 65.12 | Answers after the timeout, `ALWAYS_ON` |
| `3598789` | TU700, 25.4 | Belongs to `acc_alpenrent` |

## Staying in scope

The budget is about 4 hours in total. Until pull request 4 is merged:

- **A case the simulator can't trigger gets one line in the README and no code.** Being able to trigger it doesn't
  automatically earn it code either.
- **If time runs short,** stop after the current pull request and write down what is missing. Task 4.4's redo test and
  6.3 go first. 6.2 stays, because the brief requires an end-to-end test.

Not planned: automatic retry of busy devices, paging, cancelling an update, listing updates, several workers, and
cleaning up old answers.

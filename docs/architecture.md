# Architecture

The design of the bulk update service, and the reference for implementing it.

- **Keep it true.** If code and document disagree, fix one of them in the same change.
- **It describes the target.** [plan.md](plan.md) says which parts are built.
- **Related documents:** the [starter kit description](handout-architecture.md) covers the simulator. The
  [README](../README.md) summarises the decisions for reviewers.

The service answers two questions for Anna, a fleet manager: **"Did it work?"** and **"Undo it."**

## Overview

```mermaid
flowchart LR
    Anna -- GraphQL --> API["Controller and service"]
    API -- "insert PENDING rows" --> DB[(Postgres)]
    API -. "metadata, reported settings" .-> SIM["DeviceSimulator"]
    Worker["Worker<br/>(scheduled)"] -- "read and update rows" --> DB
    Worker -- send --> SIM
    SIM -- "answers, on simulator threads" --> Listener["Ack listener"]
    Listener -- "insert answer" --> DB
```

1. The API validates a request, stores it with one row per device, and returns. It never waits for a device.
2. The worker sends pending rows, matches answers to rows, and times out the silent ones.
3. The ack listener only stores answers.

These parts only share work through the database, so accepted updates survive a restart. Commands the simulator
hasn't answered by then are lost, and those devices time out.

### Code layout

Two packages under `com.trackunit.devicecase`:

| Package | Contents |
|---|---|
| `gateway` | The starter kit. Its behaviour is not changed. |
| `bulkupdate` | Everything we write |

| Class in `bulkupdate` | Responsibility |
|---|---|
| `BulkUpdateController` | Maps GraphQL to the service |
| `AccountInterceptor` | Passes the `X-Account-Id` header to the controller |
| `BulkUpdateService` | Create and revert: validation and the rules below |
| `Setting` | Enum of the three settings, with their allowed values and models |
| `BulkUpdate`, `BulkUpdateDevice`, `DeviceCounts`, `CreateBulkUpdateInput`, `CreateBulkUpdatePayload`, `RevertBulkUpdatePayload`, `UserError` | Records for the GraphQL types. `BulkUpdate` also derives the status from the counts. |
| `PendingChange` | Record for a change the worker still has to send |
| `BulkUpdateRepository` | All SQL, through Spring's `JdbcClient` |
| `BulkUpdateWorker` | The scheduled steps |
| `AckListener` | Stores answers |
| `SimulatorConfig`, `BulkUpdateProperties` | Simulator bean and settings |

Plain SQL rather than JPA: the important operations are set-based updates and a partial unique index, which are
easier to read and explain as SQL.

## Data model

```mermaid
erDiagram
    bulk_update ||--o{ device_change : "has one per device"
    bulk_update |o--o{ bulk_update : "is reverted by"
    device_change |o--o| device_ack : "command_id, no foreign key"
```

Flyway creates this as `V1__create_bulk_update_tables.sql`. Merged migrations are never edited; a change gets a new one.

```sql
CREATE TABLE bulk_update (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id  TEXT        NOT NULL,
    kind        TEXT        NOT NULL CHECK (kind IN ('UPDATE', 'REVERT')),
    setting_key TEXT        NOT NULL,
    value       TEXT,
    reverts_id  BIGINT      REFERENCES bulk_update (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((kind = 'UPDATE' AND value IS NOT NULL AND reverts_id IS NULL)
        OR (kind = 'REVERT' AND value IS NULL AND reverts_id IS NOT NULL))
);

CREATE INDEX bulk_update_reverts ON bulk_update (reverts_id);

CREATE TABLE device_change (
    bulk_update_id  BIGINT      NOT NULL REFERENCES bulk_update (id),
    serial_number   TEXT        NOT NULL,
    setting_key     TEXT        NOT NULL,
    previous_value  TEXT,
    requested_value TEXT,
    reported_value  TEXT,
    state           TEXT        NOT NULL CHECK (state IN
        ('PENDING', 'SENT', 'APPLIED', 'APPLIED_WITH_DIFFERENT_VALUE', 'FAILED', 'TIMED_OUT', 'SKIPPED')),
    reason          TEXT,
    command_id      TEXT        UNIQUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (bulk_update_id, serial_number)
);

CREATE UNIQUE INDEX device_change_one_open
    ON device_change (serial_number, setting_key)
    WHERE state IN ('PENDING', 'SENT');

CREATE TABLE device_ack (
    command_id     TEXT        PRIMARY KEY,
    status         TEXT        NOT NULL CHECK (status IN ('APPLIED', 'REJECTED')),
    reported_value TEXT,
    reason         TEXT,
    received_at    TIMESTAMPTZ NOT NULL
);
```

### Why it looks like this

- **`bulk_update`** is what Anna creates, queries and reverts. `value` is null for a revert, because each device
  gets its own old value back.
- **`device_change`** is both the worker's queue and the history. The key allows a device only once per update.
  - **`setting_key` is repeated** from the parent because the partial index needs it.
  - **`device_change_one_open`** allows one open change per device and setting. Delays are random, so two
    overlapping changes could be applied in either order, and the saved old value would be unreliable.
- **`device_ack`** holds raw answers.
  - An answer can arrive before we have stored its command id, so it may not match a row yet. That is also why
    there is no foreign key.
  - The primary key makes a repeated answer harmless.
- **`command_id` is assumed to be unique across all devices.** The gateway interface doesn't promise that, but the
  simulator uses random UUIDs, so a clash is extremely unlikely. See [Known limits](#known-limits).
- **There is no device table.** `DeviceDirectory` owns device metadata, and a copy could go stale.
- **The serial number identifies a device**, also in our keys. It belongs to one physical unit, so we assume it never
  changes and is never reused. An id of our own would add nothing.
- **Serial numbers are stored as text**, as in the gateway interface. We only compare them and never do arithmetic
  with them.

## States

### Per device

```mermaid
stateDiagram-v2
    [*] --> PENDING: accepted
    [*] --> SKIPPED: left out
    PENDING --> SENT: gateway accepted it
    PENDING --> FAILED: gateway unavailable too long
    SENT --> APPLIED: applied as requested
    SENT --> APPLIED_WITH_DIFFERENT_VALUE: applied another value
    SENT --> FAILED: rejected
    SENT --> TIMED_OUT: no answer in time
    TIMED_OUT --> APPLIED: late answer
    TIMED_OUT --> APPLIED_WITH_DIFFERENT_VALUE: late answer
    TIMED_OUT --> FAILED: late answer
```

`PENDING` and `SENT` are open; the others are finished. Only `TIMED_OUT` can still move, when a late answer arrives.
We accept late answers because the device really did change: ignoring one would give Anna a wrong result, and a
revert would miss the device.

### Reasons

| State | Reasons |
|---|---|
| `FAILED` | The device's own reason (such as `DEVICE_BUSY` or `UNSUPPORTED_BY_FIRMWARE`), or `GATEWAY_UNAVAILABLE` |
| `TIMED_OUT` | `NO_ANSWER` |
| `SKIPPED` on create | `UNKNOWN_DEVICE`, `SETTING_NOT_SUPPORTED`, `CHANGE_IN_PROGRESS` |
| `SKIPPED` on revert | See [Revert](#revert) |

`APPLIED_WITH_DIFFERENT_VALUE` has no reason: the requested and reported values show what happened.

### Per bulk update

The status and counts are calculated from the device rows when queried, so they can't drift from them.

| Status | Meaning |
|---|---|
| `IN_PROGRESS` | At least one device is `PENDING` or `SENT` |
| `COMPLETED` | Every listed device is `APPLIED` |
| `COMPLETED_WITH_ISSUES` | Finished, but at least one device is in another state |

A late answer can turn `COMPLETED_WITH_ISSUES` into `COMPLETED`. Skipped devices count as issues, so `COMPLETED`
always means there is nothing to look into.

The counts are `total`, `inProgress`, `applied`, `appliedWithDifferentValue`, `failed`, `timedOut` and `skipped`.
The last six add up to `total`.

One query reads the counts, and the status is derived from them, so those two always agree. The devices are read by a
second query, only when asked for. If an answer is processed in between, the device list can be slightly newer than the
counts; the next query shows both up to date.

## Create

**Problems with the request reject all of it.** Nothing is stored, and the payload's `errors` says why:

| Code | When |
|---|---|
| `UNKNOWN_SETTING` | The setting is not one of the three |
| `INVALID_VALUE` | The value is not allowed for the setting |
| `NO_DEVICES` | The list is empty |

**Problems with a device leave out only that device.** It is stored as `SKIPPED` with a reason. One mistyped serial
number shouldn't stop 199 other machines from getting ready for winter.

- A skipped row stores the requested value, so Anna sees what the device missed. It has no previous value.
- A device of another account is reported as `UNKNOWN_DEVICE`, so the API doesn't reveal that it exists.
- Values are trimmed and integers normalised (`060` becomes `60`), so they compare correctly with reported values.
- Serial numbers are trimmed, and duplicates are removed.
- The firmware rule for `DEEP_SLEEP` is not checked up front. The device is the authority, and its rejection reason
  reaches Anna anyway.

Then, in one transaction:

1. Insert the `bulk_update`.
2. For each device, in serial number order, read its reported value and insert a `PENDING` row with that as
   `previous_value`. Null means unknown.
3. If the device has an open change for this setting, insert a `SKIPPED` row instead.

Step 2 detects the open change in the insert itself, so two simultaneous requests can't both get through. The fixed
order keeps them from deadlocking.

```sql
INSERT INTO device_change (...) VALUES (...)
ON CONFLICT (serial_number, setting_key) WHERE state IN ('PENDING', 'SENT') DO NOTHING
```

**Why the old value is read here and not in the worker:** it is stored before anything is sent, so a crash and resend
can't replace it with the new value. `reportedSettings()` is a lookup of the last known value and doesn't contact the
device, so it doesn't slow the request down.

## Send and receive

One scheduled method runs these steps, 500 ms after the previous run finished. Runs never overlap.

### 1. Apply answers

```sql
UPDATE device_change c
SET state = CASE
        WHEN a.status = 'REJECTED' THEN 'FAILED'
        WHEN a.reported_value = c.requested_value THEN 'APPLIED'
        ELSE 'APPLIED_WITH_DIFFERENT_VALUE'
    END,
    reported_value = a.reported_value,
    reason = a.reason,
    updated_at = now()
FROM device_ack a
WHERE a.command_id = c.command_id
  AND c.state IN ('SENT', 'TIMED_OUT')
```

This covers the awkward cases without extra code:

- **Early answer:** it stays in `device_ack` until its command id is stored.
- **Late answer:** it still matches a `TIMED_OUT` row.
- **Repeated answer:** the listener's insert ignores it.

### 2. Time out

`SENT` rows older than the answer timeout become `TIMED_OUT`. This runs after step 1, so an answer already received
is never reported as a timeout. The clock starts when the command is sent, and `sent_at` survives a restart.

### 3. Send

For each `PENDING` row, call `send()`, then store the command id and `SENT`.

- **Gateway unavailable:** leave the row `PENDING` for the next run. If it was created longer ago than the send limit,
  mark it `FAILED` with `GATEWAY_UNAVAILABLE`.
- **Crash between sending and storing:** the command is sent again after a restart. That is safe, because setting the
  same value twice has the same effect.

`DEVICE_BUSY` is not retried automatically. Anna sees it and can send a new update.

### Ack listener

It inserts the answer with `ON CONFLICT DO NOTHING` and does nothing else, because it runs on the simulator's threads.
If the insert fails, that answer is lost and the device times out.

## Revert

A revert is a new bulk update of kind `REVERT`. It lists every device of the original, and each is either sent its old
value or skipped. The checks run in this order, and the first match decides:

| # | Check on the original's device row | Reason |
|---|---|---|
| 1 | It is `TIMED_OUT` | `ORIGINAL_TIMED_OUT` |
| 2 | It is `FAILED` or `SKIPPED` | `NOT_CHANGED_BY_ORIGINAL` |
| 3 | The previous value is unknown | `PREVIOUS_VALUE_UNKNOWN` |
| 4 | The previous value equals the reported value | `NOT_CHANGED_BY_ORIGINAL` |
| 5 | An earlier revert of the same update already restored it | `ALREADY_REVERTED` |
| 6 | The device's current value differs from what it reported after the original | `CHANGED_SINCE` |
| 7 | Another change to the same setting is open | `CHANGE_IN_PROGRESS` |

Check 6 uses the *reported* value, not the requested one: a GW200 asked for 30 seconds reports 60. It treats changes
by technicians and by other bulk updates the same way.

A skipped row stores the old value as its requested value, so Anna sees what the device would have been sent. It is null
if the original didn't save an old value, because it was unknown or the original skipped the device too. Check 5
counts a device as restored only if it is `APPLIED` in the earlier revert.

After that, a revert is sent, answered and timed out like any other update. Its rows also store the value
from before the revert.

| Situation | Behaviour | Why |
|---|---|---|
| Original still running | Refused with `ORIGINAL_IN_PROGRESS` | We don't yet know what changed. The wait is limited by the timeouts. |
| Reverted twice | Allowed, skipping restored devices | It is how Anna retries devices that were busy, silent or late the first time |
| Revert of a revert | Allowed, with the same rules | It is a redo. The original's value comes back. |
| Unknown update, or another account's | `NOT_FOUND` | Doesn't reveal that it exists |

`ALREADY_REVERTED` still applies after a revert has itself been reverted. To undo a redo, revert the redo.

## GraphQL API

Based on the starter kit's sketch, with these changes:

| Change | Why |
|---|---|
| Status, state and count fields filled in | The sketch left them to us |
| `revertedBy` is a list | An update can be reverted more than once |
| `serialNumber` removed from `UserError` | Problems with a device are stored on the device's own row, so it would always be null |
| `reason` stays a string | Devices can send reasons we don't know |

Request problems are returned in the payload's `errors`. A missing `X-Account-Id` header is a normal GraphQL error,
raised by the operation and not by `AccountInterceptor`, so GraphiQL can still load the schema without it.
Every `BulkUpdateService` method the controller calls takes the account id, and lookups filter on it in the SQL.
If a request has several problems, `errors` lists them all.
`bulkUpdate` returns null for an unknown id or another account's update.

## Configuration

| Property | Default | Meaning |
|---|---|---|
| `bulk-update.answer-timeout` | `2m` | How long a device has to answer |
| `bulk-update.send-limit` | `2m` | How long to keep trying an unavailable gateway |
| `bulk-update.worker-interval` | `500ms` | Pause between worker runs |
| `simulator.time-scale` | `1.0` | Simulator speed. It doesn't scale our timeouts. |

The defaults are in `application.yaml`. Tests use shorter times, from `src/test/resources/config/application.yaml`.

## Known limits

We protect every change the platform can see, but not those it hasn't heard about. These cases are accepted and not
built for:

| Case | What it would take |
|---|---|
| The last reported value was already stale when we saved it, so a revert can undo a technician's change. The simulator can't show this. | The device includes its old value in its answer, or reported values carry a timestamp |
| A technician changes the setting between our reading it and the device applying our change. The same gap exists in a revert. | A "change only if the value is still X" command |
| A setting was changed and then changed back | A change history from the device |
| A timed-out command is applied after a newer one | Ordering or expiry of commands on the device side |
| Command ids might only be unique per device in a real gateway. A clash would block storing the second command id, or drop the second answer as a repeat. Accepted to save time, because the simulator's ids are random UUIDs. | Confirm it with the gateway's owners. If needed, use `(serial_number, command_id)` as the key in both tables; answers already carry the serial number. |
| A restart resets the simulator but not the database. Open commands then time out, and reverts may report `CHANGED_SINCE`. | Nothing: real devices keep their settings |

**Scaling out:** one worker is assumed. Running several needs rows to be claimed, for example with
`FOR UPDATE SKIP LOCKED`. Moving the worker to another machine also needs a real gateway, because the simulator lives
in the application's memory.

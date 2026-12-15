# Architecture overview

This describes the code in the repository as of commit `a7e1289`: the unmodified starter kit, before any service code has been written.
Requirements are in the [candidate brief](../handout/dma-backendhiring-candidatebrief-v4.pdf).

## Current state

The repository holds a simulated device fleet and the interfaces for talking to it. It can't be built or run yet.

| Present | Not present yet |
|---|---|
| Gateway and directory interfaces | Build file (Maven or Gradle) |
| In-process simulator implementing both | Spring Boot application and configuration |
| 300 fictional devices in a CSV file | GraphQL resolvers and a final schema |
| GraphQL schema sketch with `TODO_YOU_DECIDE` enums | Database, migrations and domain model |
| | Tests |

## Components

All Java code is in one package, `com.trackunit.devicecase.gateway`, and uses only the JDK.

```mermaid
flowchart LR
    service["Bulk update service<br/>(not built yet)"]

    subgraph gateway["com.trackunit.devicecase.gateway"]
        GW["DeviceGateway<br/>(interface)"]
        DIR["DeviceDirectory<br/>(interface)"]
        SIM["DeviceSimulator"]
    end

    CSV[("devices.csv")]

    service -. "send, reportedSettings" .-> GW
    service -. "findDevice, listDevices" .-> DIR
    SIM -- implements --> GW
    SIM -- implements --> DIR
    CSV -- "loaded at construction" --> SIM
    SIM -. "DeviceAck, via onAck listener" .-> service
```

| Component | Responsibility |
|---|---|
| [`DeviceGateway`](../src/main/java/com/trackunit/devicecase/gateway/DeviceGateway.java) | Sends a setting change, delivers acks to listeners, and returns the settings a device last reported. Stands in for Kafka and the connectivity layer. |
| [`DeviceDirectory`](../src/main/java/com/trackunit/devicecase/gateway/DeviceDirectory.java) | Read-only metadata lookup by serial number or account. Stands in for another team's service. |
| [`DeviceSimulator`](../src/main/java/com/trackunit/devicecase/gateway/DeviceSimulator.java) | Implements both interfaces in memory. Its behaviour must not be changed. |
| [`DeviceInfo`](../src/main/java/com/trackunit/devicecase/gateway/DeviceInfo.java) | Serial number, account, model and firmware version. Equality is by serial number only. |
| [`DeviceAck`](../src/main/java/com/trackunit/devicecase/gateway/DeviceAck.java), [`AckStatus`](../src/main/java/com/trackunit/devicecase/gateway/AckStatus.java) | A device's answer: `APPLIED` with a reported value, or `REJECTED` with a reason. |
| [`GatewayUnavailableException`](../src/main/java/com/trackunit/devicecase/gateway/GatewayUnavailableException.java) | The command was not sent and can be retried. |

## Command flow

`send` only returns a command id. The outcome arrives later, on a simulator thread, in an ack carrying the same id.

```mermaid
sequenceDiagram
    participant C as Caller
    participant S as DeviceSimulator
    participant T as Simulator thread
    participant L as Ack listener

    C->>S: send(serial, key, value)
    alt unknown serial number
        S-->>C: IllegalArgumentException
    else gateway unavailable (5% by default)
        S-->>C: GatewayUnavailableException
    else accepted
        S-->>C: commandId
        Note over S,T: after a delay, unless the device is offline
        T->>T: validate, then 5% chance of DEVICE_BUSY
        opt valid and not busy
            T->>T: update reported settings
        end
        T->>L: DeviceAck (APPLIED or REJECTED)
        opt serial number divisible by 19
            T->>L: same DeviceAck again
        end
    end
```

### Device behaviour

The serial number determines how a device answers, so specific cases can be targeted in tests.
Delays are for `timeScale` 1.0.

| Serial number | Behaviour | Devices in `devices.csv` |
|---|---|---|
| Divisible by 41 | Never answers | 11 |
| Divisible by 31 | Answers after 2.5 to 5 minutes | 7 |
| Divisible by 19 | Answers normally, then repeats the ack 0.5 to 5 seconds later | 21 |
| Any other | Answers after 0.2 to 4 seconds | 261 |

### Validation on the device

| Setting | Accepted values | Models |
|---|---|---|
| `operatingMode` | `ALWAYS_ON`, `POWER_SAVE`, `DEEP_SLEEP` | TU600, TU700 |
| `reportingIntervalSeconds` | Integer 30 to 3600 | TU600, TU700, GW200 |
| `input1OffsetHours` | Integer 0 to 99999 | TU600, TU700 |

Rejection reasons are `UNKNOWN_SETTING`, `SETTING_NOT_SUPPORTED`, `INVALID_VALUE`, `UNSUPPORTED_BY_FIRMWARE` and `DEVICE_BUSY`.

Two rules are in the simulator but not in the brief's settings table:

- A TU600 with firmware below 65.10 rejects `DEEP_SLEEP` with `UNSUPPORTED_BY_FIRMWARE`. This affects 22 devices.
- A GW200 raises any `reportingIntervalSeconds` below 60 to 60. The ack is `APPLIED`, but its reported value differs from the requested one.

## Data

### Device fleet

[`devices.csv`](../src/main/resources/devices.csv) has one row per device: four metadata columns, then one column per setting.

| | Count |
|---|---|
| Accounts | `acc_nordbyg` 260, `acc_alpenrent` 40 |
| Models | TU700 152, TU600 98, GW200 50 |

An empty setting is left out of `reportedSettings`, which means its value is unknown.
That is the case for `operatingMode` on 25 TU devices and `reportingIntervalSeconds` on 9 devices.
GW200 devices also have no `operatingMode` or `input1OffsetHours`, because they don't support them.

### Runtime state

The simulator keeps everything in memory, so a restart resets the fleet to the CSV and drops pending acks:

- **Devices:** immutable after loading.
- **Reported settings:** one concurrent map per device, changed by applied commands and by `simulateLocalChange`.
- **Last acks:** kept by command id for redelivery and never removed.

## Concurrency

- A pool of four daemon threads handles device answers and calls listeners directly. Listeners can run concurrently, and slow ones delay other acks.
- If a listener throws a `RuntimeException`, the error is printed to stderr and that ack is lost for that listener.
- Reported settings are updated before the ack is delivered, so a device can have changed even if its ack is lost.

## Configuration

The simulator is configured through `DeviceSimulator.builder()`:

| Option | Default | Effect |
|---|---|---|
| `timeScale` | 1.0 | Multiplies every delay; 0.01 is 100 times faster |
| `seed` | Current nano time | Seeds the random delays and failures |
| `gatewayFailureRate` | 0.05 | Chance that `send` throws `GatewayUnavailableException` |
| `deviceBusyRate` | 0.05 | Chance that a valid command is rejected with `DEVICE_BUSY` |
| `devicesCsv` | Bundled file | Alternative device list |

The simulator is `AutoCloseable`; closing it stops the pool and discards pending acks.
`simulateLocalChange` changes a device without sending an ack, as if a technician did it on site.

## GraphQL schema sketch

[`schema-sketch.graphqls`](../src/main/resources/graphql/schema-sketch.graphqls) is a starting point that nothing uses yet. It outlines:

- **Operations:** `bulkUpdate`, `createBulkUpdate` and `revertBulkUpdate`.
- **Model:** a `BulkUpdate` of kind `UPDATE` or `REVERT`, containing one `BulkUpdateDevice` per device. A revert and its original link to each other.
- **Errors:** mutation payloads return a list of `UserError`, optionally tied to a serial number.

The status and state enums and most of the device counts are left to be designed.

## What this means for the service

These follow from the code above and need handling in the service design:

1. **An ack can arrive before its command id is stored.** The delay is at least 200 ms by default, but only 2 ms at `timeScale` 0.01.
2. **Acks can arrive after the timeout.** Slow devices take at least 2.5 minutes, beyond the brief's 2-minute default. `timeScale` does not affect a timeout defined in the service.
3. **Duplicate acks are routine**, so ack handling must be idempotent.
4. **Commands to the same device can finish out of order**, because each gets its own random delay.
5. **`APPLIED` doesn't mean the requested value was applied.** The reported value has to be stored and compared.
6. **The previous value must be captured before sending.** The gateway keeps no history, and the value may be unknown.
7. **Local changes are silent.** They only show up by reading `reportedSettings`, and a change made and then undone can't be detected.
8. **The gateway does not check accounts.** `send` accepts any known serial number, so the service must enforce ownership.
9. **A null setting key or value gets no ack.** Validation throws on the simulator thread and the error is swallowed, so it looks like an offline device.
10. **A fixed seed is not fully repeatable.** Threads share one random generator, so results can depend on the order they run in.

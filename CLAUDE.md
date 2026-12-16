# CLAUDE.md

Take-home case for Trackunit: a backend that applies one configuration change to many unreliable
telematics devices, shows what happened per device, and can revert it.

The user it serves is Anna, a fleet manager who asks two things: **"Did it work?"** and **"Undo it."**
When a choice is unclear, pick what answers those two questions best.

This file condenses `handout/dma-backendhiring-candidatebrief-v4.pdf` and the starter kit. You should
not need to re-read the PDF. If the two ever disagree, the PDF wins; fix this file.

## Hard rules

- **Stack:** Java 17+, Spring Boot 3 (not 4), Spring for GraphQL, a relational database (Postgres or H2).
- **Never change how `DeviceSimulator` behaves.** Wrap it or configure it through its builder. Converting
  the small gateway types to records is allowed.
- **Every added library needs a one-line reason** in the README. Prefer what Spring Boot already provides.
- **The author must be able to explain, and change live, every line.** Write plain, readable code. No
  clever abstractions, speculative extension points or unexplained generated code.
- **Stay inside the MVP.** Total budget is about 4 hours. Spare time goes to tests and the README, never
  to extra features. Unfinished work gets written down, not rushed.
- **No real customer data or personal information** in the repo. All fixture data is fictional.
- **Don't rewrite git history:** no amend of pushed commits or force-push, and never squash `main`. Pull
  requests are squash-merged and stay available on GitHub (see the README). Reviewers read the history, so
  keep each pull request small, with one purpose and a clear message.
- **Treat `handout/` as read-only.** The starter kit is already unpacked into `src/main`.

## How to work

- **Unclear requirement?** Take the simplest reasonable assumption, record it in the README, continue, and
  mention it in your final message. Ask only if a wrong guess would be expensive to undo.
- **Follow the design.** `docs/architecture.md` is the reference for the implementation, and `docs/plan.md` lists the
  tasks in build order. If the code has to deviate, update the document in the same change. Tick a task in the commit
  that finishes it.
- **Decisions need a "why".** Record them in the README in the same change as the code.
- **Design choices not recorded in `docs/architecture.md`, the README or the code are still open.** Don't present one
  as settled, and don't settle extra ones in passing.
- **Be honest about state.** Say what is rough, untested or cut. Never claim a test passed without running it.
- **No Java on the PATH?** Run the build in a JDK container with Docker. Don't search for or install a JDK.
- **Commands:** build `mvn package`, test `mvn test`, run `docker compose up -d db` then `mvn spring-boot:run`,
  or everything in Docker with `docker compose up --build`. The app listens on port 8090.

## Required behaviour

1. **Create** a bulk update: one setting, one value, a list of serial numbers. Validate it. Whether a bad
   device rejects the request or only that device is our decision; document why.
2. **Send** through `DeviceGateway` and process answers as they arrive. No answer within **2 minutes**
   means timed out; the limit must be configurable.
3. **Query** a bulk update: overall status, counts useful to a fleet manager, and per device its state,
   requested value, reported value and failure reason. We define the states and transitions.
4. **Revert** creates a *new* bulk update that restores each device's value from before the original.
   - Only touch devices the original actually changed.
   - Leave out devices whose setting was changed since, by anyone. Report them with a reason.
   - Leave out devices whose old value can't be known. Report those too.
   - Decide and document: reverting while the original is running, reverting twice, reverting a revert.
5. **Persist** in the relational database, with the schema and its evolution visible in the repo (Flyway,
   Liquibase or plain SQL).
6. **Test** a few things that matter, including at least one end-to-end test of the asynchronous flow.
   Coverage is not a goal; be able to say why each test exists.

## Domain facts

Every request carries an `X-Account-Id` header; treat the caller as already authenticated as that account.
Use `acc_nordbyg` for testing (260 devices). The other 40 belong to `acc_alpenrent`.

| Setting | Values | Models |
|---|---|---|
| `operatingMode` | `ALWAYS_ON`, `POWER_SAVE`, `DEEP_SLEEP` | TU600, TU700 |
| `reportingIntervalSeconds` | integer 30 to 3600 | TU600, TU700, GW200 |
| `input1OffsetHours` | integer 0 to 99999 | TU600, TU700 |

## Gateway and simulator facts

Code is in `src/main/java/com/trackunit/devicecase/gateway/`. `DeviceSimulator` implements both
`DeviceGateway` and `DeviceDirectory`. These are easy to miss:

**Sending**
- `send()` returns a command id; the ack carries the same id. An ack can arrive before the caller has
  stored that id, especially at a low `timeScale`.
- `send()` throws `GatewayUnavailableException` (5% by default): nothing was sent, safe to retry. It throws
  `IllegalArgumentException` for an unknown serial number.
- Delays are random, so two commands to the same device can be applied out of order.

**Acks**
- They arrive on gateway threads, several at once, and may be duplicated. If a listener throws, that ack is
  lost for that listener.
- `APPLIED` does not mean "applied as requested": compare `reportedValue()`. A GW200 raises
  `reportingIntervalSeconds` below 60 to 60.
- `REJECTED` has a null `reportedValue()` and one of these reasons: `DEVICE_BUSY` (random, 5% by default),
  `SETTING_NOT_SUPPORTED`, `INVALID_VALUE`, `UNKNOWN_SETTING`, `UNSUPPORTED_BY_FIRMWARE`.
- `UNSUPPORTED_BY_FIRMWARE`: `DEEP_SLEEP` on a TU600 needs firmware 65.10 or newer. The brief omits this.
  Compare versions numerically, not as strings.

**Timing by serial number** (checked in this order, at `timeScale` 1.0)
- Divisible by 41: never answers.
- Divisible by 31: answers after 150 to 300 seconds, so *after* the default timeout, and the change may
  still be applied. All others take 0.2 to 4 seconds.
- Also divisible by 19: the ack is delivered twice.

**Reported settings**
- A key missing from `reportedSettings()` means unknown, not a default. This is common in `devices.csv`.
- They live in memory and reset to `devices.csv` on restart; the database may not.
- `simulateLocalChange()` changes a device without notifying the service, like a technician on site.

## Testing

- Use `DeviceSimulator.builder().timeScale(0.01).seed(42).build()`. Scale the timeout to match: the
  simulator does not scale ours.
- A seed does not make concurrent runs fully repeatable, because threads share the random source. Set
  `gatewayFailureRate(0)` and `deviceBusyRate(0)` when a test needs certainty.
- Choose serial numbers by the timing rules above. Examples in `acc_nordbyg`: `3515463` never answers,
  `3503279` is slow, `3501852` acks twice (all TU600).
- Wait on conditions, not fixed sleeps.

## Repo notes

- `src/main/resources/graphql/schema-sketch.graphqls` is a starting point, not a contract. Rename it to
  `schema.graphqls` rather than copying it, or types will be defined twice. Note changes and reasons in
  the README.
- `.gitignore` excludes `*.jar`, which would silently drop a Maven or Gradle wrapper jar.

## README

The README is a graded deliverable. Keep its existing section headings and order; short bullets are fine.
Update the relevant section with each change.

Don't invent content for **Time spent**, **Things that surprised me** or **How I used AI**. Those are the
author's own account (tools, steering, where AI was overruled); offer facts for them, clearly marked as
suggestions.

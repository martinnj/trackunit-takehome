---
name: wait-what
description: "Stop. That last message did not land: re-pitch it."
disable-model-invocation: true
---

Wait, I don't understand where you've got to here. Re-pitch that: give me a little bit of context, talk in ASD-STE100 Simplified Technical English, and use this project's own words:

- **Bulk update**: one setting and one value, for a list of devices.
- **Revert**: a new bulk update that puts devices back to the value they had before the original.
- **Device**: one telematics unit, identified by its **serial number**. Not "machine", which is what it is mounted on.
- **Setting**: a named option on a device, such as `operatingMode`.
- **Requested / reported / previous value**: what we asked for / what the device says it has / what it had before the bulk update.
- **Ack**: a device's answer to a command, `APPLIED` or `REJECTED`.
- **Timed out**: no ack within the time limit. The device may still have changed.
- **Left out**: a device that a revert does not touch, always with a reason.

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

-- A time a clinic offers. Rows come from the clinic's own calendar.
CREATE TABLE slots (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    clinic    text        NOT NULL,
    reason    text        NOT NULL,
    starts_at timestamptz NOT NULL,
    minutes   int         NOT NULL CHECK (minutes > 0),
    UNIQUE (clinic, reason, starts_at)
);

-- A slot kept for one phone call while the caller makes up their mind. A call holds one slot at a time.
CREATE TABLE holds (
    slot_id    bigint PRIMARY KEY REFERENCES slots,
    call_id    text        NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL
);

CREATE TABLE appointments (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    slot_id      bigint NOT NULL REFERENCES slots,
    call_id      text   NOT NULL,
    patient_name text   NOT NULL,
    phone        text   NOT NULL,
    status       text   NOT NULL DEFAULT 'booked' CHECK (status IN ('booked', 'cancelled'))
);

-- The code already prevents double bookings by locking the slot. This is for the day someone changes the code.
CREATE UNIQUE INDEX one_booking_per_slot ON appointments (slot_id) WHERE status = 'booked';
CREATE INDEX appointments_by_phone ON appointments (phone);

-- What happened to an appointment and during which call. No names or phone numbers here.
CREATE TABLE appointment_events (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    appointment_id uuid        NOT NULL REFERENCES appointments,
    at             timestamptz NOT NULL,
    what           text        NOT NULL,
    slot_id        bigint      NOT NULL REFERENCES slots,
    call_id        text        NOT NULL
);

-- Asynchronous group verification for recording, correcting and removing expenses (architecture design §4).
-- New expenses wait in expenses with status = 'PENDING'; corrections and removals wait here so the confirmed
-- expense stays visible and counting in balances until group confirms.

-- Finds PENDING new expenses whose 60 s deadline has expired without scanning confirmed expenses.
CREATE INDEX expenses_pending_created_idx ON expenses (created_at) WHERE status = 'PENDING';

CREATE TABLE pending_expense_changes (
    -- Pre-generated bookingReference (revisionId for CORRECT, removalId for REMOVE) used as correlation-id.
    id                 UUID           PRIMARY KEY,
    -- At most one pending correction or removal per expense (409 CHANGE_PENDING, architecture design §4).
    expense_id         UUID           NOT NULL UNIQUE REFERENCES expenses (id) ON DELETE CASCADE,
    change_type        VARCHAR(20)    NOT NULL,
    actor              UUID           NOT NULL,
    created_at         TIMESTAMPTZ    NOT NULL,
    -- Populated for CORRECT, null for REMOVE.
    new_title          VARCHAR(200),
    new_total_amount   NUMERIC(19, 2) CHECK (new_total_amount IS NULL OR new_total_amount > 0),
    currency           VARCHAR(3),
    new_date           DATE,
    new_paid_by        UUID,
    new_split_strategy VARCHAR(20),
    reason             VARCHAR(200)
);

-- Finds expired pending corrections/removals for the 60 s deadline sweep.
CREATE INDEX pending_expense_changes_created_idx ON pending_expense_changes (created_at);

CREATE TABLE pending_expense_change_shares (
    pending_change_id UUID           NOT NULL REFERENCES pending_expense_changes (id) ON DELETE CASCADE,
    position          INT            NOT NULL,
    participant_id    UUID           NOT NULL,
    owed_share        NUMERIC(19, 2) NOT NULL CHECK (owed_share >= 0),
    PRIMARY KEY (pending_change_id, position)
);

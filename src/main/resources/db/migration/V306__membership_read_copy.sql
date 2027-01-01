-- Local read copy of group existence, names and active memberships, fed by group's events (architecture design §3).
-- Used for reads (GET /groups/{groupId}/expenses) and outgoing event groupName only; never for writes.

CREATE TABLE expense_known_groups (
    group_id   UUID         PRIMARY KEY,
    group_name VARCHAR(200) NOT NULL,
    -- Time of the newest event applied, so out-of-order events never overwrite a newer row.
    updated_at TIMESTAMPTZ  NOT NULL
);

CREATE TABLE expense_known_members (
    group_id   UUID        NOT NULL,
    user_id    UUID        NOT NULL,
    active     BOOLEAN     NOT NULL,
    -- Time of the newest membership event applied for this (group, user) pair.
    changed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (group_id, user_id)
);

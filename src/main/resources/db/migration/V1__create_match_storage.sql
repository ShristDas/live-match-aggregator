CREATE TABLE matches (
    match_id TEXT PRIMARY KEY,
    primary_provider TEXT NOT NULL
        CHECK (primary_provider IN ('provider-a', 'provider-b'))
);

CREATE TABLE provider_match (
    provider TEXT NOT NULL CHECK (provider IN ('provider-a', 'provider-b')),
    provider_match_id TEXT NOT NULL,
    match_id TEXT NOT NULL REFERENCES matches (match_id),
    PRIMARY KEY (provider, provider_match_id)
);

CREATE INDEX provider_match_by_match ON provider_match (match_id);

CREATE TABLE score (
    match_id TEXT NOT NULL REFERENCES matches (match_id),
    provider TEXT NOT NULL CHECK (provider IN ('provider-a', 'provider-b')),
    sequence BIGINT NOT NULL CHECK (sequence >= 0),
    revision INTEGER NOT NULL CHECK (revision >= 1),
    status TEXT NOT NULL CHECK (status IN (
        'scheduled', 'live', 'innings_break', 'completed', 'abandoned'
    )),
    innings INTEGER NOT NULL CHECK (innings >= 1),
    runs INTEGER NOT NULL CHECK (runs >= 0),
    wickets INTEGER NOT NULL CHECK (wickets >= 0),
    overs TEXT NOT NULL,
    PRIMARY KEY (match_id, provider)
);

CREATE TABLE commentary (
    match_id TEXT NOT NULL REFERENCES matches (match_id),
    provider TEXT NOT NULL CHECK (provider IN ('provider-a', 'provider-b')),
    ball_id TEXT NOT NULL,
    sequence BIGINT NOT NULL CHECK (sequence >= 0),
    revision INTEGER NOT NULL CHECK (revision >= 1),
    innings INTEGER NOT NULL CHECK (innings >= 1),
    over_number INTEGER NOT NULL CHECK (over_number >= 0),
    ball INTEGER NOT NULL CHECK (ball >= 0),
    text TEXT NOT NULL,
    PRIMARY KEY (match_id, provider, ball_id)
);

CREATE INDEX commentary_display_order
    ON commentary (match_id, provider, sequence, ball_id);

CREATE TABLE push_receipt (
    provider TEXT NOT NULL CHECK (provider IN ('provider-a', 'provider-b')),
    delivery_id TEXT NOT NULL,
    match_id TEXT NOT NULL REFERENCES matches (match_id),
    facts_digest TEXT NOT NULL,
    PRIMARY KEY (provider, delivery_id)
);

CREATE INDEX push_receipt_by_match ON push_receipt (match_id);

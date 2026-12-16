-- Local H2 database. The backend supplies UTC timestamps.
CREATE TABLE conversation (
    conversation_id VARCHAR(36) PRIMARY KEY,
    owner_token_hash BINARY(32) NOT NULL,
    origin_place_id VARCHAR(96),
    destination_place_id VARCHAR(96),
    departure_at_utc TIMESTAMP(3),
    preference VARCHAR(20) NOT NULL DEFAULT 'RECOMMENDED',
    state VARCHAR(24) NOT NULL DEFAULT 'COLLECTING',
    pending_confirmation CLOB,
    state_version BIGINT NOT NULL DEFAULT 0 CHECK (state_version >= 0),
    next_message_seq BIGINT NOT NULL DEFAULT 1 CHECK (next_message_seq > 0),
    created_at_utc TIMESTAMP(3) NOT NULL,
    updated_at_utc TIMESTAMP(3) NOT NULL,
    UNIQUE (conversation_id, owner_token_hash),
    CHECK (state IN ('COLLECTING', 'AWAITING_CONFIRMATION', 'READY', 'CLOSED')),
    CHECK ((state = 'AWAITING_CONFIRMATION') = (pending_confirmation IS NOT NULL)),
    CHECK (pending_confirmation IS NULL OR pending_confirmation IS JSON OBJECT)
);

CREATE TABLE conversation_message (
    message_id VARCHAR(36) PRIMARY KEY,
    conversation_id VARCHAR(36) NOT NULL REFERENCES conversation (conversation_id),
    sequence_no BIGINT NOT NULL CHECK (sequence_no > 0),
    role VARCHAR(12) NOT NULL CHECK (role IN ('USER', 'ASSISTANT', 'TOOL')),
    content CLOB NOT NULL,
    created_at_utc TIMESTAMP(3) NOT NULL,
    UNIQUE (conversation_id, sequence_no)
);

CREATE TABLE journey_query (
    request_id VARCHAR(36) PRIMARY KEY,
    conversation_id VARCHAR(36) NOT NULL,
    owner_token_hash BINARY(32) NOT NULL,
    conversation_version BIGINT NOT NULL CHECK (conversation_version >= 0),
    entry_point VARCHAR(12) NOT NULL,
    origin_place_id VARCHAR(96) NOT NULL,
    destination_place_id VARCHAR(96) NOT NULL,
    departure_at_utc TIMESTAMP(3) NOT NULL,
    preference VARCHAR(20) NOT NULL,
    campus_data_version VARCHAR(64) NOT NULL,
    provider VARCHAR(32) NOT NULL,
    request_snapshot CLOB NOT NULL CHECK (request_snapshot IS JSON OBJECT),
    status VARCHAR(12) NOT NULL,
    result_snapshot CLOB CHECK (result_snapshot IS NULL OR result_snapshot IS JSON OBJECT),
    error_code VARCHAR(64),
    error_message VARCHAR(1000),
    started_at_utc TIMESTAMP(3) NOT NULL,
    completed_at_utc TIMESTAMP(3) NOT NULL,
    FOREIGN KEY (conversation_id, owner_token_hash) REFERENCES conversation (conversation_id, owner_token_hash),
    CHECK (completed_at_utc >= started_at_utc),
    CHECK ((status IN ('SUCCEEDED', 'NO_ROUTE') AND result_snapshot IS NOT NULL AND error_code IS NULL)
        OR (status = 'FAILED' AND result_snapshot IS NULL AND error_code IS NOT NULL))
);

CREATE TABLE conversation_turn (
    conversation_id VARCHAR(36) NOT NULL,
    client_request_id VARCHAR(36) NOT NULL,
    request_hash BINARY(32) NOT NULL,
    assistant_sequence BIGINT NOT NULL,
    journey_request_id VARCHAR(36) UNIQUE REFERENCES journey_query (request_id),
    response_snapshot CLOB NOT NULL CHECK (response_snapshot IS JSON OBJECT),
    PRIMARY KEY (conversation_id, client_request_id),
    UNIQUE (conversation_id, assistant_sequence),
    FOREIGN KEY (conversation_id, assistant_sequence) REFERENCES conversation_message (conversation_id, sequence_no)
);

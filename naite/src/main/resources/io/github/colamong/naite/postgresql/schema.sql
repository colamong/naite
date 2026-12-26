-- naite needs PostgreSQL 16 or later. Naite.createSchema runs this file; you can also add it to your migrations.

CREATE TABLE IF NOT EXISTS naite_bundle (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name            TEXT        NOT NULL UNIQUE,
    head_version    BIGINT      NOT NULL,
    head_created_at TIMESTAMPTZ NOT NULL,
    head_hash       BYTEA       NOT NULL,
    head_author     TEXT,
    head_message    TEXT,
    next_doc_id     INTEGER     NOT NULL,
    undo_count      INTEGER     NOT NULL,
    undo_bytes      BIGINT      NOT NULL
);

-- The documents of the latest version.
CREATE TABLE IF NOT EXISTS naite_head (
    bundle_id    BIGINT  NOT NULL REFERENCES naite_bundle (id) ON DELETE CASCADE,
    doc_id       INTEGER NOT NULL,
    doc_key      TEXT    NOT NULL,
    content_hash BYTEA   NOT NULL,
    content_size INTEGER NOT NULL,
    content      BYTEA   STORAGE EXTERNAL NOT NULL,
    PRIMARY KEY (bundle_id, doc_id)
);

-- One row per older version. Rows are inserted once, never updated, and deleted by retention.
CREATE TABLE IF NOT EXISTS naite_history (
    bundle_id  BIGINT      NOT NULL REFERENCES naite_bundle (id) ON DELETE CASCADE,
    version    BIGINT      NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    state_hash BYTEA       NOT NULL,
    author     TEXT,
    message    TEXT,
    keyframe   BOOLEAN     NOT NULL,
    payload    BYTEA       STORAGE EXTERNAL NOT NULL,
    PRIMARY KEY (bundle_id, version)
);

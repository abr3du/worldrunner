-- Personal revocable tokens for iPhone Apple Shortcuts / automated Health imports.
-- Tokens are stored only as SHA-256 hashes (never plaintext).

CREATE TABLE IF NOT EXISTS import_tokens (
    id TEXT PRIMARY KEY,
    account_id TEXT NOT NULL UNIQUE REFERENCES accounts(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL,
    last_used_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_import_tokens_hash ON import_tokens(token_hash);

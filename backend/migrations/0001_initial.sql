-- Worldrunner initial D1 schema (SQLite)
-- Distance is always stored as integer metres. Dates are ISO YYYY-MM-DD.
-- Instants are ISO-8601 UTC strings.

PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS accounts (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    display_name TEXT NOT NULL,
    unit TEXT NOT NULL DEFAULT 'km' CHECK (unit IN ('km', 'mi')),
    created_at TEXT NOT NULL,
    deleted_at TEXT
);

CREATE TABLE IF NOT EXISTS sessions (
    id TEXT PRIMARY KEY,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_account ON sessions(account_id);

CREATE TABLE IF NOT EXISTS magic_codes (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL,
    code_hash TEXT NOT NULL,
    display_name TEXT,
    expires_at TEXT NOT NULL,
    used_at TEXT,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_magic_codes_email ON magic_codes(email, created_at);

CREATE TABLE IF NOT EXISTS leagues (
    id TEXT PRIMARY KEY,
    season_key TEXT NOT NULL,
    tier INTEGER NOT NULL,
    name TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_leagues_season ON leagues(season_key, tier);

CREATE TABLE IF NOT EXISTS teams (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    captain_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
    invite_code TEXT NOT NULL UNIQUE,
    max_members INTEGER NOT NULL DEFAULT 500,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS league_placements (
    league_id TEXT NOT NULL REFERENCES leagues(id) ON DELETE CASCADE,
    team_id TEXT NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    season_key TEXT NOT NULL,
    PRIMARY KEY (team_id, season_key)
);

CREATE INDEX IF NOT EXISTS idx_league_placements_league ON league_placements(league_id);

CREATE TABLE IF NOT EXISTS memberships (
    id TEXT PRIMARY KEY,
    team_id TEXT NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    season_key TEXT NOT NULL,
    joined_week_monday TEXT NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (team_id, account_id, season_key)
);

CREATE INDEX IF NOT EXISTS idx_memberships_account_season ON memberships(account_id, season_key);
CREATE INDEX IF NOT EXISTS idx_memberships_team_season ON memberships(team_id, season_key);

CREATE TABLE IF NOT EXISTS runs (
    id TEXT PRIMARY KEY,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    idempotency_key TEXT NOT NULL,
    run_date TEXT NOT NULL,
    week_monday TEXT NOT NULL,
    season_key TEXT NOT NULL,
    metres INTEGER NOT NULL CHECK (metres > 0),
    recording_id TEXT,
    recording_start TEXT,
    recording_end TEXT,
    source_app TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    deleted_at TEXT,
    UNIQUE (account_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_runs_account_week ON runs(account_id, week_monday) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_runs_account_season ON runs(account_id, season_key) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_runs_account_date ON runs(account_id, run_date) WHERE deleted_at IS NULL;

-- Preserves distance already credited in closed Weeks when an Account is deleted.
CREATE TABLE IF NOT EXISTS anonymous_team_distance (
    id TEXT PRIMARY KEY,
    team_id TEXT NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    season_key TEXT NOT NULL,
    week_monday TEXT NOT NULL,
    metres INTEGER NOT NULL CHECK (metres >= 0),
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_anon_distance_team_season ON anonymous_team_distance(team_id, season_key);

CREATE TABLE IF NOT EXISTS week_closures (
    week_monday TEXT PRIMARY KEY,
    season_key TEXT NOT NULL,
    closed_at TEXT NOT NULL
);

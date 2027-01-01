-- Counts sign-in attempts against each code, so a 6-digit code cannot be guessed by brute force.
ALTER TABLE magic_codes ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0;

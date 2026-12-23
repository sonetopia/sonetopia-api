-- ============================================================
-- Sonetopia API
-- Migration: V12
-- Database: PostgreSQL
-- ============================================================

-- Cover image uploaded by the user for this playlist. NULL = no cover (the client shows a collage).
ALTER TABLE playlists
    ADD COLUMN cover_storage_key TEXT,
    ADD COLUMN cover_mime_type VARCHAR(100);

-- Size of the cover in bytes; counts toward the user's storage quota.
ALTER TABLE playlists
    ADD COLUMN cover_file_size BIGINT;

-- Bumped on every upload and never reset, so a client does not mistake a later cover for a cached one.
ALTER TABLE playlists
    ADD COLUMN cover_version INTEGER;

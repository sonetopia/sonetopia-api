-- ============================================================
-- Sonetopia API
-- Migration: V11
-- Database: PostgreSQL
-- ============================================================

-- Lyrics file (.lrc / .txt) uploaded by the user for this audio. NULL = no file.
-- When present it takes precedence over the LRCLIB record (lrclib_id).
ALTER TABLE audio
    ADD COLUMN lyric_storage_key VARCHAR(512);

-- Size of the lyrics file in bytes; counts toward the user's storage quota.
ALTER TABLE audio
    ADD COLUMN lyric_file_size BIGINT;

-- Bumped on every change (upload, replace, remove) so clients know when to refetch the file.
ALTER TABLE audio
    ADD COLUMN lyric_version INTEGER;


-- ============================================================
-- Sonetopia API
-- Migration: V10
-- Database: PostgreSQL
-- ============================================================

-- LRCLIB record (https://lrclib.net) whose lyrics belong to this audio. NULL = not matched yet,
-- or (with lyrics_pinned) the user marked the audio as having no lyrics.
ALTER TABLE audio
    ADD COLUMN lrclib_id BIGINT;

-- TRUE when the user chose lrclib_id themselves; automatic matches are FALSE and are dropped
-- when the title or artist changes.
ALTER TABLE audio
    ADD COLUMN lyrics_pinned BOOLEAN NOT NULL DEFAULT FALSE;

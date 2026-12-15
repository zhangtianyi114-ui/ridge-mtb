\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
    IF current_database() <> 'ridge' THEN RAISE EXCEPTION 'requires ridge'; END IF;
END $$;
SET LOCAL ROLE ridge_owner;
\ir ../migrations/008_club_post.sql
COMMIT;

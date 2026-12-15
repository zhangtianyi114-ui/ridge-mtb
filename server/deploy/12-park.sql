\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout='5s';
SET LOCAL statement_timeout='20s';
DO $$ BEGIN
 IF current_database()<>'ridge' OR to_regclass('ops.park_trails') IS NOT NULL THEN RAISE EXCEPTION 'requires pre-park ridge'; END IF;
END $$;
SET LOCAL ROLE ridge_owner;
\ir ../migrations/012_park.sql
COMMIT;

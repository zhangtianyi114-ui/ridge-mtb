-- After restoring the previous binary and route. Refuse to discard any data.
\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
    IF current_database() <> 'ridge' THEN RAISE EXCEPTION 'requires ridge'; END IF;
END $$;
SET LOCAL ROLE ridge_owner;
LOCK TABLE teams.directory, teams.members, teams.outings, teams.signups IN ACCESS EXCLUSIVE MODE;
DO $$ BEGIN
    IF EXISTS (SELECT FROM teams.directory) OR EXISTS (SELECT FROM teams.members) OR EXISTS (SELECT FROM teams.outings) OR EXISTS (SELECT FROM teams.signups) THEN
        RAISE EXCEPTION 'teams data exists, keep schema';
    END IF;
END $$;
DROP TABLE teams.signups;
DROP TABLE teams.outings;
DROP TABLE teams.members;
DROP TABLE teams.directory;
DROP SCHEMA teams;
COMMIT;

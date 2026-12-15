\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
    IF current_database() <> 'ridge' THEN RAISE EXCEPTION 'requires ridge'; END IF;
END $$;
CREATE ROLE ridge_console LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION CONNECTION LIMIT 4;
GRANT CONNECT ON DATABASE ridge TO ridge_console;
ALTER ROLE ridge_console IN DATABASE ridge SET statement_timeout='4s';
ALTER ROLE ridge_console IN DATABASE ridge SET lock_timeout='1200ms';
ALTER ROLE ridge_console IN DATABASE ridge SET idle_in_transaction_session_timeout='6s';
SET LOCAL ROLE ridge_owner;
\ir ../migrations/010_control.sql
COMMIT;

-- Run once as the local PostgreSQL administrator with psql -d ridge.
\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
  IF current_database() <> 'ridge' THEN RAISE EXCEPTION 'requires ridge'; END IF;
END $$;
CREATE ROLE ridge_auth LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION CONNECTION LIMIT 5;
GRANT CONNECT ON DATABASE ridge TO ridge_auth;
ALTER ROLE ridge_auth IN DATABASE ridge SET statement_timeout = '1500ms';
ALTER ROLE ridge_auth IN DATABASE ridge SET lock_timeout = '600ms';
ALTER ROLE ridge_auth IN DATABASE ridge SET idle_in_transaction_session_timeout = '4s';
SET LOCAL ROLE ridge_owner;
\ir ../migrations/002_auth.sql
COMMIT;

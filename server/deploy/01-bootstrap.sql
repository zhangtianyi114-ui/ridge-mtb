-- Run under the local PostgreSQL administrator, exactly once on a fresh install.
\set ON_ERROR_STOP on
CREATE ROLE ridge_owner NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
CREATE ROLE ridge_api LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION CONNECTION LIMIT 8;
CREATE DATABASE ridge OWNER ridge_owner TEMPLATE template0 ENCODING 'UTF8';
REVOKE ALL ON DATABASE ridge FROM PUBLIC;
GRANT CONNECT ON DATABASE ridge TO ridge_api;
ALTER ROLE ridge_api IN DATABASE ridge SET default_transaction_read_only = on;
ALTER ROLE ridge_api IN DATABASE ridge SET statement_timeout = '1200ms';
ALTER ROLE ridge_api IN DATABASE ridge SET idle_in_transaction_session_timeout = '4s';
ALTER ROLE ridge_api IN DATABASE ridge SET lock_timeout = '500ms';
\connect ridge
SET ROLE ridge_owner;
\ir ../migrations/001_public.sql

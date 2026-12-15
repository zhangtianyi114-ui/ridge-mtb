-- Inside deploy/02-auth.sql's transaction. No access to the public catalog.
CREATE SCHEMA auth;
REVOKE ALL ON SCHEMA auth FROM PUBLIC;
CREATE TABLE auth.accounts (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    phone_key bytea NOT NULL UNIQUE CHECK (octet_length(phone_key) = 32),
    last_four text NOT NULL CHECK (last_four ~ '^[0-9]{4}$'),
    created_at timestamptz NOT NULL DEFAULT now(),
    last_login timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE auth.sessions (
    digest bytea PRIMARY KEY CHECK (octet_length(digest) = 32),
    account_id uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL DEFAULT now() + interval '720 hours'
);
CREATE INDEX session_expiry ON auth.sessions(expires_at);
CREATE INDEX session_owner ON auth.sessions(account_id);
CREATE TABLE auth.flows (
    digest bytea PRIMARY KEY CHECK (octet_length(digest) = 32),
    expires_at timestamptz NOT NULL DEFAULT now() + interval '900 seconds',
    proof_digest bytea UNIQUE CHECK (octet_length(proof_digest) = 32)
);
-- Counts SDK authorizations, including abandoned ones. This is NOT a billing meter.
-- Only an administrator can increase the budget or extend its lifetime.
CREATE TABLE auth.preview (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    issued integer NOT NULL DEFAULT 0 CHECK (issued >= 0),
    cap integer NOT NULL CHECK (cap BETWEEN 0 AND 100),
    ends_at timestamptz NOT NULL
);
INSERT INTO auth.preview (cap, ends_at) VALUES (20, '2027-12-14 23:59:59+08');
GRANT USAGE ON SCHEMA auth TO ridge_auth;
GRANT SELECT, INSERT (phone_key, last_four), UPDATE (last_login) ON auth.accounts TO ridge_auth;
GRANT SELECT, INSERT (digest, account_id), DELETE ON auth.sessions TO ridge_auth;
GRANT SELECT, INSERT (digest), UPDATE (proof_digest) ON auth.flows TO ridge_auth;
GRANT SELECT, UPDATE (issued) ON auth.preview TO ridge_auth;

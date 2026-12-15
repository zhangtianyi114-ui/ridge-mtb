-- One lifetime allowance. A reservation counts even after a network timeout.
-- The service cannot change the limit or delete quota records.
CREATE TABLE auth.sms_budget (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    issued integer NOT NULL DEFAULT 0 CHECK (issued BETWEEN 0 AND 50),
    cap integer NOT NULL CHECK (cap BETWEEN 0 AND 50)
);
INSERT INTO auth.sms_budget (cap) VALUES (50);
CREATE TABLE auth.sms_flows (
    digest bytea PRIMARY KEY CHECK (octet_length(digest)=32),
    phone_key bytea NOT NULL CHECK (octet_length(phone_key)=32),
    peer_key bytea NOT NULL CHECK (octet_length(peer_key)=32),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    delivered boolean NOT NULL DEFAULT false,
    attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    checking_until timestamptz,
    closed boolean NOT NULL DEFAULT false
);
CREATE INDEX sms_phone ON auth.sms_flows (phone_key,created_at DESC);
CREATE INDEX sms_peer ON auth.sms_flows (peer_key,created_at DESC);
GRANT SELECT, UPDATE(issued) ON auth.sms_budget TO ridge_auth;
GRANT SELECT, INSERT(digest,phone_key,peer_key),
    UPDATE(delivered,attempts,checking_until,closed) ON auth.sms_flows TO ridge_auth;
-- Only an upward step of 1 is allowed, even in case of an application error.
CREATE FUNCTION auth.enforce_reservation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.issued <> OLD.issued + 1 OR NEW.issued > NEW.cap THEN
      RAISE EXCEPTION 'invalid reservation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER protect_sms_budget BEFORE UPDATE OF issued ON auth.sms_budget
    FOR EACH ROW EXECUTE FUNCTION auth.enforce_reservation();
-- Only ephemeral records are removed. Never reset issued or delete accounts.
CREATE FUNCTION auth.prune_expired() RETURNS void LANGUAGE sql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp AS $$
    DELETE FROM auth.sms_flows WHERE created_at < now() - interval '25 hours';
    DELETE FROM auth.flows WHERE expires_at < now() - interval '24 hours';
    DELETE FROM auth.sessions WHERE expires_at <= now();
$$;
REVOKE ALL ON FUNCTION auth.prune_expired() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION auth.prune_expired() TO ridge_auth;

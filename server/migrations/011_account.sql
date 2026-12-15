-- A NULL binding denotes an ordinary sign-in, including existing flows.
-- A non-null binding is a purpose-specific, session-scoped MAC. A web request
-- deliberately has no session; its binding differs from all app sign-ins.
ALTER TABLE auth.sms_flows
    ADD COLUMN closure_binding bytea CHECK(octet_length(closure_binding)=32),
    ADD COLUMN closure_target uuid REFERENCES auth.accounts(id) ON DELETE SET NULL;
ALTER TABLE auth.flows
    ADD COLUMN closure_binding bytea CHECK(octet_length(closure_binding)=32);
GRANT INSERT(closure_binding,closure_target) ON auth.sms_flows TO ridge_auth;
GRANT INSERT(closure_binding) ON auth.flows TO ridge_auth;

CREATE TABLE auth.close_tickets (
    digest bytea PRIMARY KEY CHECK(octet_length(digest)=32),
    rider uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    session_digest bytea REFERENCES auth.sessions(digest) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '5 minutes'
);
REVOKE ALL ON auth.close_tickets FROM PUBLIC;
GRANT INSERT(digest,rider,session_digest) ON auth.close_tickets TO ridge_auth;
CREATE INDEX close_ticket_rider ON auth.close_tickets(rider);

-- The service still has no DELETE grant on accounts. Never accept a caller-
-- supplied account id. Only the digest of a live ticket may select a rider.
CREATE FUNCTION auth.close_account(proof bytea, login bytea) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    who uuid;
    phone bytea;
    affected bigint[];
BEGIN
    SELECT a.id, a.phone_key INTO who, phone
      FROM auth.close_tickets t JOIN auth.accounts a ON a.id=t.rider
      WHERE t.digest=proof AND t.expires_at>clock_timestamp()
        AND t.session_digest IS NOT DISTINCT FROM login
      FOR UPDATE OF a;
    IF NOT FOUND THEN RETURN false; END IF;
    IF login IS NOT NULL THEN
        PERFORM 1 FROM auth.sessions
         WHERE digest=login AND account_id=who AND expires_at>clock_timestamp() FOR UPDATE;
        IF NOT FOUND THEN RETURN false; END IF;
    END IF;
    DELETE FROM auth.close_tickets
     WHERE digest=proof AND rider=who AND expires_at>clock_timestamp()
       AND session_digest IS NOT DISTINCT FROM login;
    IF NOT FOUND THEN RETURN false; END IF;

    -- Use the same team row locks as membership changes. The next seat takes
    -- over a shared team. Remove empty teams only, never someone else's team.
    SELECT array_agg(locked.id) INTO affected FROM (
        SELECT d.id FROM teams.directory d
         WHERE d.creator=who OR EXISTS(SELECT FROM teams.members m WHERE m.team=d.id AND m.rider=who)
         ORDER BY d.id FOR UPDATE OF d
    ) locked;
    -- Close outstanding codes without deleting any phone/IP throttle counters.
    UPDATE auth.sms_flows SET closed=true, checking_until=NULL
     WHERE phone_key=phone AND NOT closed;
    DELETE FROM auth.accounts WHERE id=who;
    IF NOT FOUND THEN RAISE EXCEPTION 'unexpected account change'; END IF;
    DELETE FROM teams.directory d WHERE d.id=ANY(affected)
      AND NOT EXISTS(SELECT FROM teams.members m WHERE m.team=d.id);
    RETURN true;
END $$;
REVOKE ALL ON FUNCTION auth.close_account(bytea,bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION auth.close_account(bytea,bytea) TO ridge_auth;

CREATE OR REPLACE FUNCTION auth.prune_expired() RETURNS void LANGUAGE sql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp AS $$
    DELETE FROM auth.close_tickets WHERE expires_at <= now();
    DELETE FROM auth.sms_flows WHERE created_at < now() - interval '25 hours';
    DELETE FROM auth.flows WHERE expires_at < now() - interval '24 hours';
    DELETE FROM auth.sessions WHERE expires_at <= now();
$$;

-- Opaque per-relationship ids keep the underlying account UUIDs private.
CREATE TABLE club.blocks (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    viewer uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    hidden uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    nickname text NOT NULL DEFAULT '' CHECK(char_length(nickname)<=20),
    CHECK(viewer<>hidden), UNIQUE(viewer,hidden)
);
CREATE INDEX block_target ON club.blocks(hidden,viewer);
REVOKE ALL ON club.blocks FROM PUBLIC;
GRANT SELECT,INSERT(viewer,hidden,nickname),DELETE ON club.blocks TO ridge_auth;
CREATE FUNCTION club.connected(first_id uuid,second_id uuid) RETURNS boolean
    LANGUAGE sql STABLE SET search_path=pg_catalog,pg_temp AS $$
    SELECT NOT EXISTS(SELECT FROM club.blocks
        WHERE (viewer=first_id AND hidden=second_id) OR (viewer=second_id AND hidden=first_id))
$$;
REVOKE ALL ON FUNCTION club.connected(uuid,uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION club.connected(uuid,uuid) TO ridge_auth;

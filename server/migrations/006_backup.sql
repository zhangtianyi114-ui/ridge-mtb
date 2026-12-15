CREATE SCHEMA rides_private;
REVOKE ALL ON SCHEMA rides_private FROM PUBLIC;
CREATE TABLE rides_private.tracks (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    rider uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    started_ms bigint NOT NULL CHECK (started_ms BETWEEN 1 AND 4102444799999),
    distance_mm bigint NOT NULL CHECK (distance_mm BETWEEN 0 AND 10000000000),
    samples integer NOT NULL CHECK (samples BETWEEN 2 AND 50000),
    packet bytea NOT NULL CHECK (octet_length(packet) = 24 + 21 * samples),
    checksum bytea NOT NULL CHECK (octet_length(checksum) = 32 AND sha256(packet) = checksum),
    saved_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (rider, checksum)
);
ALTER TABLE rides_private.tracks ENABLE ROW LEVEL SECURITY;
CREATE POLICY rider_only ON rides_private.tracks TO ridge_auth
    USING (rider = nullif(current_setting('ridge.backup_owner', true), '')::uuid)
    WITH CHECK (rider = nullif(current_setting('ridge.backup_owner', true), '')::uuid);
GRANT USAGE ON SCHEMA rides_private TO ridge_auth;
GRANT SELECT, INSERT (rider,started_ms,distance_mm,samples,packet,checksum), DELETE
    ON rides_private.tracks TO ridge_auth;

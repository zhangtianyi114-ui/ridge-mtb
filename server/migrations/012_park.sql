-- Extend the existing identity space so links from older community articles keep working.
-- Only the operations view can change park rows. Rights notes are never in the public view.
ALTER TABLE ridge.trails
 ADD COLUMN park text,
 ADD COLUMN permission text,
 ADD COLUMN expires date,
 ADD COLUMN status text,
 ADD COLUMN advisory text,
 ADD COLUMN checked_at timestamptz,
 ADD COLUMN points jsonb,
 ADD COLUMN revision int NOT NULL DEFAULT 1,
 ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now(),
 ADD CONSTRAINT park_complete CHECK (park IS NULL OR (
    char_length(btrim(park)) BETWEEN 1 AND 60 AND
    permission IS NOT NULL AND char_length(btrim(permission)) BETWEEN 1 AND 200 AND
    expires IS NOT NULL AND isfinite(expires) AND
    status IS NOT NULL AND status IN ('open','closed','unknown') AND
    advisory IS NOT NULL AND char_length(advisory)<=240 AND (status<>'closed' OR btrim(advisory)<>'') AND
    checked_at IS NOT NULL AND points IS NOT NULL AND jsonb_typeof(points)='array' AND
    jsonb_array_length(points) BETWEEN 2 AND 5000 AND distance_m BETWEEN 10 AND 300000 AND
    ascent_m<=50000 AND char_length(city)<=60 AND char_length(description)<=2000 AND
    (withdrawn_at IS NULL OR published_at IS NOT NULL)
 ));
CREATE INDEX parks_recent ON ridge.trails(updated_at DESC,id DESC) WHERE park IS NOT NULL;
CREATE INDEX parks_visible ON ridge.trails(id DESC)
 WHERE park IS NOT NULL AND published_at IS NOT NULL AND withdrawn_at IS NULL;

CREATE VIEW ops.park_trails WITH (security_barrier=true) AS
 SELECT id,revision,name,city,difficulty,distance_m,ascent_m,description,published_at,withdrawn_at,
   park,permission,expires,status,advisory,checked_at,points,updated_at
 FROM ridge.trails WHERE park IS NOT NULL WITH LOCAL CHECK OPTION;
GRANT SELECT,INSERT(name,city,difficulty,distance_m,ascent_m,description,park,permission,expires,status,advisory,checked_at,points),
 UPDATE(name,city,difficulty,distance_m,ascent_m,description,published_at,withdrawn_at,park,permission,expires,status,advisory,checked_at,points)
 ON ops.park_trails TO ridge_console;

-- Audit immutable decisions, including withdrawal and changes to permission, without
-- indefinitely retaining the track itself in a second place.
CREATE TABLE ops.park_history(
 trail bigint NOT NULL REFERENCES ridge.trails(id),
 revision int NOT NULL,
 name text NOT NULL, park text NOT NULL, permission text NOT NULL, expires date NOT NULL,
 stage text NOT NULL, status text NOT NULL, advisory text NOT NULL,
 checked_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
 PRIMARY KEY(trail,revision));
CREATE FUNCTION ops.park_revision() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,pg_temp AS $$
BEGIN
 NEW.revision := OLD.revision+1;
 NEW.updated_at := statement_timestamp();
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION ops.park_revision() FROM PUBLIC;
CREATE TRIGGER count_revision BEFORE UPDATE ON ridge.trails FOR EACH ROW WHEN (NEW.park IS NOT NULL)
 EXECUTE FUNCTION ops.park_revision();
CREATE FUNCTION ops.park_audit() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
BEGIN
 INSERT INTO ops.park_history VALUES(NEW.id,NEW.revision,NEW.name,NEW.park,NEW.permission,NEW.expires,
 CASE WHEN NEW.withdrawn_at IS NOT NULL THEN 'withdrawn' WHEN NEW.published_at IS NOT NULL THEN 'published' ELSE 'draft' END,
 NEW.status,NEW.advisory,NEW.checked_at,NEW.updated_at);
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION ops.park_audit() FROM PUBLIC;
CREATE TRIGGER record_decision AFTER INSERT OR UPDATE ON ridge.trails FOR EACH ROW WHEN (NEW.park IS NOT NULL)
 EXECUTE FUNCTION ops.park_audit();

-- Public views also control trail links in public_posts. For safety an old "open"
-- expires, but closures remain in effect until explicitly changed by an operator.
CREATE OR REPLACE VIEW ridge.public_trails AS
 SELECT id,name,city,difficulty,distance_m,ascent_m,description,published_at,
 park, CASE WHEN status='open' AND checked_at<=now()-interval '168 hours' THEN 'unknown' ELSE status END AS status,
 CASE WHEN status='open' AND checked_at<=now()-interval '168 hours' THEN '' ELSE advisory END AS advisory,
 checked_at,jsonb_array_length(points) AS samples, (expires+1)::timestamp AT TIME ZONE 'Asia/Shanghai' AS valid_until, points
 FROM ridge.trails WHERE published_at<=now() AND withdrawn_at IS NULL
 AND (park IS NULL OR expires>=(now() AT TIME ZONE 'Asia/Shanghai')::date);

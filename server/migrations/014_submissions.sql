-- Submissions contain only the cropped polyline explicitly reviewed by the rider.
CREATE SCHEMA route_review;
REVOKE ALL ON SCHEMA route_review FROM PUBLIC;
ALTER TABLE ridge.trails ADD COLUMN category text;
CREATE TABLE route_review.items (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 owner uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
 client_id uuid NOT NULL, fingerprint bytea NOT NULL,
 name text NOT NULL, city text NOT NULL, category text NOT NULL CHECK(category IN ('road','greenway','mountain','tour')),
 difficulty smallint NOT NULL CHECK(difficulty BETWEEN 1 AND 5),
 meters integer NOT NULL CHECK(meters BETWEEN 10 AND 300000),
 points jsonb, stage text NOT NULL DEFAULT 'pending' CHECK(stage IN ('pending','published','returned','withdrawn')),
 reason text NOT NULL DEFAULT '', trail bigint REFERENCES ridge.trails(id),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(owner,client_id)
);
CREATE INDEX by_route_owner ON route_review.items(owner,id DESC);
ALTER TABLE route_review.items ENABLE ROW LEVEL SECURITY;
CREATE POLICY own ON route_review.items TO ridge_auth
 USING (owner=nullif(current_setting('ridge.route_owner',true),'')::uuid);
CREATE POLICY author_withdraw_only ON route_review.items AS RESTRICTIVE FOR UPDATE TO ridge_auth USING (true) WITH CHECK (stage='withdrawn');
CREATE POLICY review ON route_review.items TO ridge_console USING (true);
GRANT USAGE ON SCHEMA route_review TO ridge_auth,ridge_console;
GRANT SELECT, INSERT(owner,client_id,fingerprint,name,city,category,difficulty,meters,points), UPDATE(stage)
 ON route_review.items TO ridge_auth;
GRANT SELECT(id,name,city,category,difficulty,meters,points,stage,reason,updated_at), UPDATE(stage,reason)
 ON route_review.items TO ridge_console;

-- Publishing and withdrawal are atomic with the review decision, including account erasure.
CREATE FUNCTION route_review.apply_change() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
 SET search_path=pg_catalog,pg_temp AS $$
BEGIN
 IF TG_OP='DELETE' OR NEW.stage='withdrawn' THEN
   UPDATE ridge.trails SET withdrawn_at=now(),points=NULL WHERE id=OLD.trail;
   IF TG_OP='DELETE' THEN RETURN OLD; END IF;
   NEW.points=NULL;
 ELSIF NEW.stage='published' THEN
   IF OLD.stage<>'pending' THEN RAISE EXCEPTION 'already reviewed'; END IF;
   INSERT INTO ridge.trails(name,city,difficulty,distance_m,ascent_m,category,points,published_at)
     VALUES(NEW.name,NEW.city,NEW.difficulty,NEW.meters,0,NEW.category,NEW.points,now()) RETURNING id INTO NEW.trail;
 ELSIF NEW.stage='returned' THEN
   NEW.points=NULL;
 END IF;
 NEW.updated_at=now();
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION route_review.apply_change() FROM PUBLIC;
CREATE TRIGGER review_stage BEFORE UPDATE OR DELETE ON route_review.items FOR EACH ROW EXECUTE FUNCTION route_review.apply_change();
CREATE OR REPLACE VIEW ridge.public_trails AS
 SELECT id,name,city,difficulty,distance_m,ascent_m,description,published_at,
 park, CASE WHEN status='open' AND checked_at<=now()-interval '168 hours' THEN 'unknown' ELSE status END AS status,
 CASE WHEN status='open' AND checked_at<=now()-interval '168 hours' THEN '' ELSE advisory END AS advisory,
 checked_at,jsonb_array_length(points) AS samples, (expires+1)::timestamp AT TIME ZONE 'Asia/Shanghai' AS valid_until, points, category
 FROM ridge.trails WHERE published_at<=now() AND withdrawn_at IS NULL
 AND (park IS NULL OR expires>=(now() AT TIME ZONE 'Asia/Shanghai')::date);

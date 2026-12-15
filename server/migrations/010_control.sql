-- Only the console role may append a release. The mobile process cannot change policy.
CREATE SCHEMA ops;
REVOKE ALL ON SCHEMA ops FROM PUBLIC;
GRANT USAGE ON SCHEMA ops TO ridge_auth,ridge_console;
CREATE TABLE ops.releases(
 revision bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 channel text NOT NULL CHECK(channel IN ('preview','play','china')),
 notice text NOT NULL CHECK(char_length(notice)<=160),
 publishing boolean NOT NULL, team_creation boolean NOT NULL, cloud_backup boolean NOT NULL, weather boolean NOT NULL,
 code int NOT NULL CHECK(code BETWEEN 1 AND 2100000000),
 name text NOT NULL CHECK(name ~ '^[0-9]{1,4}[.][0-9]{1,4}[.][0-9]{1,4}$'),
 minimum int NOT NULL CHECK(minimum BETWEEN 0 AND code),
 url text NOT NULL CHECK(
    (url='' AND minimum=0) OR
    (channel='preview' AND url='https://trails.maplezhang.top/releases/ridge-'||code::text||'.apk') OR
    (channel='play' AND url='https://play.google.com/store/apps/details?id=cn.ridge.mtb') OR
    (channel='china' AND url ~ '^https://appgallery[.]huawei[.]com/app/C[0-9]{1,20}$')),
 notes text NOT NULL CHECK(char_length(notes)<=600),
 published_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX releases_by_channel ON ops.releases(channel,revision DESC);
INSERT INTO ops.releases(channel,notice,publishing,team_creation,cloud_backup,weather,code,name,minimum,url,notes)
 SELECT tag,'',true,true,true,true,17,'0.8.0',0,'','' FROM unnest(ARRAY['preview','china','play']) tag;
CREATE VIEW ops.latest AS SELECT DISTINCT ON (channel) * FROM ops.releases ORDER BY channel,revision DESC;
GRANT SELECT ON ops.latest TO ridge_console,ridge_auth;
GRANT SELECT,INSERT(channel,notice,publishing,team_creation,cloud_backup,weather,code,name,minimum,url,notes)
 ON ops.releases TO ridge_console;

-- Account activity is separate from the opt-in, pseudonymous installation sample.
-- Only one row per day, no IP, position, phone, photos, contact data or account join on visits.
CREATE TABLE ops.activity(
 day date NOT NULL DEFAULT (now() AT TIME ZONE 'Asia/Shanghai')::date,
 account_id uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
 PRIMARY KEY(day,account_id)
);
CREATE INDEX activity_account ON ops.activity(account_id);
CREATE TABLE ops.visits(
 day date NOT NULL DEFAULT (now() AT TIME ZONE 'Asia/Shanghai')::date,
 tag bytea NOT NULL CHECK(octet_length(tag)=32),
 channel text NOT NULL CHECK(channel IN ('preview','play','china')),
 code int NOT NULL CHECK(code BETWEEN 1 AND 2100000000),
 PRIMARY KEY(day,tag)
);
GRANT INSERT(account_id) ON ops.activity TO ridge_auth;
GRANT INSERT(tag,channel,code),UPDATE(code,channel),SELECT(day,tag,code,channel) ON ops.visits TO ridge_auth;
CREATE FUNCTION ops.prune() RETURNS void LANGUAGE SQL SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
 DELETE FROM ops.activity WHERE day < (now() AT TIME ZONE 'Asia/Shanghai')::date-34;
 DELETE FROM ops.visits WHERE day < (now() AT TIME ZONE 'Asia/Shanghai')::date-34;
$$;
REVOKE ALL ON FUNCTION ops.prune() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ops.prune() TO ridge_auth;

-- Preserve a rider's local report/hide after moderation. The console gets no direct access
-- to unreported posts, owner identities, account records, private tracks or rider sessions.
CREATE TABLE ops.moderation(
 revision bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 message bigint NOT NULL REFERENCES club.messages(id) ON DELETE CASCADE,
 decision text NOT NULL CHECK(decision IN ('hide','restore','dismiss')),
 reviewed_through timestamptz NOT NULL,
 decided_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX moderation_by_message ON ops.moderation(message,revision DESC);
CREATE VIEW ops.actions AS SELECT DISTINCT ON(message) * FROM ops.moderation ORDER BY message,revision DESC;
CREATE VIEW ops.hidden AS SELECT message FROM ops.actions WHERE decision='hide';
GRANT SELECT ON ops.hidden TO ridge_auth;
ALTER TABLE club.messages ENABLE ROW LEVEL SECURITY;
CREATE POLICY visible_posts ON club.messages FOR ALL TO ridge_auth
 USING (NOT EXISTS(SELECT 1 FROM ops.hidden h WHERE h.message=id OR h.message=parent))
 WITH CHECK(true);
CREATE VIEW ops.review_queue WITH (security_barrier=true) AS
 SELECT m.id, m.body, m.parent IS NOT NULL AS comment, m.created_at, coalesce(r.total,0) AS total,
        coalesce(r.last_at,a.reviewed_through) AS last_at, coalesce(a.decision='hide',false) AS hidden,
        (SELECT count(*) FROM club.photos p WHERE p.message=m.id) AS photos
 FROM club.messages m
 LEFT JOIN (SELECT message,count(*) AS total,max(created_at) AS last_at FROM club.reports GROUP BY message) r ON r.message=m.id
 LEFT JOIN ops.actions a ON a.message=m.id
 WHERE a.decision='hide' OR r.last_at>coalesce(a.reviewed_through,'-infinity'::timestamptz);
CREATE VIEW ops.review_photos WITH (security_barrier=true) AS
 SELECT p.message,p.position,p.jpeg FROM club.photos p JOIN ops.review_queue q ON q.id=p.message;
GRANT SELECT ON ops.review_queue,ops.review_photos TO ridge_console;
CREATE FUNCTION ops.moderate(target bigint,action text,expected int) RETURNS boolean
 LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
DECLARE item record;
BEGIN
 PERFORM pg_advisory_xact_lock(8010,1);
 SELECT * INTO item FROM ops.review_queue WHERE id=target;
 IF NOT FOUND OR item.total<>expected OR (action='restore')<>item.hidden OR action NOT IN ('hide','dismiss','restore') THEN RETURN false; END IF;
 INSERT INTO ops.moderation(message,decision,reviewed_through) VALUES(target,action,item.last_at);
 RETURN true;
END $$;
REVOKE ALL ON FUNCTION ops.moderate(bigint,text,int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ops.moderate(bigint,text,int) TO ridge_console;

CREATE VIEW ops.summary AS
 WITH base AS (SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date AS d)
 SELECT d::text AS today,(SELECT (min(published_at) AT TIME ZONE 'Asia/Shanghai')::date::text FROM ops.releases) AS since,
 (SELECT count(*) FROM auth.accounts) AS registered,
 (SELECT count(*) FROM auth.accounts WHERE created_at >= (d::timestamp AT TIME ZONE 'Asia/Shanghai')) AS new_today,
 (SELECT count(*) FROM ops.activity WHERE day=d) AS dau,
 (SELECT count(DISTINCT account_id) FROM ops.activity WHERE day BETWEEN d-6 AND d) AS wau,
 (SELECT count(DISTINCT account_id) FROM ops.activity WHERE day BETWEEN d-29 AND d) AS mau,
 (SELECT count(*) FROM ops.visits WHERE day=d) AS installs_today,
 (SELECT count(DISTINCT tag) FROM ops.visits WHERE day BETWEEN d-29 AND d) AS installs_30,
 (SELECT count(*) FROM club.messages WHERE parent IS NULL) AS posts,
 (SELECT count(*) FROM club.messages WHERE parent IS NOT NULL) AS comments,
 (SELECT count(*) FROM rides_private.tracks) AS backups,
 (SELECT count(*) FROM ops.review_queue WHERE NOT hidden) AS pending
 FROM base;
-- Avoid a dependency on the optional teams schema during maintenance.
GRANT USAGE ON SCHEMA teams TO ridge_console;
GRANT SELECT(closed_at) ON teams.directory TO ridge_console;
CREATE VIEW ops.daily AS
 WITH base AS (SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date AS d),
 dates AS (SELECT d-g AS day FROM base,generate_series(0,29) g),
 joins AS (SELECT (created_at AT TIME ZONE 'Asia/Shanghai')::date AS day,count(*) AS joined
   FROM auth.accounts WHERE created_at>now()-interval '31 days' GROUP BY 1)
 SELECT day::text AS date,coalesce(active,0) AS active,coalesce(installs,0) AS installs,coalesce(joined,0) AS joined
 FROM dates LEFT JOIN joins USING(day)
 LEFT JOIN (SELECT day,count(*) AS active FROM ops.activity GROUP BY day) a USING(day)
 LEFT JOIN (SELECT day,count(*) AS installs FROM ops.visits GROUP BY day) v USING(day);
CREATE VIEW ops.versions AS SELECT channel,code,count(*) AS installs FROM
 (SELECT DISTINCT ON(tag) channel,code FROM ops.visits
 WHERE day BETWEEN (now() AT TIME ZONE 'Asia/Shanghai')::date-29 AND (now() AT TIME ZONE 'Asia/Shanghai')::date
 ORDER BY tag,day DESC) visits GROUP BY channel,code;
GRANT SELECT ON ops.summary,ops.daily,ops.versions TO ridge_console;

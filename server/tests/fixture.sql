-- Isolated development cluster only. Never part of the deployment archive.
DO $$ BEGIN
    IF current_database() <> 'ridge_local' THEN RAISE EXCEPTION 'requires ridge_local'; END IF;
END $$;
INSERT INTO ridge.trails(name,city,difficulty,distance_m,ascent_m,description,published_at)
    SELECT '本地测试 ' || i, '测试城市',1+(i%5),1000+i,50,'测试正文',current_timestamp
    FROM generate_series(1,5000) i;
INSERT INTO ridge.trails(name,city,difficulty,distance_m,ascent_m,description,published_at,withdrawn_at)
    VALUES ('draft','测试',2,2500,100,'hidden',null,null),
           ('future','测试',2,2500,100,'hidden',now()+interval '1 day',null),
           ('removed','测试',2,2500,100,'hidden',now(),now());
INSERT INTO ridge.posts(author_name,title,body,trail_id,published_at)
    SELECT '测试骑手', '动态 '||i, repeat('测试正文',100),1+(i%5000),now() FROM generate_series(1,20000) i;
INSERT INTO ridge.posts(author_name,title,body,trail_id,published_at,withdrawn_at)
    VALUES ('骑手','unlinked','安全测试',5001,now(),null),
           ('骑手','draft','hidden',null,null,null),
           ('骑手','future','hidden',null,now()+interval '1 day',null),
           ('骑手','removed','hidden',null,now(),now());
ANALYZE ridge.posts;
ANALYZE ridge.trails;

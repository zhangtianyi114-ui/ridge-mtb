-- Apply once as the owner of a fresh database with an existing ridge_api role.
BEGIN;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA ridge;
REVOKE ALL ON SCHEMA ridge FROM PUBLIC;
CREATE TABLE ridge.trails (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name text NOT NULL CHECK (char_length(btrim(name)) BETWEEN 1 AND 100),
    city text NOT NULL CHECK (char_length(btrim(city)) BETWEEN 1 AND 100),
    difficulty smallint NOT NULL CHECK (difficulty BETWEEN 1 AND 5),
    distance_m integer NOT NULL CHECK (distance_m > 0),
    ascent_m integer NOT NULL CHECK (ascent_m >= 0),
    description text NOT NULL DEFAULT '' CHECK (char_length(description) <= 5000),
    published_at timestamptz,
    withdrawn_at timestamptz
);
CREATE TABLE ridge.posts (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    author_name text NOT NULL CHECK (char_length(btrim(author_name)) BETWEEN 1 AND 80),
    title text NOT NULL CHECK (char_length(btrim(title)) BETWEEN 1 AND 180),
    body text NOT NULL CHECK (char_length(body) <= 5000),
    trail_id bigint REFERENCES ridge.trails(id) ON DELETE SET NULL,
    published_at timestamptz,
    withdrawn_at timestamptz
);
CREATE INDEX trails_public_page ON ridge.trails(id DESC)
    WHERE published_at IS NOT NULL AND withdrawn_at IS NULL;
CREATE INDEX posts_public_page ON ridge.posts(id DESC)
    WHERE published_at IS NOT NULL AND withdrawn_at IS NULL;
CREATE INDEX posts_trail ON ridge.posts(trail_id) WHERE trail_id IS NOT NULL;
CREATE VIEW ridge.public_trails AS
    SELECT id, name, city, difficulty, distance_m, ascent_m, description, published_at
      FROM ridge.trails
     WHERE published_at <= CURRENT_TIMESTAMP AND withdrawn_at IS NULL;
CREATE VIEW ridge.public_posts AS
    SELECT p.id, p.author_name, p.title, p.body, t.id AS trail_id, p.published_at
      FROM ridge.posts p LEFT JOIN ridge.public_trails t ON t.id = p.trail_id
     WHERE p.published_at <= CURRENT_TIMESTAMP AND p.withdrawn_at IS NULL;
GRANT USAGE ON SCHEMA ridge TO ridge_api;
GRANT SELECT ON ridge.public_trails, ridge.public_posts TO ridge_api;
COMMIT;

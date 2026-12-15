-- Only server-reencoded JPEGs. The original, its metadata and the picker
-- URI do not enter this table. One post owns both sizes and their lifetime.
CREATE TABLE club.photos (
    message bigint PRIMARY KEY REFERENCES club.messages(id) ON DELETE CASCADE,
    digest bytea NOT NULL CHECK(octet_length(digest)=32),
    jpeg bytea NOT NULL CHECK(octet_length(jpeg) BETWEEN 1 AND 1048576),
    preview bytea NOT NULL CHECK(octet_length(preview) BETWEEN 1 AND 262144)
);
REVOKE ALL ON club.photos FROM PUBLIC;
GRANT SELECT, INSERT ON club.photos TO ridge_auth;

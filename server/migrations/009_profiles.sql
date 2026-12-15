-- Public to signed-in riders only. One current copy per account.
CREATE TABLE club.profiles (
    owner uuid PRIMARY KEY REFERENCES auth.accounts(id) ON DELETE CASCADE,
    nickname text NOT NULL CHECK(char_length(nickname) BETWEEN 1 AND 20),
    bio text NOT NULL DEFAULT '' CHECK(char_length(bio)<=100),
    avatar bytea CHECK(octet_length(avatar) BETWEEN 1 AND 131072),
    thumb bytea CHECK(octet_length(thumb) BETWEEN 1 AND 3072),
    cover bytea CHECK(octet_length(cover) BETWEEN 1 AND 393216),
    revision bigint NOT NULL DEFAULT 1 CHECK(revision > 0),
    CHECK((avatar IS NULL) = (thumb IS NULL))
);
REVOKE ALL ON club.profiles FROM PUBLIC;
GRANT SELECT, INSERT(owner,nickname,bio,avatar,thumb,cover),
      UPDATE(nickname,bio,avatar,thumb,cover,revision) ON club.profiles TO ridge_auth;
CREATE INDEX club_profile_posts ON club.messages(owner,id DESC) WHERE parent IS NULL;

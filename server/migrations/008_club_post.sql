-- Existing posts remain uncategorised. Only explicitly selected one-decimal
-- place cells belong here. Full GPS samples belong exclusively to ride storage.
ALTER TABLE club.messages
  ADD COLUMN topic text NOT NULL DEFAULT '' CHECK (topic IN ('','求助','路况','约骑','装备','骑行','技巧','赛事','日常')),
  ADD COLUMN area text NOT NULL DEFAULT '' CHECK (area='' OR area ~ '^-?([0-8]?[0-9][.][0-9]|90[.]0),-?([0-9]?[0-9][.][0-9]|1[0-7][0-9][.][0-9]|180[.]0)$'),
  ADD CONSTRAINT club_post_metadata CHECK (parent IS NULL OR (topic='' AND area='')),
  DROP CONSTRAINT messages_body_check,
  ADD CONSTRAINT club_text CHECK (char_length(body) BETWEEN 1 AND (CASE WHEN parent IS NULL THEN 2000 ELSE 600 END));
GRANT INSERT(topic,area) ON club.messages TO ridge_auth;
CREATE INDEX club_by_topic ON club.messages(topic,id DESC) WHERE parent IS NULL;
-- Keep the original cover at position zero for earlier app versions.
ALTER TABLE club.photos ADD COLUMN position smallint NOT NULL DEFAULT 0 CHECK(position BETWEEN 0 AND 8);
ALTER TABLE club.photos DROP CONSTRAINT photos_pkey, ADD PRIMARY KEY(message,position);

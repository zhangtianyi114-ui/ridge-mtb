-- Authenticated, text-only rider feed. No grants to the public catalog.
CREATE SCHEMA club;
REVOKE ALL ON SCHEMA club FROM PUBLIC;
CREATE TABLE club.messages (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    client_id uuid NOT NULL,
    parent bigint REFERENCES club.messages(id) ON DELETE CASCADE,
    body text NOT NULL CHECK (char_length(body) BETWEEN 1 AND 600),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (owner,client_id)
);
CREATE INDEX club_thread ON club.messages(parent,id DESC);
CREATE INDEX club_rate ON club.messages(owner,created_at);
CREATE TABLE club.hearts (
    message bigint NOT NULL REFERENCES club.messages(id) ON DELETE CASCADE,
    rider uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    PRIMARY KEY (message,rider)
);
CREATE TABLE club.reports (
    message bigint NOT NULL REFERENCES club.messages(id) ON DELETE CASCADE,
    rider uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (message,rider)
);
GRANT USAGE ON SCHEMA club TO ridge_auth;
GRANT SELECT,INSERT(owner,client_id,parent,body),DELETE ON club.messages TO ridge_auth;
GRANT SELECT,INSERT,DELETE ON club.hearts TO ridge_auth;
GRANT SELECT,INSERT ON club.reports TO ridge_auth;

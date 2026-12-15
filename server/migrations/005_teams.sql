-- Only the authenticated application may access these records.
CREATE SCHEMA teams;
REVOKE ALL ON SCHEMA teams FROM PUBLIC;
CREATE TABLE teams.directory (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    creator uuid REFERENCES auth.accounts(id) ON DELETE SET NULL,
    request_id uuid NOT NULL,
    name text NOT NULL CHECK (char_length(name) BETWEEN 2 AND 30),
    city text NOT NULL CHECK (char_length(city) BETWEEN 1 AND 24),
    intro text NOT NULL CHECK (char_length(intro) <= 180),
    created_at timestamptz NOT NULL DEFAULT now(),
    closed_at timestamptz,
    UNIQUE (creator, request_id)
);
CREATE UNIQUE INDEX team_live_name ON teams.directory (lower(name)) WHERE closed_at IS NULL;
CREATE INDEX team_created ON teams.directory (creator, created_at);
-- The longest-standing active member leads. Transfers need no extra write.
CREATE TABLE teams.members (
    seat bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    team bigint NOT NULL REFERENCES teams.directory(id) ON DELETE CASCADE,
    rider uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    UNIQUE (team, rider)
);
CREATE INDEX member_teams ON teams.members (rider,team DESC);
CREATE INDEX team_roster ON teams.members (team,seat);
GRANT USAGE ON SCHEMA teams TO ridge_auth;
GRANT SELECT, INSERT(creator,request_id,name,city,intro), UPDATE(closed_at) ON teams.directory TO ridge_auth;
GRANT SELECT, INSERT(team,rider), DELETE ON teams.members TO ridge_auth;

-- Event locations, dates and signups are private to current team members.
CREATE TABLE teams.outings (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    team bigint NOT NULL REFERENCES teams.directory(id) ON DELETE CASCADE,
    host uuid NOT NULL REFERENCES auth.accounts(id) ON DELETE CASCADE,
    request_id uuid NOT NULL,
    title text NOT NULL CHECK (char_length(title) BETWEEN 2 AND 40),
    meeting text NOT NULL CHECK (char_length(meeting) BETWEEN 1 AND 100),
    notes text NOT NULL CHECK (char_length(notes) <= 300),
    starts_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    canceled_at timestamptz,
    UNIQUE (team, id),
    UNIQUE (team, host, request_id)
);
CREATE INDEX outing_dates ON teams.outings(team,starts_at,id);
CREATE INDEX outing_creation ON teams.outings(team,host,created_at);
CREATE TABLE teams.signups (
    team bigint NOT NULL,
    outing bigint NOT NULL,
    rider uuid NOT NULL,
    PRIMARY KEY (team, outing, rider),
    FOREIGN KEY (team, outing) REFERENCES teams.outings(team,id) ON DELETE CASCADE,
    FOREIGN KEY (team, rider) REFERENCES teams.members(team,rider) ON DELETE CASCADE
);
CREATE INDEX rider_signups ON teams.signups(team,rider);
GRANT SELECT, INSERT(team,host,request_id,title,meeting,notes,starts_at), UPDATE(canceled_at) ON teams.outings TO ridge_auth;
GRANT SELECT, INSERT(team,outing,rider), DELETE ON teams.signups TO ridge_auth;

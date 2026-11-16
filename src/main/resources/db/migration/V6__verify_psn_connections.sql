CREATE TABLE psn_connections (
    uid varchar(128) PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
    account_id varchar(32) NOT NULL UNIQUE,
    online_id varchar(32) NOT NULL,
    verified_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE psn_connection_challenges (
    uid varchar(128) PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
    account_id varchar(32) NOT NULL,
    online_id varchar(32) NOT NULL,
    code varchar(12) NOT NULL UNIQUE CHECK (code ~ '^BUDDY-[A-Z]{6}$'),
    expires_at timestamptz NOT NULL
);

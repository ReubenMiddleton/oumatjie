-- One row per phone that was ever set up. After a deletion only the key's hash and the consent
-- record are left: the hash refuses late reports, the consent record proves what was agreed.
CREATE TABLE phones (
  id INTEGER PRIMARY KEY,
  install TEXT UNIQUE,
  key_hash TEXT NOT NULL UNIQUE,
  wording INTEGER NOT NULL,
  agreed_on TEXT NOT NULL,
  ended_on TEXT,
  last_report_on TEXT,
  silence_emailed_on TEXT
);

CREATE TABLE setup_codes (
  code_hash TEXT PRIMARY KEY,
  expires_at INTEGER NOT NULL,
  wrong_attempts INTEGER NOT NULL DEFAULT 0
);

-- `day` is the day the report is about. No time of day is stored anywhere.
CREATE TABLE reports (
  phone INTEGER NOT NULL,
  day TEXT NOT NULL,
  identity TEXT NOT NULL,
  app TEXT NOT NULL,
  body TEXT NOT NULL,
  received_on TEXT NOT NULL,
  PRIMARY KEY (phone, day, identity)
);

-- What was worth telling the developer. `email` is sent, held (over the daily limit) or failed.
CREATE TABLE alerts (
  phone INTEGER NOT NULL,
  day TEXT NOT NULL,
  code TEXT NOT NULL,
  detail TEXT NOT NULL DEFAULT '',
  raised_on TEXT NOT NULL,
  email TEXT NOT NULL,
  email_on TEXT NOT NULL,
  PRIMARY KEY (phone, day, code, detail)
);

-- Which kinds of failure each app version has shown, to recognise a new one after an update.
CREATE TABLE failures (
  phone INTEGER NOT NULL,
  app TEXT NOT NULL,
  failure TEXT NOT NULL,
  last_day TEXT NOT NULL,
  PRIMARY KEY (phone, app, failure)
);

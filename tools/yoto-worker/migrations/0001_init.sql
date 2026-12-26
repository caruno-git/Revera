CREATE TABLE IF NOT EXISTS yoto_requests (
  request_id TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL,
  duration_seconds INTEGER NOT NULL,
  key_id TEXT NOT NULL UNIQUE,
  issued_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS desktop_keys (
  key_id TEXT PRIMARY KEY NOT NULL,
  source TEXT NOT NULL,
  request_id TEXT UNIQUE,
  telegram_user_id TEXT NOT NULL DEFAULT '',
  note TEXT NOT NULL DEFAULT '',
  duration_seconds INTEGER NOT NULL,
  issued_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  activated_at INTEGER,
  max_devices INTEGER NOT NULL DEFAULT 1,
  bound_devices TEXT NOT NULL DEFAULT '[]',
  revoked INTEGER NOT NULL DEFAULT 0,
  revoked_at INTEGER
);

CREATE INDEX IF NOT EXISTS idx_desktop_keys_tg ON desktop_keys(telegram_user_id);
CREATE INDEX IF NOT EXISTS idx_desktop_keys_expires ON desktop_keys(expires_at);

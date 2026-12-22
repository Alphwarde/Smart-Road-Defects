"""SQLite storage. Every request opens its own short-lived connection."""
import os
import sqlite3
from contextlib import contextmanager

SCHEMA = '''
CREATE TABLE IF NOT EXISTS users (
    id            INTEGER PRIMARY KEY,
    email         TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    created_at    INTEGER NOT NULL
);

-- Only hashes of tokens and codes are stored, so a leaked database can't be used to sign in.
CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    expires_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS email_codes (
    email      TEXT PRIMARY KEY,
    code_hash  TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    attempts   INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS rate_limits (
    key       TEXT PRIMARY KEY,
    count     INTEGER NOT NULL,
    resets_at INTEGER NOT NULL
);

-- The photo and the readings arrive separately, so either may be missing for a while.
-- user_id is empty for detections made before accounts existed.
CREATE TABLE IF NOT EXISTS detections (
    id            TEXT PRIMARY KEY,
    user_id       INTEGER REFERENCES users(id) ON DELETE SET NULL,
    created_at    INTEGER NOT NULL,
    latitude      REAL,
    longitude     REAL,
    max_accel     REAL,
    max_gyro      REAL,
    severity      TEXT,
    accelerometer TEXT,
    gyroscope     TEXT,
    has_photo     INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS detections_by_place ON detections (latitude, longitude);

-- The street each pothole is on, as a JSON list of stretches. The list is empty if there is none.
CREATE TABLE IF NOT EXISTS pothole_streets (
    detection_id TEXT PRIMARY KEY REFERENCES detections(id) ON DELETE CASCADE,
    name         TEXT,
    way_id       INTEGER,
    shapes       TEXT NOT NULL
);

-- details is JSON: the vehicles and the answers given when setting up the account.
CREATE TABLE IF NOT EXISTS profiles (
    user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    details TEXT NOT NULL,
    avoided INTEGER NOT NULL DEFAULT 0
);
'''


# Columns added since the first version, so that older databases gain them too.
#
# status is new, confirmed, rejected or fixed. Drivers only see confirmed potholes.
# role is driver, reviewer or admin.
NEW_COLUMNS = {
    'users': {'role': "TEXT NOT NULL DEFAULT 'driver'"},
    'detections': {
        'status': "TEXT NOT NULL DEFAULT 'new'",
        'reviewed_by': 'INTEGER REFERENCES users(id) ON DELETE SET NULL',
        'reviewed_at': 'INTEGER',
        'has_fixed_photo': 'INTEGER NOT NULL DEFAULT 0',
        'chance': 'REAL',  # That it is a real pothole, from checker.py. Empty if it wasn't checked.
    },
}


class Database:
    def __init__(self, data_dir):
        self.photo_dir = os.path.join(data_dir, 'photos')
        self.fixed_photo_dir = os.path.join(data_dir, 'fixed-photos')
        os.makedirs(self.photo_dir, exist_ok=True)
        os.makedirs(self.fixed_photo_dir, exist_ok=True)
        self.path = os.path.join(data_dir, 'potholes.db')
        connection = sqlite3.connect(self.path)
        connection.execute('PRAGMA journal_mode = WAL')
        connection.executescript(SCHEMA)
        for table, columns in NEW_COLUMNS.items():
            existing = {row[1] for row in connection.execute(f'PRAGMA table_info({table})')}
            for name, kind in columns.items():
                if name not in existing:
                    connection.execute(f'ALTER TABLE {table} ADD COLUMN {name} {kind}')
        connection.close()

    def photo_path(self, detection_id, fixed=False):
        """The photo of the pothole, or with [fixed] the one of its repair."""
        return os.path.join(self.fixed_photo_dir if fixed else self.photo_dir, f'{detection_id}.jpg')

    def write_photo(self, detection_id, photo, fixed=False):
        path = self.photo_path(detection_id, fixed)
        with open(path + '.part', 'wb') as file:
            file.write(photo)
        os.replace(path + '.part', path)

    @contextmanager
    def transaction(self):
        """Commits on success and rolls back on any error. Writers wait for each other."""
        connection = sqlite3.connect(self.path, timeout=10, isolation_level=None)
        connection.row_factory = sqlite3.Row
        try:
            connection.execute('PRAGMA foreign_keys = ON')
            connection.execute('BEGIN IMMEDIATE')
            try:
                yield connection
            except BaseException:
                connection.execute('ROLLBACK')
                raise
            connection.execute('COMMIT')
        finally:
            connection.close()

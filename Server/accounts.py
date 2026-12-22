"""Accounts, proven by a code sent to the owner's email.

Signing up and resetting a password are the same steps: request a code, then set a password
with it. The replies never reveal whether an email already has an account.
"""
import hashlib
import re
import secrets
import time

from werkzeug.security import check_password_hash, generate_password_hash

from errors import ApiError

MINUTE, HOUR, DAY = 60, 3600, 86400
CODE_LIFETIME = 10 * MINUTE
CODE_ATTEMPTS = 5
SESSION_LIFETIME = 90 * DAY
PASSWORD_LENGTH = range(8, 129)
ROLES = ('driver', 'reviewer', 'admin')
EMAIL_PATTERN = re.compile(r'[^@\s]+@[^@\s]+\.[^@\s]+')

# Compared against when an email is unknown, so that reply takes just as long.
UNKNOWN_USER_HASH = generate_password_hash(secrets.token_hex())


def now():
    return int(time.time())


def sha256(text):
    return hashlib.sha256(text.encode()).hexdigest()


def hash_code(email, code):
    return sha256(f'{email}:{code}')


def clean_email(value):
    email = value.strip().lower() if isinstance(value, str) else ''
    if len(email) > 254 or not EMAIL_PATTERN.fullmatch(email):
        raise ApiError(400, 'Enter a valid email address')
    return email


class Accounts:
    def __init__(self, database, send_code):
        self.database = database
        self.send_code = send_code

    def request_code(self, email, address):
        email = clean_email(email)
        self.limit(f'code-address:{address}', 20, HOUR)
        self.limit(f'code-wait:{email}', 1, MINUTE, 'Wait a minute before asking for another code')
        self.limit(f'code-day:{email}', 10, DAY)

        code = f'{secrets.randbelow(1_000_000):06}'
        with self.database.transaction() as db:
            db.execute(
                'REPLACE INTO email_codes (email, code_hash, expires_at) VALUES (?, ?, ?)',
                (email, hash_code(email, code), now() + CODE_LIFETIME),
            )
        self.send_code(email, code)

    def check_code(self, email, code):
        """Lets the app catch a mistyped code before asking for a new password."""
        self._use_code(clean_email(email), code, consume=False)

    def set_password(self, email, code, password):
        """Creates the account, or replaces its password and signs out its other devices."""
        email = clean_email(email)
        if not isinstance(password, str) or len(password) not in PASSWORD_LENGTH:
            raise ApiError(400, 'Use a password of 8 to 128 characters')
        self._use_code(email, code, consume=True)

        password_hash = generate_password_hash(password)
        with self.database.transaction() as db:
            user_id = db.execute(
                '''INSERT INTO users (email, password_hash, created_at) VALUES (?, ?, ?)
                   ON CONFLICT (email) DO UPDATE SET password_hash = excluded.password_hash
                   RETURNING id''',
                (email, password_hash, now()),
            ).fetchone()['id']
            db.execute('DELETE FROM sessions WHERE user_id = ?', (user_id,))
            return self._start_session(db, user_id)

    def sign_in(self, email, password, address):
        email = clean_email(email)
        self.limit(f'sign-in:{address}:{email}', 10, 15 * MINUTE)
        self.limit(f'sign-in-address:{address}', 100, 15 * MINUTE)
        with self.database.transaction() as db:
            user = db.execute('SELECT * FROM users WHERE email = ?', (email,)).fetchone()

        password_hash = user['password_hash'] if user else UNKNOWN_USER_HASH
        matches = check_password_hash(password_hash, password if isinstance(password, str) else '')
        if not (user and matches):
            raise ApiError(401, 'Wrong email or password')
        with self.database.transaction() as db:
            db.execute('DELETE FROM rate_limits WHERE key = ?', (f'sign-in:{address}:{email}',))
            return self._start_session(db, user['id'])

    def sign_out(self, token):
        with self.database.transaction() as db:
            db.execute('DELETE FROM sessions WHERE token_hash = ?', (sha256(token),))

    def user_id_for(self, token):
        with self.database.transaction() as db:
            session = db.execute(
                'SELECT user_id FROM sessions WHERE token_hash = ? AND expires_at > ?',
                (sha256(token), now()),
            ).fetchone()
        if session is None:
            raise ApiError(401, 'Sign in again')
        return session['user_id']

    def reviewer_id_for(self, token, admin=False):
        """The user behind [token], who must be a reviewer or, if [admin], an admin."""
        user_id = self.user_id_for(token)
        with self.database.transaction() as db:
            role = db.execute('SELECT role FROM users WHERE id = ?', (user_id,)).fetchone()['role']
        if role != 'admin' and (admin or role != 'reviewer'):
            raise ApiError(403, "Your account can't do this")
        return user_id

    def team(self):
        with self.database.transaction() as db:
            rows = db.execute(
                "SELECT email, role FROM users WHERE role != 'driver' ORDER BY role, email").fetchall()
        return [dict(row) for row in rows]

    def set_role(self, email, role, changed_by=None):
        email = clean_email(email)
        if role not in ROLES:
            raise ApiError(400, 'Unknown role')
        with self.database.transaction() as db:
            user = db.execute('SELECT id FROM users WHERE email = ?', (email,)).fetchone()
            if user is None:
                raise ApiError(404, 'Nobody has signed up with that email yet')
            if user['id'] == changed_by:
                raise ApiError(400, "You can't change your own role")  # So an admin always remains.
            db.execute('UPDATE users SET role = ? WHERE id = ?', (role, user['id']))

    def _start_session(self, db, user_id):
        db.execute('DELETE FROM sessions WHERE expires_at <= ?', (now(),))
        token = secrets.token_urlsafe(32)
        db.execute(
            'INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (?, ?, ?)',
            (sha256(token), user_id, now() + SESSION_LIFETIME),
        )
        return token

    def _use_code(self, email, code, consume):
        # The attempt is counted and committed before the result is raised.
        with self.database.transaction() as db:
            db.execute('UPDATE email_codes SET attempts = attempts + 1 WHERE email = ?', (email,))
            row = db.execute('SELECT * FROM email_codes WHERE email = ?', (email,)).fetchone()
            usable = row and row['expires_at'] > now() and row['attempts'] <= CODE_ATTEMPTS
            valid = bool(usable) and secrets.compare_digest(
                row['code_hash'], hash_code(email, str(code).strip())
            )
            if valid and consume:
                db.execute('DELETE FROM email_codes WHERE email = ?', (email,))
            elif valid:
                # A correct check must not use up the attempts needed to finish.
                db.execute('UPDATE email_codes SET attempts = attempts - 1 WHERE email = ?', (email,))
        if not valid:
            raise ApiError(400, 'That code is wrong or has expired')

    def limit(self, key, count, seconds, message='Too many attempts. Try again later'):
        with self.database.transaction() as db:
            db.execute('DELETE FROM rate_limits WHERE resets_at <= ?', (now(),))
            used = db.execute(
                '''INSERT INTO rate_limits (key, count, resets_at) VALUES (?, 1, ?)
                   ON CONFLICT (key) DO UPDATE SET count = count + 1 RETURNING count''',
                (key, now() + seconds),
            ).fetchone()['count']
        if used > count:
            raise ApiError(429, message)

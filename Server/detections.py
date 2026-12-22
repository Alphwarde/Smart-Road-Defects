"""Pothole reports, how severe they are, and which ones are believed."""
import json
import logging
import math
import re
import time

from accounts import now
from checker import check_photo
from errors import ApiError
from geometry import distance
from photos import clean_photo
from roads import SAME_POTHOLE_METERS

ID_PATTERN = re.compile(r'[A-Za-z0-9_-]{1,64}')  # Used in file names, so nothing else is allowed.
MAX_SAMPLES = 10_000

# Resting accelerometer reading (x, y, z) of a phone in its car mount.
MOUNT_OFFSET = (0.0, 8.0, 3.5)
NO_OFFSET = (0.0, 0.0, 0.0)
SEVERE_ABOVE = 25
MODERATE_ABOVE = 13

# What happens to a report, by the chance that it is a real pothole. On 799 reports from test photos,
# 95% of those above SURE were real, and so were 5 of the 33 below UNLIKELY.
SURE = 0.88  # On the map at once.
LIKELY = 0.6  # On the map once another drive reports the same place, at least as likely.
UNLIKELY = 0.3  # Rejected below this.
ANOTHER_DRIVE_SECONDS = 3600  # Reports from one account this far apart are separate drives.


def classify(max_accel, max_gyro):
    reading = max(max_accel, max_gyro)
    if reading > SEVERE_ABOVE:
        return 'Severe'
    if reading > MODERATE_ABOVE:
        return 'Moderate'
    return 'Minor'


def peak(samples, offset):
    """Largest absolute axis value, with the mount's resting position removed."""
    return max((abs(value - rest) for row in samples for value, rest in zip(row, offset)), default=0.0)


def number(value, limit=math.inf):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ApiError(400, 'Invalid number')
    if not math.isfinite(value) or abs(value) > limit:
        raise ApiError(400, 'Number out of range')
    return float(value)


def parse_samples(value):
    if not isinstance(value, list) or len(value) > MAX_SAMPLES:
        raise ApiError(400, 'Invalid motion samples')
    if any(not isinstance(row, list) or len(row) != 3 for row in value):
        raise ApiError(400, 'Each motion sample needs x, y and z')
    return [[number(axis) for axis in row] for row in value]


def parse_spot(value):
    """Where the phone saw the pothole in its photo: ((left, top, right, bottom), confidence)."""
    if value is None:
        return None  # From an older version of the app.
    try:
        spot = [number(float(part), 1) for part in value.split(',')]
    except ValueError:
        raise ApiError(400, 'Invalid Pothole-Spot') from None
    if len(spot) != 5 or min(spot) < 0 or spot[0] >= spot[2] or spot[1] >= spot[3]:
        raise ApiError(400, 'Invalid Pothole-Spot')
    return tuple(spot[:4]), spot[4]


def check_id(detection_id):
    if not ID_PATTERN.fullmatch(detection_id or ''):
        raise ApiError(400, 'Missing or invalid Detection-ID')
    return detection_id


class Detections:
    def __init__(self, database, clean=clean_photo, check=check_photo):
        self.database = database
        self.clean = clean
        self.check = check

    def save_readings(self, detection_id, user_id, data, created_at=None):
        latitude = number(data.get('latitude'), 90)
        longitude = number(data.get('longitude'), 180)
        accelerometer = parse_samples(data.get('accelerometer', []))
        gyroscope = parse_samples(data.get('gyroscope', []))
        has_motion = bool(accelerometer or gyroscope)
        max_accel, max_gyro = peak(accelerometer, MOUNT_OFFSET), peak(gyroscope, NO_OFFSET)
        severity = classify(max_accel, max_gyro) if has_motion else None
        with self.database.transaction() as db:
            if self._claim(db, detection_id, user_id, created_at)['status'] != 'new':
                raise ApiError(409, 'This report has already been reviewed')
            db.execute('DELETE FROM pothole_streets WHERE detection_id = ?', (detection_id,))
            db.execute(
                '''UPDATE detections SET latitude = ?, longitude = ?, max_accel = ?, max_gyro = ?,
                   severity = ?, accelerometer = ?, gyroscope = ? WHERE id = ?''',
                (latitude, longitude, max_accel, max_gyro,
                 severity,
                 json.dumps(accelerometer), json.dumps(gyroscope), detection_id),
            )
            self._decide(db, detection_id)
        return severity

    def save_photo(self, detection_id, user_id, photo, created_at=None, spot=None):
        # Both are slow, so they come before the transaction, which makes others wait.
        clean = self.clean(photo)
        chance = self._chance(photo, spot)  # From the original: blurring can cover the pothole.
        # Written inside the transaction: if it fails, the database doesn't claim to have it.
        with self.database.transaction() as db:
            row = self._claim(db, detection_id, user_id, created_at)
            if row['status'] != 'new' and row['has_photo']:
                raise ApiError(409, 'This report has already been reviewed')
            db.execute('UPDATE detections SET has_photo = 1, chance = ? WHERE id = ?', (chance, detection_id))
            self._decide(db, detection_id)
            self.database.write_photo(detection_id, clean)

    def _chance(self, photo, spot):
        if spot is None:
            return None
        try:
            return self.check(photo, *spot)
        except Exception:  # The report is kept, and waits for a reviewer.
            logging.exception('Could not check a photo')
            return None

    def _decide(self, db, detection_id):
        """Accepts or rejects a report once its photo and readings are both here, or lets it wait."""
        report = db.execute('SELECT * FROM detections WHERE id = ?', (detection_id,)).fetchone()
        chance = report['chance']
        if report['status'] != 'new' or report['severity'] is None or chance is None:
            return
        if chance >= SURE:
            self._set_status(db, 'confirmed', [detection_id])
        elif chance < UNLIKELY:
            self._set_status(db, 'rejected', [detection_id])
        elif chance >= LIKELY:
            place = report['latitude'], report['longitude']
            others = [row['id'] for row in db.execute(
                '''SELECT id, latitude, longitude FROM detections
                   WHERE status = 'new' AND severity IS NOT NULL AND chance >= ?
                   AND latitude BETWEEN ? AND ? AND (user_id IS NOT ? OR ABS(created_at - ?) >= ?)''',
                (LIKELY, place[0] - 0.001, place[0] + 0.001,
                 report['user_id'], report['created_at'], ANOTHER_DRIVE_SECONDS),
            ) if distance(place, (row['latitude'], row['longitude'])) <= SAME_POTHOLE_METERS]
            if others:
                self._set_status(db, 'confirmed', [detection_id, *others])

    @staticmethod
    def _set_status(db, status, ids):
        """reviewed_by stays empty, which tells these from a reviewer's decisions."""
        db.executemany('UPDATE detections SET status = ?, reviewed_at = ? WHERE id = ?',
                       [(status, now(), report_id) for report_id in ids])

    def potholes(self):
        """Potholes that were confirmed and haven't been fixed."""
        with self.database.transaction() as db:
            rows = db.execute(
                '''SELECT id AS detection_id, latitude, longitude, severity, max_accel, max_gyro,
                   created_at FROM detections WHERE status = 'confirmed' ORDER BY created_at, id'''
            ).fetchall()
        return [dict(row) for row in rows]

    def _claim(self, db, detection_id, user_id, created_at):
        """Starts the detection, or checks that this user started it."""
        db.execute(
            'INSERT OR IGNORE INTO detections (id, user_id, created_at) VALUES (?, ?, ?)',
            (detection_id, user_id, int(created_at or time.time())),
        )
        row = db.execute('SELECT * FROM detections WHERE id = ?', (detection_id,)).fetchone()
        if row['user_id'] != user_id:
            raise ApiError(403, 'This detection belongs to someone else')
        return row

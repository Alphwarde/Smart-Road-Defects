"""Pothole reports and how severe they are."""
import json
import math
import os
import re
import time

from errors import ApiError

ID_PATTERN = re.compile(r'[A-Za-z0-9_-]{1,64}')  # Used in file names, so nothing else is allowed.
MAX_SAMPLES = 10_000

# Resting accelerometer reading (x, y, z) of a phone in its car mount.
MOUNT_OFFSET = (0.0, 8.0, 3.5)
NO_OFFSET = (0.0, 0.0, 0.0)
SEVERE_ABOVE = 25
MODERATE_ABOVE = 13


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


def check_id(detection_id):
    if not ID_PATTERN.fullmatch(detection_id or ''):
        raise ApiError(400, 'Missing or invalid Detection-ID')
    return detection_id


class Detections:
    def __init__(self, database):
        self.database = database

    def save_readings(self, detection_id, user_id, data, created_at=None):
        latitude = number(data.get('latitude'), 90)
        longitude = number(data.get('longitude'), 180)
        accelerometer = parse_samples(data.get('accelerometer', []))
        gyroscope = parse_samples(data.get('gyroscope', []))
        has_motion = bool(accelerometer or gyroscope)
        max_accel, max_gyro = peak(accelerometer, MOUNT_OFFSET), peak(gyroscope, NO_OFFSET)
        severity = classify(max_accel, max_gyro) if has_motion else None
        with self.database.transaction() as db:
            self._claim(db, detection_id, user_id, created_at)
            db.execute('DELETE FROM pothole_streets WHERE detection_id = ?', (detection_id,))
            db.execute(
                '''UPDATE detections SET latitude = ?, longitude = ?, max_accel = ?, max_gyro = ?,
                   severity = ?, accelerometer = ?, gyroscope = ? WHERE id = ?''',
                (latitude, longitude, max_accel, max_gyro,
                 severity,
                 json.dumps(accelerometer), json.dumps(gyroscope), detection_id),
            )
        return severity

    def save_photo(self, detection_id, user_id, photo, created_at=None):
        if not photo.startswith(b'\xff\xd8'):
            raise ApiError(400, 'The photo is not a JPEG')
        # Written inside the transaction: if it fails, the database doesn't claim to have it.
        with self.database.transaction() as db:
            self._claim(db, detection_id, user_id, created_at)
            db.execute('UPDATE detections SET has_photo = 1 WHERE id = ?', (detection_id,))
            path = self.database.photo_path(detection_id)
            with open(path + '.part', 'wb') as file:
                file.write(photo)
            os.replace(path + '.part', path)

    def potholes(self):
        """Detections that have both a location and motion data."""
        with self.database.transaction() as db:
            rows = db.execute(
                '''SELECT id AS detection_id, latitude, longitude, severity, max_accel, max_gyro,
                   created_at FROM detections WHERE severity IS NOT NULL ORDER BY created_at, id'''
            ).fetchall()
        return [dict(row) for row in rows]

    def _claim(self, db, detection_id, user_id, created_at):
        db.execute(
            'INSERT OR IGNORE INTO detections (id, user_id, created_at) VALUES (?, ?, ?)',
            (detection_id, user_id, int(created_at or time.time())),
        )
        row = db.execute('SELECT user_id FROM detections WHERE id = ?', (detection_id,)).fetchone()
        if row['user_id'] != user_id:
            raise ApiError(403, 'This detection belongs to someone else')

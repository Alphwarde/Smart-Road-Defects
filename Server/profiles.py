"""What a driver tells the app about themselves, and their totals."""
import json

from errors import ApiError
from roads import merge_reports

MAX_VEHICLES = 20
YEARS = range(1950, 2101)


def text(value, length=60):
    if not isinstance(value, str) or not 1 <= len(value.strip()) <= length:
        raise ApiError(400, 'Some of the details are missing or too long')
    return value.strip()


def whole(value, allowed):
    if isinstance(value, bool) or not isinstance(value, int) or value not in allowed:
        raise ApiError(400, 'Some of the details are out of range')
    return value


class Profiles:
    def __init__(self, database):
        self.database = database

    def get(self, user_id):
        with self.database.transaction() as db:
            user = db.execute('SELECT email, role FROM users WHERE id = ?', (user_id,)).fetchone()
            row = db.execute('SELECT * FROM profiles WHERE user_id = ?', (user_id,)).fetchone()
            reports = db.execute(
                '''SELECT latitude, longitude FROM detections
                   WHERE user_id = ? AND status != 'rejected' AND severity IS NOT NULL''', (user_id,)).fetchall()
        details = json.loads(row['details']) if row else {
            'vehicles': [], 'current': 0, 'passengers': 0, 'daily_distance': None, 'city': None}
        return {**details, **dict(user), 'avoided': row['avoided'] if row else 0,
                'detected': len(merge_reports(reports))}

    def save(self, user_id, data):
        vehicles = data.get('vehicles')
        if not isinstance(vehicles, list) or len(vehicles) > MAX_VEHICLES:
            raise ApiError(400, f'You can add up to {MAX_VEHICLES} vehicles')
        if any(not isinstance(vehicle, dict) for vehicle in vehicles):
            raise ApiError(400, 'Each vehicle needs a make, a model and a year')
        details = {
            'vehicles': [{'make': text(vehicle.get('make')), 'model': text(vehicle.get('model')),
                          'year': whole(vehicle.get('year'), YEARS)} for vehicle in vehicles],
            'current': whole(data.get('current'), range(max(len(vehicles), 1))),
            'passengers': whole(data.get('passengers'), range(100)),
            'daily_distance': text(data.get('daily_distance')),
            'city': text(data.get('city')),
        }
        with self.database.transaction() as db:
            db.execute(
                '''INSERT INTO profiles (user_id, details) VALUES (?, ?)
                   ON CONFLICT (user_id) DO UPDATE SET details = excluded.details''',
                (user_id, json.dumps(details)))

    def add_avoided(self, user_id, count):
        count = whole(count, range(1, 1001))
        with self.database.transaction() as db:
            changed = db.execute('UPDATE profiles SET avoided = avoided + ? WHERE user_id = ?',
                                 (count, user_id)).rowcount
        if not changed:
            raise ApiError(409, 'Finish setting up your account first')

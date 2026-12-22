"""Reviewing: people can settle the reports that weren't certain, and correct any mistake."""
import json

from accounts import now
from errors import ApiError
from roads import group_reports

STATUSES = ('new', 'confirmed', 'rejected', 'fixed')
WORST_FIRST = ('Severe', 'Moderate', 'Minor')
MAX_SHOWN = 100
MAX_IDS = 1000


class Reports:
    def __init__(self, database, roads, clean):
        self.database = database
        self.roads = roads
        self.clean = clean

    def list(self, status):
        """Potholes with this status, worst first. Reports of the same pothole are shown as one."""
        if status not in STATUSES:
            raise ApiError(400, 'Unknown status')
        groups = self._groups()
        shown = sorted(groups[status], key=lambda group: (
            min(WORST_FIRST.index(row['severity']) for row in group), -len(group)))[:MAX_SHOWN]
        streets = {report['id']: street['name'] for report, street in
                   self.roads.with_streets([group[0] for group in shown])}
        return {
            'counts': {name: len(found) for name, found in groups.items()},
            'reports': [self._describe(group, streets) for group in shown],
        }

    def review(self, user_id, ids, before, after):
        """Changes only the reports the reviewer saw, so any that came since are still checked."""
        if (not isinstance(ids, list) or not 1 <= len(ids) <= MAX_IDS
                or any(not isinstance(report_id, str) for report_id in ids)
                or before not in STATUSES or after not in STATUSES[1:]):
            raise ApiError(400, 'Invalid review')
        with self.database.transaction() as db:
            # The first one stands for the pothole.
            first = db.execute('SELECT status FROM detections WHERE id = ?', (ids[0],)).fetchone()
            if first is None:
                raise ApiError(404, 'That report no longer exists')
            if first['status'] != before:
                raise ApiError(409, 'Someone else has just reviewed this one')
            db.execute(
                '''UPDATE detections SET status = ?, reviewed_by = ?, reviewed_at = ?
                   WHERE severity IS NOT NULL AND status IN ('new', ?)
                   AND id IN (SELECT value FROM json_each(?))''',
                (after, user_id, now(), before, json.dumps(ids)))

    def save_fixed_photo(self, report_id, photo):
        photo = self.clean(photo)
        with self.database.transaction() as db:
            changed = db.execute(
                "UPDATE detections SET has_fixed_photo = 1 WHERE id = ? AND status = 'confirmed'",
                (report_id,)).rowcount
            if not changed:
                raise ApiError(409, 'Only a confirmed pothole can be fixed')
            self.database.write_photo(report_id, photo, fixed=True)

    def _groups(self):
        with self.database.transaction() as db:
            rows = db.execute(
                '''SELECT id, status, latitude, longitude, severity, has_photo, has_fixed_photo,
                   created_at, reviewed_at, reviewed_by, chance FROM detections WHERE severity IS NOT NULL
                   ORDER BY created_at, id''').fetchall()
        by_status = {status: [row for row in rows if row['status'] == status] for status in STATUSES}
        groups = {status: group_reports(by_status[status]) for status in ('rejected', 'fixed')}
        # More reports of a pothole that is already confirmed don't need another review.
        known = group_reports(by_status['confirmed'] + by_status['new'])
        for status in ('new', 'confirmed'):
            groups[status] = [group for group in known if group[0]['status'] == status]
        return groups

    @staticmethod
    def _describe(group, streets):
        first = group[0]
        return {
            'ids': [row['id'] for row in group],
            'latitude': first['latitude'],
            'longitude': first['longitude'],
            'severity': min((row['severity'] for row in group), key=WORST_FIRST.index),
            'street': streets.get(first['id']),
            'reported_at': [group[0]['created_at'], max(row['created_at'] for row in group)],
            'reviewed_at': first['reviewed_at'],
            'automatic': first['reviewed_at'] is not None and first['reviewed_by'] is None,
            'chance': max((row['chance'] for row in group if row['chance'] is not None), default=None),
            'photos': [row['id'] for row in group if row['has_photo']],
            'fixed_photos': [row['id'] for row in group if row['has_fixed_photo']],
        }

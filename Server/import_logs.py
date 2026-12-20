"""Copies detections from the old text logs into the database. Safe to run more than once.

Usage: python import_logs.py [folder with the old logs]
"""
import json
import os
import sys

from database import Database
from detections import ID_PATTERN, Detections
from errors import ApiError
from server2 import DATA_DIR

OLD_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'Pothole')


def read_rows(path):
    if not os.path.exists(path):
        return
    with open(path, encoding='utf-8') as file:
        for line in file:
            try:
                row = json.loads(line)
            except ValueError:
                continue
            if isinstance(row, dict):
                yield row


def import_logs(old_dir, database):
    detections = Detections(database)
    with database.transaction() as db:
        existing = {row['id'] for row in db.execute('SELECT id FROM detections')}

    # Old app versions kept sending the driver's position. The first one is the pothole's.
    locations = {}
    gps_log = os.path.join(old_dir, 'consolidated_gps_log.txt')
    for row in read_rows(gps_log):
        locations.setdefault(str(row.get('detection_id')), row)

    imported = 0
    for detection_id, location in locations.items():
        if detection_id in existing or not ID_PATTERN.fullmatch(detection_id):
            continue
        data = {'latitude': location.get('latitude'), 'longitude': location.get('longitude')}
        created_at = os.path.getmtime(gps_log)
        for sensor in ('accelerometer', 'gyroscope'):
            path = os.path.join(old_dir, f'{sensor}_log_{detection_id}.txt')
            data[sensor] = [[row.get(axis) for axis in 'xyz'] for row in read_rows(path)]
            if os.path.exists(path):
                created_at = os.path.getmtime(path)
        try:
            detections.save_readings(detection_id, None, data, created_at)
            imported += 1
            photo = os.path.join(old_dir, f'{detection_id}.jpg')
            if os.path.exists(photo):
                with open(photo, 'rb') as file:
                    detections.save_photo(detection_id, None, file.read())
        except ApiError as error:
            print(f'Detection {detection_id}: {error.message}')
    return imported


if __name__ == '__main__':
    folder = sys.argv[1] if len(sys.argv) > 1 else OLD_DIR
    print(f'Imported {import_logs(folder, Database(DATA_DIR))} detections from {folder}')

"""Pothole collection server.

POST /upload    JSON or JPEG from the app (a Detection-ID header is required)
GET  /potholes  one classified record per detection, used by the app's map
GET  /          the raw logs, kept for older versions of the app
"""
import json
import logging
import math
import os
import re
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DATA_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'Pothole')
GPS_LOG = 'consolidated_gps_log.txt'
SENSORS = ('accelerometer', 'gyroscope')
MAX_BODY_BYTES = 20 * 1024 * 1024

# Detection ids end up in file names, so anything that could leave DATA_DIR is refused.
ID_PATTERN = re.compile(r'[A-Za-z0-9_-]{1,64}')

# Resting accelerometer reading (x, y, z) of a phone in its car mount.
MOUNT_OFFSET = (0.0, 8.0, 3.5)
SEVERE_ABOVE = 25
MODERATE_ABOVE = 13


def classify_pothole(max_accel, max_gyro):
    reading = max(max_accel, max_gyro)
    if reading > SEVERE_ABOVE:
        return 'Severe'
    if reading > MODERATE_ABOVE:
        return 'Moderate'
    return 'Minor'


def peak(sensor, sample):
    """Largest absolute axis value, with the mount's resting position removed."""
    offset = MOUNT_OFFSET if sensor == 'accelerometer' else (0.0, 0.0, 0.0)
    return max(abs(value - rest) for value, rest in zip(sample, offset))


def finite(value):
    number = float(value)
    if not math.isfinite(number):
        raise ValueError('Numbers must be finite')
    return number


def parse_location(latitude, longitude):
    latitude, longitude = finite(latitude), finite(longitude)
    if not (-90 <= latitude <= 90 and -180 <= longitude <= 180):
        raise ValueError('Coordinates out of range')
    return latitude, longitude


def parse_sample(sample):
    x, y, z = sample
    return finite(x), finite(y), finite(z)


class PotholeStore:
    """Append-only log files, plus an in-memory summary so reads stay cheap."""

    def __init__(self, data_dir=DATA_DIR):
        self.data_dir = data_dir
        self._lock = threading.Lock()
        self._locations = {}  # detection id -> (latitude, longitude)
        self._peaks = {}      # detection id -> {sensor: peak reading}
        os.makedirs(data_dir, exist_ok=True)
        self._load()

    def add_location(self, detection_id, latitude, longitude):
        latitude, longitude = parse_location(latitude, longitude)
        row = {'detection_id': detection_id, 'latitude': latitude, 'longitude': longitude}
        with self._lock:
            self._append(GPS_LOG, [row])
            self._index_location(row)

    def add_samples(self, detection_id, sensor, samples):
        if sensor not in SENSORS:
            raise ValueError('Invalid sensor data type')
        rows = [
            {'type': sensor, 'detection_id': detection_id, 'x': x, 'y': y, 'z': z}
            for x, y, z in map(parse_sample, samples)
        ]
        with self._lock:
            self._append(f'{sensor}_log_{detection_id}.txt', rows)
            for row in rows:
                self._index_sample(row)

    def add_image(self, detection_id, data):
        filename = f'{detection_id}.jpg'
        with open(os.path.join(self.data_dir, filename), 'wb') as file:
            file.write(data)
        return filename

    def potholes(self):
        """Detections that have both a location and motion data."""
        with self._lock:
            located = [
                (detection_id, location, dict(self._peaks[detection_id]))
                for detection_id, location in self._locations.items()
                if detection_id in self._peaks
            ]
        result = []
        for detection_id, (latitude, longitude), peaks in located:
            max_accel = peaks.get('accelerometer', 0.0)
            max_gyro = peaks.get('gyroscope', 0.0)
            image = f'{detection_id}.jpg'
            result.append({
                'detection_id': detection_id,
                'latitude': latitude,
                'longitude': longitude,
                'severity': classify_pothole(max_accel, max_gyro),
                'max_accel': max_accel,
                'max_gyro': max_gyro,
                'image': image if os.path.exists(os.path.join(self.data_dir, image)) else None,
            })
        return result

    def raw_logs(self):
        logs = {'gps_log': [], 'accelerometer_log': [], 'gyroscope_log': []}
        with self._lock:
            for name in sorted(os.listdir(self.data_dir)):
                if name == GPS_LOG:
                    logs['gps_log'].extend(self._read(name))
                for sensor in SENSORS:
                    if name.startswith(f'{sensor}_log_'):
                        logs[f'{sensor}_log'].extend(self._read(name))
        return logs

    def _load(self):
        logs = self.raw_logs()
        indexers = {
            'gps_log': self._index_location,
            'accelerometer_log': self._index_sample,
            'gyroscope_log': self._index_sample,
        }
        for name, index in indexers.items():
            for row in logs[name]:
                try:
                    index(row)
                except (KeyError, TypeError, ValueError) as error:
                    logging.warning('Skipping malformed row %s: %r', row, error)

    def _index_location(self, row):
        # Older app versions kept sending the driver's position under the same id.
        # The first one is where the pothole is.
        location = parse_location(row['latitude'], row['longitude'])
        self._locations.setdefault(str(row['detection_id']), location)

    def _index_sample(self, row):
        reading = peak(row['type'], parse_sample((row['x'], row['y'], row['z'])))
        peaks = self._peaks.setdefault(str(row['detection_id']), {})
        peaks[row['type']] = max(reading, peaks.get(row['type'], 0.0))

    def _append(self, name, rows):
        with open(os.path.join(self.data_dir, name), 'a', encoding='utf-8') as file:
            file.writelines(json.dumps(row) + '\n' for row in rows)

    def _read(self, name):
        rows = []
        with open(os.path.join(self.data_dir, name), encoding='utf-8') as file:
            for line in file:
                if not line.strip():
                    continue
                try:
                    rows.append(json.loads(line))
                except json.JSONDecodeError as error:
                    logging.error('Bad JSON in %s: %s', name, error)
        return rows


class PotholeRequestHandler(BaseHTTPRequestHandler):
    timeout = 30  # seconds without data before a stalled phone is dropped

    @property
    def store(self):
        return self.server.store

    def do_POST(self):
        detection_id = self.headers.get('Detection-ID')
        if detection_id is None:
            return self.send_failure(400, 'Detection-ID header missing')
        if not ID_PATTERN.fullmatch(detection_id):
            return self.send_failure(400, 'Invalid Detection-ID')

        handlers = {'application/json': self.save_json, 'image/jpeg': self.save_image}
        save = handlers.get(self.headers.get_content_type())
        if save is None:
            return self.send_failure(400, 'Unsupported content type')

        try:
            length = int(self.headers.get('Content-Length', 0))
            if length <= 0:
                raise ValueError('Empty body')
            if length > MAX_BODY_BYTES:
                return self.send_failure(413, 'Body too large')
            body = self.rfile.read(length)
            if len(body) != length:
                raise ValueError('Incomplete body')
            response = save(detection_id, body)
        except (ValueError, TypeError, KeyError) as error:
            logging.error('Rejected upload %s: %r', detection_id, error)
            return self.send_failure(400, str(error))
        except OSError:
            logging.exception('Could not store upload %s', detection_id)
            return self.send_failure(500, 'Server error')
        self.send_json(200, {'status': 'success', **response})

    def save_json(self, detection_id, body):
        data = json.loads(body)
        if not isinstance(data, dict):
            raise ValueError('Invalid data format')
        kind = data.get('type')

        if kind == 'detection':
            # One request per pothole: its location and every motion sample.
            # Everything is parsed first, so a bad request stores nothing.
            location = parse_location(data['latitude'], data['longitude'])
            samples = {
                sensor: [parse_sample(sample) for sample in data.get(sensor, [])]
                for sensor in SENSORS
            }
            self.store.add_location(detection_id, *location)
            for sensor, rows in samples.items():
                if rows:
                    self.store.add_samples(detection_id, sensor, rows)
            return {'type': 'detection'}

        # One request per reading, sent by older versions of the app.
        if 'latitude' in data and 'longitude' in data:
            self.store.add_location(detection_id, data['latitude'], data['longitude'])
            return {'type': 'gps'}
        if kind is not None:
            self.store.add_samples(detection_id, kind, [(data['x'], data['y'], data['z'])])
            return {'type': kind}
        raise ValueError('Invalid data format')

    def save_image(self, detection_id, body):
        return {'type': 'image', 'filename': self.store.add_image(detection_id, body)}

    def do_GET(self):
        path = self.path.split('?', 1)[0]
        try:
            if path == '/potholes':
                self.send_json(200, {'potholes': self.store.potholes()})
            elif path == '/':
                self.send_json(200, self.store.raw_logs())
            else:
                self.send_failure(404, 'Not found')
        except OSError:
            logging.exception('GET %s failed', path)
            self.send_failure(500, 'Server error')

    def send_failure(self, status, message):
        self.send_json(status, {'status': 'error', 'message': message})

    def send_json(self, status, payload):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def create_server(port=8000, data_dir=DATA_DIR, host=''):
    server = ThreadingHTTPServer((host, port), PotholeRequestHandler)
    server.store = PotholeStore(data_dir)
    return server


def main():
    logging.basicConfig(level=logging.INFO)
    with create_server() as server:
        logging.info('Server running on port %s', server.server_port)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            logging.info('Server stopped.')


if __name__ == '__main__':
    main()

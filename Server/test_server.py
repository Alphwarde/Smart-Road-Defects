import json
import logging
import os
import tempfile
import threading
import unittest
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from server2 import PotholeRequestHandler, PotholeStore, classify_pothole, create_server


class ServerTest(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)
        PotholeRequestHandler.log_message = lambda *args: None
        self.dir = tempfile.TemporaryDirectory()
        self.data_dir = os.path.join(self.dir.name, 'data')
        self.server = create_server(0, self.data_dir, '127.0.0.1')
        self.url = f'http://127.0.0.1:{self.server.server_port}'
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.dir.cleanup()

    def post(self, detection_id, body, content_type='application/json'):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        headers = {'Content-Type': content_type, 'Detection-ID': detection_id}
        with urlopen(Request(f'{self.url}/upload', data, headers)) as response:
            return json.load(response)

    def get(self, path):
        with urlopen(self.url + path) as response:
            return json.load(response)

    def assert_rejected(self, status, *args):
        with self.assertRaises(HTTPError) as caught:
            self.post(*args)
        self.assertEqual(status, caught.exception.code)
        caught.exception.close()

    def test_batched_detection(self):
        self.post('a-1', {
            'type': 'detection', 'latitude': 31.9, 'longitude': 35.9,
            'accelerometer': [[0, 8, 3.5], [-30, 8, 3.5]], 'gyroscope': [[1, -2, 0]],
        })
        self.post('a-1', b'jpeg', 'image/jpeg')
        self.assertEqual([{
            'detection_id': 'a-1', 'latitude': 31.9, 'longitude': 35.9, 'severity': 'Severe',
            'max_accel': 30.0, 'max_gyro': 2.0, 'image': 'a-1.jpg',
        }], self.get('/potholes')['potholes'])

    def test_older_app_protocol(self):
        self.post('7', {'detection_id': '7', 'latitude': 1, 'longitude': 2})
        self.post('7', {'detection_id': '7', 'latitude': 5, 'longitude': 6})
        self.post('7', {'type': 'accelerometer', 'detection_id': '7', 'x': 0, 'y': 22, 'z': 3.5})
        [pothole] = self.get('/potholes')['potholes']
        self.assertEqual((1, 2, 'Moderate'),
                         (pothole['latitude'], pothole['longitude'], pothole['severity']))
        logs = self.get('/')
        self.assertEqual(2, len(logs['gps_log']))
        self.assertEqual(1, len(logs['accelerometer_log']))
        self.assertEqual([], logs['gyroscope_log'])

    def test_data_survives_restart_and_bad_rows(self):
        self.post('x', {'type': 'detection', 'latitude': 1, 'longitude': 2, 'gyroscope': [[0, 0, 1]]})
        with open(os.path.join(self.data_dir, 'consolidated_gps_log.txt'), 'a') as file:
            file.write('not json\n{"latitude": 3}\n')
        before = self.get('/potholes')['potholes']
        self.assertEqual(1, len(before))
        self.assertEqual(before, PotholeStore(self.data_dir).potholes())

    def test_detection_without_motion_is_not_listed(self):
        self.post('x', {'latitude': 1, 'longitude': 2})
        self.assertEqual([], self.get('/potholes')['potholes'])

    def test_rejects_path_traversal(self):
        self.assert_rejected(400, '../escaped', b'x', 'image/jpeg')
        self.assertFalse(os.path.exists(os.path.join(self.dir.name, 'escaped.jpg')))

    def test_rejects_bad_input_without_storing_it(self):
        location = {'type': 'detection', 'latitude': 1, 'longitude': 2}
        for body in ({}, [], {'type': 'compass', 'x': 1, 'y': 1, 'z': 1}, b'{',
                     {'latitude': 91, 'longitude': 0}, b'{"latitude": NaN, "longitude": 0}',
                     {**location, 'gyroscope': [[1, 2]]}):
            with self.subTest(body=body):
                self.assert_rejected(400, 'x', body)
        self.assert_rejected(400, 'x', b'x', 'text/plain')
        self.assertEqual([], self.get('/')['gps_log'])

    def test_concurrent_uploads(self):
        def upload(number):
            self.post(f'd{number}', {'type': 'detection', 'latitude': 1, 'longitude': 2,
                                     'accelerometer': [[0, 0, 0]] * 50})
        threads = [threading.Thread(target=upload, args=(n,)) for n in range(20)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual(20, len(self.get('/potholes')['potholes']))
        self.assertEqual(1000, len(self.get('/')['accelerometer_log']))

    def test_severity_thresholds(self):
        self.assertEqual(['Minor', 'Moderate', 'Moderate', 'Severe'],
                         [classify_pothole(value, 0) for value in (13, 13.1, 25, 25.1)])


if __name__ == '__main__':
    unittest.main()

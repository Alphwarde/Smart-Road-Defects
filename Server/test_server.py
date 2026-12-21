import json
import os
import smtplib
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest import mock

import accounts
from database import Database
from detections import Detections, classify
from import_logs import import_logs
from server2 import create_app

EMAIL = 'driver@example.com'
PASSWORD = 'correct horse'
JPEG = b'\xff\xd8 photo'
READINGS = {
    'latitude': 31.9, 'longitude': 35.9,
    'accelerometer': [[0, 8, 3.5], [-30, 8, 3.5]], 'gyroscope': [[1, -2, 0]],
}


class ServerTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = folder.name
        self.sent = []
        self.app = create_app(folder.name, lambda email, code: self.sent.append((email, code)))
        self.client = self.app.test_client()
        self.clock = 1_800_000_000
        patch = mock.patch.object(accounts, 'now', lambda: self.clock)
        patch.start()
        self.addCleanup(patch.stop)

    def post(self, path, status=200, **data):
        response = self.client.post(path, json=data)
        self.assertEqual(status, response.status_code, response.text)
        self.assertIsInstance(response.json, dict)  # The app can't read anything else.
        return response.json

    def get_code(self, email=EMAIL):
        self.clock += 61
        self.post('/codes', 202, email=email)
        return self.sent[-1][1]

    def sign_up(self, email=EMAIL, password=PASSWORD):
        code = self.get_code(email)
        return self.post('/accounts', email=email, code=code, password=password)['token']

    def upload(self, token, detection_id='a-1', data=None, status=200, photo=None):
        headers = {'Detection-ID': detection_id}
        if token:
            headers['Authorization'] = f'Bearer {token}'
        body = {'data': photo, 'content_type': 'image/jpeg'} if photo else {'json': data or READINGS}
        response = self.client.post('/upload', headers=headers, **body)
        self.assertEqual(status, response.status_code, response.text)
        self.assertIsInstance(response.json, dict)

    def potholes(self):
        return self.client.get('/potholes').json['potholes']

    # Profiles

    def test_profile_is_saved_and_counts_potholes_once(self):
        token = self.sign_up()
        auth = {'Authorization': f'Bearer {token}'}
        empty = self.client.get('/profile', headers=auth).json
        self.assertEqual((EMAIL, [], None, 0, 0), tuple(
            empty[key] for key in ('email', 'vehicles', 'city', 'detected', 'avoided')))
        self.assertEqual(409, self.client.post('/avoided', json={'count': 1}, headers=auth).status_code)

        details = {'vehicles': [{'make': 'Toyota', 'model': 'Camry', 'year': 2012}], 'current': 0,
                   'passengers': 2, 'daily_distance': '0-10', 'city': 'Amman'}
        saved = self.client.put('/profile', json=details, headers=auth).json
        self.assertEqual(details, {key: saved[key] for key in details})
        self.upload(token, 'a-1')
        self.upload(token, 'a-2')  # The same place again.
        self.client.post('/avoided', json={'count': 2}, headers=auth)
        self.client.put('/profile', json={**details, 'city': 'Irbid'}, headers=auth)
        profile = self.client.get('/profile', headers=auth).json
        self.assertEqual(('Irbid', 1, 2), (profile['city'], profile['detected'], profile['avoided']))

    def test_bad_profiles_are_refused(self):
        auth = {'Authorization': f'Bearer {self.sign_up()}'}
        good = {'vehicles': [], 'current': 0, 'passengers': 0, 'daily_distance': '0-10', 'city': 'Amman'}
        for change in ({'vehicles': [{'make': 'Kia'}]}, {'vehicles': None}, {'vehicles': [1]}, {'current': 1},
                       {'passengers': -1}, {'passengers': True}, {'city': ' '}, {'city': None}):
            response = self.client.put('/profile', json={**good, **change}, headers=auth)
            self.assertEqual(400, response.status_code, change)
        self.assertEqual(401, self.client.get('/profile').status_code)

    # Accounts

    def test_sign_up_then_sign_in_and_out(self):
        self.upload(self.sign_up())
        token = self.post('/sessions', email=' Driver@Example.com ', password=PASSWORD)['token']
        self.upload(token)
        response = self.client.delete('/sessions', headers={'Authorization': f'Bearer {token}'})
        self.assertEqual({}, response.json)
        self.upload(token, status=401)

    def test_reset_replaces_password_and_signs_out_other_devices(self):
        old_token = self.sign_up()
        new_token = self.sign_up(password='another password')
        self.upload(old_token, status=401)
        self.upload(new_token)
        self.post('/sessions', 401, email=EMAIL, password=PASSWORD)
        self.post('/sessions', email=EMAIL, password='another password')

    def test_checking_a_code_does_not_use_it_up(self):
        code = self.get_code()
        for _ in range(8):
            self.post('/codes/check', email=EMAIL, code=code)
        self.post('/accounts', email=EMAIL, code=code, password=PASSWORD)
        self.post('/accounts', 400, email=EMAIL, code=code, password=PASSWORD)

    def test_code_stops_working_after_wrong_guesses(self):
        code = self.get_code()
        wrong = '000000' if code != '000000' else '111111'
        for _ in range(5):
            self.post('/codes/check', 400, email=EMAIL, code=wrong)
        self.post('/accounts', 400, email=EMAIL, code=code, password=PASSWORD)

    def test_code_expires_and_is_tied_to_its_email(self):
        code = self.get_code()
        self.post('/codes/check', 400, email='other@example.com', code=code)
        self.clock += 600
        self.post('/codes/check', 400, email=EMAIL, code=code)

    def test_short_password_does_not_use_up_the_code(self):
        code = self.get_code()
        self.post('/accounts', 400, email=EMAIL, code=code, password='short')
        self.post('/accounts', email=EMAIL, code=code, password=PASSWORD)

    def test_codes_are_rate_limited(self):
        self.get_code()
        self.post('/codes', 429, email=EMAIL)
        for _ in range(8):
            self.get_code()
        self.clock += 61
        self.post('/codes', 202, email='other@example.com')

    def test_one_address_cannot_email_everyone(self):
        for number in range(20):
            self.post('/codes', 202, email=f'person{number}@example.com')
        self.post('/codes', 429, email='one-more@example.com')

    def test_sign_in_is_rate_limited(self):
        self.sign_up()
        for _ in range(10):
            self.post('/sessions', 401, email=EMAIL, password='wrong')
        self.post('/sessions', 429, email=EMAIL, password=PASSWORD)
        self.clock += 901
        self.post('/sessions', email=EMAIL, password=PASSWORD)

    def test_sign_in_does_not_reveal_accounts(self):
        self.sign_up()
        self.assertEqual(self.post('/sessions', 401, email=EMAIL, password='wrong'),
                         self.post('/sessions', 401, email='nobody@example.com', password='wrong'))

    def test_session_expires(self):
        token = self.sign_up()
        self.clock += 90 * 86400
        self.upload(token, status=401)

    def test_secrets_are_not_stored(self):
        token = self.sign_up()
        code = self.get_code()
        with Database(self.folder).transaction() as db:
            dump = '\n'.join(db.iterdump())
        for secret in (PASSWORD, token, f"'{code}'"):
            self.assertNotIn(secret, dump)

    def test_failed_email_is_reported(self):
        def fail(email, code):
            raise smtplib.SMTPServerDisconnected('down')
        client = create_app(self.folder, fail).test_client()
        with self.assertLogs(level='ERROR'):
            self.assertEqual(502, client.post('/codes', json={'email': EMAIL}).status_code)

    def test_bad_account_input(self):
        for email in ('', 'nope', 'a@b', None, 5, 'a b@example.com', 'a@example.com\nBcc: x@example.com'):
            self.post('/codes', 400, email=email)
        self.assertEqual(400, self.client.post('/codes', data='[]').status_code)
        self.post('/sessions', 401, email=EMAIL, password=None)

    # Detections

    def test_uploads_need_an_account(self):
        self.upload(None, status=401)
        self.upload('made-up', status=401)
        self.assertEqual([], self.potholes())

    def test_readings_and_photo_in_either_order(self):
        token = self.sign_up()
        self.upload(token, 'photo-first', photo=JPEG)
        self.assertEqual([], self.potholes())
        self.upload(token, 'photo-first')
        self.upload(token, 'photo-last')
        self.upload(token, 'photo-last', photo=JPEG)
        self.assertEqual({'photo-first', 'photo-last'}, {p['detection_id'] for p in self.potholes()})
        pothole = self.potholes()[0]
        self.assertEqual((31.9, 35.9, 'Severe', 30.0, 2.0), tuple(
            pothole[key] for key in ('latitude', 'longitude', 'severity', 'max_accel', 'max_gyro')))
        with open(os.path.join(self.folder, 'photos', 'photo-last.jpg'), 'rb') as file:
            self.assertEqual(JPEG, file.read())

    def test_public_list_does_not_say_who_reported(self):
        self.upload(self.sign_up())
        self.assertNotIn('user_id', self.potholes()[0])

    def test_cannot_change_someone_elses_detection(self):
        self.upload(self.sign_up())
        other = self.sign_up('other@example.com')
        self.upload(other, data={**READINGS, 'latitude': 0}, status=403)
        self.upload(other, photo=JPEG, status=403)
        self.assertEqual(31.9, self.potholes()[0]['latitude'])

    def test_bad_uploads(self):
        token = self.sign_up()
        for detection_id in ('../escaped', '', 'a' * 65):
            self.upload(token, detection_id, photo=JPEG, status=400)
        for change in ({'latitude': 91}, {'longitude': '35'}, {'latitude': None}, {'gyroscope': [[1, 2]]},
                       {'accelerometer': 'x'}, {'accelerometer': [[1, 2, True]]}):
            with self.subTest(change=change):
                self.upload(token, data={**READINGS, **change}, status=400)
        self.upload(token, photo=b'not a jpeg', status=400)
        with Database(self.folder).transaction() as db:
            self.assertEqual(0, db.execute('SELECT COUNT(*) FROM detections').fetchone()[0])

    def test_concurrent_uploads(self):
        token = self.sign_up()
        headers = {'Authorization': f'Bearer {token}'}

        def send(number):
            return self.app.test_client().post(
                '/upload', json=READINGS, headers={**headers, 'Detection-ID': f'd{number}'}).status_code
        with ThreadPoolExecutor(10) as pool:
            self.assertEqual({200}, set(pool.map(send, range(40))))
        self.assertEqual(40, len(self.potholes()))

    def test_severity_thresholds(self):
        self.assertEqual(['Minor', 'Moderate', 'Moderate', 'Severe'],
                         [classify(value, 0) for value in (13, 13.1, 25, 25.1)])

    def test_import_old_logs(self):
        old = os.path.join(self.folder, 'old')
        os.mkdir(old)

        def write(name, *rows):
            with open(os.path.join(old, name), 'w') as file:
                file.writelines(json.dumps(row) + '\n' for row in rows)
                file.write('broken\n')
        write('consolidated_gps_log.txt', {'detection_id': '7', 'latitude': 1, 'longitude': 2},
              {'detection_id': '7', 'latitude': 5, 'longitude': 6}, {'detection_id': '8', 'latitude': 999})
        write('accelerometer_log_7.txt', {'x': 0, 'y': 22, 'z': 3.5})
        with open(os.path.join(old, '7.jpg'), 'wb') as file:
            file.write(JPEG)
        database = Database(self.folder)
        with mock.patch('builtins.print'):
            self.assertEqual([1, 0], [import_logs(old, database), import_logs(old, database)])
        [pothole] = Detections(database).potholes()
        self.assertEqual((1, 'Moderate'), (pothole['latitude'], pothole['severity']))


if __name__ == '__main__':
    unittest.main()

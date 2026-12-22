import io
import json
import os
import sqlite3
import smtplib
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest import mock

from PIL import Image

import accounts
from checker import check_photo
from database import Database
from detections import Detections, classify
from import_logs import import_logs
from photos import clean_photo
from server2 import create_app

EMAIL = 'driver@example.com'
PASSWORD = 'correct horse'
READINGS = {
    'latitude': 31.9, 'longitude': 35.9,
    'accelerometer': [[0, 8, 3.5], [-30, 8, 3.5]], 'gyroscope': [[1, -2, 0]],
}


def jpeg(size=(80, 60), **details):
    file = io.BytesIO()
    Image.effect_noise(size, 100).convert('RGB').save(file, 'JPEG', **details)
    return file.getvalue()


JPEG = jpeg()


def clean_only(photo):
    return clean_photo(photo, find=lambda image: [])  # The model is slow, and has its own test.


class ServerTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = folder.name
        self.sent = []
        self.app = create_app(folder.name, lambda email, code: self.sent.append((email, code)),
                              clean=clean_only, check=self.check)
        self.client = self.app.test_client()
        self.clock = 1_800_000_000
        patch = mock.patch.object(accounts, 'now', lambda: self.clock)
        patch.start()
        self.addCleanup(patch.stop)

    def check(self, photo, box, confidence):
        return confidence  # So a test can choose the chance. The models have their own test.

    def report(self, token, detection_id, chance, status=200, data=None, spot='0.1,0.2,0.3,0.4,{}'):
        headers = {'Authorization': f'Bearer {token}', 'Detection-ID': detection_id,
                   'Pothole-Spot': spot.format(chance)}
        response = self.client.post('/upload', headers=headers, data=JPEG, content_type='image/jpeg')
        self.assertEqual(status, response.status_code, response.text)
        if status == 200:
            self.upload(token, detection_id, data)

    def statuses(self):
        with Database(self.folder).transaction() as db:
            return {row['id']: row['status'] for row in db.execute('SELECT id, status FROM detections')}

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

    def make(self, role, email='reviewer@example.com'):
        token = self.sign_up(email)
        accounts.Accounts(Database(self.folder), None).set_role(email, role)
        return token

    def ask(self, method, path, token, status=200, **options):
        response = self.client.open(path, method=method, headers={'Authorization': f'Bearer {token}'}, **options)
        self.assertEqual(status, response.status_code, response.text)
        return response.json

    def review(self, token, ids, after, before='new', status=200):
        self.ask('PUT', '/reports', token, status, json={'ids': ids, 'from': before, 'status': after})

    def see_photo(self, token, path):
        with self.client.get(path, headers={'Authorization': f'Bearer {token}'}) as response:
            self.assertEqual((200, 'image/jpeg'), (response.status_code, response.mimetype))

    def confirm_all(self):
        with Database(self.folder).transaction() as db:
            db.execute("UPDATE detections SET status = 'confirmed' WHERE severity IS NOT NULL")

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
        self.confirm_all()
        self.assertEqual({'photo-first', 'photo-last'}, {p['detection_id'] for p in self.potholes()})
        pothole = self.potholes()[0]
        self.assertEqual((31.9, 35.9, 'Severe', 30.0, 2.0), tuple(
            pothole[key] for key in ('latitude', 'longitude', 'severity', 'max_accel', 'max_gyro')))
        with open(os.path.join(self.folder, 'photos', 'photo-last.jpg'), 'rb') as file:
            self.assertEqual((80, 60), Image.open(file).size)

    def test_public_list_does_not_say_who_reported(self):
        self.upload(self.sign_up())
        self.confirm_all()
        self.assertNotIn('user_id', self.potholes()[0])

    def test_cannot_change_someone_elses_detection(self):
        self.upload(self.sign_up())
        other = self.sign_up('other@example.com')
        self.upload(other, data={**READINGS, 'latitude': 0}, status=403)
        self.upload(other, photo=JPEG, status=403)
        self.confirm_all()
        self.assertEqual(31.9, self.potholes()[0]['latitude'])

    def test_bad_uploads(self):
        token = self.sign_up()
        for detection_id in ('../escaped', '', 'a' * 65):
            self.upload(token, detection_id, photo=JPEG, status=400)
        for change in ({'latitude': 91}, {'longitude': '35'}, {'latitude': None}, {'gyroscope': [[1, 2]]},
                       {'accelerometer': 'x'}, {'accelerometer': [[1, 2, True]]}):
            with self.subTest(change=change):
                self.upload(token, data={**READINGS, **change}, status=400)
        for photo in (b'not a jpeg', b'\xff\xd8 broken', JPEG[:200]):
            self.upload(token, photo=photo, status=400)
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
        self.confirm_all()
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
        self.confirm_all()
        [pothole] = Detections(database).potholes()
        self.assertEqual((1, 'Moderate'), (pothole['latitude'], pothole['severity']))

    def test_uploads_are_rate_limited(self):
        token = self.sign_up()
        with mock.patch('server2.UPLOADS_PER_MINUTE', 2):
            self.upload(token)
            self.upload(token)
            self.upload(token, status=429)

    # Photos

    def test_photos_keep_no_hidden_details(self):
        exif = Image.Exif()
        exif[0x0110] = 'Secret phone'
        exif[0x0112] = 6  # On its side.
        exif.get_ifd(0x8825)[2] = (31.0, 57.0, 0.0)  # The place.
        clean = clean_only(jpeg(exif=exif))
        self.assertNotIn(b'Secret', clean)
        image = Image.open(io.BytesIO(clean))
        self.assertEqual((60, 80), image.size)
        self.assertEqual({}, dict(image.getexif()))

    def test_boxes_are_blurred_and_the_rest_is_not(self):
        photo = jpeg((400, 300), quality=95)
        clean = clean_photo(photo, find=lambda image: [(-20, 50, 150, 200), (500, 500, 600, 600)])
        image = Image.open(io.BytesIO(clean)).convert('L')

        def contrast(area):
            low, high = image.crop(area).getextrema()
            return high - low
        self.assertLess(contrast((5, 60, 140, 190)), 100)
        self.assertGreater(contrast((200, 60, 390, 190)), 200)

    def test_large_photos_are_shrunk(self):
        self.assertEqual((1600, 800), Image.open(io.BytesIO(clean_only(jpeg((2400, 1200))))).size)

    def test_the_model_runs(self):
        self.assertEqual((400, 300), Image.open(io.BytesIO(clean_photo(jpeg((400, 300))))).size)

    # Checking

    def test_the_checking_models_run(self):
        chance = check_photo(jpeg((640, 480)), (0.4, 0.6, 0.5, 0.7), 0.3)
        self.assertTrue(0 < chance < 0.6, chance)  # Only noise, so it must not reach the map.

    def test_certain_reports_need_nobody(self):
        driver, reviewer = self.sign_up(), self.make('reviewer')
        self.report(driver, 'sure', 0.95)
        self.report(driver, 'unsure', 0.5, data={**READINGS, 'latitude': 32.1})
        self.report(driver, 'wrong', 0.1, data={**READINGS, 'latitude': 32.2})
        self.assertEqual({'sure': 'confirmed', 'unsure': 'new', 'wrong': 'rejected'}, self.statuses())
        self.assertEqual(['sure'], [p['detection_id'] for p in self.potholes()])
        [report] = self.ask('GET', '/reports?status=confirmed', reviewer)['reports']
        self.assertEqual((True, 0.95), (report['automatic'], report['chance']))
        self.review(reviewer, ['wrong'], 'confirmed', before='rejected')  # Mistakes can be corrected.
        self.assertEqual(2, len(self.potholes()))

    def test_the_order_of_photo_and_readings_does_not_matter(self):
        driver = self.sign_up()
        self.upload(driver, 'a')
        self.report(driver, 'b', 0.95)
        headers = {'Authorization': f'Bearer {driver}', 'Detection-ID': 'a', 'Pothole-Spot': '0,0,1,1,0.95'}
        self.client.post('/upload', headers=headers, data=JPEG, content_type='image/jpeg')
        self.assertEqual({'a': 'confirmed', 'b': 'confirmed'}, self.statuses())

    def test_likely_reports_wait_for_another_drive(self):
        first, second = self.sign_up(), self.sign_up('second@example.com')
        self.report(first, 'a', 0.7)
        self.report(first, 'same-drive', 0.7)
        self.report(second, 'far', 0.7, data={**READINGS, 'latitude': 31.901})
        self.report(second, 'doubtful', 0.5)
        self.assertEqual({'new'}, set(self.statuses().values()))
        self.report(second, 'b', 0.7)
        self.assertEqual({'a': 'confirmed', 'same-drive': 'confirmed', 'b': 'confirmed', 'far': 'new',
                          'doubtful': 'new'}, self.statuses())

    def test_the_same_driver_can_come_back_later(self):
        driver = self.sign_up()
        self.report(driver, 'a', 0.7)
        with Database(self.folder).transaction() as db:
            db.execute('UPDATE detections SET created_at = created_at - 3600')
        self.report(driver, 'b', 0.7)
        self.assertEqual({'a': 'confirmed', 'b': 'confirmed'}, self.statuses())

    def test_a_failed_check_keeps_the_report(self):
        driver = self.sign_up()
        with mock.patch.object(ServerTest, 'check', side_effect=RuntimeError):
            client = create_app(self.folder, None, clean=clean_only, check=self.check).test_client()
            headers = {'Authorization': f'Bearer {driver}', 'Detection-ID': 'a', 'Pothole-Spot': '0,0,1,1,1'}
            with self.assertLogs(level='ERROR'):
                response = client.post('/upload', headers=headers, data=JPEG, content_type='image/jpeg')
        self.assertEqual(200, response.status_code)
        self.upload(driver, 'a')
        self.assertEqual({'a': 'new'}, self.statuses())

    def test_bad_spots_are_refused(self):
        driver = self.sign_up()
        for spot in ('', '1,2', 'a,b,c,d,e', '0.5,0,0.4,1,1', '0,0,1,1,nan', '0,0,1,2,1', '-0.1,0,1,1,1'):
            self.report(driver, 'a', 0, status=400, spot=spot)

    # Reviewing

    def test_only_reviewers_can_review(self):
        token = self.sign_up()
        self.upload(token, photo=JPEG)
        self.upload(token)
        for method, path in (('GET', '/reports'), ('PUT', '/reports'), ('GET', '/reports/a-1/photo'),
                             ('PUT', '/reports/a-1/photo'), ('GET', '/team'), ('PUT', '/team')):
            self.ask(method, path, token, 403)
            self.ask(method, path, 'made-up', 401)
        reviewer = self.make('reviewer')
        self.ask('GET', '/team', reviewer, 403)
        self.ask('PUT', '/team', reviewer, 403, json={'email': 'reviewer@example.com', 'role': 'admin'})

    def test_a_report_from_new_to_fixed(self):
        driver, reviewer = self.sign_up(), self.make('reviewer')
        self.upload(driver, photo=JPEG)
        self.upload(driver)
        self.upload(driver, 'a-2')  # The same place.
        self.assertEqual([], self.potholes())
        page = self.ask('GET', '/reports', reviewer)
        self.assertEqual({'new': 1, 'confirmed': 0, 'rejected': 0, 'fixed': 0}, page['counts'])
        [report] = page['reports']
        self.assertEqual((['a-1', 'a-2'], ['a-1'], 'Severe'), (report['ids'], report['photos'], report['severity']))
        self.see_photo(reviewer, '/reports/a-1/photo')
        self.ask('GET', '/reports/a-2/photo', reviewer, 404)

        self.upload(driver, 'a-3')  # Arrives while the page is open.
        self.ask('PUT', '/reports/a-1/photo', reviewer, 409, data=JPEG)
        self.review(reviewer, ['a-1', 'a-2'], 'confirmed')
        self.review(reviewer, ['a-1', 'a-2'], 'rejected', status=409)
        self.assertEqual({'a-1', 'a-2'}, {p['detection_id'] for p in self.potholes()})
        self.assertEqual([], self.ask('GET', '/reports', reviewer)['reports'])  # It is known already.
        [report] = self.ask('GET', '/reports?status=confirmed', reviewer)['reports']
        self.assertEqual(['a-1', 'a-2', 'a-3'], report['ids'])

        self.ask('PUT', '/reports/a-1/photo', reviewer, data=JPEG)
        self.review(reviewer, report['ids'], 'fixed', before='confirmed')
        self.assertEqual([], self.potholes())
        [report] = self.ask('GET', '/reports?status=fixed', reviewer)['reports']
        self.assertEqual(['a-1'], report['fixed_photos'])
        self.see_photo(reviewer, '/reports/a-1/photo?fixed=1')

        self.upload(driver, 'a-4')  # It has come back.
        self.assertEqual(1, self.ask('GET', '/reports', reviewer)['counts']['new'])

    def test_a_reviewed_report_cannot_be_changed_by_its_driver(self):
        driver, reviewer = self.sign_up(), self.make('reviewer')
        self.upload(driver)
        self.review(reviewer, ['a-1'], 'confirmed')
        self.upload(driver, data={**READINGS, 'latitude': 0}, status=409)
        self.upload(driver, photo=JPEG)  # The photo can still be on its way.
        self.upload(driver, photo=JPEG, status=409)

    def test_rejected_reports_do_not_count(self):
        driver, reviewer = self.sign_up(), self.make('reviewer')
        self.upload(driver)
        self.assertEqual(1, self.ask('GET', '/profile', driver)['detected'])
        self.review(reviewer, ['a-1'], 'rejected')
        self.assertEqual(0, self.ask('GET', '/profile', driver)['detected'])
        self.assertEqual([], self.potholes())

    def test_bad_reviews(self):
        reviewer = self.make('reviewer')
        self.review(reviewer, ['nothing'], 'confirmed', status=404)
        for ids, after, before in (([], 'fixed', 'new'), ('a', 'fixed', 'new'), ([1], 'fixed', 'new'),
                                   (['a'], 'new', 'new'), (['a'], 'fixed', None), (['a'], [], 'new')):
            self.review(reviewer, ids, after, before, status=400)
        self.ask('GET', '/reports?status=other', reviewer, 400)

    def test_admins_choose_the_reviewers(self):
        admin, driver = self.make('admin', 'admin@example.com'), self.sign_up()
        self.assertEqual('admin', self.ask('GET', '/profile', admin)['role'])
        team = self.ask('PUT', '/team', admin, json={'email': EMAIL, 'role': 'reviewer'})['team']
        self.assertEqual([('admin@example.com', 'admin'), (EMAIL, 'reviewer')],
                         [(person['email'], person['role']) for person in team])
        self.ask('GET', '/reports', driver)
        self.ask('PUT', '/team', admin, json={'email': EMAIL, 'role': 'driver'})
        self.ask('GET', '/reports', driver, 403)
        self.ask('PUT', '/team', admin, 400, json={'email': 'admin@example.com', 'role': 'driver'})
        self.ask('PUT', '/team', admin, 400, json={'email': EMAIL, 'role': 'king'})
        self.ask('PUT', '/team', admin, 404, json={'email': 'nobody@example.com', 'role': 'reviewer'})

    def test_admin_page(self):
        for path in ('/admin/', '/admin/admin.js', '/admin/admin.css'):
            with self.client.get(path) as response:
                self.assertEqual(200, response.status_code)
                self.assertIn("default-src 'none'", response.headers['Content-Security-Policy'])
        self.assertEqual(308, self.client.get('/admin').status_code)
        self.assertEqual(404, self.client.get('/admin/../server2.py').status_code)

    def test_older_databases_are_upgraded(self):
        with tempfile.TemporaryDirectory() as folder:
            old = sqlite3.connect(os.path.join(folder, 'potholes.db'))
            old.executescript('''
                CREATE TABLE users (id INTEGER PRIMARY KEY, email TEXT NOT NULL UNIQUE,
                    password_hash TEXT NOT NULL, created_at INTEGER NOT NULL);
                CREATE TABLE detections (id TEXT PRIMARY KEY, user_id INTEGER, created_at INTEGER NOT NULL,
                    latitude REAL, longitude REAL, max_accel REAL, max_gyro REAL, severity TEXT,
                    accelerometer TEXT, gyroscope TEXT, has_photo INTEGER NOT NULL DEFAULT 0);
                INSERT INTO users VALUES (1, 'a@example.com', 'x', 1);
                INSERT INTO detections (id, created_at, severity) VALUES ('old', 1, 'Minor');
            ''')
            old.close()
            for _ in range(2):
                with Database(folder).transaction() as db:
                    self.assertEqual('new', db.execute('SELECT status FROM detections').fetchone()[0])
                    self.assertEqual('driver', db.execute('SELECT role FROM users').fetchone()[0])


if __name__ == '__main__':
    unittest.main()

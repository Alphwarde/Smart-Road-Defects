import json
import tempfile
import unittest

from detections import Detections
from database import Database
from errors import ApiError
from geometry import cut, decode, distance, distances_along, nearest
from maps import MapService
from roads import Roads, health, merge_reports
from server2 import create_app

KM = 1000 / 111_195  # Degrees of latitude.
READINGS = {'accelerometer': [[0, 30, 0]], 'gyroscope': []}


def encode(line):
    text, last = '', (0, 0)
    for point in line:
        point = tuple(round(value * 1e6) for value in point)
        for value, before in zip(point, last):
            change = value - before
            change = ~(change << 1) if change < 0 else change << 1
            while change >= 32:
                text += chr((change & 31 | 32) + 63)
                change >>= 5
            text += chr(change + 63)
        last = point
    return text


def road(longitude, kilometres=2, seconds=100):
    """A straight road to the north."""
    line = [(32.0, longitude), (32.0 + KM, longitude), (32.0 + kilometres * KM, longitude)]
    return {'seconds': seconds, 'line': line, 'steps': [(0, 'Drive north.'), (2, 'You have arrived.')]}


class FakeMaps:
    def __init__(self):
        self.usual, self.detours = [road(36.0)], []
        self.avoided, self.lookups = [], 0

    def places(self, query, near=None):
        return [{'name': query, 'address': '', 'latitude': 32, 'longitude': 36}]

    def routes(self, start, end, avoid=()):
        if avoid:
            self.avoided = avoid
            if not self.detours:
                raise ApiError(404, 'No way around')
        return self.detours if avoid else self.usual

    def streets(self, points, reach):
        self.lookups += len(points)
        shape = encode([(32.0, 36.0), (32.0 + KM / 10, 36.0)])
        return [None if p[1] > 36.5 else {'name': 'Main', 'way_id': 1, 'shapes': [shape]} for p in points]


class FakeRouter(MapService):
    """Main Street runs north in stretches of 100 m. Side Street crosses its end at 500 m."""

    def _fetch(self, url, body=None, refusal=None):
        def edge(name, a, b, away):
            return {'distance': away, 'edge': {'forward': True},
                    'edge_info': {'way_id': 1, 'names': [name], 'shape': encode([a, b])}}

        def edges(point):
            metres = (point['lat'] - 32) / KM * 1000
            first = int(metres // 100)
            side = edge('Side', (32 + KM / 2, 36), (32 + KM / 2, 36.01), abs(metres - 500))
            if 0 <= first < 5:
                start, end = (32 + first * KM / 10, 36), (32 + (first + 1) * KM / 10, 36)
                return [edge('Main', start, end, 0), side]
            return [side] if abs(metres - 500) < 35 else []
        return [{'edges': edges(point)} for point in body['locations']]


class RoadsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = folder.name
        self.database = Database(folder.name)
        self.maps = FakeMaps()
        self.roads = Roads(self.database, self.maps)
        self.count = 0

    def report(self, *kilometres, longitude=36.0):
        for km in kilometres:
            self.count += 1
            Detections(self.database).save_readings(
                f'd{self.count}', None, {'latitude': 32.0 + km * KM, 'longitude': longitude, **READINGS})
        with self.database.transaction() as db:
            db.execute("UPDATE detections SET status = 'confirmed'")

    def routes(self):
        return self.roads.routes((32, 36), (32.02, 36))

    def test_geometry(self):
        line = [(32.0, 36.0), (32.0 + KM, 36.0)]
        along = distances_along(line)
        self.assertAlmostEqual(1000, along[-1], delta=1)
        away, meters = nearest((32.0 + KM / 4, 36.0001), line, along)
        self.assertAlmostEqual(9.4, away, delta=.1)
        self.assertAlmostEqual(250, meters, delta=1)
        sections = cut(line, along, 3)
        self.assertEqual([2, 2, 2], [len(section) for section in sections])
        self.assertEqual(sections[0][-1], sections[1][0])
        for section in sections:
            self.assertAlmostEqual(333.3, distance(*section), delta=1)
        self.assertEqual([line], cut(line, along, 1))
        self.assertEqual([line[0]] * 2, cut([line[0]] * 2, [0, 0], 1)[0])  # Already there.
        for expected, actual in zip(line, decode(encode(line))):
            self.assertAlmostEqual(expected[0], actual[0], places=5)

    def test_health_levels(self):
        self.assertEqual(['good', 'good', 'fair', 'fair', 'poor'],
                         [health(count, 1000) for count in (0, 2, 3, 6, 7)])
        self.assertEqual('good', health(1, 20))

    def test_same_pothole_counts_once(self):
        reports = [{'latitude': 32 + meters * KM / 1000, 'longitude': 36} for meters in (0, 8, 40, 46)]
        self.assertEqual([reports[0], reports[2]], merge_reports(reports))

    def test_sections_are_coloured_separately(self):
        self.report(1.05, 1.1, 1.2, 1.3, 1.4, .6, .7)
        self.report(1.25, longitude=36.001)  # 94 m to the side, so another street.
        [route] = self.routes()
        self.assertEqual(['good', 'fair', 'poor', 'good'], [s['health'] for s in route['sections']])
        self.assertEqual((7, 'poor'), (route['potholes'], route['health']))
        self.assertEqual([600, 700, 1050, 1100, 1200, 1300, 1400], [round(m, -1) for m in route['pothole_meters']])
        self.assertEqual([0, 2000], [round(step['meters'], -1) for step in route['steps']])
        self.assertNotIn('spots', route)
        json.dumps(route)

    def test_healthier_way_around_is_suggested(self):
        self.report(.1, .2, 1.1)
        self.maps.detours = [road(36.01, seconds=150)]
        rough, smooth = self.routes()
        self.assertEqual((False, True), (rough['suggested'], smooth['suggested']))
        self.assertEqual((3, 0), (rough['potholes'], smooth['potholes']))
        self.assertEqual(3, len(self.maps.avoided))

    def test_long_detours_are_not_offered(self):
        self.report(.1)
        self.maps.detours = [road(36.01, seconds=100 * 1.25 + 181)]
        [route] = self.routes()
        self.assertTrue(route['suggested'])

    def test_smooth_road_needs_no_detour(self):
        self.maps.usual = [road(36.0), road(36.01, seconds=120)]
        self.assertEqual([True, False], [route['suggested'] for route in self.routes()])
        self.assertEqual([], self.maps.avoided)

    def test_unconfirmed_reports_do_not_colour_roads(self):
        self.report(.02, .05, .08, .2)
        for status in ('new', 'rejected', 'fixed'):
            with self.database.transaction() as db:
                db.execute('UPDATE detections SET status = ?', (status,))
            self.assertEqual([], self.roads.streets(31.9, 35.9, 32.1, 36.1))

    def test_streets(self):
        self.report(.02, .05, .08, .2)
        self.report(.02, longitude=36.9)  # Not on a street.
        [street] = self.roads.streets(31.9, 35.9, 32.1, 36.1)
        self.assertEqual(('Main', 4, 'poor'), (street['name'], street['potholes'], street['health']))
        self.roads.streets(31.9, 35.9, 32.1, 36.1)
        self.assertEqual(4, self.maps.lookups)  # Each pothole is only looked up once.
        self.assertEqual([], self.roads.streets(31.9, 36.8, 32.1, 37))
        self.assertEqual([], self.roads.streets(33, 35, 33.1, 35.1))

    def test_street_is_followed_past_junctions(self):
        middle, nowhere = FakeRouter().streets([(32 + KM * .25, 36), (33, 36)], 120)
        self.assertEqual(('Main', 5), (middle['name'], len(middle['shapes'])))
        [end] = FakeRouter().streets([(32 + KM * .45, 36)], 250)
        self.assertEqual(4, len(end['shapes']))  # Three back, and none onto Side Street.
        self.assertIsNone(nowhere)

    def test_requests_need_an_account_and_sense(self):
        sent = []
        app = create_app(self.folder, lambda email, code: sent.append(code), self.maps)
        client = app.test_client()
        client.post('/codes', json={'email': 'a@example.com'})
        token = client.post('/accounts', json={
            'email': 'a@example.com', 'code': sent[0], 'password': 'long enough'}).json['token']

        def status(path, signed_in=True, **data):
            headers = {'Authorization': f'Bearer {token}'} if signed_in else {}
            reply = client.post(path, json=data, headers=headers)
            self.assertIsInstance(reply.json, dict)
            return reply.status_code
        trip = {'from': [32, 36], 'to': [32.02, 36]}
        area = {'south': 31.9, 'west': 35.9, 'north': 32.1, 'east': 36.1}
        self.assertEqual([401] * 3, [status(path, False, **trip) for path in ('/places', '/routes', '/streets')])
        self.assertEqual(200, status('/places', query='mall', near=[32, 36]))
        self.assertEqual(200, status('/routes', **trip))
        self.assertEqual(200, status('/streets', **area))
        self.assertEqual(400, status('/places', query=' '))
        self.assertEqual(400, status('/routes', **{**trip, 'to': [99, 36]}))
        self.assertEqual(400, status('/routes', **{**trip, 'to': None}))
        self.assertEqual(400, status('/streets', **{**area, 'north': 40}))
        self.assertIn(429, [status('/places', query='mall') for _ in range(60)])


if __name__ == '__main__':
    unittest.main()

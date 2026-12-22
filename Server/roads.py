"""Road health: how many separate potholes there are per kilometre of road."""
import json
import math

from errors import ApiError
from geometry import DEGREE_METERS, cut, decode, distance, distances_along, nearest
from maps import MAX_AVOIDED

SAME_POTHOLE_METERS = 15  # Phones place the same pothole a few metres apart.
ON_ROUTE_METERS = 20
SECTION_METERS = 500  # Health is judged over stretches of about this length.
FAIR_FROM, POOR_FROM = 3, 7  # Potholes per kilometre.
MAX_AREA_DEGREES = 0.5
MAX_LOOKUPS = 60  # New potholes matched to a street in one request.

# How much longer than the fastest route the suggested one may take.
EXTRA_TIME_SHARE, EXTRA_SECONDS = 0.25, 180
MAX_ROUTES = 3


def health(potholes, meters):
    """Short roads count as a full section, so one pothole can't make a short street poor."""
    per_km = potholes * 1000 / max(meters, SECTION_METERS)
    return 'poor' if per_km >= POOR_FROM else 'fair' if per_km >= FAIR_FROM else 'good'


def group_reports(reports):
    """One list for each pothole, with every report of it. The first report decides the place."""
    groups, cells = [], {}
    for report in reports:
        point = (report['latitude'], report['longitude'])
        size = SAME_POTHOLE_METERS / DEGREE_METERS
        # Cells are wider than the distance everywhere south of 60 degrees north.
        row, column = math.floor(point[0] / size), math.floor(point[1] / (2 * size))
        near = (group for r in (row - 1, row, row + 1) for c in (column - 1, column, column + 1)
                for place, group in cells.get((r, c), ())
                if distance(point, place) <= SAME_POTHOLE_METERS)
        group = next(near, None)
        if group is None:
            group = []
            groups.append(group)
            cells.setdefault((row, column), []).append((point, group))
        group.append(report)
    return groups


def merge_reports(reports):
    """Keeps one report of each pothole, however many times it was driven over."""
    return [group[0] for group in group_reports(reports)]


class Roads:
    def __init__(self, database, maps):
        self.database = database
        self.maps = maps

    def routes(self, start, end):
        """Up to three routes, fastest first, with the healthiest reasonable one suggested."""
        found = [self._judge(route) for route in self.maps.routes(start, end)]
        fastest = min(found, key=lambda route: route['seconds'])
        if fastest['spots']:
            worst = sorted(fastest['spots'], key=lambda spot: -spot['section_potholes'])
            try:
                avoiding = self.maps.routes(start, end, [spot['point'] for spot in worst[:MAX_AVOIDED]])
                found += [self._judge(route) for route in avoiding]
            except ApiError:
                pass  # There may be no way around. The other routes still work.
        found = list({tuple(route['line']): route for route in found}.values())
        found.sort(key=lambda route: route['seconds'])
        limit = found[0]['seconds'] * (1 + EXTRA_TIME_SHARE) + EXTRA_SECONDS
        found = [route for route in found if route['seconds'] <= limit]
        suggested = min(found, key=lambda route: (route['potholes'], route['seconds']))
        others = [route for route in found if route is not suggested]
        shown = sorted([suggested] + others[:MAX_ROUTES - 1], key=lambda route: route['seconds'])
        hidden = ('line', 'spots')
        return [{**{key: value for key, value in route.items() if key not in hidden},
                 'suggested': route is suggested} for route in shown]

    def streets(self, south, west, north, east):
        """Streets with reported potholes inside an area."""
        if not (0 < north - south <= MAX_AREA_DEGREES and 0 < east - west <= MAX_AREA_DEGREES):
            raise ApiError(400, 'That area is too large')
        # A margin, so that streets at the edge count every pothole near them.
        margin = 2 * SECTION_METERS / DEGREE_METERS
        reports = self._reports(south - margin, west - margin, north + margin, east + margin)
        spots, stretches = [], {}
        for report, street in self.with_streets(reports):
            # A street changes OSM way along its length, so its name says more than the way.
            key = street['name'] or street['way_id']
            spots.append((key, (report['latitude'], report['longitude'])))
            stretches.update((shape, (key, street['name'])) for shape in json.loads(street['shapes']))

        streets = []
        for shape, (key, name) in stretches.items():
            line = decode(shape)
            along = distances_along(line)
            # A stretch between two junctions can be short, so potholes just past its ends count too.
            reach = max(SECTION_METERS - along[-1], 0) / 2 + ON_ROUTE_METERS
            count = sum(other == key and nearest(point, line, along)[0] <= reach for other, point in spots)
            streets.append({'name': name, 'potholes': count, 'health': health(count, along[-1]),
                            'line': line})
        return streets

    def _judge(self, route):
        line = route['line']
        along = distances_along(line)
        sections = cut(line, along, max(1, round(along[-1] / SECTION_METERS)))
        length = along[-1] / len(sections)
        latitudes, longitudes = zip(*line)
        margin = 2 * ON_ROUTE_METERS / DEGREE_METERS
        reports = self._reports(min(latitudes) - margin, min(longitudes) - margin,
                                max(latitudes) + margin, max(longitudes) + margin)
        spots, counts = [], [0] * len(sections)
        for report in reports:
            point = (report['latitude'], report['longitude'])
            away, meters = nearest(point, line, along)
            if away <= ON_ROUTE_METERS:
                section = min(int(meters / length), len(sections) - 1) if length else 0
                counts[section] += 1
                spots.append({'point': point, 'meters': meters, 'section': section})
        for spot in spots:
            spot['section_potholes'] = counts[spot['section']]
        return {
            'seconds': route['seconds'],
            'meters': round(along[-1]),
            'potholes': len(spots),
            'health': health(max(counts), length),  # Its worst section: long routes hide bad roads.
            'sections': [{'health': health(count, length), 'line': section}
                         for count, section in zip(counts, sections)],
            'steps': [{'meters': round(along[index]), 'instruction': text}
                      for index, text in route['steps']],
            'pothole_meters': sorted(round(spot['meters']) for spot in spots),
            'line': line,
            'spots': spots,
        }

    def _reports(self, south, west, north, east):
        with self.database.transaction() as db:
            rows = db.execute(
                '''SELECT id, latitude, longitude FROM detections WHERE status = 'confirmed'
                   AND latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ?
                   ORDER BY created_at, id''', (south, north, west, east)).fetchall()
        return merge_reports(rows)

    def with_streets(self, reports):
        """Pairs each report with its street. The map service is asked once, then it is remembered."""
        ids = json.dumps([report['id'] for report in reports])
        query = 'SELECT * FROM pothole_streets WHERE detection_id IN (SELECT value FROM json_each(?))'
        with self.database.transaction() as db:
            streets = {row['detection_id']: dict(row) for row in db.execute(query, (ids,))}
        new = [report for report in reports if report['id'] not in streets][:MAX_LOOKUPS]
        try:
            # Half a section each way covers everything that this pothole counts towards.
            found = self.maps.streets([(report['latitude'], report['longitude']) for report in new],
                                      SECTION_METERS / 2)
        except ApiError:
            found = []  # The streets known so far are still worth showing.
        with self.database.transaction() as db:
            for report, street in zip(new, found):
                street = street or {'name': None, 'way_id': None, 'shapes': []}
                street = {**street, 'shapes': json.dumps(street['shapes'])}
                streets[report['id']] = street
                db.execute('INSERT OR REPLACE INTO pothole_streets VALUES (?, ?, ?, ?)',
                           (report['id'], street['name'], street['way_id'], street['shapes']))
        return [(report, streets[report['id']]) for report in reports if report['id'] in streets]

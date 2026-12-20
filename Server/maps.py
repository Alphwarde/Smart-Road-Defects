"""Place search, routes and street lookup, from free services built on OpenStreetMap.

The public servers are meant for light use. Before many people rely on this, run your own and
set ROUTER_URL (Valhalla) and PLACES_URL (Photon).
"""
import json
import logging
import os
import urllib.error
import urllib.parse
import urllib.request

from errors import ApiError
from geometry import ahead, decode, distance, distances_along

ROUTER_URL = os.environ.get('ROUTER_URL') or 'https://valhalla1.openstreetmap.de'
PLACES_URL = os.environ.get('PLACES_URL') or 'https://photon.komoot.io'
TIMEOUT_SECONDS = 15
MAX_AVOIDED = 50  # Valhalla's own limit.
LOOKUP_BATCH = 50
MAX_STREET_METERS = 30
PROBE_METERS = 10  # How far past a junction to look for the rest of a street.
MAX_JUNCTIONS = 8


class MapService:
    def places(self, query, near=None):
        options = {'q': query, 'limit': 6, 'lang': 'en'}
        if near:
            options.update(lat=near[0], lon=near[1], zoom=12, location_bias_scale=0.1)
        found = self._fetch(f'{PLACES_URL}/api/?{urllib.parse.urlencode(options)}')
        places = []
        for feature in found['features']:
            about = feature['properties']
            longitude, latitude = feature['geometry']['coordinates']
            name = about.get('name') or ' '.join(
                about[key] for key in ('housenumber', 'street') if about.get(key))
            area = [about.get(key) for key in ('street', 'district', 'city', 'country')]
            address = ', '.join(dict.fromkeys(part for part in area if part and part != name))
            if name or address:
                places.append({'name': name or address, 'address': address if name else '',
                               'latitude': latitude, 'longitude': longitude})
        return places

    def routes(self, start, end, avoid=()):
        """Returns the best route first, then any alternatives."""
        request = {
            'locations': [{'lat': latitude, 'lon': longitude} for latitude, longitude in (start, end)],
            'costing': 'auto', 'units': 'kilometers', 'language': 'en-US',
        }
        if avoid:
            request['exclude_locations'] = [{'lat': p[0], 'lon': p[1]} for p in avoid[:MAX_AVOIDED]]
        else:
            request['alternates'] = 2
        reply = self._fetch(f'{ROUTER_URL}/route', request, 'No road route was found to that place')
        routes = []
        for trip in [reply['trip']] + [other['trip'] for other in reply.get('alternates', [])]:
            [leg] = trip['legs']
            routes.append({
                'seconds': round(trip['summary']['time']),
                'line': decode(leg['shape']),
                'steps': [(step['begin_shape_index'], step['instruction']) for step in leg['maneuvers']],
            })
        return routes

    def streets(self, points, reach):
        """The street under each point, or None, followed for `reach` metres both ways.

        Its shapes are stretches from one junction to the next.
        """
        streets, ends = [], []
        for edges in self._edges(points):
            if not edges or edges[0]['distance'] > MAX_STREET_METERS:
                streets.append(None)
                continue
            about = edges[0]['edge_info']
            names = about.get('names') or []
            street = {'name': ' / '.join(names), 'way_id': about['way_id'], 'shapes': [about['shape']]}
            streets.append(street)
            line = decode(about['shape'])
            ends += [(street, line[-2:], 0), (street, line[1::-1], 0)]

        for _ in range(MAX_JUNCTIONS):
            ends = [end for end in ends if end[2] < reach]
            if not ends:
                break
            found = self._edges([ahead(*line, PROBE_METERS) for _, line, _ in ends])
            following = []
            for (street, (_, junction), done), edges in zip(ends, found):
                for edge in edges:
                    about = edge['edge_info']
                    name = ' / '.join(about.get('names') or [])
                    same = name == street['name'] if name else about['way_id'] == street['way_id']
                    if not same or about['shape'] in street['shapes'] or edge['distance'] > PROBE_METERS:
                        continue
                    line = decode(about['shape'])
                    if distance(line[-1], junction) < distance(line[0], junction):
                        line.reverse()
                    if distance(line[0], junction) > PROBE_METERS:
                        continue  # A parallel street with the same name.
                    street['shapes'].append(about['shape'])
                    following.append((street, line[-2:], done + distances_along(line)[-1]))
                    break
            ends = following
        return streets

    def _edges(self, points):
        """The stretches of street near each point, nearest first."""
        result = []
        for first in range(0, len(points), LOOKUP_BATCH):
            locations = [{'lat': p[0], 'lon': p[1]} for p in points[first:first + LOOKUP_BATCH]]
            reply = self._fetch(f'{ROUTER_URL}/locate', {
                'locations': locations, 'costing': 'auto', 'verbose': True,
            })
            # Both directions of a street come back; always taking the same one keeps it one street.
            result += [sorted(found.get('edges') or [],
                              key=lambda edge: (round(edge['distance']), not edge['edge']['forward']))
                       for found in reply]
        return result

    def _fetch(self, url, body=None, refusal=None):
        request = urllib.request.Request(
            url, json.dumps(body).encode() if body else None,
            {'Content-Type': 'application/json', 'User-Agent': 'road-health-server/1.0'},
        )
        try:
            with urllib.request.urlopen(request, timeout=TIMEOUT_SECONDS) as reply:
                return json.load(reply)
        except urllib.error.HTTPError as error:
            logging.warning('Map service answered %s: %s', error.code, error.read()[:300])
            if refusal and error.code == 400:
                raise ApiError(404, refusal) from None
        except (OSError, ValueError):
            logging.exception('Map service failed')
        raise ApiError(502, "The map service isn't answering. Try again in a minute")

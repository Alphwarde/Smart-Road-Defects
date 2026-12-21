"""Smart Road server.

POST   /codes        email a 6-digit code                     {email}
POST   /codes/check  see if a code is right                   {email, code}
POST   /accounts     sign up, or reset a password             {email, code, password}
POST   /sessions     sign in                                  {email, password}
DELETE /sessions     sign out
GET    /profile      the driver's vehicles, details and totals
PUT    /profile      {vehicles: [{make, model, year}], current, passengers, daily_distance, city}
POST   /avoided      add to the potholes avoided              {count}
POST   /upload       a detection's readings or JPEG photo (needs a Detection-ID header)
GET    /potholes     every classified pothole (public)
POST   /places       search for a destination                 {query, near?}
POST   /routes       routes and the health of their roads     {from, to}
POST   /streets      streets with potholes in an area         {south, west, north, east}

Places are [latitude, longitude]. Road health is "good", "fair" or "poor".
Signing up and signing in return a token. Send it as "Authorization: Bearer <token>" with
everything that isn't about signing in or marked as public.
"""
import logging
import os

from flask import Flask, jsonify, request
from werkzeug.exceptions import HTTPException

import mailer
from accounts import Accounts
from database import Database
from detections import Detections, check_id, number
from errors import ApiError
from maps import MapService
from profiles import Profiles
from roads import Roads

DATA_DIR = os.environ.get('POTHOLE_DATA_DIR') or os.path.join(
    os.path.dirname(os.path.abspath(__file__)), 'data'
)


MAP_REQUESTS_PER_MINUTE = 60  # For each account.


def json_body():
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        raise ApiError(400, 'Expected a JSON object')
    return data


def bearer_token():
    scheme, _, token = request.headers.get('Authorization', '').partition(' ')
    if scheme.lower() != 'bearer' or not token:
        raise ApiError(401, 'Sign in first')
    return token


def place(value):
    if not isinstance(value, list) or len(value) != 2:
        raise ApiError(400, 'A place needs a latitude and a longitude')
    return number(value[0], 90), number(value[1], 180)


def create_app(data_dir=DATA_DIR, send_code=mailer.send_code, maps=None):
    app = Flask(__name__, static_folder=None)
    app.config['MAX_CONTENT_LENGTH'] = 20 * 1024 * 1024
    database = Database(data_dir)
    accounts = Accounts(database, send_code)
    detections = Detections(database)
    profiles = Profiles(database)
    maps = maps or MapService()
    roads = Roads(database, maps)

    def map_request():
        user_id = accounts.user_id_for(bearer_token())
        accounts.limit(f'maps:{user_id}', MAP_REQUESTS_PER_MINUTE, 60)
        return json_body()

    @app.errorhandler(ApiError)
    def api_error(error):
        return jsonify(message=error.message), error.status

    @app.errorhandler(HTTPException)
    def http_error(error):
        return jsonify(message=error.name), error.code

    @app.post('/codes')
    def request_code():
        try:
            accounts.request_code(json_body().get('email'), request.remote_addr)
        except OSError:  # Includes every smtplib error.
            logging.exception('Could not send a code')
            raise ApiError(502, "The email couldn't be sent. Try again in a minute") from None
        return jsonify({}), 202

    @app.post('/codes/check')
    def check_code():
        data = json_body()
        accounts.check_code(data.get('email'), data.get('code'))
        return jsonify({})

    @app.post('/accounts')
    def set_password():
        data = json_body()
        token = accounts.set_password(data.get('email'), data.get('code'), data.get('password'))
        return jsonify(token=token)

    @app.post('/sessions')
    def sign_in():
        data = json_body()
        token = accounts.sign_in(data.get('email'), data.get('password'), request.remote_addr)
        return jsonify(token=token)

    @app.delete('/sessions')
    def sign_out():
        accounts.sign_out(bearer_token())
        return jsonify({})

    @app.post('/upload')
    def upload():
        user_id = accounts.user_id_for(bearer_token())
        detection_id = check_id(request.headers.get('Detection-ID'))
        if request.mimetype == 'image/jpeg':
            detections.save_photo(detection_id, user_id, request.get_data())
        else:
            severity = detections.save_readings(detection_id, user_id, json_body())
            return jsonify(severity=severity)
        return jsonify({})

    @app.get('/profile')
    def profile():
        return jsonify(profiles.get(accounts.user_id_for(bearer_token())))

    @app.put('/profile')
    def save_profile():
        user_id = accounts.user_id_for(bearer_token())
        profiles.save(user_id, json_body())
        return jsonify(profiles.get(user_id))

    @app.post('/avoided')
    def add_avoided():
        user_id = accounts.user_id_for(bearer_token())
        profiles.add_avoided(user_id, json_body().get('count'))
        return jsonify(profiles.get(user_id))

    @app.get('/potholes')
    def potholes():
        return jsonify(potholes=detections.potholes())

    @app.post('/places')
    def places():
        data = map_request()
        query = data.get('query')
        if not isinstance(query, str) or not 1 <= len(query.strip()) <= 200:
            raise ApiError(400, 'Type a place to search for')
        near = place(data['near']) if data.get('near') else None
        return jsonify(places=maps.places(query.strip(), near))

    @app.post('/routes')
    def routes():
        data = map_request()
        return jsonify(routes=roads.routes(place(data.get('from')), place(data.get('to'))))

    @app.post('/streets')
    def streets():
        data = map_request()
        (south, west), (north, east) = place([data.get('south'), data.get('west')]), place(
            [data.get('north'), data.get('east')])
        return jsonify(streets=roads.streets(south, west, north, east))

    return app


if __name__ == '__main__':
    from waitress import serve

    logging.basicConfig(level=logging.INFO)
    serve(create_app(), host='0.0.0.0', port=8000, threads=8)

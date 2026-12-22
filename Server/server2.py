"""Smart Road server.

POST   /codes        email a 6-digit code                     {email}
POST   /codes/check  see if a code is right                   {email, code}
POST   /accounts     sign up, or reset a password             {email, code, password}
POST   /sessions     sign in                                  {email, password}
DELETE /sessions     sign out
GET    /profile      the driver's vehicles, details and totals
PUT    /profile      {vehicles: [{make, model, year}], current, passengers, daily_distance, city}
POST   /avoided      add to the potholes avoided              {count}
POST   /upload       a detection's readings or JPEG photo. Needs a Detection-ID header. With a photo,
                     Pothole-Spot says where the pothole is, as left,top,right,bottom,confidence
                     from 0 to 1, so that it can be checked
GET    /potholes     every confirmed pothole that isn't fixed (public)
POST   /places       search for a destination                 {query, near?}
POST   /routes       routes and the health of their roads     {from, to}
POST   /streets      streets with potholes in an area         {south, west, north, east}

For reviewers, who use the page at /admin:
GET    /reports              potholes with a status, and how many have each   ?status=new
PUT    /reports              review the reports of one pothole                {ids, from, status}
GET    /reports/<id>/photo   the photo, or with ?fixed=1 the one of its repair
PUT    /reports/<id>/photo   the JPEG photo of a repair
GET    /team                 who can review (admins only)
PUT    /team                 {email, role} (admins only)

Places are [latitude, longitude]. Road health is "good", "fair" or "poor".
Signing up and signing in return a token. Send it as "Authorization: Bearer <token>" with
everything that isn't about signing in or marked as public.
"""
import logging
import os

from flask import Flask, jsonify, request, send_file, send_from_directory
from werkzeug.exceptions import HTTPException

import mailer
from accounts import Accounts
from checker import check_photo
from database import Database
from detections import Detections, check_id, number, parse_spot
from errors import ApiError
from maps import MapService
from photos import clean_photo
from profiles import Profiles
from reports import Reports
from roads import Roads

DATA_DIR = os.environ.get('POTHOLE_DATA_DIR') or os.path.join(
    os.path.dirname(os.path.abspath(__file__)), 'data'
)
ADMIN_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'admin')

# For each account.
MAP_REQUESTS_PER_MINUTE = 60
UPLOADS_PER_MINUTE = 300  # The app sends up to 260 on a road full of potholes.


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


def create_app(data_dir=DATA_DIR, send_code=mailer.send_code, maps=None, clean=clean_photo,
               check=check_photo):
    app = Flask(__name__, static_folder=None)
    app.config['MAX_CONTENT_LENGTH'] = 20 * 1024 * 1024
    database = Database(data_dir)
    accounts = Accounts(database, send_code)
    detections = Detections(database, clean, check)
    profiles = Profiles(database)
    maps = maps or MapService()
    roads = Roads(database, maps)
    reports = Reports(database, roads, clean)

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
        accounts.limit(f'uploads:{user_id}', UPLOADS_PER_MINUTE, 60)
        detection_id = check_id(request.headers.get('Detection-ID'))
        if request.mimetype == 'image/jpeg':
            spot = parse_spot(request.headers.get('Pothole-Spot'))
            detections.save_photo(detection_id, user_id, request.get_data(), spot=spot)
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

    @app.get('/reports')
    def list_reports():
        accounts.reviewer_id_for(bearer_token())
        return jsonify(reports.list(request.args.get('status', 'new')))

    @app.put('/reports')
    def review():
        user_id = accounts.reviewer_id_for(bearer_token())
        data = json_body()
        reports.review(user_id, data.get('ids'), data.get('from'), data.get('status'))
        return jsonify({})

    @app.get('/reports/<report_id>/photo')
    def report_photo(report_id):
        accounts.reviewer_id_for(bearer_token())
        path = database.photo_path(check_id(report_id), fixed=request.args.get('fixed') == '1')
        if not os.path.exists(path):
            raise ApiError(404, 'There is no photo')
        return send_file(path, mimetype='image/jpeg', max_age=0)

    @app.put('/reports/<report_id>/photo')
    def save_fixed_photo(report_id):
        accounts.reviewer_id_for(bearer_token())
        reports.save_fixed_photo(check_id(report_id), request.get_data())
        return jsonify({})

    @app.get('/team')
    def team():
        accounts.reviewer_id_for(bearer_token(), admin=True)
        return jsonify(team=accounts.team())

    @app.put('/team')
    def set_role():
        user_id = accounts.reviewer_id_for(bearer_token(), admin=True)
        data = json_body()
        accounts.set_role(data.get('email'), data.get('role'), changed_by=user_id)
        return jsonify(team=accounts.team())

    @app.get('/admin/')
    @app.get('/admin/<path:name>')
    def admin_page(name='index.html'):
        response = send_from_directory(ADMIN_DIR, name)
        # The page holds a sign-in, so nothing from elsewhere may run in it or frame it.
        response.headers['Content-Security-Policy'] = (
            "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
            "img-src 'self' blob:; form-action 'none'; base-uri 'none'; frame-ancestors 'none'")
        response.headers['X-Content-Type-Options'] = 'nosniff'
        response.headers['Referrer-Policy'] = 'no-referrer'
        return response

    return app


if __name__ == '__main__':
    from waitress import serve

    logging.basicConfig(level=logging.INFO)
    serve(create_app(), host='0.0.0.0', port=8000, threads=8)

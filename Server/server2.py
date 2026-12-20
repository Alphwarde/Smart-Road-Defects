"""Smart Road server.

POST   /codes        email a 6-digit code                     {email}
POST   /codes/check  see if a code is right                   {email, code}
POST   /accounts     sign up, or reset a password             {email, code, password}
POST   /sessions     sign in                                  {email, password}
DELETE /sessions     sign out
POST   /upload       a detection's readings or JPEG photo (needs a Detection-ID header)
GET    /potholes     every classified pothole (public)

Signing up and signing in return a token. Signing out and uploading need it, sent as
"Authorization: Bearer <token>".
"""
import logging
import os

from flask import Flask, jsonify, request
from werkzeug.exceptions import HTTPException

import mailer
from accounts import Accounts
from database import Database
from detections import Detections, check_id
from errors import ApiError

DATA_DIR = os.environ.get('POTHOLE_DATA_DIR') or os.path.join(
    os.path.dirname(os.path.abspath(__file__)), 'data'
)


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


def create_app(data_dir=DATA_DIR, send_code=mailer.send_code):
    app = Flask(__name__, static_folder=None)
    app.config['MAX_CONTENT_LENGTH'] = 20 * 1024 * 1024
    database = Database(data_dir)
    accounts = Accounts(database, send_code)
    detections = Detections(database)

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
            detections.save_readings(detection_id, user_id, json_body())
        return jsonify({})

    @app.get('/potholes')
    def potholes():
        return jsonify(potholes=detections.potholes())

    return app


if __name__ == '__main__':
    from waitress import serve

    logging.basicConfig(level=logging.INFO)
    serve(create_app(), host='0.0.0.0', port=8000, threads=8)

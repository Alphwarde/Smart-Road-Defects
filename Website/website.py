import os

from flask import Flask, render_template

app = Flask(__name__)


@app.route('/')
def home():
    return render_template('index.html')


@app.route('/team')
def team():
    return render_template('team.html')


@app.route('/contact')
def contact():
    return render_template('contact.html')


if __name__ == '__main__':
    # The debugger lets visitors run code on this machine, so it is opt-in
    # and then only reachable from this machine.
    debug = os.environ.get('FLASK_DEBUG') == '1'
    app.run(host='127.0.0.1' if debug else '0.0.0.0', port=5000, debug=debug)

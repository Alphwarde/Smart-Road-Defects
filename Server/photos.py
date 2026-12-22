"""Makes photos safe to keep: people and vehicles are blurred, and hidden data is left out.

Whole vehicles are blurred, not only their plates, so this doesn't depend on what plates look like
in each country.
"""
import io
import os
import threading
import warnings

import numpy
from PIL import Image, ImageOps

from errors import ApiError

MODEL = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'people_and_vehicles.onnx')
MODEL_SIZE = 960
HIDDEN_CLASSES = [0, 2, 3, 5, 7]  # COCO's person, car, motorcycle, bus and truck.
CONFIDENCE = 0.2  # Low, because missing a face is worse than blurring too much.
MARGIN = 0.05  # Added around each box, as a share of its size.
BLOCKS = 10  # A blurred area keeps this many blocks of detail along its longer side.

MAX_SIDE = 1600  # Larger photos are shrunk to save space.
MAX_PIXELS = 60_000_000
QUALITY = 85

_models = {}
_lock = threading.Lock()


def load_model(path):
    with _lock:
        if path not in _models:
            import onnxruntime  # Only needed once a photo arrives.
            options = onnxruntime.SessionOptions()
            options.intra_op_num_threads = 1  # Leaves the server's other cores for requests.
            _models[path] = onnxruntime.InferenceSession(
                path, options, providers=['CPUExecutionProvider'])
        return _models[path]


def fit(image, size):
    """The image as a model's square input, and how much it was scaled to fit."""
    scale = size / max(image.size)
    small = image.resize([max(1, round(side * scale)) for side in image.size], Image.Resampling.BILINEAR)
    canvas = Image.new('RGB', (size, size), (114, 114, 114))
    canvas.paste(small)
    return numpy.asarray(canvas, numpy.float32).transpose(2, 0, 1)[None] / 255, scale


def find_people_and_vehicles(image):
    """Boxes as (left, top, right, bottom), in pixels."""
    pixels, scale = fit(image, MODEL_SIZE)
    [found] = load_model(MODEL).run(None, {'images': pixels})[0]
    found = found[:, found[[4 + index for index in HIDDEN_CLASSES]].max(axis=0) >= CONFIDENCE]
    x, y, width, height = found[:4] / scale
    return numpy.stack([x - width / 2, y - height / 2, x + width / 2, y + height / 2], axis=1).tolist()


def blur(image, box):
    left, top, right, bottom = box
    across, down = (right - left) * MARGIN, (bottom - top) * MARGIN
    area = (max(0, int(left - across)), max(0, int(top - down)),
            min(image.width, int(right + across) + 1), min(image.height, int(bottom + down) + 1))
    width, height = area[2] - area[0], area[3] - area[1]
    if width <= 0 or height <= 0:
        return
    block = max(width, height) / BLOCKS
    tiny = [max(1, round(width / block)), max(1, round(height / block))]
    # Averaging into a few blocks can't be undone, unlike a light blur.
    part = image.crop(area).resize(tiny, Image.Resampling.BOX)
    image.paste(part.resize((width, height), Image.Resampling.BICUBIC), area)


def open_photo(photo):
    """The JPEG as an upright image."""
    try:
        with warnings.catch_warnings():
            warnings.simplefilter('ignore', Image.DecompressionBombWarning)  # Checked below.
            image = Image.open(io.BytesIO(photo), formats=['JPEG'])
        if image.width * image.height > MAX_PIXELS:
            raise ApiError(400, 'The photo is too large')
        return ImageOps.exif_transpose(image).convert('RGB')
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        raise ApiError(400, 'The photo is not a JPEG') from None


def clean_photo(photo, find=find_people_and_vehicles):
    """The JPEG with people and vehicles blurred, upright, and without its place or camera."""
    image = open_photo(photo)
    image.thumbnail((MAX_SIDE, MAX_SIDE))
    original = image.copy()
    for box in find(original):
        blur(image, box)
    clean = io.BytesIO()
    image.save(clean, 'JPEG', quality=QUALITY)
    return clean.getvalue()

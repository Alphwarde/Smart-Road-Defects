"""The second look: heavier models check each pothole that a phone reports.

One searches the whole photo again, and the other looks closely at the spot the phone found. Their
opinions and the phone's are combined into the chance that the report is a real pothole.
"""
import math
import os
import threading

import numpy
from PIL import Image

from photos import fit, load_model, open_photo

FOLDER = os.path.dirname(os.path.abspath(__file__))
DETECTOR = os.path.join(FOLDER, 'pothole_detector.onnx')  # YOLO26s, trained like the phone's model.
CLOSEUP = os.path.join(FOLDER, 'pothole_closeup.onnx')  # DINOv2 ViT-B/14, trained to judge one spot.
DETECTOR_SIZE = 640
CLOSEUP_SIZE = 224
SURROUNDINGS = 2.5  # The close-up is this many times wider than the pothole, to show the road too.
SMALLEST_VIEW = 0.1  # Tiny potholes are treated as this share of the photo's width.
SAME_SPOT_OVERLAP = 0.3
LOWEST_CONFIDENCE = 0.01

# Fitted on 473 reports from RDD2022 photos that no model was trained on.
PHONE_WEIGHT, DETECTOR_WEIGHT, CLOSEUP_WEIGHT, BIAS = 0.423, 0.827, 0.565, 1.767

_lock = threading.Lock()  # One check at a time, so that a busy road can't use up the memory.


def _detector_opinion(image, box):
    """The detector's confidence in a pothole at the same spot, or 0 if it sees none there."""
    pixels, scale = fit(image, DETECTOR_SIZE)
    [found] = load_model(DETECTOR).run(None, {'images': pixels})[0]
    x, y, width, height, confidence = found[:, found[4] >= LOWEST_CONFIDENCE]
    left, top, right, bottom = numpy.multiply(box, [*image.size, *image.size]) * scale
    lefts, tops, rights, bottoms = x - width / 2, y - height / 2, x + width / 2, y + height / 2
    shared = (numpy.clip(numpy.minimum(right, rights) - numpy.maximum(left, lefts), 0, None)
              * numpy.clip(numpy.minimum(bottom, bottoms) - numpy.maximum(top, tops), 0, None))
    overlap = shared / ((right - left) * (bottom - top) + width * height - shared)
    across, down = (left + right) / 2, (top + bottom) / 2
    inside = (lefts <= across) & (across <= rights) & (tops <= down) & (down <= bottoms)
    return float(confidence[inside | (overlap >= SAME_SPOT_OVERLAP)].max(initial=0))


def _closeup_opinion(image, box):
    width, height = image.size
    left, top, right, bottom = numpy.multiply(box, [width, height, width, height])
    side = max(right - left, bottom - top, width * SMALLEST_VIEW) * SURROUNDINGS
    side = min(side, width, height)
    x = min(max((left + right - side) / 2, 0), width - side)
    y = min(max((top + bottom - side) / 2, 0), height - side)
    view = image.resize((CLOSEUP_SIZE, CLOSEUP_SIZE), Image.Resampling.BICUBIC, (x, y, x + side, y + side))
    pixels = numpy.asarray(view, numpy.float32).transpose(2, 0, 1) / 255
    # Judged as it is and mirrored, which steadies the answer.
    both = numpy.stack([pixels, pixels[:, :, ::-1]])
    return float(load_model(CLOSEUP).run(None, {'images': both})[0].mean())


def _log_odds(chance):
    chance = min(max(chance, 0.003), 0.997)
    return math.log(chance / (1 - chance))


def opinions(image, box, confidence):
    """What the phone, the detector and the close-up model think, as log-odds."""
    with _lock:
        return (_log_odds(confidence), _log_odds(_detector_opinion(image, box)),
                min(max(_closeup_opinion(image, box), -5.8), 5.8))


def check_photo(photo, box, confidence):
    """The chance (0 to 1) that this is a pothole. box is left, top, right, bottom as shares of the photo."""
    phone, detector, closeup = opinions(open_photo(photo), box, confidence)
    total = PHONE_WEIGHT * phone + DETECTOR_WEIGHT * detector + CLOSEUP_WEIGHT * closeup + BIAS
    return 1 / (1 + math.exp(-total))

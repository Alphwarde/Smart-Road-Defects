"""Measures a pothole model on labelled RDD2022 photos, prepared the way the app does it.

    python evaluate.py model.tflite India.zip Czech.zip

Every held-out photo with a pothole is used, plus up to the same number without one.
"""
import argparse
import io
import os
import zipfile

import numpy as np
from ai_edge_litert.interpreter import Interpreter
from PIL import Image

from rdd import choose

THRESHOLDS = (0.1, 0.15, 0.2, 0.25, 0.3, 0.4, 0.5)  # The app uses the one in YoloOutputParser.kt.
APP_OVERLAP = 0.5  # Matches YoloOutputParser.kt.
LOWEST_CONFIDENCE = 0.01
MATCH_OVERLAP = 0.5  # How well a found box must fit a labelled one to count.


def overlaps(box, others):
    """Intersection over union of one box with many."""
    width = np.minimum(box[2], others[:, 2]) - np.maximum(box[0], others[:, 0])
    height = np.minimum(box[3], others[:, 3]) - np.maximum(box[1], others[:, 1])
    shared = np.clip(width, 0, None) * np.clip(height, 0, None)
    areas = (others[:, 2] - others[:, 0]) * (others[:, 3] - others[:, 1])
    return shared / ((box[2] - box[0]) * (box[3] - box[1]) + areas - shared)


class Model:
    def __init__(self, path):
        self.interpreter = Interpreter(path, num_threads=os.cpu_count())
        self.interpreter.allocate_tensors()
        self.input = self.interpreter.get_input_details()[0]
        self.output = self.interpreter.get_output_details()[0]

    def run(self, photo):
        """Returns rows of x1, y1, x2, y2, confidence before any filtering by the app."""
        _, *shape = self.input['shape']
        channels_first = shape[0] == 3
        height, width = shape[1:] if channels_first else shape[:2]
        photo = photo.convert('RGB').resize((width, height), Image.Resampling.NEAREST)
        values = np.asarray(photo, np.float32) / 255
        if channels_first:
            values = values.transpose(2, 0, 1)
        self.interpreter.set_tensor(self.input['index'], np.ascontiguousarray(values)[None])
        self.interpreter.invoke()
        cx, cy, w, h, score = self.interpreter.get_tensor(self.output['index'])[0][:5]
        rows = np.stack([cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, score], axis=1)
        return rows[score > LOWEST_CONFIDENCE]


def filter_boxes(rows):
    rows = rows[(rows[:, :2] >= 0).all(axis=1) & (rows[:, 2:4] <= 1).all(axis=1)]
    rows = rows[np.argsort(-rows[:, 4])]
    kept = []
    while len(rows):
        kept.append(rows[0])
        rows = rows[1:][overlaps(rows[0], rows[1:]) < APP_OVERLAP]
    return np.array(kept).reshape(-1, 5)


def match(found, labelled):
    """Says which found boxes are right. Each labelled pothole can only be found once."""
    free = np.ones(len(labelled), bool)
    right = []
    for row in found:
        scores = overlaps(row, labelled) * free if len(labelled) else np.zeros(1)
        best = scores.argmax()
        right.append(scores[best] >= MATCH_OVERLAP)
        if right[-1]:
            free[best] = False
    return np.array(right, bool)


def average_precision(confidence, right, total):
    right = right[np.argsort(-confidence)]
    hits = right.cumsum()
    precision = hits / np.arange(1, len(right) + 1)
    precision = np.maximum.accumulate(precision[::-1])[::-1]
    return float((precision * right).sum() / total)


def roughly_found(found, labelled):
    """How many labelled potholes have the centre of a found box inside them."""
    centres = (found[:, None, :2] + found[:, None, 2:4]) / 2
    inside = (centres >= labelled[None, :, :2]) & (centres <= labelled[None, :, 2:])
    return inside.all(axis=2).any(axis=0).sum()


def report(results):
    confidence = np.concatenate([found[:, 4] for found, _, _ in results])
    right = np.concatenate([right for _, right, _ in results])
    total = sum(len(labelled) for _, _, labelled in results)
    best = np.array([found[:, 4].max(initial=0) for found, _, _ in results])
    has_pothole = np.array([len(labelled) > 0 for _, _, labelled in results])
    print(f'  {total} potholes, AP50 {average_precision(confidence, right, total):.3f}')
    print('  confidence   found  roughly found  reports right  alarms on photos with / without')
    for threshold in THRESHOLDS:
        used = confidence > threshold
        hits = (right & used).sum()
        rough = sum(roughly_found(found[found[:, 4] > threshold], labelled)
                    for found, _, labelled in results)
        print(f'  {threshold:10.2f}  {hits / total:6.1%}  {rough / total:13.1%}'
              f'  {hits / max(used.sum(), 1):13.1%}  {(best[has_pothole] > threshold).mean():21.1%}'
              f' / {(best[~has_pothole] > threshold).mean():.1%}')


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('model')
    parser.add_argument('zips', nargs='+')
    parser.add_argument('--all', action='store_true', help='also use the photos kept for training')
    args = parser.parse_args()

    model = Model(args.model)
    everything = []
    for path in args.zips:
        with zipfile.ZipFile(path) as archive:
            splits = {'test', 'val', 'train'} if args.all else {'test'}
            potholes, clear = choose(archive, splits)
            results = []
            for name, labelled in potholes + clear:
                found = filter_boxes(model.run(Image.open(io.BytesIO(archive.read(name)))))
                results.append((found, match(found, labelled), labelled))
        print(f'\n{os.path.basename(path)}: {len(potholes)} photos with potholes, {len(clear)} without')
        report(results)
        everything += results
    if len(args.zips) > 1:
        print('\nAll together')
        report(everything)


if __name__ == '__main__':
    main()

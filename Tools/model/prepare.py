"""Turns RDD2022 country zips into a YOLO training folder, leaving the test photos out.

    python prepare.py folder India.zip Czech.zip Japan.zip United_States.zip
"""
import io
import os
import sys
import zipfile

import numpy as np
from PIL import Image

from rdd import choose

SIZE = 640
CLEAR_PER_POTHOLE = 1.5  # Roads without potholes teach the model what not to report.


def save(archive, name, boxes, folder, split):
    stem = os.path.splitext(os.path.basename(name))[0]
    photo = Image.open(io.BytesIO(archive.read(name))).convert('RGB')
    photo.thumbnail((SIZE, SIZE))
    photo.save(os.path.join(folder, 'images', split, stem + '.jpg'), quality=92)
    boxes = np.clip(boxes, 0, 1)
    centres, sizes = (boxes[:, :2] + boxes[:, 2:]) / 2, boxes[:, 2:] - boxes[:, :2]
    with open(os.path.join(folder, 'labels', split, stem + '.txt'), 'w') as file:
        for row in np.hstack([centres, sizes]):
            file.write('0 ' + ' '.join(f'{value:.6f}' for value in row) + '\n')


def main(folder, *zips):
    for split in ('train', 'val'):
        for kind in ('images', 'labels'):
            os.makedirs(os.path.join(folder, kind, split), exist_ok=True)
        for path in zips:
            with zipfile.ZipFile(path) as archive:
                potholes, clear = choose(archive, {split}, CLEAR_PER_POTHOLE)
                for name, boxes in potholes + clear:
                    save(archive, name, boxes, folder, split)
            print(f'{split} {os.path.basename(path)}: {len(potholes)} with potholes, {len(clear)} without')
    with open(os.path.join(folder, 'data.yaml'), 'w') as file:
        file.write(f'path: {os.path.abspath(folder)}\ntrain: images/train\nval: images/val\nnames: [Pothole]\n')


if __name__ == '__main__':
    main(*sys.argv[1:])

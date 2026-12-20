"""Reads pothole labels from the country zips inside RDD2022.

The archive is at https://doi.org/10.6084/m9.figshare.21431547
"""
import random
import re
import xml.etree.ElementTree as ET

import numpy as np

POTHOLE = 'D40'
STRETCH = 50  # Neighbouring photos often show the same road, so they stay together.


def split_of(photo):
    """'test' (20%), 'val' (10%) or 'train'. Always the same for the same photo."""
    number = int(re.search(r'(\d+)\.jpg$', photo).group(1))
    return {0: 'test', 5: 'test', 2: 'val'}.get(number // STRETCH % 10, 'train')


def read_labels(archive):
    """Yields each labelled photo's path and its pothole boxes, as fractions of the photo."""
    for name in sorted(archive.namelist()):
        if not name.endswith('.xml'):
            continue
        root = ET.fromstring(archive.read(name))
        size = [float(root.findtext(f'size/{side}')) for side in ('width', 'height')] * 2
        boxes = [
            [float(item.findtext(f'bndbox/{edge}')) for edge in ('xmin', 'ymin', 'xmax', 'ymax')]
            for item in root.iter('object') if item.findtext('name') == POTHOLE
        ]
        photo = name.replace('annotations/xmls', 'images').replace('.xml', '.jpg')
        yield photo, np.array(boxes).reshape(-1, 4) / size


def choose(archive, splits, clear_per_pothole=1):
    """Returns every photo with a pothole in these splits, then a fixed choice of clear ones."""
    photos = [photo for photo in read_labels(archive) if split_of(photo[0]) in splits]
    random.Random(0).shuffle(photos)
    potholes = [photo for photo in photos if len(photo[1])]
    clear = [photo for photo in photos if not len(photo[1])]
    return potholes, clear[:int(len(potholes) * clear_per_pothole)]

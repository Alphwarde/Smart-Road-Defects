"""Distances and lines on the map. Points are (latitude, longitude), and lengths are in metres."""
import math
from itertools import accumulate, pairwise

DEGREE_METERS = 111_195


def offset(origin, point):
    """Metres east and north. Accurate enough over the short distances used here."""
    return ((point[1] - origin[1]) * DEGREE_METERS * math.cos(math.radians(origin[0])),
            (point[0] - origin[0]) * DEGREE_METERS)


def distance(a, b):
    return math.hypot(*offset(a, b))


def ahead(before, point, meters):
    """A point further along the line from one point through another."""
    share = meters / (distance(before, point) or 1)
    return (point[0] + share * (point[0] - before[0]), point[1] + share * (point[1] - before[1]))


def distances_along(line):
    return list(accumulate((distance(a, b) for a, b in pairwise(line)), initial=0.0))


def nearest(point, line, along):
    """How far the point is from the line, and how far along the line that is."""
    best = (math.inf, 0.0)
    for index, (a, b) in enumerate(pairwise(line)):
        (ax, ay), (bx, by) = offset(point, a), offset(point, b)
        dx, dy = bx - ax, by - ay
        squared = dx * dx + dy * dy
        share = min(max(-(ax * dx + ay * dy) / squared, 0), 1) if squared else 0
        away = math.hypot(ax + share * dx, ay + share * dy)
        if away < best[0]:
            best = (away, along[index] + share * (along[index + 1] - along[index]))
    return best


def cut(line, along, count):
    """Splits a line into equally long sections that share their end points."""
    step = along[-1] / count
    sections, current, border = [], [line[0]], 1
    for (a, b), (start, end) in zip(pairwise(line), pairwise(along)):
        while border < count and end >= border * step:
            share = (border * step - start) / (end - start)
            middle = (a[0] + share * (b[0] - a[0]), a[1] + share * (b[1] - a[1]))
            sections.append(current + [middle])
            current = [middle]
            border += 1
        current.append(b)
    return sections + [current]


def decode(shape):
    """Unpacks an encoded polyline with six decimals into (latitude, longitude) points."""
    points, position, latitude, longitude = [], 0, 0, 0
    while position < len(shape):
        changes = []
        for _ in range(2):
            value = shift = 0
            while True:
                part = ord(shape[position]) - 63
                position += 1
                value |= (part & 31) << shift
                shift += 5
                if part < 32:
                    break
            changes.append(~(value >> 1) if value & 1 else value >> 1)
        latitude += changes[0]
        longitude += changes[1]
        points.append((latitude / 1e6, longitude / 1e6))
    return points

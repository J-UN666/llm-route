#!/usr/bin/env python3
"""Extract the Chengdu overview from OpenFreeMap. Requires curl and mapbox-vector-tile."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import math
from pathlib import Path
import subprocess

from mapbox_vector_tile import decode
from shapely.geometry import box, shape
from shapely.ops import linemerge


ZOOM = 10
TILES = [(x, y) for x in range(806, 810) for y in range(419, 422)]
DESTINATION = Path(__file__).resolve().parents[1] / 'web/data/chengdu-basemap.json'
TILEJSON = 'https://tiles.openfreemap.org/planet'
COORDINATE_ORIGIN = (103, 30)
COORDINATE_PRECISION = 100_000


def fetch(url):
    return subprocess.run(
        ['curl', '--fail', '--silent', '--show-error', '--compressed', '--retry', '2', '--max-time', '20', url],
        check=True, capture_output=True,
    ).stdout


def unproject(x, y, tile, extent):
    world_size = 2 ** ZOOM
    lon = (tile[0] + x / extent) / world_size * 360 - 180
    lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (tile[1] + y / extent) / world_size))))
    return [round(lon, 5), round(lat, 5)]


def clipped_lines(geometry, extent):
    clipped = shape(geometry).intersection(box(0, 0, extent, extent)).simplify(2)
    lines = clipped.geoms if hasattr(clipped, 'geoms') else [clipped]
    return [line.coords for line in lines if line.geom_type == 'LineString' and not line.is_empty]


def read_tile(template, tile):
    layers = decode(fetch(template.format(z=ZOOM, x=tile[0], y=tile[1])),
                    default_options={'y_coord_down': True})
    data = {'expressways': [], 'roads': [], 'waterways': [], 'labels': []}
    for name in ('transportation', 'waterway'):
        layer = layers.get(name, {})
        for feature in layer.get('features', []):
            props = feature['properties']
            kind = props.get('class')
            if name == 'waterway':
                target = 'waterways'
            elif props.get('ramp'):
                continue
            elif kind in ('motorway', 'trunk'):
                target = 'expressways'
            elif kind in ('primary', 'secondary'):
                target = 'roads'
            else:
                continue
            extent = layer['extent']
            for coords in clipped_lines(feature['geometry'], extent):
                data[target].append([unproject(x, y, tile, extent) for x, y in coords])

    layer = layers.get('place', {})
    for feature in layer.get('features', []):
        props, geometry = feature['properties'], feature['geometry']
        kind = props.get('class')
        label = props.get('name:zh-Hans') or props.get('name:zh') or props.get('name')
        if kind not in ('city', 'town') or not label or geometry['type'] != 'Point':
            continue
        x, y = geometry['coordinates']
        extent = layer['extent']
        if 0 <= x < extent and 0 <= y < extent:
            data['labels'].append([label, *unproject(x, y, tile, extent), int(props.get('rank', 20))])
    return data


def encode_lines(paths, minimum_length):
    merged = linemerge(paths)
    lines = merged.geoms if hasattr(merged, 'geoms') else [merged]
    encoded = []
    for line in lines:
        if line.length < minimum_length:
            continue
        prev_x, prev_y = [value * COORDINATE_PRECISION for value in COORDINATE_ORIGIN]
        values = []
        for lon, lat in line.simplify(0.00045).coords:
            x, y = round(lon * COORDINATE_PRECISION), round(lat * COORDINATE_PRECISION)
            values.extend((x - prev_x, y - prev_y))
            prev_x, prev_y = x, y
        encoded.append(values)
    return encoded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tile-template', help='Versioned OpenFreeMap tile URL template')
    args = parser.parse_args()
    template = args.tile_template or json.loads(fetch(TILEJSON))['tiles'][0]
    with ThreadPoolExecutor(max_workers=3) as pool:
        tiles = list(pool.map(lambda tile: read_tile(template, tile), TILES))
    result = {name: [item for tile in tiles for item in tile[name]] for name in tiles[0]}
    result['labels'].sort(key=lambda label: (label[3], label[0]))
    for name, limit in [('roads', 0.0015), ('expressways', 0.001), ('waterways', 0.001)]:
        result[name] = encode_lines(result[name], limit)
    result.update(source=template, zoom=ZOOM, coordinateSystem='WGS84', origin=COORDINATE_ORIGIN,
                  precision=COORDINATE_PRECISION,
                  attribution='OpenFreeMap / © OpenMapTiles / © OpenStreetMap contributors (ODbL)')
    if not all(result[name] for name in tiles[0]):
        raise RuntimeError('An expected map layer was empty')
    DESTINATION.parent.mkdir(parents=True, exist_ok=True)
    DESTINATION.write_text(json.dumps(result, ensure_ascii=False, separators=(',', ':')) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()

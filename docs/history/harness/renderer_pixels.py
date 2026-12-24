"""Read --all-effects folders and emit RGB differences. Requires Pillow.

For exact verification use report.py --exact separately. Alpha-only differences
are retained there. Menu captures use a live clock, so they are reviewed
separately from the deterministic camera probes.
"""
import csv
import sys
from pathlib import Path
from PIL import Image, ImageChops


def load(folder, name):
    if name.endswith('.rgba'):
        return Image.frombytes('RGBA', (854, 480), (folder/name).read_bytes(), 'raw', 'RGBA', 0, -1).convert('RGB')
    with Image.open(folder/name) as image:
        return image.convert('RGB')


def compare(a, b):
    if a.size != b.size:
        raise ValueError('Mismatched dimensions')
    r, g, blue = ImageChops.difference(a, b).split()
    h = ImageChops.lighter(ImageChops.lighter(r, g), blue).histogram()
    return [sum(h), sum(h[1:]), sum(h[2:]), sum(h[9:]), sum(h[41:]),
            round(sum(i*n for i, n in enumerate(h))/sum(h), 6)]


def captures(hud=False):
    yield 'scene.png'
    for i in range(0, 360, 45):
        yield f'angle-{i}.png'
    for tag, count in [('pad', 6), ('photo', 11), ('weather-view', 4)]:
        for i in range(count):
            yield f'{tag}-{i}.png'
    if hud:
        for i in range(7):
            yield f'hud-live-{i}.png'
    for i in range(1, 49):
        yield f'pan-{i}.rgba'


def main(a, b):
    writer = csv.writer(sys.stdout, lineterminator='\n')
    writer.writerow(['frame', 'pixels', 'changed_rgb', 'delta_gt1', 'delta_gt8', 'delta_gt40', 'mean_max_channel_delta'])
    hud=any(next(folder.glob('hud-live-*.png'),None) is not None for folder in (a,b))
    names=list(captures(hud))
    if any(next(folder.glob('font-pages-*.png'),None) is not None for folder in (a,b)):
        names.extend(['font-pages-0.png','font-pages-1.png'])
    for name in names:
        writer.writerow([name, *compare(load(a, name), load(b, name))])
    # The live atlas contains clock-driven cells. Never compare an animated
    # texture at an unrelated instant in another JVM.
    for side,folder in [('a',a),('b',b)]:
        if (folder/'hud-atlas.png').exists() or (folder/'hud-atlas-reference.png').exists():
            writer.writerow(['hud-atlas-'+side, *compare(load(folder,'hud-atlas-reference.png'),
                                                           load(folder,'hud-atlas.png'))])


if __name__ == '__main__':
    main(*map(Path, sys.argv[1:]))

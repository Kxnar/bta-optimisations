#!/usr/bin/env python3
"""Summarise fresh-process pairs, rejecting incomplete or mismatched runs."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
from statistics import median


def read_run(folder):
    meta = json.loads((folder/'run.json').read_text())
    log = (folder/'game.log').read_text(errors='replace')
    if 'Minecraft has crashed' in log or 'Shutting Down' not in log:
        raise ValueError(f'Unclean exit: {folder}')
    frames = list(map(int, (folder/'frames.txt').read_text().splitlines()))
    end = re.search(r'FIXTURE complete frames=(\d+) quiet=(\d+)', log)
    expected = (2*meta['rd'] + 3)**2
    if not end or len(frames) != int(end[1]) or int(end[2]) != 180 or (
            f'FIXTURE drained Loaded: {expected}, Queued: 0, Undecorated: 0' not in log):
        raise ValueError(f'Backlog or wrong footprint: {folder}')
    if meta['enabled'] != ('class dev.kxnar.bta.DirtyList' in log and
                           'dev.kxnar.bta.Requests save=dev.kxnar.bta.SaveQueue' in log):
        raise ValueError(f'Wrong patch state: {folder}')
    capture = folder/'capture/manifest.json'
    if capture.exists():
        r = json.loads(capture.read_text())
        if not (r['buffer_complete'] and r['export_reached_shutdown_hook'] and not r['rebuild_overlap']
                and r['rebuild_entries'] == r['rebuild_calls_returned'] and r['rebuild_true']):
            raise ValueError(f'Invalid capture: {folder}')
    # First of 180 consecutive clean samples. Skip first 120 frames for the streaming tail only.
    elapsed = frames[-180]
    samples = sorted((b-a)/1e6 for a, b in zip(frames[119:-180], frames[120:-179]))
    values = dict(title_ms=int(re.search(r'FIXTURE title ms=(\d+)', log)[1]),
                  drain_ms=elapsed/1e6, p99_ms=samples[math.ceil(.99*len(samples))-1],
                  settled_fps=179e9/(frames[-1]-elapsed), main_MB=int(re.search(
                      r'FIXTURE threadBytes=(\d+)', log)[1])/1e6, process_s=meta['elapsed'])
    return meta, values


def compare(paths):
    rows = [read_run(folder) for folder in paths]
    if len(rows) % 2 or not rows:
        raise ValueError('Need complete pairs')
    mods = set()
    controls = set()
    for m, v in rows:
        deps = m['hashes'].copy()
        if m['enabled']:
            name, = [name for name in deps if name.startswith('bta-optimisations-')]
            mods.add(deps.pop(name))
        if m.get('verify'):
            raise ValueError('Verification runs include extra work')
        controls.add((tuple(sorted(deps.items())), m['rd'], bool(m['source']), m.get('overworld')))
    if len(mods) != 1 or len(controls) != 1:
        raise ValueError('Mixed builds or workloads')
    pairs = []
    print('artifact', mods.pop())
    print('variant,' + ','.join(rows[0][1]))
    for m, v in rows:
        print(('B' if m['enabled'] else 'A') + ',' + ','.join(f'{x:.4f}' for x in v.values()))
    for i in range(0, len(rows), 2):
        a, b = sorted(rows[i:i+2], key=lambda row: row[0]['enabled'])
        if a[0]['enabled'] or not b[0]['enabled']:
            raise ValueError('Expected AB or BA')
        pairs.append((a[1], b[1]))
    for key in rows[0][1]:
        diffs = [100*(b[key]/a[key]-1) for a,b in pairs]
        print(f'{key}: {median(a[key] for a,b in pairs):.3f} -> {median(b[key] for a,b in pairs):.3f}, '
              f'paired {median(diffs):+.2f}% [{min(diffs):+.2f}, {max(diffs):+.2f}]')


def exact(control, mod):
    variants = []
    settings = set()
    for folder in (control, mod):
        meta, _ = read_run(folder)
        hashes = {k:v for k,v in meta['hashes'].items() if not k.startswith('bta-optimisations-')}
        settings.add((meta['rd'], tuple(sorted(hashes.items()))))
        if not meta.get('verify') or meta.get('source'):
            raise ValueError('Expected fresh verification runs')
        variants.append(meta['enabled'])
    if set(variants) != {True, False} or len(settings) != 1:
        raise ValueError('Expected a control and a modded build with identical dependencies and distance')

    def digests(folder):
        log = (folder/'game.log').read_text(errors='replace')
        records = re.findall(r'CHECK ([\w-]+) ([0-9a-f]{64})', log)
        labels = {key.split('-')[0] for key, _ in records}
        required = {'atlas', 'region', 'terrain', 'columns', 'vbo', 'seams', 'biomes', 'sound', 'ticks',
                    'readers', 'entities', 'craft', 'uploads'}
        if required - labels or 'FIXTURE complete' not in log or 'Shutting Down' not in log:
            raise ValueError(f'Missing comparison probes or unclean exit: {required - labels}')
        atlases = [v for k,v in records if k.startswith('atlas-')]
        if len(atlases) != 2 or atlases[0] != atlases[1]:
            raise ValueError('Atlas changed across restitch')
        records.append(('scene', hashlib.sha256((folder/'scene.png').read_bytes()).hexdigest()))
        return records
    a, b = digests(control), digests(mod)
    for label, value in a:
        print(label, value, 'pass' if (label, value) in b else 'DIFFERENT')
    if a != b:
        raise SystemExit('Exact comparison failed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('log', type=Path, help='redirected stdout of run.py')
    parser.add_argument('--exact', action='store_true')
    args = parser.parse_args()
    paths = [Path(line) for line in args.log.read_text().splitlines() if line.startswith('/')]
    if args.exact:
        exact(*paths)
    else:
        compare(paths)

#!/usr/bin/env python3
"""Linux sidecar for run.py. No JVM flags or in-game sampling."""
import argparse
import csv
from pathlib import Path
import subprocess
import sys
import time

from build import OUT


def temperature_sensor():
    for name in sorted(Path('/sys/class/hwmon').glob('hwmon*/name')):
        try:
            if name.read_text().strip() == 'k10temp':
                return name.with_name('temp1_input')
        except OSError:
            continue


def sample(pid, sensor):
    base = Path('/proc') / pid
    if (base / 'comm').read_text().strip() != 'java':
        return
    folder = (base / 'cwd').resolve(strict=True)
    if (folder.parent != OUT or not folder.name.startswith(('base-', 'mod-'))
            or not (folder / '.fixture').is_file()):
        return
    rss = {}
    for line in (base / 'status').read_text().splitlines():
        key, _, rest = line.partition(':')
        if key in ('VmRSS', 'VmHWM'):
            rss[key] = int(rest.split()[0])
    if len(rss) != 2:
        return
    tctl = ''
    if sensor:
        try:
            tctl = int(sensor.read_text()) / 1000
        except (ValueError, OSError):
            pass
    return folder, rss['VmRSS'], rss['VmHWM'], tctl


def record(output, command):
    sensor = temperature_sensor()
    writer = csv.writer(output)
    writer.writerow(['folder', 'seconds', 'tctl_c', 'jvm_rss_kib', 'jvm_hwm_kib'])
    starts = {}
    with subprocess.Popen(command) as process:
        children = Path(f'/proc/{process.pid}/task/{process.pid}/children')
        while process.poll() is None:
            try:
                for pid in children.read_text().split():
                    point = sample(pid, sensor)
                    if not point:
                        continue
                    folder, rss, peak, tctl = point
                    now = time.monotonic()
                    elapsed = now - starts.setdefault(folder, now)
                    writer.writerow([folder.name, round(elapsed, 3), tctl, rss, peak])
                    output.flush()
            except (FileNotFoundError, ProcessLookupError):
                pass  # JVM exited during a sample.
            time.sleep(0.5)
    return process.returncode


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('samples', type=Path)
    parser.add_argument('command', nargs=argparse.REMAINDER, help='taskset -c 0,2,4,6 python3 run.py ...')
    args = parser.parse_args()
    if not args.command:
        parser.error('Provide the direct run.py command')
    with args.samples.open('x', newline='') as output:
        sys.exit(record(output, args.command))

#!/usr/bin/env python3
"""Plays the game for about three minutes and checks that it still does the same as BTA. ./gradlew testGame runs this.

  vulkan   Loads, flies, jumps, quits and comes back. Meanwhile the mod works out everything twice, in its own way and
           in BTA's, and stops at the first difference.
  opengl   The same path with the other renderer and without the second calculation, as players have it.
  portal   Checks that a block lookup during Nether travel does not move the source view.
  menus, menus-opengl
           Opens the debug screen, the inventory, the guidebook and so on, which must not crash.
  day, dusk, night
           Pictures with and without the shortcuts of the Vulkan renderer, which have to be the same, except for a few
           pixels at the edges of blocks.

  check.py vulkan day      only these two
"""
import os
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from project import OUT, ROOT, WINDOWS, Game, gradle

PATH = '--rd 8 --warm 3 --still 1 --fly 3 --jumps 1 --reopen 1'
MENUS = '--rd 6 --warm 2 --tour'
# The name of a new piece of music slides into the picture.
PICTURES = '--rd 10 --warm 3 --pairs 8 --option sound.music=0.0 --option musicToasts=false'
CHECKS = {
    'vulkan': ('vk', PATH + ' --furnaces 20 --flag=-Dbtaopt.audit=true'),
    'opengl': ('gl', PATH),
    'portal': ('vk', '--rd 8 --dim 1 --warm 1 --still 0 --fly 0 --jumps 0 --flag=-Dbench.portalReturn=true'),
    'menus': ('vk', MENUS + ' --flag=-Dbtaopt.audit=true'),
    'menus-opengl': ('gl', MENUS),
    'day': ('vk', PICTURES + ' --time 1000'),
    'dusk': ('vk', PICTURES + ' --time 12800'),
    'night': ('vk', PICTURES + ' --time 18000'),
}
# On Windows bench.py holds an exclusive lock, even for shared checks.
AT_ONCE = 1 if WINDOWS else max(1, min(3, (os.cpu_count() or 1)//5))


def run(name):
    renderer, options = CHECKS[name]
    start = time.time()
    output = OUT/f'check-{name}.log'
    with output.open('w') as out:
        status = subprocess.run(
            [sys.executable, str(ROOT/'tools/bench.py'), f'{Game().mod}:{renderer}', *options.split(),
             '--shared', '--title', '1', '--size', '1280x720'], stdout=out, stderr=subprocess.STDOUT).returncode
    print(f'{name}: {"passed" if status == 0 else "FAILED"} after {time.time()-start:.0f} s, {output}', flush=True)
    if status:
        print('   ', '\n    '.join(output.read_text().splitlines()[-5:]), flush=True)
    return status == 0


def main():
    names = sys.argv[1:] or list(CHECKS)
    if not set(names) <= set(CHECKS):
        raise SystemExit(__doc__)
    if 'BENCH_IS_BUILT' not in os.environ:
        gradle('jar', 'benchJar', 'describeGame')
        os.environ['BENCH_IS_BUILT'] = 'yes'
    with ThreadPoolExecutor(AT_ONCE) as pool:
        passed = list(pool.map(run, names))
    raise SystemExit(0 if all(passed) else 1)


if __name__ == '__main__':
    main()

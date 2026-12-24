#!/usr/bin/env python3
"""Plays with Better With Backpacks in several clients, and compares what happens with the first one.

  play.py stock now.jar:gl now.jar:vk --mod btabackpacks-1.2.0-8.0.jar --mod halplibe-6.2.0+8.0.1.jar

Every client plays the same scripts, see src/bench/java/bench/Play.java, with a scripted keyboard and mouse. The clients
then open each other's saves. With --server, they also join a server, which gets the same mods.
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import NamedTuple
from bench import VULKAN_END, VULKAN_START, launch, parser, run_on_private_desktop, split_client
from project import OUT, ROOT

PORT = 25699
# What the script on the server waits for: names and amounts.
GIFTS = [
    ('betterwithbackpacks:item/backpack_diamond', 1),
    ('minecraft:block/stone', 64),
    ('minecraft:item/food_apple', 1),
    ('minecraft:item/coal', 33)]
SERVER_PROPERTIES = f"""\
server-ip=127.0.0.1
server-port={PORT}
online-mode=false
view-distance=4
level-seed=12345
spawn-monsters=false
spawn-animals=false
level-name=play
"""
# Out of 255. Smaller differences of a colour are not visible.
VISIBLE = 12


class Run(NamedTuple):
    folder: Path
    steps: list      # what Play.java printed about the player after each step
    pictures: dict   # name: file


# ---- The server.

def serve(folder, command):
    """Starts a server and then the client, and gives things to the player. Both are in the client's own network."""
    subprocess.run(['ip', 'link', 'set', 'lo', 'up'], check=True)
    log = Path(folder)/'server.log'
    with log.open('w') as out:
        server = subprocess.Popen(
            ['java', '-Xmx768M', '-Djava.awt.headless=true', '-jar', 'fabric-server-launch.jar', 'nogui'],
            cwd=folder, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT, text=True)
    try:
        for _ in range(600):
            if 'For help, type' in log.read_text(errors='replace') or server.poll() is not None:
                break
            time.sleep(.1)
        client = subprocess.Popen(command)
        has_given = False
        while client.poll() is None:
            if not has_given and 'SERVER ready' in Path('game.log').read_text(errors='replace'):
                has_given = True
                for name, amount in GIFTS:
                    server.stdin.write(f'give Bench {name} {amount}\n')
                server.stdin.flush()
            time.sleep(.1)
        return client.returncode
    finally:
        if server.poll() is None:
            server.communicate('stop\n', timeout=60)


def server_folder(source, mods):
    folder = Path(tempfile.mkdtemp(prefix='server-', dir=OUT))
    shutil.copytree(source, folder, dirs_exist_ok=True)
    (folder/'mods').mkdir(exist_ok=True)
    for mod in mods:
        shutil.copyfile(mod, folder/'mods'/Path(mod).name)
    (folder/'server.properties').write_text(SERVER_PROPERTIES)
    return folder


# ---- One script in one client.

def printed(text, kind):
    """What follows this word in the lines that begin with it."""
    return re.findall(rf'(?m)^(?:.*STDOUT\]: )?{kind} (.*)$', text)


def play(args, failed, script, client, save=None):
    args = argparse.Namespace(**vars(args))
    args.play, args.open, args.port = script, save, PORT
    wrap = ()
    if script == 'server':
        folder = server_folder(args.server, args.mod)
        wrap = (sys.executable, str(ROOT/'tools/play.py'), '--serve', str(folder))
    start = time.time()
    folder, text, status = launch(client, args, wrap)
    seconds = time.time()-start

    if status or 'BENCH complete' not in text:
        failed.append(f'{script} {client}: exit {status}, {folder}/game.log')
    renderer = split_client(client)[1]
    wants_vulkan, wants_opengl = renderer == 'vk', renderer == 'gl' or client == 'stock'
    if wants_vulkan and not re.search(VULKAN_END, text) or wants_opengl and VULKAN_START in text:
        failed.append(f'{script} {client}: wrong renderer, {folder}/game.log')

    for line in text.splitlines():
        if '[BTA Optimisations]' in line:
            print(f'{script} {client}: {line.strip()}', flush=True)
    result = Run(folder, printed(text, 'PLAY'),
                 {name: folder/'screenshots'/file for name, file in map(str.split, printed(text, 'SHOT'))})
    summary = f'{script} {client}: {len(result.steps)} steps in {seconds:.0f} s'
    if repeated := len(printed(text, 'AGAIN')):
        summary += f', {repeated} clicks repeated'
    print(f'{summary}, {folder}', flush=True)
    return result


# ---- Comparing them.

def compare_saves(args, failed, pool, clients, runs):
    """The first client opens the save of every other, and they open its save."""
    others = range(1, len(clients))
    pairs = [(0, 0), *((0, other) for other in others), *((other, 0) for other in others)]

    def saved_world(writer):
        return next((runs['use', writer].folder/'saves').iterdir())

    checks = {(reader, writer): pool.submit(play, args, failed, 'check', clients[reader], saved_world(writer))
              for reader, writer in pairs}
    for (reader, writer), check in checks.items():
        # It prints "checked" with the player, and "checked chest" with the backpack in the chest.
        player, chest = [step.removeprefix('checked ') for step in check.result().steps][:2]
        last = next(step for step in runs['use', writer].steps if step.startswith('last '))
        inventory = re.search(r'inventory=\[.*\]', last)[0].split(' open=')[0]
        is_same = inventory in player and '*' in chest
        print(f'{clients[reader]} opens the save of {clients[writer]}: {"same" if is_same else "DIFFERENT"}', flush=True)
        if not is_same:
            failed.append(f'{clients[reader]} read {player} and {chest} instead of {inventory}')


def compare_steps(failed, name, expected, actual):
    different = [(a, b) for a, b in zip(expected, actual) if a != b]
    if len(expected) != len(actual):
        failed.append(f'{name}: {len(actual)} steps instead of {len(expected)}')
    for a, b in different[:5]:
        failed.append(f'{name}:\n  {a}\n  {b}')
    print(f'{name}: {len(expected)-len(different)} of {len(expected)} steps the same', flush=True)


def compare_pictures(expected, actual):
    """Only prints the difference, as things in the world move a little differently each time."""
    from PIL import Image, ImageChops
    for name in expected:
        if name not in actual:
            continue
        a, b = (Image.open(pictures[name]).convert('RGB') for pictures in (expected, actual))
        if a.size != b.size:
            print(f'  {name}: {b.size} instead of {a.size}', flush=True)
            continue
        red, green, blue = ImageChops.difference(a, b).split()
        largest = ImageChops.lighter(ImageChops.lighter(red, green), blue)
        visible = largest.point(lambda difference: 255 if difference > VISIBLE else 0)
        print(f'  {name}: {visible.histogram()[255]} pixels differ {visible.getbbox() or ""}', flush=True)


def main():
    p = parser()
    p.add_argument('--scripts', default='use,travel,look')
    p.add_argument('--server', type=Path, help='folder of an unpacked BTA server with Fabric')
    p.add_argument('--jobs', type=int, default=3, help='how many games to run at the same time')
    p.set_defaults(rd=4, size='1280x720', limit=0, heap='1g', shared=True, keep=True,
                   option=['clouds=false', 'sound.music=0.0', 'musicToasts=false', 'viewBobbing=false'])
    args = p.parse_args()
    sys.argv.append('--shared')
    run_on_private_desktop('play.py', args)

    clients, failed = args.clients, []
    scripts = [script for script in args.scripts.split(',') if script]
    if args.server:
        scripts.append('server')
    with ThreadPoolExecutor(args.jobs) as pool:
        runs = {(script, i): pool.submit(play, args, failed, script, client)
                for script in scripts for i, client in enumerate(clients)}
        runs = {key: run.result() for key, run in runs.items()}
        if 'use' in scripts and not failed:
            compare_saves(args, failed, pool, clients, runs)
    for script in scripts:
        expected = runs[script, 0]
        for i, client in enumerate(clients[1:], 1):
            compare_steps(failed, f'{script} {client}', expected.steps, runs[script, i].steps)
            compare_pictures(expected.pictures, runs[script, i].pictures)
    print('\n'.join(['FAILED', *failed]) if failed else 'PASSED')
    raise SystemExit(bool(failed))


if __name__ == '__main__':
    if sys.argv[1:2] == ['--serve']:
        raise SystemExit(serve(sys.argv[2], sys.argv[3:]))
    main()

#!/usr/bin/env python3
"""Play with Better With Backpacks in several clients and compare what happens with the first one.

  play.py stock now.jar:gl now.jar:vk --mod btabackpacks-1.2.0-8.0.jar --mod halplibe-6.2.0+8.0.1.jar

Every client plays the same scripts (../src/bench/java/bench/Play.java) with a scripted keyboard and mouse. The
clients then open each other's saves. With --server, they also join a server, which gets the same mods.
"""
import argparse, os, re, shutil, subprocess, sys, tempfile, threading, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from bench import VULKAN_END, VULKAN_START, run_on_private_desktop, launch, parser, split_client
from project import ROOT

PORT = 25699
GIFTS = [('betterwithbackpacks:item/backpack_diamond', 1), ('minecraft:block/stone', 64), ('minecraft:item/food_apple', 1), ('minecraft:item/coal', 33)]


def serve(folder, command):
    """In the client's network namespace: a server, then the client."""
    subprocess.run(['ip', 'link', 'set', 'lo', 'up'], check=True)
    log = Path(folder)/'server.log'
    with log.open('w') as out:
        server = subprocess.Popen(['java', '-Xmx768M', '-Djava.awt.headless=true', '-jar', 'fabric-server-launch.jar', 'nogui'],
                                  cwd=folder, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT, text=True)
    try:
        for _ in range(600):
            if 'For help, type' in log.read_text(errors='replace') or server.poll() is not None:
                break
            time.sleep(.1)
        client = subprocess.Popen(command)
        given = False
        while client.poll() is None:
            if not given and 'SERVER ready' in Path('game.log').read_text(errors='replace'):
                given = True
                for name, amount in GIFTS:
                    server.stdin.write(f'give Bench {name} {amount}\n')
                server.stdin.flush()
            time.sleep(.1)
        return client.returncode
    finally:
        if server.poll() is None:
            server.communicate('stop\n', timeout=60)


def server_folder(source, mods):
    folder = Path(tempfile.mkdtemp(prefix='server-', dir=os.environ['BTA_BUILD_DIR']))
    shutil.copytree(source, folder, dirs_exist_ok=True)
    (folder/'mods').mkdir(exist_ok=True)
    for mod in mods:
        shutil.copyfile(mod, folder/'mods'/Path(mod).name)
    (folder/'server.properties').write_text(f'server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\nview-distance=4\n'
                                            'level-seed=12345\nspawn-monsters=false\nspawn-animals=false\nlevel-name=play\n')
    return folder


def lines(text, kind):
    return re.findall(rf'(?m)^(?:.*STDOUT\]: )?{kind} (.*)$', text)


def pictures(first, second):
    """Name, number of pixels that differ visibly, and where."""
    from PIL import Image, ImageChops
    result = []
    for name in first:
        if name not in second:
            continue
        a, b = (Image.open(p[name]).convert('RGB') for p in (first, second))
        if a.size != b.size:
            result.append((name, -1, None))
            continue
        r, g, bl = ImageChops.difference(a, b).split()
        far = ImageChops.lighter(ImageChops.lighter(r, g), bl).point(lambda v: 255 if v > 12 else 0)
        result.append((name, far.histogram()[255], far.getbbox()))
    return result


def main():
    p = parser()
    p.add_argument('--scripts', default='use,travel,look')
    p.add_argument('--server', type=Path, help='folder of an unpacked BTA server with Fabric')
    p.add_argument('--jobs', type=int, default=3)
    p.set_defaults(rd=4, size='1280x720', limit=0, heap='1g', shared=True, keep=True,
                   option=['clouds=false', 'sound.music=0.0', 'musicToasts=false', 'viewBobbing=false'])
    args = p.parse_args()
    sys.argv.append('--shared')
    run_on_private_desktop('play.py', args)
    failed = []

    def run(script, client, save=None):
        own = argparse.Namespace(**vars(args))
        own.play, own.open, wrap = script, save, ()
        own.port = PORT
        if script == 'server':
            folder = server_folder(args.server, args.mod)
            wrap = (sys.executable, str(ROOT/'tools/play.py'), '--serve', str(folder))
        start = time.time()
        game, text, status = launch(client, own, wrap)
        shots = dict(line.split() for line in lines(text, 'SHOT'))
        renderer = split_client(client)[1]
        if status or 'BENCH complete' not in text:
            failed.append(f'{script} {client}: exit {status}, {game}/game.log')
        if renderer == 'vk' and not re.search(VULKAN_END, text) or (renderer == 'gl' or client == 'stock') and VULKAN_START in text:
            failed.append(f'{script} {client}: wrong renderer, {game}/game.log')
        for line in text.splitlines():
            if '[BTA Optimisations]' in line and 'Verified' not in line:
                print(f'{script} {client}: {line.strip()}', flush=True)
        again = len(lines(text, 'AGAIN'))
        rebuilt = text.count('Section will be built again')  # With btaopt.audit=true: a worker's check raced with an edit.
        print(f'{script} {client}: {len(lines(text, "PLAY"))} steps in {time.time()-start:.0f} s, '
              f'{f"{again} clicks repeated, " if again else ""}{f"{rebuilt} sections built again, " if rebuilt else ""}{game}', flush=True)
        return game, lines(text, 'PLAY'), {k: game/'screenshots'/v for k, v in shots.items()}

    scripts = [s for s in args.scripts.split(',') if s] + (['server'] if args.server else [])
    clients = args.clients
    with ThreadPoolExecutor(args.jobs) as pool:
        runs = {(s, i): pool.submit(run, s, c) for s in scripts for i, c in enumerate(clients)}
        runs = {k: f.result() for k, f in runs.items()}
        if 'use' in scripts and not failed:
            # The first client opens every other save, and they open its save.
            pairs = [(0, i) for i in range(len(clients))] + [(i, 0) for i in range(1, len(clients))]
            checks = {(reader, writer): pool.submit(run, 'check', clients[reader], next((runs['use', writer][0]/'saves').iterdir()))
                      for reader, writer in pairs}
            for (reader, writer), f in checks.items():
                seen = [line.split(' ', 1)[1] if line.startswith('checked ') else line for line in f.result()[1]]
                wanted = re.search(r'inventory=\[.*\]', next(line for line in runs['use', writer][1] if line.startswith('last ')))[0].split(' open=')[0]
                ok = wanted in seen[0] and '*' in seen[1]
                print(f'{clients[reader]} opens the save of {clients[writer]}: {"same" if ok else "DIFFERENT"}', flush=True)
                if not ok:
                    failed.append(f'{clients[reader]} read {seen} instead of {wanted}')
    for script in scripts:
        base = runs[script, 0]
        for i, client in enumerate(clients[1:], 1):
            other = runs[script, i]
            wrong = [(a, b) for a, b in zip(base[1], other[1]) if a != b]
            if len(base[1]) != len(other[1]):
                failed.append(f'{script} {client}: {len(other[1])} steps instead of {len(base[1])}')
            for a, b in wrong[:5]:
                failed.append(f'{script} {client}:\n  {a}\n  {b}')
            print(f'{script} {client}: {len(base[1])-len(wrong)} of {len(base[1])} steps the same', flush=True)
            for name, count, box in pictures(base[2], other[2]):
                print(f'  {name}: {count} pixels differ {box or ""}', flush=True)
    print('\n'.join(['FAILED', *failed]) if failed else 'PASSED')
    raise SystemExit(bool(failed))


if __name__ == '__main__':
    if sys.argv[1:2] == ['--serve']:
        raise SystemExit(serve(sys.argv[2], sys.argv[3:]))
    main()

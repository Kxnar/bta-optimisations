#!/usr/bin/env python3
"""Wall-clock benchmark. Launch clients in order on a private desktop and compare.

  bench.py stock before.jar:vk now.jar -- --rd 12 --size 1920x1080
"""
import argparse, os, re, shutil, subprocess, sys, tempfile, time
from pathlib import Path
from build import ROOT, OUT, INSTANCE, DEPS, HALP, MENU, LEGACY, compile_set

BENCH = OUT/'bench.jar'
MODES = {
    'auto': [],
    'gl': ['-Dbtaopt.renderer=opengl'],
    'vk': ['-Dbtaopt.renderer=vulkan'],
}


def launch(client, args):
    jar, _, mode = client.partition(':')
    classpath = list(DEPS)
    mods = [BENCH]
    flags = ['-Xms'+args.heap, '-Xmx'+args.heap]
    if jar != 'stock':
        mods.append(Path(jar))
        flags += MODES[mode or 'auto']
        flags += args.flag
    if args.legacy:
        mods += [HALP, MENU, LEGACY]
    mods += map(Path, args.mod)
    if args.jfr:
        flags += ['-XX:StartFlightRecording=filename=run.jfr,settings=profile,dumponexit=true', '-XX:FlightRecorderOptions=stackdepth=128']
    game = Path(tempfile.mkdtemp(prefix='bench-', dir=OUT))
    (game/'mods').mkdir()
    for m in mods:
        shutil.copyfile(m, game/'mods'/m.name)
    os.symlink(INSTANCE/'minecraft/resources', game/'resources')
    (game/'options.txt').write_text(f'renderDistance:{args.rd}\ndownloadSoundfiles:false\npauseOnLostFocus:false\n'
                                    'enableVsync:false\ncustomFpsLimit:0\n'+''.join(o.replace('=', ':', 1)+'\n' for o in args.option))
    flags += ['-Dbench.dump='+str(game/'world.gz')] if args.dump else []
    for entry in args.file:
        name, _, value = entry.partition('=')
        (game/name).parent.mkdir(parents=True, exist_ok=True)
        if value.startswith('@'):
            shutil.copyfile(value[1:], game/name)
        else:
            (game/name).write_text(value+'\n')
    if args.open:
        (game/'saves').mkdir()
        shutil.copytree(args.open, game/'saves'/'Bench')
        flags += ['-Dbench.open=Bench']
    w, h = args.size.split('x')
    flags += [f'-Dbench.{k}={v}' for k, v in dict(rd=args.rd, speed=args.speed, still=args.still, fly=args.fly,
              jumps=args.jumps, tour=str(args.tour).lower(), title=args.title, pairs=args.pairs, reload=str(args.reload).lower(), swing=str(args.swing).lower(), reopen=args.reopen, world=args.world, dim=args.dim, time=args.time, kit=str(args.kit).lower(), seed=args.seed, limit=args.limit, shots=str(args.shots).lower(), resize=str(args.resize).lower()).items()]
    command = ['unshare', '-Urn', args.java, *flags, '-cp', os.pathsep.join(map(str, classpath)),
               'net.fabricmc.loader.impl.launch.knot.KnotClient', '--gameDir', str(game), '--username', 'Bench',
               '--uuid', '00000000-0000-0000-0000-000000000001', '--width', w, '--height', h]
    env = dict(os.environ, XDG_SESSION_TYPE='wayland' if args.wayland else 'x11', ALSOFT_DRIVERS='null', vblank_mode='0')
    env.pop('DISPLAY' if args.wayland else 'WAYLAND_DISPLAY', None)
    with (game/'game.log').open('w') as log:
        child = subprocess.Popen(command, cwd=game, env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            child.wait(timeout=args.limit*4+200)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()
    peak = 0
    text = (game/'game.log').read_text(errors='replace')
    shutil.rmtree(game/'mods')
    (game/'resources').unlink()
    if not args.keep:
        shutil.rmtree(game/'saves', ignore_errors=True)
    return game, text


def main():
    p = argparse.ArgumentParser()
    p.add_argument('clients', nargs='+', help='stock, or JAR[:auto|gl|vk]')
    p.add_argument('--rd', type=int, default=12)
    p.add_argument('--size', default='1920x1080')
    p.add_argument('--speed', type=float, default=40)
    p.add_argument('--still', type=int, default=5)
    p.add_argument('--fly', type=int, default=8)
    p.add_argument('--jumps', type=int, default=1)
    p.add_argument('--limit', type=int, default=60)
    p.add_argument('--title', type=int, default=3, help='seconds on the title screen')
    p.add_argument('--seed', type=int, default=12345)
    p.add_argument('--heap', default='2g')
    p.add_argument('--java', default='java')
    p.add_argument('--flag', action='append', default=[])
    p.add_argument('--option', action='append', default=[])
    p.add_argument('--legacy', action='store_true')
    p.add_argument('--wayland', action='store_true', help='without Xwayland')
    p.add_argument('--file', action='append', default=[], help='PATH=TEXT or PATH=@FILE to put into the game directory')
    p.add_argument('--swing', action='store_true', help='fly back and forth, then check the entity lists')
    p.add_argument('--reload', action='store_true', help='reload all resources on the title screen')
    p.add_argument('--reopen', type=int, default=0, help='quit to the title and open the world again')
    p.add_argument('--mod', action='append', default=[], help='another mod to load')
    p.add_argument('--jfr', action='store_true')
    p.add_argument('--shots', action='store_true')
    p.add_argument('--dump', action='store_true', help='write blocks and light to world.gz')
    p.add_argument('--open', type=Path, help='open a copy of this save instead of a new world')
    p.add_argument('--world', default='', help='constant of WorldTypes')
    p.add_argument('--dim', type=int, default=0, help='1 is the Nether')
    p.add_argument('--tour', action='store_true', help='take pictures of menus')
    p.add_argument('--time', type=int, default=6000, help='of the day, in ticks')
    p.add_argument('--kit', action='store_true', help='survival mode with things in hand, on the ground and around')
    p.add_argument('--pairs', type=int, default=0)
    p.add_argument('--resize', action='store_true', help='keep changing the size of the window while standing')
    p.add_argument('--shared', action='store_true', help='not a measurement, may run beside others')
    p.add_argument('--keep', action='store_true')
    p.add_argument('--inside', action='store_true', help=argparse.SUPPRESS)
    args = p.parse_args()
    if not args.inside:
        # Several checks may start together, so only build what changed.
        if not BENCH.exists() or any(f.stat().st_mtime > BENCH.stat().st_mtime for f in (ROOT/'src/bench').rglob('*') if f.is_file()):
            compile_set('bench', BENCH)
        prism = os.environ.get('PRISM', str(Path.home()/'.local/share/PrismLauncher'))
        lock = open('/tmp/bta-opt-bench-20261220.lock', 'a')
        import fcntl
        # Runs that only check correctness may share the machine with each other.
        fcntl.flock(lock, fcntl.LOCK_SH if args.shared else fcntl.LOCK_EX)
        raise SystemExit(subprocess.run(['/home/kenar/.local/bin/agent-gui', 'env', 'PRISM='+prism, 'BTA_BUILD_DIR='+str(OUT),
            *(f'{k}={v}' for k, v in os.environ.items() if k.startswith(('RADV_', 'MESA_', 'VK_'))),
            'PYTHONDONTWRITEBYTECODE=1', 'bash', 'src/test/isolated-renderer.sh', 'python3', '-u', 'bench.py', '--inside', *sys.argv[1:]],
            cwd=Path(__file__).resolve().parent).returncode)
    for client in args.clients:
        game, text = launch(client, args)
        print('=====', client, game, flush=True)
        for line in text.splitlines():
            if 'BENCH' in line and 'progress' not in line:
                print(line[line.index('BENCH'):], flush=True)
        if 'BENCH complete' not in text:
            print('INCOMPLETE', game/'game.log')


if __name__ == '__main__':
    main()

#!/usr/bin/env python3
"""Wall-clock benchmark. Launch clients in order on a private desktop and compare.

  bench.py stock before.jar:vk now.jar --rd 12 --size 1920x1080
"""
import argparse, os, re, shutil, subprocess, sys, tempfile, time
from pathlib import Path
from project import OUT, ROOT, WINDOWS, Game, gradle

# With --legacy, from the instance.
OTHER_MODS = ('halplibe-6.2.0+8.0.1.jar', 'modmenu-bta-5.0.2.jar', 'legacyui-2.1.0-8.0.1.jar')
MODES = {
    'auto': [],
    'gl': ['-Dbtaopt.renderer=opengl'],
    'vk': ['-Dbtaopt.renderer=vulkan'],
}

# What the mod prints when its Vulkan renderer starts, opens the window, and closes.
VULKAN_START = 'Vulkan renderer on '
VULKAN_WINDOW = 'Vulkan window '
VULKAN_END = r'Vulkan closed after [1-9]\d* pictures'
# What it prints with -Dbtaopt.audit=true.
TERRAIN_MISSING = 'Terrain is missing at pixel'
WORTH_SHOWING = [VULKAN_START, VULKAN_WINDOW, TERRAIN_MISSING, 'Compared with BTA', 'Section will be built again']


def split_client(client):
    jar, sep, mode = client.rpartition(':')
    if sep and mode in MODES:
        return jar, mode
    if ':' in client[2:]:
        raise ValueError(f'Unknown renderer in {client}')
    return client, 'auto'


def settings(args):
    """The options of somebody's instance, except those that decide what is measured."""
    if not args.settings:
        return ''
    ours = {'renderDistance', 'downloadSoundfiles', 'pauseOnLostFocus', 'enableVsync', 'customFpsLimit', 'fullscreen',
            'startInFullscreen', 'borderlessFullscreen', 'windowWidth', 'windowHeight', 'uuidServer', 'skin', 'lastServer'}
    return ''.join(line+'\n' for line in args.settings.read_text().splitlines() if line.partition(':')[0] not in ours)


def launch(client, args, wrap=()):
    jar, mode = split_client(client)
    installed = Game()
    mods = [installed.bench]
    flags = ['-Xms'+(args.first_heap or args.heap), '-Xmx'+args.heap]
    if args.parts or args.stacks:
        flags.append('-Xlog:gc*,safepoint*:file=gc.log')
    if jar != 'stock':
        mods.append(Path(jar))
        flags += MODES[mode or 'auto']
        flags += args.flag
    if args.legacy:
        mods += [installed.instance/'minecraft/mods'/name for name in OTHER_MODS]
    mods += map(Path, args.mod)
    if args.jfr:
        flags += ['-XX:StartFlightRecording=filename=run.jfr,settings=profile,dumponexit=true', '-XX:FlightRecorderOptions=stackdepth=128']
    game = Path(tempfile.mkdtemp(prefix='bench-', dir=OUT))
    (game/'mods').mkdir()
    for m in mods:
        shutil.copyfile(m, game/'mods'/m.name)
    if WINDOWS:
        shutil.copytree(installed.instance/'minecraft/resources', game/'resources')
    else:
        os.symlink(installed.instance/'minecraft/resources', game/'resources')
    (game/'options.txt').write_text(f'renderDistance:{args.rd}\ndownloadSoundfiles:false\npauseOnLostFocus:false\n'
                                    f'enableVsync:{str(args.vsync).lower()}\ncustomFpsLimit:0\n'+settings(args)+''.join(o.replace('=', ':', 1)+'\n' for o in args.option))
    flags += ['-Dbench.dump='+str(game/'world.gz')] if args.dump else []
    for entry in args.file:
        name, _, value = entry.partition('=')
        (game/name).parent.mkdir(parents=True, exist_ok=True)
        if value.startswith('@'):
            shutil.copyfile(value[1:], game/name)
        else:
            (game/name).write_text(value+'\n')
    if args.caches and (args.caches/'mod').exists():
        shutil.copytree(args.caches/'mod', game/'.bta-optimisations')
    if args.open:
        (game/'saves').mkdir()
        shutil.copytree(args.open, game/'saves'/'Bench')
        flags += ['-Dbench.open=Bench']
    w, h = args.size.split('x')
    flags += [f'-Dbench.{k}={v}' for k, v in dict(rd=args.rd, warm=args.warm, speed=args.speed, still=args.still, fly=args.fly, glide=args.glide, hz=args.hz, look=str(args.look).lower(), vsync=str(args.vsync).lower(),
              jumps=args.jumps, tour=str(args.tour).lower(), parts=str(args.parts or args.stacks).lower(), stacks=str(args.stacks).lower(), heap=str(args.heap_use).lower(), title=args.title, pairs=args.pairs, reload=str(args.reload).lower(), swing=str(args.swing).lower(), reopen=args.reopen, hurry=str(args.hurry).lower(), world=args.world, dim=args.dim, time=args.time, kit=str(args.kit).lower(), seed=args.seed, limit=args.limit, shots=str(args.shots).lower(), play=args.play, port=getattr(args, 'port', 0), resize=str(args.resize).lower(), textures=str(args.textures).lower()).items()]
    command = [args.java, *flags, '-cp', os.pathsep.join(map(str, installed.classpath)),
               'net.fabricmc.loader.impl.launch.knot.KnotClient', '--gameDir', str(game), '--username', 'Bench',
               '--uuid', '00000000-0000-0000-0000-000000000001', '--width', w, '--height', h]
    env = dict(os.environ, XDG_SESSION_TYPE='wayland' if args.wayland else 'x11', ALSOFT_DRIVERS='null', vblank_mode='0')
    if args.caches:
        args.caches.mkdir(parents=True, exist_ok=True)
        env['MESA_SHADER_CACHE_DIR'] = str(args.caches.resolve())
    env.pop('DISPLAY' if args.wayland else 'WAYLAND_DISPLAY', None)
    with (game/'game.log').open('w') as log:
        timeout = args.limit*4+200
        if WINDOWS:
            import winbench
            status = winbench.run(command, game, env, log, timeout)
        else:
            with subprocess.Popen(['unshare', '-Urn', *wrap, *command], cwd=game, env=env,
                                  stdout=log, stderr=subprocess.STDOUT) as child:
                try:
                    status = child.wait(timeout=timeout)
                except subprocess.TimeoutExpired:
                    child.kill()
                    status = child.wait()
    text = (game/'game.log').read_text(errors='replace')
    shutil.rmtree(game/'mods')
    if args.caches and (game/'.bta-optimisations').exists():
        shutil.copytree(game/'.bta-optimisations', args.caches/'mod', dirs_exist_ok=True)
    if WINDOWS:
        shutil.rmtree(game/'resources')
    else:
        (game/'resources').unlink()
    if not args.keep:
        shutil.rmtree(game/'saves', ignore_errors=True)
    return game, text, status


def parser():
    p = argparse.ArgumentParser()
    p.add_argument('clients', nargs='+', help='stock, or JAR[:auto|gl|vk]')
    p.add_argument('--rd', type=int, default=12)
    p.add_argument('--size', default='1920x1080')
    p.add_argument('--speed', type=float, default=40)
    p.add_argument('--warm', type=int, default=20, help='seconds that loading takes at least')
    p.add_argument('--still', type=int, default=5)
    p.add_argument('--fly', type=int, default=8)
    p.add_argument('--glide', type=int, default=0, help='seconds of flight with the forward key held, and how evenly the picture moves')
    p.add_argument('--hz', type=float, default=120, help='refresh rate of the private desktop, and of the screen that --glide imagines')
    p.add_argument('--vsync', action='store_true')
    p.add_argument('--look', action='store_true', help='turn the head during --glide')
    p.add_argument('--settings', type=Path, help='options.txt to play with')
    p.add_argument('--caches', type=Path, help='directory with what the mod and the driver keep between sessions. Without it every run is the first one')
    p.add_argument('--first-heap', default='', help='-Xms, if it is not the same as --heap')
    p.add_argument('--load', type=int, default=0, help='threads of other programs that are busy meanwhile, with a tenth of the priority')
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
    p.add_argument('--reopen', type=int, default=0, help='quit to the title and open the world again this many times, and check that saving and loading changed nothing')
    p.add_argument('--hurry', action='store_true', help='before each --reopen go to new terrain, and quit before it is finished')
    p.add_argument('--mod', action='append', default=[], help='another mod to load')
    p.add_argument('--jfr', action='store_true')
    p.add_argument('--parts', action='store_true', help='what the game thread did in the slowest frames')
    p.add_argument('--stacks', action='store_true', help='--parts, and where the game thread was during frames above 8 ms')
    p.add_argument('--heap-use', action='store_true', help='print what fills the heap after each part. Not for measurements')
    p.add_argument('--shots', action='store_true')
    p.add_argument('--textures', action='store_true', help='print a checksum of each texture on the title screen. Only for stock and :gl')
    p.add_argument('--dump', action='store_true', help='write blocks and light to world.gz')
    p.add_argument('--open', type=Path, help='open a copy of this save instead of a new world')
    p.add_argument('--world', default='', help='constant of WorldTypes')
    p.add_argument('--dim', type=int, default=0, help='1 is the Nether')
    p.add_argument('--tour', action='store_true', help='take pictures of menus')
    p.add_argument('--time', type=int, default=6000, help='of the day, in ticks')
    p.add_argument('--kit', action='store_true', help='survival mode with things in hand, on the ground and around')
    p.add_argument('--pairs', type=int, default=0)
    p.add_argument('--resize', action='store_true', help='keep changing the size of the window while standing')
    p.add_argument('--play', default='', help=argparse.SUPPRESS)  # play.py
    p.add_argument('--shared', action='store_true', help='not a measurement, may run beside others')
    p.add_argument('--keep', action='store_true')
    p.add_argument('--inside', action='store_true', help=argparse.SUPPRESS)
    return p


def isolate(script, args):
    """Build the benchmark mod, then run this script again on a private desktop."""
    if not args.inside:
        gradle('benchJar', 'describeGame')
    if not args.inside and not WINDOWS:
        lock = open('/tmp/bta-opt-bench-20261220.lock', 'a')
        import fcntl
        # Runs that only check correctness may share the machine with each other.
        fcntl.flock(lock, fcntl.LOCK_SH if args.shared else fcntl.LOCK_EX)
        busy = args.load and subprocess.Popen(['systemd-run', '--user', '--scope', '--quiet', '--collect', '-p', 'CPUWeight=10', '--slice=app-t3code-gui.slice',
            'java', '-Xmx512m', str(ROOT/'tools/Churn.java'), str(args.load)], stdin=subprocess.PIPE)
        try:
            status = subprocess.run(['/home/kenar/.local/bin/agent-gui', 'env', 'PRISM='+str(Game().prism), 'BTA_BUILD_DIR='+str(OUT), f'REFRESH={args.hz:g}',
            *(f'{k}={v}' for k, v in os.environ.items() if k.startswith(('RADV_', 'MESA_', 'VK_'))),
            'PYTHONDONTWRITEBYTECODE=1', 'bash', 'private-desktop.sh', 'python3', '-u', script, '--inside', *sys.argv[1:]],
            cwd=Path(__file__).resolve().parent).returncode
        finally:
            if busy:
                # It ends with its input.
                busy.stdin.close()
                busy.wait()
        raise SystemExit(status)


def main():
    args = parser().parse_args()
    isolate('bench.py', args)
    if WINDOWS:
        import msvcrt
        lock = open(Path(tempfile.gettempdir())/'bta-opt-bench.lock', 'a+b')
        lock.seek(0)
        msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
    for client in args.clients:
        game, text, status = launch(client, args)
        print('=====', client, game, flush=True)
        for line in text.splitlines():
            if 'BENCH' in line and 'progress' not in line:
                print(line[line.index('BENCH'):], flush=True)
            elif any(message in line for message in WORTH_SHOWING):
                print(line, flush=True)
        validate(client, game, text, status, args)


def validate(client, game, text, status, args):
    if status or 'BENCH complete' not in text or 'BENCH fill TIMEOUT' in text:
        raise SystemExit(f'INCOMPLETE (exit {status}) {game}/game.log')
    if TERRAIN_MISSING in text:
        raise SystemExit(f'The terrain has holes: {game}/game.log')
    mode = split_client(client)[1]
    if mode == 'vk' and (VULKAN_START not in text or VULKAN_WINDOW not in text or not re.search(VULKAN_END, text)):
        raise SystemExit(f'Vulkan unavailable: {game}/game.log')
    if (mode == 'gl' or client == 'stock') and VULKAN_START in text:
        raise SystemExit(f'Unexpected Vulkan renderer: {game}/game.log')
    reopened = re.findall(r'BENCH reopened .*', text)
    if len(reopened) != args.reopen or any(not re.search(r' saving=0 loading=0 contents=0 unexplained=0$', line.rstrip()) for line in reopened):
        raise SystemExit(f'Reopening changed the world: {game}/game.log')
    if not args.resize:
        sizes = re.findall(VULKAN_WINDOW + r'(\d+x\d+),', text)
        if (sizes and sizes[-1] != args.size) or f'BENCH display {args.size} ' not in text:
            raise SystemExit(f'Unexpected resolution: {game}/game.log')


if __name__ == '__main__':
    main()

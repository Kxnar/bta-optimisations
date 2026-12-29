#!/usr/bin/env python3
"""Plays the game by itself in one client after the other, and prints how fast each was.

  bench.py stock ../build/libs/bta-optimisations-0.4.1.jar
  bench.py before.jar after.jar --rd 24 --still 5 --fly 20 --jumps 1

A client is "stock" for BTA without the mod, or the jar of a version of the mod. JAR:gl and JAR:vk choose the renderer.
docs/performance.md explains the output. src/bench/java/bench/Bench.java is what drives the game.
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from project import OUT, ROOT, WINDOWS, Game, gradle

RENDERERS = {'auto': 'auto', 'gl': 'opengl', 'vk': 'vulkan'}
# For --legacy, from the mods folder of the instance.
OTHER_MODS = ('halplibe-6.2.0+8.0.1.jar', 'modmenu-bta-5.0.2.jar', 'legacyui-2.1.0-8.0.1.jar')
# Game options that decide what is measured, so --settings does not take them from the file.
FIXED_OPTIONS = {
    'renderDistance', 'downloadSoundfiles', 'pauseOnLostFocus', 'enableVsync', 'customFpsLimit', 'fullscreen',
    'startInFullscreen', 'borderlessFullscreen', 'windowWidth', 'windowHeight', 'uuidServer', 'skin', 'lastServer'}

# What the mod prints when its Vulkan renderer starts, opens the window, and closes.
VULKAN_START = 'Vulkan renderer on '
VULKAN_WINDOW = 'Vulkan window '
VULKAN_END = r'Vulkan closed after [1-9]\d* pictures'
# What it prints with -Dbtaopt.audit=true.
TERRAIN_MISSING = 'Terrain is missing at pixel'
COMPARED = 'Compared with BTA'
WORTH_SHOWING = [VULKAN_START, VULKAN_WINDOW, TERRAIN_MISSING, COMPARED, 'Section will be built again']

# Our terrain shader rounds positions in another way than BTA's, which shows at the edges of a few blocks. So these
# shares of the pixels in a picture may differ at all, and by 8 out of 255 or more.
MAX_DIFFERING, MAX_VISIBLE = 0.02, 0.001


def parser():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('clients', nargs='+', metavar='CLIENT', help='stock, JAR, JAR:gl or JAR:vk')

    g = p.add_argument_group('what to do, in this order. All times are in seconds')
    g.add_argument('--title', type=int, default=3, metavar='S', help='wait on the title screen')
    g.add_argument('--warm', type=int, default=20, metavar='S', help='wait at least this long for a new world to load')
    g.add_argument('--still', type=int, default=5, metavar='S', help='stand and turn around once')
    g.add_argument('--fly', type=int, default=8, metavar='S', help='move the camera over new terrain')
    g.add_argument('--glide', type=int, default=0, metavar='S', help='fly with the forward key held, and print how evenly the picture moves')
    g.add_argument('--jumps', type=int, default=1, metavar='N', help='go far away and wait for the terrain, this many times')
    g.add_argument('--reopen', type=int, default=0, metavar='N', help='quit to the title and open the world again this many times, and check that saving and loading changed nothing')
    g.add_argument('--pairs', type=int, default=0, metavar='N', help='instead: take this many pictures twice, with and without the shortcuts of the Vulkan renderer, and compare them')
    g.add_argument('--furnaces', type=int, default=0, metavar='N', help='first, time this many furnaces, and print a checksum of what they made')
    g.add_argument('--tour', action='store_true', help='instead: take pictures of menus')

    g = p.add_argument_group('the game')
    g.add_argument('--rd', type=int, default=12, metavar='CHUNKS', help='render distance')
    g.add_argument('--size', default='1920x1080', help='of the window')
    g.add_argument('--vsync', action='store_true')
    g.add_argument('--hz', type=float, default=120, help='refresh rate of the screen')
    g.add_argument('--option', action='append', default=[], metavar='NAME=VALUE', help='an option of the game')
    g.add_argument('--settings', type=Path, metavar='FILE', help='an options.txt to play with')
    g.add_argument('--flag', action='append', default=[], help='for Java, except in stock, such as --flag=-Dbtaopt.audit=true')
    g.add_argument('--mod', action='append', default=[], metavar='JAR', help='another mod to load')
    g.add_argument('--legacy', action='store_true', help='load HalpLibe, Legacy UI and Mod Menu from the instance')
    g.add_argument('--file', action='append', default=[], metavar='PATH=TEXT', help='a file for the folder of the game. PATH=@FILE copies one')
    g.add_argument('--caches', type=Path, metavar='FOLDER', help='keep what the mod and the graphics driver remember between sessions. Without it, every run is the first one')
    g.add_argument('--heap', default='2g', help='memory for Java')
    g.add_argument('--first-heap', default='', help='memory to begin with, if not the same')
    g.add_argument('--java', default='java')
    g.add_argument('--wayland', action='store_true', help='run without Xwayland')

    g = p.add_argument_group('the world')
    g.add_argument('--seed', type=int, default=12345)
    g.add_argument('--open', type=Path, metavar='SAVE', help='play in a copy of this save instead of a new world')
    g.add_argument('--world', default='', metavar='NAME', help='a constant of WorldTypes')
    g.add_argument('--dim', type=int, default=0, metavar='N', help='dimension. 1 is the Nether')
    g.add_argument('--time', type=int, default=6000, metavar='TICKS', help='of the day')

    g = p.add_argument_group('changes to the steps')
    g.add_argument('--speed', type=float, default=40, help='of --fly, in blocks per second')
    g.add_argument('--swing', action='store_true', help='--fly back and forth, and check the lists of entities')
    g.add_argument('--look', action='store_true', help='turn the head during --glide')
    g.add_argument('--hurry', action='store_true', help='before each --reopen go to new terrain, and quit before it is finished')
    g.add_argument('--kit', action='store_true', help='survival mode with things in hand, on the ground and around')
    g.add_argument('--resize', action='store_true', help='keep changing the size of the window during --still')
    g.add_argument('--reload', action='store_true', help='load all resources again on the title screen')
    g.add_argument('--load', type=int, default=0, metavar='THREADS', help='let other programs keep this many threads busy. Linux only')
    g.add_argument('--limit', type=int, default=60, metavar='S', help='give up if loading takes longer')

    g = p.add_argument_group('more output')
    g.add_argument('--parts', action='store_true', help='what the game thread did in the slowest frames')
    g.add_argument('--stacks', action='store_true', help='--parts, and which code was running during frames above 8 ms')
    g.add_argument('--heap-use', action='store_true', help='what fills the memory after each step. This takes time')
    g.add_argument('--jfr', action='store_true', help='record a profile with Java Flight Recorder')
    g.add_argument('--shots', action='store_true', help='take a picture after each step')
    g.add_argument('--textures', action='store_true', help='a checksum of each texture. Only for stock and :gl')
    g.add_argument('--dump', action='store_true', help='write all blocks and light to world.gz')
    g.add_argument('--keep', action='store_true', help='keep the save')
    g.add_argument('--shared', action='store_true', help='allow other runs at the same time. For checks, not for measurements')

    p.add_argument('--inside', action='store_true', help=argparse.SUPPRESS)  # See run_on_private_desktop.
    p.set_defaults(play='')  # For play.py.
    return p


def split_client(client):
    """JAR:vk -> (JAR, vk). Windows paths also have a colon, after the letter of the drive."""
    jar, colon, renderer = client.rpartition(':')
    if colon and renderer in RENDERERS:
        return jar, renderer
    if ':' in client[2:]:
        raise ValueError(f'Unknown renderer in {client}')
    return client, 'auto'


# ---- One game.

def bench_flags(args, folder):
    """What Options.java reads."""
    options = dict(
        title=args.title, warm=args.warm, still=args.still, fly=args.fly, glide=args.glide, jumps=args.jumps,
        reopen=args.reopen, pairs=args.pairs, tour=args.tour, furnaces=args.furnaces,
        play=args.play,
        rd=args.rd, seed=args.seed, world=args.world, dim=args.dim, time=args.time, open='Bench' if args.open else '',
        speed=args.speed, hz=args.hz, vsync=args.vsync, look=args.look, swing=args.swing, hurry=args.hurry,
        kit=args.kit, resize=args.resize, reload=args.reload, limit=args.limit,
        parts=args.parts or args.stacks, stacks=args.stacks, heap=args.heap_use, shots=args.shots,
        textures=args.textures, dump=folder/'world.gz' if args.dump else '')
    if args.play:
        options['port'] = args.port
    return [f'-Dbench.{name}={str(value).lower() if isinstance(value, bool) else value}' for name, value in options.items()]


def java_flags(args, jar, renderer):
    flags = [f'-Xms{args.first_heap or args.heap}', f'-Xmx{args.heap}']
    if args.parts or args.stacks:
        flags.append('-Xlog:gc*,safepoint*:file=gc.log')
    if args.jfr:
        flags += ['-XX:StartFlightRecording=filename=run.jfr,settings=profile,dumponexit=true',
                  '-XX:FlightRecorderOptions=stackdepth=128']
    if jar != 'stock':
        if renderer != 'auto':
            flags.append(f'-Dbtaopt.renderer={RENDERERS[renderer]}')
        if args.pairs:
            flags.append('-Dbtaopt.pairs=true')
        flags += args.flag
    return flags


def game_options(args):
    options = {
        'renderDistance': args.rd, 'downloadSoundfiles': 'false', 'pauseOnLostFocus': 'false',
        'enableVsync': str(args.vsync).lower(), 'customFpsLimit': 0}
    if args.settings:
        for line in args.settings.read_text().splitlines():
            name, _, value = line.partition(':')
            if name not in FIXED_OPTIONS:
                options[name] = value
    options.update(option.split('=', 1) for option in args.option)
    return ''.join(f'{name}:{value}\n' for name, value in options.items())


def make_folder(args, game, mods):
    """A folder for the game, as a launcher would make it."""
    folder = Path(tempfile.mkdtemp(prefix='bench-', dir=OUT))
    (folder/'mods').mkdir()
    for mod in mods:
        shutil.copyfile(mod, folder/'mods'/mod.name)
    resources = game.instance/'minecraft/resources'
    if WINDOWS:
        shutil.copytree(resources, folder/'resources')
    else:
        os.symlink(resources, folder/'resources')
    (folder/'options.txt').write_text(game_options(args))
    for entry in args.file:
        name, _, value = entry.partition('=')
        (folder/name).parent.mkdir(parents=True, exist_ok=True)
        if value.startswith('@'):
            shutil.copyfile(value[1:], folder/name)
        else:
            (folder/name).write_text(value+'\n')
    if args.caches and (args.caches/'mod').exists():
        shutil.copytree(args.caches/'mod', folder/'.bta-optimisations')
    if args.open:
        shutil.copytree(args.open, folder/'saves/Bench')
    return folder


def empty_folder(args, folder):
    """Leaves only what the run has written."""
    if args.caches and (folder/'.bta-optimisations').exists():
        shutil.copytree(folder/'.bta-optimisations', args.caches/'mod', dirs_exist_ok=True)
    shutil.rmtree(folder/'mods')
    if WINDOWS:
        shutil.rmtree(folder/'resources')
    else:
        (folder/'resources').unlink()
    if not args.keep:
        shutil.rmtree(folder/'saves', ignore_errors=True)


def without_network():
    """The game cannot reach the internet, so it is the same for every client. Some systems do not allow this."""
    prefix = ['unshare', '--user', '--map-root-user', '--net']
    allowed = shutil.which('unshare') and subprocess.run([*prefix, 'true'], capture_output=True).returncode == 0
    return prefix if allowed else []


def launch(client, args, wrap=()):
    """Plays once. Returns the folder of the game, its log and its exit status."""
    jar, renderer = split_client(client)
    game = Game()
    mods = [game.bench]
    if jar != 'stock':
        mods.append(Path(jar))
    if args.legacy:
        mods += [game.instance/'minecraft/mods'/name for name in OTHER_MODS]
    mods += map(Path, args.mod)
    folder = make_folder(args, game, mods)

    width, height = args.size.split('x')
    command = [args.java, *java_flags(args, jar, renderer), *bench_flags(args, folder),
               '-cp', os.pathsep.join(map(str, game.classpath)), 'net.fabricmc.loader.impl.launch.knot.KnotClient',
               '--gameDir', str(folder), '--username', 'Bench', '--uuid', '00000000-0000-0000-0000-000000000001',
               '--width', width, '--height', height]
    env = dict(os.environ, ALSOFT_DRIVERS='null', vblank_mode='0', XDG_SESSION_TYPE='wayland' if args.wayland else 'x11')
    env.pop('DISPLAY' if args.wayland else 'WAYLAND_DISPLAY', None)
    if args.caches:
        args.caches.mkdir(parents=True, exist_ok=True)
        env['MESA_SHADER_CACHE_DIR'] = str(args.caches.resolve())

    log = folder/'game.log'
    timeout = args.limit*4+200
    with log.open('w') as out:
        if WINDOWS:
            import winbench
            status = winbench.run(command, folder, env, out, timeout)
        else:
            try:
                status = subprocess.run([*without_network(), *wrap, *command], cwd=folder, env=env, stdout=out,
                                        stderr=subprocess.STDOUT, timeout=timeout).returncode
            except subprocess.TimeoutExpired:
                status = 'none, it took too long'
    empty_folder(args, folder)
    return folder, log.read_text(errors='replace'), status


def check_log(client, log, text, status, args):
    """Stops if the game did not do what it was asked to, as the numbers would mean nothing."""
    def fail(why):
        raise SystemExit(f'{why}: {log}')

    if status or 'BENCH complete' not in text or 'BENCH fill TIMEOUT' in text:
        fail(f'The game did not finish (exit status {status})')
    if '-Dbench.portalReturn=true' in args.flag and 'BENCH portal returned' not in text:
        fail('Missing Nether portal return')
    if TERRAIN_MISSING in text:
        fail('The terrain has holes')
    if '-Dbtaopt.audit=true' in args.flag and client != 'stock' and COMPARED not in text:
        fail('Nothing was compared with BTA')

    renderer = split_client(client)[1]
    if renderer == 'vk' and (VULKAN_START not in text or VULKAN_WINDOW not in text or not re.search(VULKAN_END, text)):
        fail('It did not use Vulkan')
    if (renderer == 'gl' or client == 'stock') and VULKAN_START in text:
        fail('It used Vulkan')
    if not args.resize:
        window = re.findall(VULKAN_WINDOW + r'(\d+x\d+),', text)
        if (window and window[-1] != args.size) or f'BENCH display {args.size} ' not in text:
            fail('The window has another size')

    reopened = re.findall(r'BENCH reopened .*', text)
    unchanged = [line for line in reopened if line.rstrip().endswith(' saving=0 loading=0 contents=0 unexplained=0')]
    if len(reopened) != args.reopen or len(unchanged) != args.reopen:
        fail('Reopening changed the world')
    if args.pairs:
        pairs = re.findall(r'BENCH pair \d+ differing=(\d+) visible=(\d+) of=(\d+)', text)
        if len(pairs) != args.pairs:
            fail('Pictures are missing')
        for differing, visible, pixels in (map(int, pair) for pair in pairs):
            if differing > MAX_DIFFERING*pixels or visible > MAX_VISIBLE*pixels:
                fail('The pictures of a pair differ')


# ---- All of them.

def find_agent_gui():
    """A program of the author that starts others on a private desktop and with a lower priority than normal ones."""
    return shutil.which('agent-gui', path=os.pathsep.join([os.environ.get('PATH', ''), str(Path.home()/'.local/bin')]))


def run_on_private_desktop(script, args):
    """Builds the benchmark, and runs this script a second time, with --inside, where it does not disturb anybody."""
    if args.inside:
        return
    if 'BENCH_IS_BUILT' not in os.environ:  # check.py has done it already.
        gradle('benchJar', 'describeGame')
    if WINDOWS:
        return  # See winbench.py.
    import fcntl
    lock = open(Path(tempfile.gettempdir())/'bta-optimisations-bench.lock', 'a')
    fcntl.flock(lock, fcntl.LOCK_SH if args.shared else fcntl.LOCK_EX)

    command = [sys.executable, '-u', str(ROOT/'tools'/script), '--inside', *sys.argv[1:]]
    if shutil.which('sway') and shutil.which('Xwayland'):
        # agent-gui does not pass on the environment.
        kept = {k: v for k, v in os.environ.items() if k.startswith(('RADV_', 'MESA_', 'VK_', 'PYTHON'))}
        kept |= {'BTA_BUILD_DIR': OUT, 'REFRESH': f'{args.hz:g}'}
        command = ['env', *(f'{k}={v}' for k, v in kept.items()), 'bash', str(ROOT/'tools/private-desktop.sh'), *command]
        if agent_gui := find_agent_gui():
            command.insert(0, agent_gui)
    else:
        print('Sway and Xwayland are not installed, so the game runs on your own desktop, with a hidden window.')
    busy = start_other_programs(args.load) if args.load else None
    try:
        status = subprocess.run(command).returncode
    finally:
        if busy:
            busy.stdin.close()  # It ends with its input.
            busy.wait()
    raise SystemExit(status)


def start_other_programs(threads):
    """With a tenth of the priority of the game, like a program in the background."""
    # They only compete with the game if they are in the same slice.
    group = ['--slice=app-t3code-gui.slice'] if find_agent_gui() else []
    return subprocess.Popen(
        ['systemd-run', '--user', '--scope', '--quiet', '--collect', '-p', 'CPUWeight=10', *group,
         'java', '-Xmx512m', str(ROOT/'tools/BusyThreads.java'), str(threads)], stdin=subprocess.PIPE)


def main():
    args = parser().parse_args()
    run_on_private_desktop('bench.py', args)
    if WINDOWS:
        import msvcrt
        lock = open(Path(tempfile.gettempdir())/'bta-optimisations-bench.lock', 'a+b')
        lock.seek(0)
        # Another checkout can be using the GPU. Wait for it as flock does on Linux.
        deadline = time.monotonic() + 180
        while True:
            try:
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
                break
            except PermissionError:
                if time.monotonic() >= deadline:
                    raise SystemExit('Another BTA benchmark is still running.')
                time.sleep(0.5)
    for client in args.clients:
        folder, text, status = launch(client, args)
        print('=====', client, folder, flush=True)
        for line in text.splitlines():
            if 'BENCH' in line and 'BENCH progress' not in line:
                print(line[line.index('BENCH'):], flush=True)
            elif any(message in line for message in WORTH_SHOWING):
                print(line, flush=True)
        check_log(client, folder/'game.log', text, status, args)


if __name__ == '__main__':
    main()

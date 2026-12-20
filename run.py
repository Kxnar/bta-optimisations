#!/usr/bin/env python3
import argparse
import json
import hashlib
import os
import secrets
import shutil
import subprocess
import tempfile
import time
from pathlib import Path
from build import (OUT, INSTANCE, DEPS, MOD, PROBE, HALP, MENU,
                   LEGACY, verify, digest)


def saved_input(folder):
    folder = folder.resolve()
    if (folder.parent != OUT.resolve() or not folder.name.startswith(('base-', 'mod-'))
            or not (folder/'.fixture').is_file() or not (folder/'run.json').is_file()
            or not (folder/'saves/Trial/level.dat').is_file()):
        raise ValueError('Only disposable run.py saves are accepted')
    saved = folder/'saves'
    digest = hashlib.sha256()
    if saved.is_symlink():
        raise ValueError('Linked save path')
    for path in sorted(saved.rglob('*')):
        if path.is_symlink():
            raise ValueError('Linked save path')
        if path.is_file():
            digest.update(path.relative_to(saved).as_posix().encode() + b'\0')
            digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def run(args, enabled, source=None):
    mods = [PROBE]
    if enabled:
        mods.append(MOD)
    if args.legacy:
        mods.extend([HALP, MENU, LEGACY])
    if args.recorder:
        mods.append(args.recorder)
    verify([*mods, *DEPS])
    game = Path(tempfile.mkdtemp(prefix=('mod-' if enabled else 'base-'), dir=OUT))
    print(game, flush=True)
    key = secrets.token_hex(16)
    (game/'.fixture').write_text(key)
    (game/'mods').mkdir()
    for m in mods:
        shutil.copyfile(m, game/'mods'/m.name)
    shutil.copytree(INSTANCE/'minecraft/resources', game/'resources')
    if source:
        if args.steady and saved_input(source) != args.snapshot:
            raise RuntimeError('Input save changed')
        shutil.copytree(source/'saves', game/'saves')
    (game/'options.txt').write_text(f'renderDistance:{args.rd}\ndownloadSoundfiles:false\n'
                                     'pauseOnLostFocus:false\nenableVsync:false\ncustomFpsLimit:0\n')
    flags = ['-Dfixture.verify='+str(args.verify).lower(), '-Xms512m', '-Xmx2g', '-Dfixture.key='+key, '-Dfixture.reopen='+str(bool(source)).lower()]
    if args.steady:
        flags.append('-Dfixture.steady=true')
    if args.density:
        flags.append('-Dfixture.densityBench=true')
    if args.overworld:
        flags.append('-Dfixture.overworld=true')
    if args.verify:
        flags.extend(['-Dmixin.debug.export=true', '-Dbtaopt.audit=true'])
    if args.recorder:
        flags += ['-Dbta.timing.enabled=true', '-Dbta.timing.output=capture']
    command = ['unshare', '-Urn', 'java', *flags, '-cp', os.pathsep.join(map(str, DEPS)),
               'net.fabricmc.loader.impl.launch.knot.KnotClient', '--gameDir', str(game),
               '--username', 'Fixture', '--uuid', '00000000-0000-0000-0000-000000000001',
               '--width', '854', '--height', '480']
    env = dict(os.environ, XDG_SESSION_TYPE='x11', ALSOFT_DRIVERS='null')
    env.pop('WAYLAND_DISPLAY', None)
    start = time.monotonic()
    with (game/'game.log').open('w') as log:
        result = subprocess.run(command, cwd=game, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=160)
    meta = dict(elapsed=time.monotonic()-start, hashes={m.name:digest(m) for m in [*mods, *DEPS]},
                enabled=enabled, rd=args.rd, verify=args.verify, density=args.density, overworld=args.overworld,
                snapshot=args.snapshot, source=source.name if source else None)
    (game/'run.json').write_text(json.dumps(meta, indent=2))
    output = (game/'game.log').read_text(errors='replace')
    print('\n'.join(s for s in output.splitlines() if 'FIXTURE' in s)[-1400:], flush=True)
    if result.returncode or 'FabricLoader/Mixin/ERROR' in output or 'Minecraft has crashed' in output or 'Shutting Down' not in output or 'FIXTURE complete' not in output:
        raise RuntimeError(game/'game.log')
    if enabled != ('class dev.kxnar.bta.DirtyList' in output):
        raise RuntimeError('Unexpected renderer hook state')
    if enabled and args.verify:
        hooks = {p.name for p in (game/'.mixin.out/class/net/minecraft').rglob('*.class')
                 if b'opt$' in p.read_bytes()}
        required = {x+'.class' for x in (
            'AtlasStitcher TextureRegistry RenderGlobal ChunkRendererMultiDraw VertexBuffer '
            'World ChunkProviderThreaded$ChunkGenThread Chunk ChunkGeneratorResult RegionFile '
            'ChunkLoaderRegionAsync Buffer SoundEntry BiomeRangeLookup ChunkCache '
            'ChunkLoaderRegion ChunkProviderThreaded ChunkReaderVersion2 ChunkReaderVersion3 '
            'LightmapHelper PortalHandler RecipeRegistry RecipeSymbol RegionFileCache Texture '
            'TextureManager LightingEngineLegacy BlockModelDispatcher ParticleEngine '
            'GuidebookPageManager GuidebookSectionCrafting').split()}
        if args.overworld:
            required = {x+'.class' for x in ('ChunkGenerator', 'SurfaceGeneratorOverworld',
                                              'DensityGeneratorOverworld', 'ChunkProviderThreaded')}
            if 'AUDIT parallel density verified' not in output and len(os.sched_getaffinity(0)) >= 4:
                raise RuntimeError('Parallel density audit did not execute')
        elif not any('AUDIT recycled light updates=' in line and int(line.split('=')[-1]) > 0
                   for line in output.splitlines()):
            raise RuntimeError('Lighting pool inactive')
        if not args.overworld and ('AUDIT dirty passes=500' not in output or 'AUDIT identical uploads=' not in output):
            raise RuntimeError('Missing dirty-selection or upload audit')
        if not args.overworld:
            required.add('ChunkGenerator.class')
        if required - hooks:
            raise RuntimeError(f'Missing transformed targets: {required - hooks}')
    # Keep evidence and disposable saves. Drop duplicate copies of local game resources.
    for path in (game/'resources', game/'mods'):
        shutil.rmtree(path)
    return game


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--rd', type=int, default=8)
    p.add_argument('--order', default='A', help='A = control, B = mod')
    p.add_argument('--cross', action='store_true', help='reopen with the opposite build')
    p.add_argument('--reopen', action='store_true')
    p.add_argument('--overworld', action='store_true')
    p.add_argument('--verify', action='store_true')
    p.add_argument('--density', action='store_true', help='time serial and parallel noise on a private generator')
    p.add_argument('--steady', type=Path, help='measure 4096 frames from an existing disposable run folder')
    p.add_argument('--legacy', action='store_true')
    p.add_argument('--recorder', type=Path)
    args = p.parse_args()
    if args.steady and (args.verify or args.cross or args.reopen or args.density or not args.overworld):
        p.error('Use --steady only with --overworld and fresh measurement processes')
    args.snapshot = saved_input(args.steady) if args.steady else None
    if args.steady:
        origin = json.loads((args.steady/'run.json').read_text())
        if not origin['overworld'] or origin['rd'] != args.rd or origin['verify']:
            p.error('Use an ordinary overworld save at the same render distance')
    if args.density and (args.verify or args.order != 'B' or not args.overworld):
        p.error('Use --density with --overworld --order B and no audit')
    if not args.order or set(args.order) - set('AB') or not 2 <= args.rd <= 32:
        p.error('Use an A/B order and render distance between 2 and 32')
    for variant in args.order:
        fresh = run(args, variant == 'B', args.steady)
        if args.reopen or args.cross:
            run(args, (variant == 'B') != args.cross, fresh)

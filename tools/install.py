#!/usr/bin/env python3
"""Put the mod into Prism Launcher.

  install.py          make a new instance "BTA-Optimisations". It gets no accounts, settings or worlds.
  install.py update   replace the mod in every instance that already has it
"""
import os
import shutil
import sys
import tempfile
from pathlib import Path
from project import Game

PATCHES = ('net.minecraft', 'org.lwjgl', 'custom.jarmod.bta', 'net.fabricmc.fabric-loader')


def create(game, destination):
    if destination.exists() or destination.is_symlink():
        raise FileExistsError(f'Instance already exists: {destination}')
    root = game.instance / 'minecraft/resources'
    if root.is_symlink() or any(p.is_symlink() for p in root.rglob('*')):
        raise ValueError('Refusing linked resources')
    destination.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        stage = Path(tmp)/'new'
        for rel in ['mmc-pack.json', 'pathmap.json', 'libraries/'+game.loader.name,
                    *[f'patches/{name}.json' for name in PATCHES]]:
            target = stage / rel
            target.parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(game.instance/rel, target)
        shutil.copytree(root, stage/'minecraft/resources')
        folder = stage / 'minecraft/mods'
        folder.mkdir()
        shutil.copyfile(game.mod, folder/game.mod.name)
        java = shutil.which('java') if os.name == 'nt' else '/usr/lib/jvm/java-17-openjdk/bin/java'
        if not java:
            raise FileNotFoundError('Java 17 must be on PATH')
        (stage/'instance.cfg').write_text(
            '[General]\nInstanceType=OneSix\nname=BTA Optimisations\n'
            'OverrideMemory=true\nMinMemAlloc=512\nMaxMemAlloc=2048\n'
            'OverrideJavaLocation=true\nAutomaticJava=false\n'
            f'JavaPath={Path(java).as_posix()}\n'
            'OverrideJavaArgs=true\nJvmArgs=\n')
        stage.rename(destination)
    print('Created', destination)


def update(mod, instances):
    """Replace the mod, and nothing else, wherever it is in use. The jar before it is kept beside the mods folder."""
    done = []
    for folder in sorted(instances.glob('*/minecraft/mods')):
        old = sorted(p for p in folder.glob('bta-optimisations-*.jar') if p.is_file() and not p.is_symlink())
        if not old:
            continue
        target = folder / mod.name
        if old != [target] or target.read_bytes() != mod.read_bytes():
            shutil.copyfile(old[-1], folder.parent/'bta-optimisations-previous.jar')
            # A game that is running keeps the file that it has open.
            fresh = folder / '.bta-optimisations.new'
            shutil.copyfile(mod, fresh)
            os.replace(fresh, target)
            for path in old:
                if path != target:
                    path.unlink()
        done.append(folder.parent.parent)
        print('Updated', folder.parent.parent)
    if not done:
        print('No instance has the mod')
    return done


if __name__ == '__main__':
    if sys.argv[1:] not in ([], ['update']):
        raise SystemExit(__doc__)
    game = Game()
    if not game.mod.is_file():
        raise SystemExit(f'Build the mod first: {game.mod} is missing')
    if sys.argv[1:] == ['update']:
        update(game.mod, game.prism/'instances')
    else:
        create(game, game.prism/'instances/BTA-Optimisations')

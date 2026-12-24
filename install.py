#!/usr/bin/env python3
"""Create one independent Prism instance without importing accounts, settings or worlds.

  install.py update   put the build into every instance that already has the mod
"""
import os
import shutil
import sys
import tempfile
from pathlib import Path
from build import PRISM, INSTANCE, DEPS, MOD, LOADER, verify

PATCHES = ('net.minecraft', 'org.lwjgl', 'custom.jarmod.bta', 'net.fabricmc.fabric-loader')


def create(destination):
    if destination.exists() or destination.is_symlink():
        raise FileExistsError(f'Instance already exists: {destination}')
    verify([*DEPS, MOD])
    root = INSTANCE / 'minecraft/resources'
    if root.is_symlink() or any(p.is_symlink() for p in root.rglob('*')):
        raise ValueError('Refusing linked resources')
    destination.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        stage = Path(tmp)/'new'
        for rel in ['mmc-pack.json', 'pathmap.json', 'libraries/'+LOADER.name,
                    *[f'patches/{name}.json' for name in PATCHES]]:
            target = stage / rel
            target.parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(INSTANCE/rel, target)
        shutil.copytree(root, stage/'minecraft/resources')
        folder = stage / 'minecraft/mods'
        folder.mkdir()
        shutil.copyfile(MOD, folder / MOD.name)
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


def update(instances):
    """Replace the mod, and nothing else, wherever it is in use. The jar before it is kept beside the mods folder."""
    done = []
    for folder in sorted(instances.glob('*/minecraft/mods')):
        old = sorted(p for p in folder.glob('bta-optimisations-*.jar') if p.is_file() and not p.is_symlink())
        if not old:
            continue
        target = folder / MOD.name
        if old != [target] or target.read_bytes() != MOD.read_bytes():
            shutil.copyfile(old[-1], folder.parent/'bta-optimisations-previous.jar')
            # A game that is running keeps the file that it has open.
            fresh = folder / '.bta-optimisations.new'
            shutil.copyfile(MOD, fresh)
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
    if sys.argv[1:] == ['update']:
        verify([MOD])
        update(PRISM/'instances')
    elif sys.argv[1:]:
        raise SystemExit(__doc__)
    else:
        create(PRISM/'instances/BTA-Optimisations')

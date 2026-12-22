#!/usr/bin/env python3
"""Create one independent Prism instance without importing accounts, settings or worlds."""
import os
import shutil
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


if __name__ == '__main__':
    create(PRISM/'instances/BTA-Optimisations')

#!/usr/bin/env python3
"""Create one independent Prism instance without importing accounts, settings or worlds."""
import argparse
from pathlib import Path
import shutil
import tempfile
import urllib.request
from build import (PRISM, INSTANCE, DEPS, MOD, BAGS, CATALYST, HALP, MENU, PINS,
                   LOADER, digest, verify)

DOWNLOADS = {
    BAGS: 'https://github.com/MinecraftLabs/better-with-bags/releases/download/v1.0.5/better_with_bags-1.0.5%2B8.0.1.jar',
    CATALYST: 'https://maven.thesignalumproject.net/releases/sunsetsatellite/catalyst-core/3.0.5/catalyst-core-3.0.5.jar',
}
PATCHES = ('net.minecraft', 'org.lwjgl', 'custom.jarmod.bta', 'net.fabricmc.fabric-loader')


def dependencies():
    for path, url in DOWNLOADS.items():
        if not path.exists():
            path.parent.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
                staged = Path(tmp)/path.name
                with urllib.request.urlopen(url, timeout=45) as response, staged.open('xb') as dest:
                    shutil.copyfileobj(response, dest)
                if digest(staged) != PINS[path]:
                    raise ValueError(f'Unexpected dependency: {path.name}')
                staged.rename(path)
        verify([path])


def create(destination, bags):
    if destination.exists() or destination.is_symlink():
        raise FileExistsError(f'Instance already exists: {destination}')
    verify([*DEPS, MOD])
    mods = [MOD]
    if bags:
        dependencies()
        verify([HALP, MENU])
        mods.extend([HALP, MENU, BAGS, CATALYST])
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
        for mod in mods:
            name = {BAGS: 'better_with_bags-1.0.5+8.0.1.jar',
                    CATALYST: 'catalyst-core-3.0.5.jar'}.get(mod, mod.name)
            shutil.copyfile(mod, folder/name)
        (stage/'instance.cfg').write_text(
            '[General]\nInstanceType=OneSix\nname=BTA Optimisations\n'
            'OverrideMemory=true\nMinMemAlloc=512\nMaxMemAlloc=2048\n'
            'OverrideJavaLocation=true\nAutomaticJava=false\n'
            'JavaPath=/usr/lib/jvm/java-17-openjdk/bin/java\n'
            'OverrideJavaArgs=true\nJvmArgs=\n')
        stage.rename(destination)
    print('Created', destination)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--bags', action='store_true')
    parser.add_argument('--deps-only', action='store_true')
    args = parser.parse_args()
    if args.deps_only:
        dependencies()
    else:
        create(PRISM/'instances/BTA-Optimisations', args.bags)

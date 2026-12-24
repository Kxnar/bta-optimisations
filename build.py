#!/usr/bin/env python3
"""Build against the named Prism distribution. No remapping, game repack or downloads.

  build.py          build and test
  build.py install  the same, then update every Prism instance that has the mod
  build.py mod      only build
"""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent
OUT = Path(os.environ.get('BTA_BUILD_DIR', ROOT / 'build')).resolve()
WINDOWS = os.name == 'nt'
DEFAULT_PRISM = (Path(os.environ.get('APPDATA', Path.home()))/'PrismLauncher' if WINDOWS
                 else Path.home()/'.local/share/PrismLauncher')
PRISM = Path(os.environ.get('PRISM', DEFAULT_PRISM)).resolve()
LIB = PRISM / 'libraries'
LOADER_PATH = 'libraries/fabric-loader-0.18.4-bta.11.jar'
# The benchmarks can also load these mods from the instance.
MOD_PATHS = ('minecraft/mods/halplibe-6.2.0+8.0.1.jar', 'minecraft/mods/modmenu-bta-5.0.2.jar',
             'minecraft/mods/legacyui-2.1.0-8.0.1.jar')


def find_instance(instances, name=None):
    """The named instance, or else the one with the pinned loader and the most of MOD_PATHS, first by name."""
    if name:
        return instances / name
    found = sorted(p.parent.parent for p in instances.glob('*/'+LOADER_PATH))
    return max(found, key=lambda p: sum((p/mod).is_file() for mod in MOD_PATHS), default=instances/'BTA')


INSTANCE = find_instance(PRISM/'instances', os.environ.get('BTA_SOURCE'))
LOADER = INSTANCE / LOADER_PATH
CLIENT = LIB / 'net/betterthanadventure/bta-client/v8.0.1/bta-client-v8.0.1-client.jar'
MIXIN = LIB / 'net/fabricmc/sponge-mixin/0.17.0+mixin.0.8.7/sponge-mixin-0.17.0+mixin.0.8.7.jar'
BASE = LIB / 'com/mojang/minecraft/b1.7.3/minecraft-b1.7.3-client.jar'
MOD = OUT / 'libs/bta-optimisations-0.2.0.jar'
PROBE = OUT / 'probe.jar'
HALP, MENU, LEGACY = (INSTANCE/mod for mod in MOD_PATHS)
PINS = {
    LOADER: 'd498d0279a4a72fbc95b56a9c9f8be4ffc5838d516423ec11f21899abe86e4f9',
    CLIENT: '389f042bfd5c02f2bb282303a679a2371e6d6d8c80c6d7afec0a9f48c749b982',
    MIXIN: 'e7889fcd185e4199052dcbcf0fe2128581cbf8630aea7feb37429667b1ba49a9',
    HALP: 'e356322d5ce3fda6631a322347451d5ad85704207870c0937d6193a9bc9f1738',
    MENU: '29f0c4322cebed443e542aa97e892701477e9dacda79fda370f660f2d9c10c33',
    LEGACY: '2f4afb46d30f5bd6c68289fef183ec03eb2172ae9995ace4901d4e40145432e9',
}
DEPS = [LOADER, CLIENT, BASE, MIXIN]
for name in ('asm', 'asm-analysis', 'asm-commons', 'asm-tree', 'asm-util'):
    DEPS.append(LIB / f'org/ow2/asm/{name}/9.9/{name}-9.9.jar')
for name in ('lwjgl', 'lwjgl-glfw', 'lwjgl-openal', 'lwjgl-opengl', 'lwjgl-stb'):
    for suffix in ('', '-natives-windows' if WINDOWS else '-natives-linux'):
        path = LIB / f'org/lwjgl/{name+suffix}/3.3.3/{name+suffix}-3.3.3.jar'
        if suffix and not path.exists():
            path = LIB / f'org/lwjgl/{name}/3.3.3/{name}-3.3.3{suffix}.jar'
        DEPS.append(path)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify(paths):
    for p in paths:
        if p == LOADER and not p.is_file():
            raise SystemExit(f'No {p.name} in {INSTANCE}. Install that loader in a BTA 8.0.1 instance, '
                             'or set PRISM or BTA_SOURCE to where it is.')
        if not p.is_file() or (p in PINS and digest(p) != PINS[p]):
            raise SystemExit(f'Missing or unexpected file: {p}')


VULKAN = {
    'lwjgl-vulkan-3.3.3.jar': 'd7715b77abb79c02c2b1928c0b3686762deccfbfd36a4c676c170c1eb138de78',
    'lwjgl-shaderc-3.3.3.jar': 'e0dd074be9137e3359e66d911f7b2ee2be6050bf6f0809244bd8206141dd6a49',
    'lwjgl-shaderc-3.3.3-natives-windows.jar': 'fa0667c4c6982378a4f2f479064637adfe0c0d2353ae930fed73073e903ad10d',
    'lwjgl-shaderc-3.3.3-natives-linux.jar': 'ef038e4e541b30a4158d2ea7c89a640a197a173afe78064537e918845c7c9ec7',
}


def vulkan_deps():
    deps = []
    for name, expected in VULKAN.items():
        path = OUT/'vulkan'/name
        if not path.is_file() or digest(path)!=expected:
            raise SystemExit(f'Missing or unexpected LWJGL binding: {path}')
        deps.append(path)
    return deps


def nested(path):
    """An LWJGL jar as Fabric wants it inside a mod. This is what Loom generates."""
    name = path.name.removesuffix('.jar').replace('-3.3.3', '')
    info = {'schemaVersion': 1, 'id': 'org_lwjgl_'+name, 'version': '3.3.3', 'name': name,
            'custom': {'fabric-loom:generated': True}}
    out = io.BytesIO()
    with zipfile.ZipFile(path) as old, zipfile.ZipFile(out, 'w') as jar:
        for entry in sorted(old.namelist()):
            if entry.endswith('/') or entry.startswith('META-INF/versions/') or entry.endswith(('.git', '.sha1', 'module-info.class')):
                continue
            jar.writestr(zipfile.ZipInfo(entry), old.read(entry), zipfile.ZIP_DEFLATED)
        jar.writestr(zipfile.ZipInfo('fabric.mod.json'), json.dumps(info), zipfile.ZIP_DEFLATED)
    return out.getvalue()


def compile_set(name, target, extra=()):
    src = ROOT / 'src' / name
    vulkan = name == 'main'
    verify([*DEPS, *extra])
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT) as tmp:
        compile_deps = [*DEPS, *extra]
        sources = sorted((src/'java').rglob('*.java'))
        if vulkan:
            compile_deps += vulkan_deps()
            sources += sorted((ROOT/'src/vulkan/java').rglob('*.java'))
        if name in ('main','probe','bench'):
            # Use exactly the MixinExtras version already bundled in the pinned loader.
            with zipfile.ZipFile(LOADER) as loader:
                annotations = Path(tmp)/'mixinextras.jar'
                annotations.write_bytes(loader.read('META-INF/jars/mixinextras-fabric-0.5.0.jar'))
                compile_deps.append(annotations)
        # Keep the command below Windows' CreateProcess limit, including long checkout paths.
        argfile = Path(tmp)/'sources.txt'
        argfile.write_text(''.join(f'"{p.as_posix()}"\n' for p in sources), encoding='utf-8')
        subprocess.run(['javac', '-J-Dfile.encoding=UTF-8', '--release', '17', '-proc:none', '-encoding', 'UTF-8',
                        '-cp', os.pathsep.join(map(str, compile_deps)), '-d', tmp,
                        '@'+str(argfile)], check=True)
        argfile.unlink()
        if name in ('main','probe','bench'):
            annotations.unlink()
        with zipfile.ZipFile(target, 'w') as jar:
            for base in (Path(tmp), src/'resources'):
                for path in sorted(base.rglob('*')):
                    if path.is_file():
                        entry = path.relative_to(base).as_posix()
                        if name == 'main' and not (entry.startswith('dev/kxnar/bta/') or
                                                    entry in ('fabric.mod.json', 'btaopt.mixins.json')):
                            raise ValueError(entry)
                        data = path.read_bytes()
                        if name == 'main' and entry == 'fabric.mod.json':
                            info = json.loads(data)
                            info['jars'] = [{'file': 'META-INF/jars/'+p.name} for p in vulkan_deps()]
                            data = json.dumps(info, indent=2).encode()
                        jar.writestr(zipfile.ZipInfo(entry), data, zipfile.ZIP_DEFLATED)
            if name == 'main':
                for path in vulkan_deps():
                    jar.writestr(zipfile.ZipInfo('META-INF/jars/'+path.name), nested(path))
    print(digest(target), target)


if __name__ == '__main__':
    if sys.argv[1:] == ['probe']:
        compile_set('probe', PROBE)
    elif sys.argv[1:] == ['mod']:
        compile_set('main', MOD)
    elif sys.argv[1:] not in ([], ['install']):
        raise SystemExit(__doc__)
    else:
        # The Python checks do not read the build output, so run them beside the compiler.
        checks = subprocess.Popen([sys.executable, '-m', 'unittest', 'discover', '-s', 'src/test/python'], cwd=ROOT)
        try:
            compile_set('main', MOD)
            tests = OUT / 'test.jar'
            compile_set('test', tests, [MOD])
            # Initializing the pinned lighting engine can create a Log4J file.
            with tempfile.TemporaryDirectory(dir=OUT) as work:
                subprocess.run(['java', '-ea', '-cp', os.pathsep.join(str(p.resolve()) for p in [tests, MOD, *DEPS]),
                                'dev.kxnar.bta.Tests'], cwd=work, check=True)
        finally:
            failed = checks.wait()
        if failed:
            raise SystemExit(failed)
        if sys.argv[1:] == ['install']:
            subprocess.run([sys.executable, str(ROOT/'install.py'), 'update'], check=True)

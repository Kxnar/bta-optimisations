"""Where things are. Gradle knows how to find the game, so this asks it once and remembers the answer."""
import json
import os
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WINDOWS = os.name == 'nt'
OUT = Path(os.environ.get('BTA_BUILD_DIR', ROOT/'build')).resolve()


def gradle(*tasks):
    wrapper = ROOT/('gradlew.bat' if WINDOWS else 'gradlew')
    if subprocess.run([wrapper, '-q', *tasks], cwd=ROOT).returncode:
        raise SystemExit('The build failed.')


class Game:
    """The files that make up the game, as Gradle's describeGame task lists them."""

    def __init__(self):
        description = OUT/'game.json'
        if not description.exists():
            gradle('describeGame')
        found = json.loads(description.read_text())
        self.prism = Path(found['prism'])
        self.instance = Path(found['instance'])
        self.loader = Path(found['loader'])
        self.classpath = [Path(p) for p in found['classpath']]
        self.mod = Path(found['mod'])
        self.bench = Path(found['bench'])

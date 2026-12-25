"""The installer, with made-up instances."""
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

import install


class Install(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_minimal_copy_and_no_replacement(self):
        source, target = self.root/'source', self.root/'destination'
        loader = source/'libraries/loader.jar'
        mod = self.root/'standalone.jar'
        expected = ['mmc-pack.json', 'pathmap.json', 'libraries/loader.jar',
                    *[f'patches/{p}.json' for p in install.PATCHES], 'minecraft/resources/sounds/sample']
        unrelated = ['minecraft/saves/test/level.dat', 'minecraft/mods/other.jar',
                     'minecraft/options.txt', 'instance.cfg', 'accounts.json']
        for rel in expected + unrelated:
            (source/rel).parent.mkdir(exist_ok=True, parents=True)
            (source/rel).write_text(rel)
        mod.write_text('fixture')
        game = SimpleNamespace(instance=source, loader=loader, mod=mod)
        with redirect_stdout(StringIO()):
            install.create(game, target)
        files = {str(p.relative_to(target)) for p in target.rglob('*') if p.is_file()}
        self.assertEqual(files, set(expected) | {'instance.cfg', 'minecraft/mods/standalone.jar'})
        for rel in expected:
            self.assertEqual((target/rel).read_text(), rel)
        (target/'instance.cfg').write_text('changed')
        with self.assertRaises(FileExistsError):
            install.create(game, target)
        self.assertEqual((target/'instance.cfg').read_text(), 'changed')
        (source/'minecraft/resources/linked').symlink_to(source/'accounts.json')
        with self.assertRaises(ValueError):
            install.create(game, self.root/'linked-destination')
        self.assertFalse((self.root/'linked-destination').exists())
        for rel in expected + unrelated:
            self.assertEqual((source/rel).read_text(), rel)

    def test_update_touches_only_our_jar(self):
        mod = self.root/'bta-optimisations-2.jar'
        mod.write_text('new')
        files = {'used/minecraft/mods/bta-optimisations-1.jar': 'old', 'used/minecraft/mods/other.jar': 'other',
                 'used/minecraft/options.txt': 'options', 'used/minecraft/saves/a/level.dat': 'world',
                 'without/minecraft/mods/other.jar': 'other',
                 'off/minecraft/mods/bta-optimisations-1.jar.disabled': 'off'}
        for rel, text in files.items():
            (self.root/'instances'/rel).parent.mkdir(exist_ok=True, parents=True)
            (self.root/'instances'/rel).write_text(text)
        with redirect_stdout(StringIO()):
            for _ in range(2):
                self.assertEqual(install.update(mod, self.root/'instances'), [self.root/'instances/used'])
        del files['used/minecraft/mods/bta-optimisations-1.jar']
        files |= {'used/minecraft/mods/bta-optimisations-2.jar': 'new', 'used/minecraft/bta-optimisations-previous.jar': 'old'}
        self.assertEqual({str(p.relative_to(self.root/'instances')): p.read_text()
                          for p in (self.root/'instances').rglob('*') if p.is_file()}, files)

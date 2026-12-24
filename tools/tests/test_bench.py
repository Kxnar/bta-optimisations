from types import SimpleNamespace
import unittest

from bench import check_log, split_client
from play import printed


class Benchmark(unittest.TestCase):
    args = SimpleNamespace(size='1920x1080', resize=False, reopen=0, pairs=0, flag=[])
    base = 'BENCH display 1920x1080 renderer=GPU\nBENCH complete\n'
    vk = base + 'Vulkan renderer on GPU\nVulkan window 1920x1080, 4 images, present mode 0\nVulkan closed after 55 pictures'

    def test_drive_letter(self):
        path = r'C:\Game Files\client.jar'
        self.assertEqual((path, 'auto'), split_client(path))
        self.assertEqual((path, 'vk'), split_client(path + ':vk'))
        with self.assertRaises(ValueError):
            split_client(path + ':bad')

    def test_script_lines(self):
        log = '[09:00:00] [LogUtils/INFO]: [STDOUT]: PLAY start slot=0\nPLAY end slot=1\nSHOT PLAY x.png\n'
        self.assertEqual(['start slot=0', 'end slot=1'], printed(log, 'PLAY'))
        self.assertEqual(['PLAY x.png'], printed(log, 'SHOT'))

    def test_measurement(self):
        check_log('stock', 'game.log', self.base, 0, self.args)
        check_log('mod.jar:vk', 'game.log', self.vk, 0, self.args)
        for log in (self.base, self.vk.replace('55', '0'), self.vk.replace('window 1920', 'window 1280'),
                    self.vk.replace('display 1920', 'display 1280'), self.vk + '\nBENCH fill TIMEOUT'):
            with self.subTest(log), self.assertRaises(SystemExit):
                check_log('mod.jar:vk', 'game.log', log, 0, self.args)
        with self.assertRaises(SystemExit):
            check_log('mod.jar:gl', 'game.log', self.vk, 0, self.args)
        with self.assertRaises(SystemExit):
            check_log('stock', 'game.log', self.base, 1, self.args)

    def test_reopen(self):
        args = SimpleNamespace(**{**vars(self.args), 'reopen': 2})
        good = ('[STDOUT]: BENCH reopened columns=121 objects=45 saving=0 loading=0 contents=0 unexplained=0\n'
                'BENCH since then ticks=24 changed=13 {entity EntityFallingBlock.tick=13}\n')
        check_log('stock', 'game.log', self.base + good*2, 0, args)
        for bad in ('saving=1', 'loading=2', 'contents=3', 'unexplained=40'):
            name = bad.split('=')[0]
            with self.subTest(bad), self.assertRaises(SystemExit):
                check_log('stock', 'game.log', self.base + good + good.replace(name + '=0', bad), 0, args)
        with self.subTest('missing'), self.assertRaises(SystemExit):
            check_log('stock', 'game.log', self.base + good, 0, args)

    def test_pairs(self):
        args = SimpleNamespace(**{**vars(self.args), 'pairs': 2})
        same = 'BENCH pair 0 differing=1500 visible=90 of=100000 a.png b.png\n'
        check_log('stock', 'game.log', self.base + same + same.replace('pair 0', 'pair 1'), 0, args)
        for pairs in (same, same + 'BENCH pair 1 differing=2100 visible=90 of=100000 c.png d.png\n',
                      same + 'BENCH pair 1 differing=1500 visible=110 of=100000 c.png d.png\n'):
            with self.subTest(pairs), self.assertRaises(SystemExit):
                check_log('stock', 'game.log', self.base + pairs, 0, args)

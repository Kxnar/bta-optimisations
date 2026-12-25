from types import SimpleNamespace
import unittest

from bench import split_client, validate
from play import lines


class Benchmark(unittest.TestCase):
    args = SimpleNamespace(size='1920x1080', resize=False, reopen=0)
    base = 'BENCH display 1920x1080 renderer=GPU\nBENCH complete\n'
    vk = base + 'VULKAN_ONLY api=none device=GPU\nVK_SWAPCHAIN 1920x1080 images=4 mode=0\nVULKAN_EXIT presents=55 draws=500'

    def test_drive_letter(self):
        path = r'C:\Game Files\client.jar'
        self.assertEqual((path, 'auto'), split_client(path))
        self.assertEqual((path, 'vk'), split_client(path + ':vk'))
        with self.assertRaises(ValueError):
            split_client(path + ':bad')

    def test_script_lines(self):
        log = '[09:00:00] [LogUtils/INFO]: [STDOUT]: PLAY start slot=0\nPLAY end slot=1\nSHOT PLAY x.png\n'
        self.assertEqual(['start slot=0', 'end slot=1'], lines(log, 'PLAY'))
        self.assertEqual(['PLAY x.png'], lines(log, 'SHOT'))

    def test_measurement(self):
        validate('stock', '.', self.base, 0, self.args)
        validate('mod.jar:vk', '.', self.vk, 0, self.args)
        for log in (self.base, self.vk.replace('55', '0'), self.vk.replace('SWAPCHAIN 1920', 'SWAPCHAIN 1280'),
                    self.vk.replace('display 1920', 'display 1280'), self.vk + '\nBENCH fill TIMEOUT'):
            with self.subTest(log), self.assertRaises(SystemExit):
                validate('mod.jar:vk', '.', log, 0, self.args)
        with self.assertRaises(SystemExit):
            validate('mod.jar:gl', '.', self.vk, 0, self.args)
        with self.assertRaises(SystemExit):
            validate('stock', '.', self.base, 1, self.args)

    def test_reopen(self):
        args = SimpleNamespace(**{**vars(self.args), 'reopen': 2})
        good = ('[STDOUT]: BENCH reopened columns=121 objects=45 saving=0 loading=0 contents=0 unexplained=0\n'
                'BENCH since then ticks=24 changed=13 {entity EntityFallingBlock.tick=13}\n')
        validate('stock', '.', self.base + good*2, 0, args)
        for bad in ('saving=1', 'loading=2', 'contents=3', 'unexplained=40'):
            name = bad.split('=')[0]
            with self.subTest(bad), self.assertRaises(SystemExit):
                validate('stock', '.', self.base + good + good.replace(name + '=0', bad), 0, args)
        with self.subTest('missing'), self.assertRaises(SystemExit):
            validate('stock', '.', self.base + good, 0, args)

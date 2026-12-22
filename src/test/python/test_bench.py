from types import SimpleNamespace
import unittest

from bench import split_client, validate


class Benchmark(unittest.TestCase):
    args = SimpleNamespace(size='1920x1080', resize=False)
    base = 'BENCH display 1920x1080 renderer=GPU\nBENCH complete\n'
    vk = base + 'VULKAN_ONLY api=none device=GPU\nVK_SWAPCHAIN 1920x1080 images=4 mode=0\nVULKAN_EXIT presents=55 draws=500'

    def test_drive_letter(self):
        path = r'C:\Game Files\client.jar'
        self.assertEqual((path, 'auto'), split_client(path))
        self.assertEqual((path, 'vk'), split_client(path + ':vk'))
        with self.assertRaises(ValueError):
            split_client(path + ':bad')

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

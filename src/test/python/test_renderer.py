"""Renderer results need evidence of real draws and complete diagnostic boundaries."""
import unittest
from report import resident


class Resident(unittest.TestCase):
    record = ('RESIDENT backend=gl driver=AMD\n'
              'RESIDENT draws=9 dispatches=3 cubes=4 other=7 merged=0 bytes=256/1024 '
              'commands=80 restored=512 jobs=10 used=9 cancelled=1 peak=6 pending=0\n')

    def test_gl_active(self):
        resident(dict(renderer='gl', terrain_views=True), self.record)
        for old,new in [('draws=9','draws=0'), ('dispatches=3','dispatches=0'),
                        ('peak=6','peak=7'), ('pending=0','pending=1'),
                        ('restored=512','restored=0'), ('backend=gl','backend=vulkan')]:
            with self.subTest(old), self.assertRaises(ValueError):
                resident(dict(renderer='gl', terrain_views=True),self.record.replace(old,new))

    def test_variant_requires_evidence(self):
        for variant in ('greedy','hiz','native_replay'):
            with self.subTest(variant), self.assertRaises(ValueError):
                resident({'renderer':'gl',variant:True},self.record)
        resident(dict(renderer='gl',greedy=True,hiz=True),
                 self.record.replace('merged=0','merged=2')+'HIZ passes=10 audited_rejections=3')
        with self.assertRaises(ValueError):
            resident(dict(renderer='vulkan'), self.record.replace('backend=gl','backend=vulkan'))

    def test_native_draws(self):
        log=self.record.replace('backend=gl','backend=interop')+(
            'VK_DEVICE AMD uuid=matched queue=0\nVK_SWAPCHAIN 854x480 images=3 mode=0\n'
            'VK_LIVE device=AMD draws=9 commands=10 presents=3 dispatches=9 checked=200 batches=4 opaque=5 translucent=4 skipped=0')
        meta=dict(renderer='interop',verify=True)
        resident(meta,log)
        for field in ('dispatches=9','checked=200','presents=3','translucent=4','uuid=matched','VK_SWAPCHAIN'):
            with self.subTest(field), self.assertRaises(ValueError):
                resident(meta,log.replace(field,'absent'))

    def test_fallback(self):
        for setting in ('gl41','legacy'):
            meta={'renderer':'gl', setting:True}
            resident(meta,'')
            with self.assertRaises(ValueError):
                resident(meta,self.record)

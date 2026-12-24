"""Renderer results need evidence of real draws and complete diagnostic boundaries."""
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from report import resident, vulkan_trace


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

    def test_full_client(self):
        log=('VULKAN_ONLY api=none device=test\nVK_SWAPCHAIN 854x480 images=3 mode=0\n'
             'VULKAN_FIRST draws=2\nVULKAN_TERRAIN first=16 commands=9\n'
             'VULKAN_EXIT presents=430 draws=800 terrain=400 indexed=350 first=16 '
             'upload=900 peak=500 remaining=0 waits_ns=7 readbacks=2 pipelines=16 '
             'jobs=6 used=4 cancelled=2 peak=5 pending=0')
        meta=dict(renderer='vulkan',terrain_views=True)
        resident(meta,log)
        off='\nGAME_FRAME frames=0 worlds=0 materials=0 early=0 hud=0 glyph_reuse=0 glyph_rebuild=0'
        on='\nGAME_FRAME frames=12 worlds=10 materials=20 early=9 hud=8 glyph_reuse=3 glyph_rebuild=5'
        resident(dict(meta,stock_frame=True),log+off)
        resident(dict(meta,early_present=True,hud_trial=True),log+on)
        effects='\nFRAME_EFFECTS hand=10 overlay=6 world=10 final=13 weather=4 sky=7 clouds=8 aurora=0'
        resident(meta,log+on+effects)
        diagnostics=log+on+effects+' models=3 tiles=8 debug=1 atlas=1 reference_hud=1\nHUD_ATLAS rgba=1639680 matched=true'
        fixture=dict(meta,all_effects=True,rd=8,dense_scene=True)
        resident(fixture,diagnostics)
        for key in ('models=3','tiles=8','debug=1','atlas=1','reference_hud=1','weather=4','clouds=8','sky=7'):
            with self.subTest(key), self.assertRaises(ValueError):
                resident(fixture,diagnostics.replace(key,key[:-1]+'0'))
        for old,new in [('hand=10','hand=9'),('world=10','world=8'),('final=13','final=0'),('sky=7','sky=12')]:
            with self.subTest(old), self.assertRaises(ValueError):
                resident(meta,log+on+effects.replace(old,new))
        with self.assertRaises(ValueError):
            resident(dict(meta,stock_frame=True),log+off+effects)
        trace=(log+on+'\nSCENE_PACKETS draws=800 merged=0 worker_draws=188 pages=2'
               '\nSCENE_VISIBILITY models=40 skin=60 text=20 particles=10 dispatches=2 cpu=5 checked=125 culled=5'
               '\nFRAME_FLIGHT delivered=9 ready=8')
        profiled=dict(meta,vk_profile=True)
        resident(profiled,trace)
        for old,new in [('draws=800 merged','draws=799 merged'),('pages=2','pages=0'),('skin=60','skin=61'),
                        ('ready=8','ready=10'),('delivered=9','delivered=10'),('culled=5','culled=126'),
                        ('cpu=5','cpu=4'),('SCENE_PACKETS','MISSING'),('SCENE_VISIBILITY','MISSING')]:
            with self.subTest(old), self.assertRaises(ValueError):
                resident(profiled,trace.replace(old,new))
        for config,witness in [({'stock_frame':True},on),({'stock_frame':True},''),
                               ({},off),({},on+on),({'early_present':True},on.replace('early=9','early=0')),
                               ({'hud_trial':True},on.replace('glyph_rebuild=5','glyph_rebuild=0'))]:
            with self.subTest(config=config,witness=witness), self.assertRaises(ValueError):
                resident(dict(meta,**config),log+witness)
        for bad in ['VK_LIVE ', 'RESIDENT backend=gl', 'Validation Error', 'VUID-test', log]:
            with self.subTest(bad), self.assertRaises(ValueError):
                resident(meta,log+'\n'+bad)
        for old,new in [('VK_SWAPCHAIN',''),('api=none',''),('VULKAN_FIRST',''),('commands=9','commands=0'),
                        ('presents=430','presents=15'),('indexed=350','indexed=401'),('jobs=6','jobs=7'),
                        ('pending=0','pending=1'),('remaining=0','remaining=2'),('readbacks=2','readbacks=0')]:
            with self.subTest(old), self.assertRaises(ValueError):
                resident(meta,log.replace(old,new))
        opt=dict(meta,verify=True,vk_swap=True,vk_packets=True,vk_cull=True,hiz=True)
        packed=(log+' packets=2/3/7 compressed=512/2048 raw=0 merged=0 restored=1000 direct=430 stale=0'
                    ' reused=20 cmd_bytes=4000 dispatches=200 pyramids=7 checked=320 rejected=71')
        resident(opt,packed)
        # A dense sign and boat fixture does not keep ambient particles alive.
        dry=trace.replace(log,packed).replace('particles=10','particles=0').replace('checked=125','checked=115')
        resident(dict(opt,dense_scene=True,vk_profile=True),dry)
        with self.assertRaises(ValueError):
            resident(dict(opt,dense_scene=True,vk_profile=True),dry.replace('skin=60','skin=0').replace('checked=115','checked=55'))
        for old,new in [('direct=430','direct=429'),('pyramids=7','pyramids=0'),('checked=320','checked=199'),
                        ('512/2048','512/512'),('restored=1000','restored=0'),('raw=0','raw=1550'),
                        ('rejected=71','rejected=321'),('dispatches=200','dispatches=0')]:
            with self.subTest(old), self.assertRaises(ValueError):
                resident(opt,packed.replace(old,new))

    def test_binding_trace(self):
        with TemporaryDirectory() as tmp:
            folder=Path(tmp)
            def write(*names):
                (folder/'init.log').write_text(''.join(f"Initializing 'org/lwjgl/opengl/{n}'\n" for n in names))
            write('Display','DisplayMode','GlobalLock','EventQueue')
            vulkan_trace(folder)
            for bad in [(), ('Display','GL'),('Display','GL41C'),('Display','EXTFramebufferObject')]:
                write(*bad)
                with self.subTest(bad), self.assertRaises(ValueError):
                    vulkan_trace(folder)

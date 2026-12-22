import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from src.test.frame_profile import rows


class FrameProfile(unittest.TestCase):
    def setUp(self):
        tmp=TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder=Path(tmp.name)
        meta=dict(vk_profile=True,enabled=True,vk_swap=True,render_route=True,rd=8,
                  hashes={'bta-optimisations-0.1.0.jar':'client','probe.jar':'harness'})
        (self.folder/'run.json').write_text(json.dumps(meta))
        self.log='VULKAN_ONLY api=none remaining=0 Shutting Down\n TEST GAME_FRAME worlds=2050 early=2050\n'
        for phase in (1,2):
            self.log+=f' TEST FRAME_WINDOW phase={phase} frames=1024 wait_ns=10 acquire_ns=2 submit_ns=4 present_ns=5 gpu_ns=50\n'
            for stage in ('setup','visibility','rebuild','opaque','tiles','hud','post'):
                self.log+=f' TEST FRAME_PASS phase={phase} stage={stage} draws=5 cpu_ns=10 gpu_ns=3 slow_ns=0\n'
            self.log+=f' TEST FRAME_LATENCY phase={phase} samples=1024 input_present_ns=101 p99_ns=2\n'

    def read(self,body):
        (self.folder/'game.log').write_text(body)
        return list(rows(self.folder))

    def test_phases(self):
        data=self.read(self.log)
        self.assertEqual([r['window'] for r in data if r['stage']=='input_to_present'],['stationary','moving'])
        self.assertEqual([r['gpu_ns'] for r in data if r['stage']=='whole_gpu'],[50,50])
        self.assertTrue(all(r['early'] for r in data))

    def test_sustained_motion_requires_every_turn(self):
        manifest=self.folder/'run.json'
        meta=json.loads(manifest.read_text())
        meta['route_cycles']=8
        manifest.write_text(json.dumps(meta))
        with self.assertRaises(ValueError):
            self.read(self.log)
        self.assertTrue(all(r['frames']==8192 for r in self.read(self.log.replace('1024','8192'))))

    def test_invalid(self):
        for a,b in [('samples=1024','samples=1023'), ('stage=opaque','stage=tiles'), ('worlds=2050','worlds=0'),
                    ('FRAME_WINDOW phase=2','FRAME_WINDOW phase=1'), ('remaining=0','remaining=42')]:
            with self.subTest(a=a),self.assertRaises(ValueError):
                self.read(self.log.replace(a,b))

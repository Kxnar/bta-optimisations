"""Exercise the driver checks and Prism staging without starting a game or using real profiles."""
from contextlib import redirect_stdout
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import build
import install
import report
import run


class Isolated(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)


class FindInstance(Isolated):
    def add(self, name, *files):
        for file in files:
            path = self.root/name/file
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch()

    def test_detects_the_loader_and_prefers_the_mods(self):
        self.add('A other loader', 'libraries/fabric-loader-0.19.5.jar')
        self.add('B plain', build.LOADER_PATH)
        self.add('C plain', build.LOADER_PATH)
        self.assertEqual('B plain', build.find_instance(self.root).name)
        self.add('D mods', build.LOADER_PATH, *build.MOD_PATHS)
        self.assertEqual('D mods', build.find_instance(self.root).name)
        self.assertEqual('C plain', build.find_instance(self.root, 'C plain').name)

    def test_nothing_installed(self):
        self.assertFalse(build.find_instance(self.root/'missing').exists())


class Install(Isolated):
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
        with patch.multiple(install, INSTANCE=source, LOADER=loader, MOD=mod, DEPS=[loader]):
            with redirect_stdout(StringIO()):
                install.create(target)
            files = {str(p.relative_to(target)) for p in target.rglob('*') if p.is_file()}
            self.assertEqual(files, set(expected) | {'instance.cfg', 'minecraft/mods/standalone.jar'})
            for rel in expected:
                self.assertEqual((target/rel).read_text(), rel)
            (target/'instance.cfg').write_text('changed')
            with self.assertRaises(FileExistsError):
                install.create(target)
            self.assertEqual((target/'instance.cfg').read_text(), 'changed')
            (source/'minecraft/resources/linked').symlink_to(source/'accounts.json')
            with self.assertRaises(ValueError):
                install.create(self.root/'linked-destination')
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
        with patch.object(install, 'MOD', mod), redirect_stdout(StringIO()):
            for _ in range(2):
                self.assertEqual(install.update(self.root/'instances'), [self.root/'instances/used'])
        del files['used/minecraft/mods/bta-optimisations-1.jar']
        files |= {'used/minecraft/mods/bta-optimisations-2.jar': 'new', 'used/minecraft/bta-optimisations-previous.jar': 'old'}
        self.assertEqual({str(p.relative_to(self.root/'instances')): p.read_text()
                          for p in (self.root/'instances').rglob('*') if p.is_file()}, files)


class Report(Isolated):
    def run_folder(self, name, enabled):
        path = self.root/name
        path.mkdir()
        hashes = {'driver.jar': 'driver'}
        if enabled:
            hashes['bta-optimisations-test.jar'] = 'mod'
        (path/'run.json').write_text(json.dumps(dict(enabled=enabled, rd=4, hashes=hashes,
                                              source=None, elapsed=12.5, verify=False, overworld=True)))
        (path/'frames.txt').write_text(''.join(f'{n * 1000000}\n' for n in range(1, 501)))
        hooks = ('class dev.kxnar.bta.DirtyList\ndev.kxnar.bta.Requests save=dev.kxnar.bta.SaveQueue\n'
                 if enabled else '')
        (path/'game.log').write_text(hooks + 'FIXTURE title ms=5000\n'
            'FIXTURE drained Loaded: 121, Queued: 0, Undecorated: 0 ticks=35\n'
            'FIXTURE threadBytes=1234567\nFIXTURE complete frames=500 quiet=180\nShutting Down\n')
        return path

    def test_exit_requires_same_save_and_all_markers(self):
        paths = []
        for enabled in (False, True):
            root = self.run_folder('quit-'+str(enabled), enabled)
            check = self.run_folder('read-'+str(enabled), False)
            paths.extend((root, check))
            for path, settings, row in (
                    (root, dict(exit_at_menu=True, quit_trial=True, click_exit_ms=8, menu_exit_ms=5),
                     'FIXTURE shutdown from menu click_ns=1000000 menu_ns=4000000'),
                    (check, dict(source=root.name), 'FIXTURE stock exit edits=81')):
                meta = path/'run.json'
                meta.write_text(json.dumps(dict(json.loads(meta.read_text()), lifecycle=True, **settings)))
                with (path/'game.log').open('a') as log:
                    log.write(row+'\n')
        with redirect_stdout(StringIO()) as result:
            report.compare(paths, exits=True)
        self.assertIn('click_exit_ms: 8.000 -> 8.000', result.getvalue())
        with self.assertRaises(ValueError):
            report.compare(paths[:-1], exits=True)
        with self.assertRaises(ValueError):
            report.compare([paths[0], paths[3], paths[2], paths[1]], exits=True)
        log = paths[-1]/'game.log'
        log.write_text(log.read_text().replace('edits=81','edits=80'))
        with self.assertRaises(ValueError):
            report.compare(paths, exits=True)

    def test_gpu_verification(self):
        path=self.run_folder('gpu',True)
        meta=path/'run.json'
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()),gpu_upload=True,verify=True)))
        log=path/'game.log'
        line='GPUUPLOAD draws=30 bytes=24000/280000 checked=30 released=true'
        text=log.read_text()+line+'\n'
        log.write_text(text)
        report.read_run(path)
        for key in ['checked=30','released=true','bytes=24000','draws=30']:
            log.write_text(text.replace(key,key.split('=')[0]+'=0'))
            with self.assertRaisesRegex(ValueError,'compact GPU'):
                report.read_run(path)

    def test_population_requires_shared_jobs_and_write_order(self):
        paths=[self.run_folder('plain',False),self.run_folder('patched',True)]
        checks=['generation-64','parallel-32','reuse-73','overlay-writes','population-25']
        for path in paths:
            meta=path/'run.json'
            meta.write_text(json.dumps(dict(json.loads(meta.read_text()),protocol=10,verify=True,
                                           population=True,terrain_cache=True)))
            with (path/'game.log').open('a') as log:
                log.write('FIXTURE idle generation=parked writes=0 pending=0\n')
                log.write('FIXTURE population writes=203 overwrites=7 reads=107 sections=8\n')
                if path==paths[1]:
                    log.write('AUDIT shared terrain hits=32\n')
                for i,key in enumerate(checks):
                    log.write('CHECK '+key+' '+str(i)*64+'\n')
        with redirect_stdout(StringIO()):
            report.exact(*paths)
        log=paths[1]/'game.log'
        original=log.read_text()
        for lost in ('overlay-writes','reuse-73','AUDIT shared terrain','reads=107'):
            log.write_text(original.replace(lost,'missing'))
            with self.assertRaises(ValueError):
                report.exact(*paths)
        log.write_text(original.replace('3'*64,'4'*64))
        with redirect_stdout(StringIO()),self.assertRaises(SystemExit):
            report.exact(*paths)

    def test_stream_observations_match_publisher(self):
        path=self.root/'stream-audit.csv'
        header='event,tick,x,z,residents,populated,light_steps,light_pending,joins,world_random\n'
        ticks='tick,1,,,25,9,5,0,0,abc\n'
        start='before,1,0,-3,25,9,5,0,0,abc\n'
        end='after,1,0,-3,26,10,5,7,0,abc\n'
        summary=('STREAM_AUDIT ticks=1 lights=5 joins=0 calls=1 resident_changes=1 '
                 'population_changes=1 light_changes=1 random_changes=0\n')
        receipt='BTA stream frame_columns=1\n'
        path.write_text(header+ticks+start+end)
        report.verify_stream_audit(path,summary+receipt,True)
        for bad in [summary,summary+receipt+receipt,summary+receipt.replace('=1','=2')]:
            with self.assertRaises(ValueError):
                report.verify_stream_audit(path,bad,True)
        for bad in ['',end.replace('-3','3'),end.replace('abc','def'),end+start+end]:
            path.write_text(header+ticks+start+bad)
            with self.assertRaises(ValueError):
                report.verify_stream_audit(path,summary+receipt,True)
        path.write_text(header+ticks)
        disabled=summary.replace('=1','=0').replace('ticks=0','ticks=1')
        report.verify_stream_audit(path,disabled,False)
        marker=disabled+'STAGING_AUDIT pairs=1\nCOLUMN_STAGE staged=1\n'
        stages=header+ticks+start.replace('before','stage')+start.replace('before','staged')
        path.write_text(stages)
        report.verify_stream_audit(path,marker,False)
        empty=header+ticks+start.replace('before','clear')+start.replace('before','cleared')
        path.write_text(empty)
        receipt_clear=disabled+'CLEAR_AUDIT pairs=1\nSTREAM_PROVIDER clear_meshes=1\n'
        report.verify_stream_audit(path,receipt_clear,False)
        for invalid in (disabled, receipt_clear.replace('meshes=1','meshes=0'),receipt_clear.replace('pairs=1','pairs=0')):
            with self.assertRaises(ValueError):
                report.verify_stream_audit(path,invalid,False)
        path.write_text(empty.replace('cleared,1','cleared,2'))
        with self.assertRaises(ValueError):
            report.verify_stream_audit(path,receipt_clear,False)
        path.write_text(stages)
        with self.assertRaises(ValueError):
            report.verify_stream_audit(path,marker.replace('staged=1','staged=0'),False)
        for changed in ('abc','25','-3'):
            prefix,suffix=stages.rsplit(changed,1)
            path.write_text(prefix+'8'+suffix)
            with self.assertRaises(ValueError):
                report.verify_stream_audit(path,marker,False)
        path.write_text(header+ticks)
        with self.assertRaises(ValueError):
            report.verify_stream_audit(path,disabled,True)

    def test_route_boundary(self):
        path=self.run_folder('travel',False)
        meta=path/'run.json'
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()),travel=True,overworld=True)))
        log=path/'game.log'
        text=log.read_text().replace('frames=500','frames=1000')
        (path/'frames.txt').write_text(''.join(f'{n*1000000}\n' for n in range(1,1001)))
        for i,(x,z) in enumerate(((0,0),(-3,0),(-3,3),(0,3),(0,0))):
            n=(i+1)*200
            text+=f'TRAVEL stop={i} x={x} z={z} frame={n} ns={n*1000000} ticks={i*40}\n'
        log.write_text(text)
        self.assertEqual(report.read_run(path)[1]['travel_ms'],800)
        for bad in ('stop=3','x=-3','ns=400000000','frame=1000'):
            log.write_text(text.replace(bad,bad+'1',1))
            with self.assertRaises(ValueError):
                report.read_run(path)

    def test_travel_windows_include_boundary_intervals_once(self):
        from itertools import accumulate
        # The last entry interval and first travel interval are both slow.
        # Include intervals either side of the 60 Hz and 30 Hz boundaries.
        entry=[1_000_000]*197+[20_000_000,60_000_000]
        moves=[50_000_000,16_666_666,16_666_667,33_333_333,33_333_334]+[2_000_000]*795
        frames=list(accumulate(entry+moves, initial=5_000_000))
        lines=[]
        for i,(x,z) in enumerate(((0,0),(-3,0),(-3,3),(0,3),(0,0))):
            n=(i+1)*200
            lines.append(f'TRAVEL stop={i} x={x} z={z} frame={n} ns={frames[n-1]} ticks={i*40}')
        values=report.travel_windows(frames,'\n'.join(lines))
        self.assertEqual(values['entry_frames'],199)
        self.assertEqual(values['entry_p99_ms'],20)
        self.assertEqual(values['entry_worst_ms'],60)
        self.assertEqual(values['travel_frames'],800)
        self.assertEqual(values['travel_p99_ms'],2)
        self.assertEqual(values['travel_worst_ms'],50)
        self.assertEqual(values['travel_over_60hz'],4)
        self.assertEqual(values['travel_over_30hz'],2)
        self.assertAlmostEqual(values['travel_fps'],800e9/sum(moves))
        self.assertAlmostEqual(sum(values[f'leg{i}_ms'] for i in range(1,5)),values['travel_ms'])
        with self.assertRaises(ValueError):
            report.travel_windows(frames,'\n'.join(lines).replace('frame=400','frame=1001'))

    def test_save_digest_and_workload(self):
        paths = [self.run_folder('stock',False), self.run_folder('mod',True)]
        for path in paths:
            meta = json.loads((path/'run.json').read_text())
            (path/'run.json').write_text(json.dumps(dict(meta,save_trial='sync')))
            with (path/'game.log').open('a') as log:
                for n in range(4):
                    log.write(f'SAVES {n} 95 24 1024 {str(n)*64} {"e"*64}\n')
        with redirect_stdout(StringIO()):
            report.compare(paths,saves=True)
        with self.assertRaisesRegex(ValueError, 'saves'):
            report.compare(paths)
        log = paths[1]/'game.log'
        original = log.read_text()
        for source in ['e'*64,'2'*64,'1024','SAVES 3']:
            log.write_text(original.replace(source,'9'*len(source)))
            with self.assertRaisesRegex(ValueError, 'region writes'):
                report.compare(paths,saves=True)

    def test_quit_barrier(self):
        paths=[self.run_folder('old',False),self.run_folder('new',True)]
        for path in paths:
            meta=path/'run.json'
            meta.write_text(json.dumps(dict(json.loads(meta.read_text()),quit_trial=True)))
            with (path/'game.log').open('a') as log:
                log.write('QUIT open=100 click=80 return=50 idleReturn=true idleTitle=true reopen=150 edits=81\n')
        with redirect_stdout(StringIO()):
            report.compare(paths,quits=True)
        log=paths[1]/'game.log'
        original=log.read_text()
        for target,value in [('idleTitle=true','idleTitle=false'),('idleReturn=true','idleReturn=false'),
                            ('edits=81','edits=80'),('click=80','click=40')]:
            log.write_text(original.replace(target,value))
            with self.assertRaises(ValueError):
                report.compare(paths,quits=True)

    def test_strict_drain_and_worker_failure(self):
        path=self.run_folder('strict',True)
        meta=path/'run.json'
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()),protocol=2)))
        with self.assertRaisesRegex(ValueError,'idle confirmation'):
            report.read_run(path)
        with (path/'game.log').open('a') as log:
            log.write('FIXTURE idle generation=parked writes=0 pending=0\n')
        report.read_run(path)
        with (path/'game.log').open('a') as log:
            log.write('Error in chunk gen thread!\n')
        with self.assertRaisesRegex(ValueError,'Caught failure'):
            report.read_run(path)

    def test_timed_kernels(self):
        for name,(field,kind) in report.TRIALS.items():
            paths=[self.run_folder(name+str(n),n==1) for n in range(2)]
            for path in paths:
                meta=path/'run.json'
                meta.write_text(json.dumps(dict(json.loads(meta.read_text()),**{field:True})))
                with (path/'game.log').open('a') as log:
                    for n in range(4):
                        log.write(f'{kind} {n} 5000 {"c"*64} rebuildPasses=32 allocated=1500\n')
            with redirect_stdout(StringIO()):
                report.compare(paths,trial=name)
            with self.assertRaises(ValueError):
                report.compare(paths)
            log=paths[1]/'game.log'
            original=log.read_text()
            if kind in ('SECTIONS','PACKETS'):
                log.write_text(original.replace(' allocated=1500','',1))
                with self.assertRaisesRegex(ValueError,'allocations'):
                    report.compare(paths,trial=name)
            if kind=='LIGHTWORK':
                log.write_text(original.replace('rebuildPasses=32','rebuildPasses=16'))
                with self.assertRaises(ValueError):
                    report.compare(paths,trial=name)
            log.write_text(original.replace('c'*64,'d'*64))
            with self.assertRaises(ValueError):
                report.compare(paths,trial=name)

    def test_frame_boundaries(self):
        path = self.run_folder('a', False)
        _, metrics = report.read_run(path)
        self.assertEqual(metrics['drain_ms'], 321)
        self.assertEqual(metrics['p99_ms'], 1)
        self.assertEqual(metrics['settled_fps'], 1000)
        with (path/'game.log').open('a') as log:
            log.write('FIXTURE drained Loaded: 120, Queued: 0, Undecorated: 0 ticks=36\n')
        with self.assertRaises(ValueError):
            report.read_run(path)

    def test_caught_failure(self):
        folder = self.run_folder('caught', True)
        with (folder/'game.log').open('a') as log:
            log.write('java.lang.AssertionError: light cursor drift\n')
        with self.assertRaisesRegex(ValueError, 'Caught failure'):
            report.read_run(folder)

    def test_truncation(self):
        path = self.run_folder('b', True)
        (path/'frames.txt').write_text('1\n2\n')
        with self.assertRaises(ValueError):
            report.read_run(path)

    def test_mixed_builds(self):
        a, b = self.run_folder('a', False), self.run_folder('b', True)
        with redirect_stdout(StringIO()):
            report.compare([b, a])
            with self.assertRaises(ValueError):
                report.compare([a, b, b, b])
            other = self.run_folder('other', True)
            meta = other/'run.json'
            meta.write_text(meta.read_text().replace('"mod"', '"changed"'))
            with self.assertRaises(ValueError):
                report.compare([a, b, other, a])
            with self.assertRaises(ValueError):
                report.cross([a, b])

    def test_atlas_trials(self):
        a,b = self.run_folder('a', False), self.run_folder('b', True)
        for folder in (a,b):
            config = folder/'run.json'
            meta = json.loads(config.read_text())
            meta.update(atlas_trial=True, atlas_input='same')
            config.write_text(json.dumps(meta))
            with (folder/'game.log').open('a') as log:
                log.write(('CHECK atlas-1625 ' + 'a'*64 + '\n')*5)
                for n,t in enumerate([9,1,2,3]):
                    log.write(f'ATLAS-TRIAL {n} {t*1000000} 4000000\n')
        output = StringIO()
        with redirect_stdout(output):
            report.compare([a,b],atlas=True)
        self.assertIn('reload_ms: 2.000',output.getvalue())
        with self.assertRaises(ValueError):
            report.compare([a,b])
        config.write_text(config.read_text().replace('same','changed'))
        with self.assertRaises(ValueError):
            report.compare([a,b],atlas=True)
        log = b/'game.log'
        log.write_text(log.read_text().replace('a'*64,'b'*64,1))
        with self.assertRaisesRegex(ValueError,'different atlas'):
            report.compare([a,b],atlas=True)

    def test_portal_trials(self):
        a, b = self.run_folder('a', False), self.run_folder('b', True)
        for path in (a,b):
            meta = path/'run.json'
            meta.write_text(json.dumps(dict(json.loads(meta.read_text()), portal_trial=True)))
            with (path/'game.log').open('a') as f:
                f.write('CHECK portals-7 ' + 'a'*64 + '\n')
                for n, t in enumerate([100, 4, 3, 5]):
                    f.write(f'PORTALS {n} {t*1000000}\n')
        output = StringIO()
        with redirect_stdout(output):
            report.compare([a,b], True)
        self.assertIn('median_ms: 4.000', output.getvalue())
        with self.assertRaises(ValueError):
            report.compare([a,b])
        log = b/'game.log'
        log.write_text(log.read_text().replace('a'*64, 'b'*64))
        with self.assertRaises(ValueError):
            report.compare([a,b], True)

    def test_lighting_trial(self):
        a, b, c = self.run_folder('a', False), self.run_folder('b', True), self.run_folder('c', True)
        template = (b/'game.log').read_text().replace('frames=500', 'frames=4776')
        for folder in (a,b,c):
            config = folder/'run.json'
            meta = json.loads(config.read_text())
            meta.update(baseline='older', snapshot='same', source='example', ablate='light' if folder == c else None)
            if folder == a:
                meta['hashes']['bta-optimisations-test.jar'] = 'older'
            config.write_text(json.dumps(meta))
            (folder/'game.log').write_text(template + 'STABLE start=500\nSTABLE ticks=82 dirty=13\n')
            (folder/'frames.txt').write_text(''.join(f'{n * 1000000}\n' for n in range(1, 4777)))
        order = [a,b,c,b,c,a,c,a,b]
        with redirect_stdout(StringIO()):
            report.lighting_trial(order)
        with self.assertRaises(ValueError):
            report.lighting_trial(order[::-1])
        config = c/'run.json'
        config.write_text(config.read_text().replace('same', 'different'))
        with self.assertRaises(ValueError):
            report.lighting_trial(order)

    def test_disabled_groups(self):
        a, b, c = self.run_folder('a', False), self.run_folder('b', True), self.run_folder('c', True)
        meta = c/'run.json'
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()), ablate='view')))
        with self.assertRaisesRegex(ValueError, 'Mixed disabled groups'):
            report.compare([a, b, c, a])
        output = StringIO()
        with redirect_stdout(output):
            report.compare([a, c])
        self.assertIn('disabled view', output.getvalue())

    def test_steady_boundaries_and_source_identity(self):
        path = self.run_folder('base-measure', False)
        with patch.object(run, 'OUT', self.root):
            with self.assertRaises(ValueError):
                run.saved_input(path)
            (path/'.fixture').touch()
            (path/'saves/Trial').mkdir(parents=True)
            level = path/'saves/Trial/level.dat'
            level.write_bytes(b'one')
            old = run.saved_input(path)
            level.write_bytes(b'two')
            self.assertNotEqual(old, run.saved_input(path))
            (path/'saves/Trial/external').symlink_to(self.root)
            with self.assertRaises(ValueError):
                run.saved_input(path)
        meta = path/'run.json'
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()), snapshot=old)))
        log = path/'game.log'
        log.write_text(log.read_text().replace('frames=500', 'frames=4776') +
                       'STABLE start=500\nSTABLE ticks=82 dirty=13\n')
        (path/'frames.txt').write_text(''.join(f'{n * 1000000}\n' for n in range(1, 4777)))
        _, metrics = report.read_run(path)
        self.assertEqual(metrics['fps'], 1000)
        self.assertEqual(metrics['p99_ms'], 1)
        self.assertEqual(metrics['dirty_samples'], 13)
        self.assertNotIn('q0_ms', metrics)
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()), lifecycle=True)))
        # Two step changes at the exact replay boundaries. Ignore the clear frames
        # that precede and follow the 4,096 measured intervals.
        times = [n + min(max(n-500, 0), 1024) + 2*min(max(n-3572, 0), 1024)
                 for n in range(1, 4777)]
        (path/'frames.txt').write_text(''.join(f'{n * 1000000}\n' for n in times))
        _, metrics = report.read_run(path)
        self.assertEqual(metrics['q0_ms'], 2)
        self.assertEqual(metrics['q3_ms'], 3)
        saved_meta = json.loads(meta.read_text())
        meta.write_text(json.dumps(dict(saved_meta, after_create=True, native_spawn=True)))
        with self.assertRaisesRegex(ValueError, 'fresh world'):
            report.read_run(path)
        meta.write_text(json.dumps(dict(saved_meta, after_create=True, native_spawn=True, snapshot=None)))
        _, metrics = report.read_run(path)
        self.assertEqual(metrics['first_drain_fps'], 1000)
        self.assertEqual(metrics['q3_ms'], 3)
        meta.write_text(json.dumps(saved_meta))
        meta.write_text(json.dumps(dict(json.loads(meta.read_text()), steady_frames=16384)))
        with self.assertRaisesRegex(ValueError, 'Wrong replay duration'):
            report.read_run(path)
        log.write_text(log.read_text().replace('STABLE start=500', 'STABLE start=500 length=16384')
                      .replace('frames=4776', 'frames=17064'))
        (path/'frames.txt').write_text(''.join(f'{n * 1000000}\n' for n in range(1, 17065)))
        self.assertEqual(report.read_run(path)[1]['fps'], 1000)
        log.write_text(log.read_text().replace('start=500', 'start=501'))
        with self.assertRaises(ValueError):
            report.read_run(path)

    def test_missing_capture(self):
        b = self.run_folder('b', True)
        meta = b/'run.json'
        meta.write_text(meta.read_text().replace('driver.jar', 'bta-timing-0.2.0.jar'))
        with self.assertRaises(ValueError):
            report.read_run(b)


class ComputeResults(unittest.TestCase):
    def test_compute_validation(self):
        meta=dict(verify=True)
        line='GPUTERRAIN calls=3 matched=3 rejected=0 bytes=19896/2359296 ns=917300 released=true'
        report.terrain_dispatch(meta,line)
        for invalid in ('',line+'\n'+line,line.replace('19896','19895'),line.replace('matched=3','matched=2'),
                        line.replace('true','false'),line+'\nGPU terrain mismatch'):
            with self.assertRaises(ValueError):
                report.terrain_dispatch(meta,invalid)
        with self.assertRaises(ValueError):
            report.terrain_dispatch(dict(meta,gl41=True),line)

    def test_compute_fallback(self):
        line='GPUTERRAIN calls=0 matched=0 rejected=0 bytes=0/0 ns=0 released=false'
        report.terrain_dispatch(dict(gl41=True),line)
        with self.assertRaises(ValueError):
            report.terrain_dispatch(dict(verify=True),line)
        injected='GPU terrain mismatch\nGPUTERRAIN calls=1 matched=0 rejected=1 bytes=6632/786432 ns=600 released=true'
        report.terrain_dispatch(dict(verify=True,terrain_fault=True),injected)
        with self.assertRaises(ValueError):
            report.terrain_dispatch(dict(verify=True),injected)


class ResidentSamples(Isolated):
    def test_link_samples_to_launch(self):
        path = self.root/'samples.csv'
        path.write_text('folder,seconds,jvm_rss_kib,jvm_hwm_kib\nmod-one,0,1,2\nmod-one,1,4,6\n')
        self.assertEqual(report.process_samples(path,[self.root/'mod-one'])['mod-one'][-1],(1,4,6))
        for names in (['mod-two'], ['mod-one','mod-two'], ['mod-one','mod-one']):
            with self.assertRaises(ValueError):
                report.process_samples(path,[self.root/n for n in names])

    def test_midnight_replay(self):
        (self.root/'game.log').write_text('[23:59:59] FIXTURE title ms=5000\n[00:00:04] STABLE start=42\n')
        values = dict(fps=512)
        report.memory(self.root,dict(snapshot='source',steady_frames=4096,elapsed=23),values,
                      [(0,1024,2048),(10,1024,8192),(13,3072,8192),(15,5120,8192),(22,2048,8192)])
        self.assertEqual((values['hwm_MiB'],values['replay_MiB']),(8,4))


class PopulationSave(Isolated):
    def test_all_slots_and_bytes(self):
        import zlib
        region = self.root/'saves/Trial/dimensions/0/region/r.-20.13.mcr'
        region.parent.mkdir(parents=True)
        data = bytearray(27*4096)
        slots = []
        def write(index, payload):
            raw = zlib.compress(payload)
            pos = index*4096
            data[pos:pos+5+len(raw)] = (1+len(raw)).to_bytes(4, 'big') + b'\x02' + raw
        for x in range(-615,-610):
            for z in range(425,430):
                slot = 4*((z%32)*32+x%32)
                slots.append(slot)
                start = len(slots)+1
                data[slot:slot+4] = start.to_bytes(3,'big')+b'\x01'
                write(start,b'unchanged')
        region.write_bytes(data)
        before = report.population_save(self.root)
        write(26,b'changed')
        region.write_bytes(data)
        self.assertNotEqual(before,report.population_save(self.root))
        data[slots[-1]:slots[-1]+4] = data[slots[0]:slots[0]+4]
        region.write_bytes(data)
        with self.assertRaises(ValueError):
            report.population_save(self.root)

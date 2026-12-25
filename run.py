#!/usr/bin/env python3
import argparse
import json
import hashlib
import os
import re
import secrets
import select
import shutil
import subprocess
import tempfile
import time
from pathlib import Path
from build import (OUT, INSTANCE, DEPS, MOD, PROBE, HALP, MENU,
                   LEGACY, verify, digest)


FLAT_TRIALS = ('drop', 'light', 'biome', 'font', 'sweep', 'section', 'packet', 'fluid', 'pending', 'deadline', 'mixed', 'path', 'frame')
GROUPS = {
    'render': 'RenderMixin SlotMixin CullMixin AirMixin ModelMixin VertexMixin FrustumMixin CameraMixin DrawMixin',
    'view': 'FrustumMixin CameraMixin',
    'light': 'Lights$Cursor',
    'reads': 'ChunkReadMixin',
    'uploads': 'AnimationMixin TextureLifetimeMixin LightmapMixin',
    'generation': 'ClimateMixin SurfaceMixin DensityMixin TerrainMixin ColumnsMixin',
    'simulation': 'TickMixin WorldMixin BlockReadMixin WeatherMixin Lights$Recycle Lights$Cursor RadiusMixin ResidencyMixin ParticleMixin',
    'startup': 'AtlasMixin TextureMixin BiomeMixin PixelsMixin BlockTablesMixin',
}


def saved_input(folder):
    folder = folder.resolve()
    if (folder.parent != OUT.resolve() or not folder.name.startswith(('base-', 'mod-'))
            or not (folder/'.fixture').is_file() or not (folder/'run.json').is_file()
            or not (folder/'saves/Trial/level.dat').is_file()):
        raise ValueError('Only disposable run.py saves are accepted')
    saved = folder/'saves'
    digest = hashlib.sha256()
    if saved.is_symlink():
        raise ValueError('Linked save path')
    for path in sorted(saved.rglob('*')):
        if path.is_symlink():
            raise ValueError('Linked save path')
        if path.is_file():
            digest.update(path.relative_to(saved).as_posix().encode() + b'\0')
            digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def shared_archive(folder, key):
    # Only accept a complete training run owned by this fixture. The JVM also
    # validates its base archive, class path and individual class identity.
    folder=folder.absolute()
    if folder.resolve()!=folder or folder.parent!=OUT.resolve() or not folder.name.startswith('mod-'):
        raise ValueError('Expected a local disposable CDS training run')
    archive=folder/'client.jsa'
    record=folder/'run.json'
    for path in (folder,record,archive):
        if path.is_symlink() or path.stat().st_uid!=os.getuid() or path.stat().st_mode & 0o022:
            raise ValueError('CDS training output must be private and unlinked')
    if not record.is_file() or record.stat().st_size>1048576:
        raise ValueError('Invalid CDS training record')
    if not archive.is_file() or not 0<archive.stat().st_size<=256<<20:
        raise ValueError('Unexpected CDS archive length')
    training=json.loads(record.read_text())
    if (training.get('cds')!='train' or training.get('cds_key')!=key
            or digest(archive)!=training.get('cds_hash')):
        raise ValueError('Stale CDS archive, retrain with matching Java and input files')
    return archive


def wait_for_exit(command, game, env, log):
    # subprocess.run(timeout=...) may sleep for 50 ms after a child exits.
    # Use a Linux process descriptor for the dedicated shutdown measurement.
    with subprocess.Popen(command, cwd=game, env=env, stdout=log, stderr=subprocess.STDOUT) as child:
        try:
            fd = os.pidfd_open(child.pid)
            try:
                poller = select.poll()
                poller.register(fd, select.POLLIN)
                if not poller.poll(160_000):
                    raise subprocess.TimeoutExpired(command, 160)
                end = time.monotonic_ns()
            finally:
                os.close(fd)
        except BaseException:
            child.kill()
            raise
        child.wait()
    return child, end


def exit_times(output, start, end):
    # OpenJDK 17 nanoTime and CPython monotonic_ns both use CLOCK_MONOTONIC on Linux.
    markers = re.findall(r'FIXTURE shutdown from menu click_ns=(\d+) menu_ns=(\d+)', output)
    if len(markers) != 1 or 'Picked up JAVA_TOOL_OPTIONS' in output:
        raise ValueError('Expected one unprofiled menu exit')
    clicked, menu = map(int, markers[0])
    if not start < clicked <= menu < end:
        raise ValueError('Inconsistent process and presentation clocks')
    return dict(click_exit_ms=(end-clicked)/1e6, menu_exit_ms=(end-menu)/1e6)


def run(args, enabled, source=None):
    from build import vulkan_deps
    classpath = DEPS + (vulkan_deps() if args.renderer in ('vulkan','direct','interop') else [])
    mods = [PROBE]
    if enabled:
        mods.append(MOD)
    elif args.baseline:
        mods.append(args.baseline)
    if args.legacy:
        mods.extend([HALP, MENU, LEGACY])
    if args.recorder:
        mods.append(args.recorder)
    verify([*mods, *DEPS])
    game = Path(tempfile.mkdtemp(prefix=('mod-' if enabled else 'base-'), dir=OUT))
    print(game, flush=True)
    key = secrets.token_hex(16)
    (game/'.fixture').write_text(key)
    (game/'mods').mkdir()
    for m in mods:
        shutil.copyfile(m, game/'mods'/m.name)
    shutil.copytree(INSTANCE/'minecraft/resources', game/'resources')
    if args.region_trial:
        if saved_input(args.region_trial) != args.region_data:
            raise RuntimeError('Region fixture changed')
        shutil.copytree(args.region_trial/'saves/Trial/dimensions/0/region', game/'region-replay/region')
    if args.atlas_source:
        directory = game/'.bta-optimisations'
        directory.mkdir()
        target = directory/'atlas-v1.bin'
        shutil.copyfile(args.atlas_source, target)
        if args.lifecycle:
            for name, expected in args.prepared.items():
                shutil.copyfile(args.atlas_source.parent/name, directory/name)
                if digest(directory/name) != expected:
                    raise RuntimeError('Prepared cache changed')
        if digest(target) != args.atlas_input:
            raise RuntimeError('Atlas input changed')
    if source:
        if args.steady and saved_input(source) != args.snapshot:
            raise RuntimeError('Input save changed')
        shutil.copytree(source/'saves', game/'saves')
    (game/'options.txt').write_text(f'renderDistance:{args.rd}\ndownloadSoundfiles:false\n'
                                     'pauseOnLostFocus:false\nenableVsync:false\ncustomFpsLimit:0\n')
    flags = ['-Dfixture.verify='+str(args.verify).lower(), '-Xms512m', '-Xmx2g', '-Dfixture.key='+key, '-Dfixture.reopen='+str(bool(source)).lower()]
    flags.append('-Dfixture.distance='+str(args.rd))
    if args.lifecycle:
        flags.append('-Dfixture.lifecycle=true')
    if args.native_spawn:
        flags.append('-Dfixture.nativeSpawn=true')
    if args.check_exit:
        flags.append('-Dfixture.checkExit=true')
    if args.dimensions:
        flags.append('-Dfixture.dimensions=true')
    if args.write_fault:
        flags.append('-Dfixture.writeFault=true')
    if args.exit_at_menu:
        flags.append('-Dfixture.exitAtMenu=true')
    if enabled and args.packed_lights: flags.append('-Dbtaopt.packedLights=true')
    if enabled and args.immediate: flags.append('-Dbtaopt.immediate=true')
    if enabled and args.single_rebuild: flags.append('-Dbtaopt.disable.burst=true')
    if enabled and args.frame_streaming: flags.append('-Dbtaopt.frameStreaming=true')
    if enabled and args.renderer in ('vulkan','direct'):
        flags.append('-Dorg.lwjgl.opengl.libname=disabled-in-vulkan')
        if args.vk_packets: flags.append('-Dbtaopt.vulkanPackets=true')
        if args.vk_swap: flags.append('-Dbtaopt.swapTarget=true')
        if args.vk_profile: flags.append('-Dbtaopt.vkProfile=true')
        if args.vk_inline: flags.extend(['-Dbtaopt.disable.groupCompute=true','-Dbtaopt.computeMinimum=0'])
        if args.vk_cull: flags.append('-Dbtaopt.vulkanCull=true')
        if args.verify:
            flags.append('-Xlog:class+init=info:file=init.log')
    if enabled and args.renderer:
        flags.append('-Dbtaopt.renderer='+args.renderer)
        if args.directional: flags.append('-Dbtaopt.directional=true')
        if args.greedy: flags.append('-Dbtaopt.greedy=true')
        if args.hiz: flags.append('-Dbtaopt.hiz=true')
    if enabled and args.native_replay:
        flags.append('-Dbtaopt.vulkanReplay='+str(args.native_replay))
    if args.all_effects:
        flags.extend(['-Dfixture.allEffects=true','-Dfixture.capturePan=true','-Dfixture.resizeCheck=true','-Dfixture.showWindow=true'])
    if args.terrain_views: flags.append('-Dfixture.terrainViews=true')
    if args.dense_scene: flags.append('-Dfixture.denseScene=true')
    if args.cargo: flags.append('-Dfixture.cargo=true')
    if args.hud_trial: flags.append('-Dfixture.hudTrial=true')
    if args.early_present: flags.append('-Dbtaopt.earlyPresent=true')
    if args.stock_frame: flags.append('-Dbtaopt.frameRenderer=false')
    if args.render_route:
        flags.append('-Dfixture.renderRoute=true')
        if args.route_cycles!=1: flags.append('-Dfixture.routeCycles='+str(args.route_cycles))
    if args.render_profile:
        flags.append('-Dfixture.renderProfile=true')
    if args.jit_profile:
        flags.extend(['-Dfixture.jitProfile=true',
                      '-XX:StartFlightRecording=filename=render.jfr,settings=profile,dumponexit=true',
                      '-XX:+UnlockDiagnosticVMOptions','-XX:+LogCompilation','-XX:LogFile=render.xml',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.vulkan.DrawPipelines::draw',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.vulkan.DrawPipelines::descriptors',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.vk.DrawCommands::prepare',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.vulkan.OpenGlOnVulkan$Data::expose',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.vulkan.VulkanDevice::reserve',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.mesh.ResidentTerrain$Batch::draw',
                      '-XX:CompileCommand=PrintInlining,net.minecraft.client.render.RenderGlobal::cull',
                      '-XX:CompileCommand=PrintInlining,dev.kxnar.bta.ViewState::outside'])
    if args.travel:
        flags.append('-Dfixture.travel=true')
    if args.stream_audit:
        flags.append('-Dfixture.streamAudit=true')
    if args.angles:
        flags.append('-Dfixture.angles=true')
    if args.ordered:
        flags.extend(['-XX:+UnlockExperimentalVMOptions', '-XX:hashCode=2', '-Dfixture.orderedMeshes=true'])
    if args.population:
        flags.append('-Dfixture.population=true')
    if args.region_trial:
        flags.append('-Dfixture.regionTrial=true')
    if args.cursor and enabled:
        flags.append('-Dbtaopt.cursor=true')
    if (args.gpu_upload or args.gl41 and not args.renderer) and enabled:
        flags+=['-Dbtaopt.gpuUpload=true','-Dbtaopt.traceUpload=true']
    if args.transfer_trial:
        flags.append('-Dfixture.transferTrial=true')
    if args.uniforms and enabled:
        flags.append('-Dbtaopt.uniforms=true')
    if args.indirect and enabled:
        flags.extend(['-Dbtaopt.indirect=true', '-Dbtaopt.traceIndirect=true'])
    if args.admit and enabled:
        flags.append('-Dbtaopt.admit=true')
    if args.batch and enabled:
        flags.extend(['-Dbtaopt.batch=true', '-Dbtaopt.traceBatch=true'])
    if args.save_trial:
        flags.append('-Dfixture.saves='+args.save_trial)
    if args.read_ahead and enabled:
        flags.append('-Dbtaopt.readAhead=true')
    if args.terrain_trial:
        flags.append('-Dfixture.terrainTrial=true')
    if args.repeat_terrain:
        flags.append('-Dfixture.repeatTerrain=true')
    if args.terrain_cache and enabled:
        flags.append('-Dbtaopt.terrainCache=true')
    if args.light_bounds and enabled:
        flags.append('-Dbtaopt.lightBounds=true')
    if args.short_world:
        flags.append('-Dfixture.shortWorld=true')
    flags.append('-Dfixture.seed='+str(args.seed))
    if args.packs:
        flags.append('-Dfixture.packs=true')
    if args.atlas_trial:
        flags.append('-Dfixture.atlasTrial=true')
    if args.view_trial:
        flags.append('-Dfixture.viewTrial=true')
    if args.portal_trial:
        flags.append('-Dfixture.portalTrial=true')
    if args.quit_trial:
        flags.append('-Dfixture.quitTrial=true')
    if args.close_trial:
        flags.append('-Dfixture.closeTrial=true')
    if args.lookahead:
        flags.append('-Dbtaopt.lookahead=true')
    if args.pipeline:
        flags.append('-Dbtaopt.pipeline=true')
    if args.mesh:
        flags.append('-Dbtaopt.mesh=true')
    if args.bands:
        flags.append('-Dbtaopt.bands=true')
    for name in FLAT_TRIALS:
        if getattr(args, name+'_trial'):
            flags.append(f'-Dfixture.{name}Trial=true')
    if args.packed_trial:
        flags.append('-Dfixture.packedTrial=true')
    if (args.adaptive or args.adaptive_trial) and enabled:
        flags.append("-Dbtaopt.adaptive=true")
    if args.adaptive_trial:
        flags.append("-Dfixture.adaptiveTrial=true")
    if args.mesh_trial:
        flags.append('-Dfixture.meshTrial=true')
    if args.upload_trial:
        flags.append('-Dfixture.uploadTrial=true')
    if args.probes and enabled:
        flags.append("-Dbtaopt.probes=true")
    if args.gpu_terrain and enabled:
        flags.append("-Dbtaopt.gpuTerrain=true")
        if args.terrain_fault:
            flags.append("-Dbtaopt.injectTerrainMismatch=true")
    if args.visibility and enabled:
        flags.append("-Dbtaopt.visibility=true")
    if args.pace_uploads and enabled:
        flags.append("-Dbtaopt.paceUploads=true")
    if args.pipeline_trace:
        flags.append("-Dfixture.pipelineTrace=true")
    if args.trace:
        flags.append('-Dfixture.trace=true')
    disabled = GROUPS.get(args.ablate, '').split() if enabled else []
    flags += ['-Dbtaopt.disable.'+name+'=true' for name in disabled]
    if args.long_replay:
        flags.append('-Dfixture.longReplay=true')
    if args.moving_replay:
        flags.append("-Dfixture.movingReplay=true")
    if args.steady or args.after_create:
        flags.extend(['-Dfixture.steady=true', '-Dfixture.steadyFrames='+str(args.steady_frames)])
    if args.density:
        flags.append('-Dfixture.densityBench=true')
    if args.overworld:
        flags.append('-Dfixture.overworld=true')
    if args.verify and args.legacy and not args.overworld:
        flags.append("-Dfixture.legacyClock=true")
    if args.verify:
        flags.extend(['-Dmixin.debug.export=true', '-Dbtaopt.audit=true'])
    if args.recorder:
        flags += ['-Dbta.timing.enabled=true', '-Dbta.timing.output=capture']
    command = ['unshare', '-Urn', 'java', *flags, '-cp', os.pathsep.join(map(str, classpath)),
               'net.fabricmc.loader.impl.launch.knot.KnotClient', '--gameDir', str(game),
               '--username', 'Fixture', '--uuid', '00000000-0000-0000-0000-000000000001',
               '--width', '854', '--height', '480']
    env = dict(os.environ, XDG_SESSION_TYPE='x11', ALSOFT_DRIVERS='null')
    if args.gl41:
        env.update(MESA_GL_VERSION_OVERRIDE='4.1',MESA_GLSL_VERSION_OVERRIDE='410')
    env.pop('WAYLAND_DISPLAY', None)
    if enabled and args.renderer=='zink' and not args.gl41:
        # Probe in a different process, before GLFW or any native GL calls.
        candidate=dict(env,MESA_LOADER_DRIVER_OVERRIDE='zink',GALLIUM_DRIVER='zink')
        try:
            driver=subprocess.run(['unshare','-Urn','glxinfo','-B'],env=candidate,
                                  capture_output=True,text=True,check=True,timeout=10).stdout
            if ('zink Vulkan' in driver and 'Accelerated: yes' in driver
                    and re.search(r'core profile version string: 4\.[56]',driver)):
                env=candidate
        except (OSError,subprocess.SubprocessError):
            pass
    hashes = {m.name:digest(game/'mods'/m.name) for m in mods}
    hashes.update({dep.name:digest(dep) for dep in classpath})
    baseline = digest(args.baseline) if args.baseline else None
    cds=None
    if args.cds_train or args.cds_source:
        cds='train' if args.cds_train else 'reuse'
        java=Path(shutil.which('java')).resolve()
        root=java.parent.parent
        inputs=[str(java),digest(root/'release'),digest(root/'lib/server/libjvm.so'),
                [str(p.resolve()) for p in classpath],hashes,
                [flag for flag in flags if not flag.startswith('-Dfixture.key=')]]
        cds_key=hashlib.sha256(json.dumps(inputs,sort_keys=True).encode()).hexdigest()
        if args.cds_train:
            command.insert(3,'-XX:ArchiveClassesAtExit='+str(game/'client.jsa'))
        else:
            archive=shared_archive(args.cds_source,cds_key)
            command[3:3]=['-XX:SharedArchiveFile='+str(archive),'-Xlog:cds=info']
            if args.cds_trace:
                command.insert(3,'-Xlog:class+load=info:file=cds-load.log')
    start = time.monotonic_ns()
    try:
        with (game/'game.log').open('w') as log:
            if args.exit_at_menu:
                result, end = wait_for_exit(command, game, env, log)
            else:
                result = subprocess.run(command, cwd=game, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=390 if args.long_replay else 280 if args.travel else 160*max(1,(args.rd**2+63)//64))
                end = time.monotonic_ns()
        elapsed = (end-start)/1e9
    finally:
        # Retain logs and the fixture world on failures too, without duplicating local game files.
        for path in (game/'resources', game/'mods'):
            shutil.rmtree(path)
    meta = dict(protocol=14, dense_scene=args.dense_scene, hud_trial=args.hud_trial, cargo=args.cargo, stock_frame=args.stock_frame, early_present=args.early_present, native_spawn=args.native_spawn, dimensions=args.dimensions, write_fault=args.write_fault, exit_at_menu=args.exit_at_menu, lifecycle=args.lifecycle, prepared=args.prepared,
                native_replay=digest(args.native_replay) if enabled and args.native_replay else None,
                renderer=args.renderer if enabled else None,vk_packets=args.vk_packets and enabled,vk_swap=args.vk_swap and enabled,
                vk_cull=args.vk_cull and enabled,vk_profile=args.vk_profile,vk_inline=args.vk_inline,frame_streaming=args.frame_streaming,
                packed_lights=args.packed_lights,immediate=args.immediate,single_rebuild=args.single_rebuild,
                greedy=args.greedy and enabled,directional=args.directional and enabled,hiz=args.hiz and enabled,
                terrain_views=args.terrain_views,all_effects=args.all_effects,render_route=args.render_route,route_cycles=args.route_cycles,
                render_profile=args.render_profile,jit_profile=args.jit_profile,
                legacy_clock=args.verify and args.legacy and not args.overworld, adaptive_trial=args.adaptive_trial, adaptive=args.adaptive,
                probes=args.probes, gpu_terrain=args.gpu_terrain, terrain_fault=args.terrain_fault,
                visibility=args.visibility, pace_uploads=args.pace_uploads, pipeline_trace=args.pipeline_trace,
                travel=args.travel, elapsed=elapsed, hashes=hashes, enabled=enabled, baseline=baseline, rd=args.rd,
                light_bounds=args.light_bounds,
                terrain_cache=args.terrain_cache, repeat_terrain=args.repeat_terrain,
                verify=args.verify, density=args.density, overworld=args.overworld, lookahead=args.lookahead,
                read_ahead=args.read_ahead, region_data=args.region_data, save_trial=args.save_trial, batch=args.batch, cursor=args.cursor, gpu_upload=args.gpu_upload, gl41=args.gl41, transfer_trial=args.transfer_trial, uniforms=args.uniforms, indirect=args.indirect, admit=args.admit,
                population=args.population, population_save=args.population, terrain_trial=args.terrain_trial, short_world=args.short_world, seed=args.seed,
                packs=args.packs, atlas_trial=args.atlas_trial, atlas_input=args.atlas_input,
                ordered=args.ordered, angles=args.angles, view_trial=args.view_trial, portal_trial=args.portal_trial, close_trial=args.close_trial, quit_trial=args.quit_trial,
                pipeline=args.pipeline, mesh=args.mesh, bands=args.bands, mesh_trial=args.mesh_trial, packed_trial=args.packed_trial,
                **{name+'_trial':getattr(args,name+'_trial') for name in FLAT_TRIALS},
                upload_trial=args.upload_trial, trace=args.trace, ablate=args.ablate if enabled else None,
                steady_frames=args.steady_frames, long_replay=args.long_replay, after_create=args.after_create, moving_replay=args.moving_replay,
                snapshot=args.snapshot, source=source.name if source else None)
    output = (game/'game.log').read_text(errors='replace')
    if args.stream_audit:
        meta['stream_audit']=True
    if cds:
        meta.update(cds=cds,cds_key=cds_key)
        if cds=='reuse' and not result.returncode and 'Mapped dynamic region' not in output:
            raise RuntimeError('No dynamic class archive mapped')
        if args.cds_trace and not result.returncode:
            trace=(game/'cds-load.log').read_text(errors='replace')
            hits=[line for line in trace.splitlines() if 'source: shared objects file (top)' in line]
            if not hits:
                raise RuntimeError('No dynamic class reuse')
            print('CDS shared classes',len(hits),'Fabric',sum('net.fabricmc.' in s for s in hits),
                  'Minecraft',sum('net.minecraft.' in s for s in hits))
    if args.exit_at_menu and not result.returncode:
        meta.update(exit_times(output, start, end))
        print('EXIT', 'B' if enabled else 'A', f"click_exit_ms={meta['click_exit_ms']:.4f}",
              f"menu_exit_ms={meta['menu_exit_ms']:.4f}", flush=True)
    (game/'run.json').write_text(json.dumps(meta, indent=2))
    print('\n'.join(s for s in output.splitlines() if 'FIXTURE' in s)[-1400:], flush=True)
    if args.write_fault:
        if ('fixture timestamp fault' not in output or 'FIXTURE failed write blocked reopen' not in output
                or 'FIXTURE failed write blocked deletion' not in output or not (game/'saves/Trial/level.dat').is_file()):
            raise RuntimeError('Expected failed final write and blocked reopen')
        output=output.replace('Failed to fully write data','injected fault')
    if args.dimensions and 'FIXTURE dimension round trip marker intact' not in output:
        raise RuntimeError('Missing dimension return')
    if args.hud_trial and 'CHECK hud-live-6 ' not in output:
        raise RuntimeError('Missing HUD transition coverage')
    if args.dense_scene and 'FIXTURE dense retained=96' not in output:
        raise RuntimeError('Missing dense scene coverage')
    if args.cargo and not args.exit_at_menu and 'FIXTURE recovered signs=81 boats=81' not in output:
        raise RuntimeError('Missing saved signs or boats')
    if args.check_exit and 'FIXTURE stock exit edits=81' not in output:
        raise RuntimeError('Stock failed to read 81 exit edits')
    if args.exit_at_menu and 'FIXTURE shutdown from menu' not in output:
        raise RuntimeError('Missing immediate shutdown')
    if (result.returncode or 'FabricLoader/Mixin/ERROR' in output or 'Minecraft has crashed' in output
            or 'Shutting Down' not in output or 'FIXTURE complete' not in output
            or 'FIXTURE idle generation=parked writes=0 pending=0' not in output
            or any(message in output for message in ('java.lang.AssertionError',
                   'Unhandled exception when updating lighting!', 'Error in chunk gen thread!',
                   'Exception while attempting to save chunk', 'Failed to fully write data',
                   'Uncaught exception in thread'))):
        raise RuntimeError(game/'game.log')
    if ((enabled or bool(args.baseline)) and 'RenderMixin' not in disabled) != ('class dev.kxnar.bta.DirtyList' in output):
        raise RuntimeError('Unexpected renderer hook state')
    if (args.pending_trial or args.verify and not args.overworld) and 'FIXTURE ordered pending writes=129' not in output:
        raise RuntimeError('Incomplete queued writes')
    if enabled and args.renderer in ('vulkan','direct') and args.verify:
        from report import vulkan_trace
        vulkan_trace(game)
    if enabled and args.renderer:
        from report import resident
        resident(meta,output)
    if args.stream_audit:
        from report import verify_stream_audit
        verify_stream_audit(game/"stream-audit.csv",output,args.frame_streaming)
    if args.lifecycle and ('LIFE first_ns=' not in output or 'LIFE title_ms=' not in output):
        raise RuntimeError('Missing lifecycle observation')
    if args.quit_trial and not (args.write_fault or args.exit_at_menu) and ' edits=81' not in output:
        raise RuntimeError('No completed save-and-quit check')
    if enabled and args.gpu_terrain:
        from report import terrain_dispatch
        terrain_dispatch(meta,output)
    if enabled and args.probes and args.verify and 'AUDIT resident probes=1000' not in output:
        raise RuntimeError('Missing resident probe checks')
    if enabled and args.visibility and args.angles and ('AUDIT graph rejections=1000' not in output
            or 'AUDIT clipped billboards=' not in output):
        raise RuntimeError('Missing visibility checks')
    if enabled and args.light_bounds and args.verify and 'AUDIT disjoint light updates=10000' not in output:
        raise RuntimeError('Inactive lighting bounds')
    if enabled and args.cursor and args.verify and not args.overworld and 'AUDIT empty tile sets=1000' not in output:
        raise RuntimeError('No empty tile snapshot checks')
    if enabled and args.uniforms and args.verify:
        reads=re.findall(r'AUDIT uniforms hits=(\d+) checks=(\d+) matrices=(\d+)',output)
        if not any(int(c)>=512 and int(m)>0 for _,c,m in reads):
            raise RuntimeError('Missing GPU uniform audit')
    if enabled and args.verify and not args.overworld:
        codec=game/'.mixin.out/class/paulscode/sound/codecs/CodecJOrbis.class'
        if not codec.exists() or b'dev/kxnar/bta/audio/PcmPages' not in codec.read_bytes() or 'AUDIT PCM bytes=' not in output:
            raise RuntimeError('Missing decoder hooks')
    if args.packs and any('FIXTURE shader relink stock='+mode+' passes=64' not in output for mode in ('false','true')):
        raise RuntimeError('Shader reload test did not run')
    fallback=('RESIDENT unsupported, stock terrain' if args.renderer
              else 'GPUUPLOAD draws=0 bytes=0/0 checked=0 released=false')
    if args.gl41 and ('FIXTURE OpenGL43=false' not in output or enabled and fallback not in output):
        raise RuntimeError('Missing OpenGL 4.1 fallback')
    if enabled and args.gpu_upload:
        if args.verify and not args.overworld and 'AUDIT GPU transfer CPU fallback' not in output:
            raise RuntimeError('Missing reserved-buffer fallback')
        uploads=re.findall(r'GPUUPLOAD draws=(\d+) bytes=(\d+)/(\d+) checked=(\d+) released=true',output)
        if not any(int(n)>=16 and int(full)>int(sent)>0 and (not args.verify or checks==n)
                   for n,sent,full,checks in uploads):
            raise RuntimeError('Missing compact GPU uploads, readbacks or buffer cleanup')
    if enabled and args.indirect:
        indirect = re.findall(r'INDIRECT draws=(\d+) uploads=(\d+) freed=(\d+)',output)
        if not any(int(n)>int(u)>0 and 0<int(f)<=24 for n,u,f in indirect):
            raise RuntimeError('No indirect reuse and release')
    if enabled and args.batch and args.save_trial == 'async':
        groups = re.findall(r'AUDIT grouped close chunks=(\d+)',output)
        if len(groups)<4 or any(int(n)<48 for n in groups[:4]):
            raise RuntimeError('Grouped drain not exercised on at least half the chunks')
    if enabled and args.verify:
        hooks = {p.name for p in (game/'.mixin.out/class/net/minecraft').rglob('*.class')
                 if b'opt$' in p.read_bytes()}
        required = {x+'.class' for x in (
            'AtlasStitcher TextureRegistry RenderGlobal ChunkRendererMultiDraw VertexBuffer '
            'World ChunkProviderThreaded$ChunkGenThread Chunk ChunkGeneratorResult RegionFile '
            'ChunkLoaderRegionAsync Buffer SoundEntry BiomeRangeLookup ChunkCache '
            'ChunkLoaderRegion ChunkProviderThreaded ChunkReaderVersion2 ChunkReaderVersion3 '
            'LightmapHelper PortalHandler RecipeRegistry RecipeSymbol RegionFileCache Texture '
            'TextureManager LightingEngineLegacy BlockModelDispatcher ParticleEngine '
            'GuidebookPageManager GuidebookSectionCrafting').split()}
        if args.overworld:
            if 'CHECK parallel-32' not in output:
                raise RuntimeError('Missing generator concurrency test')
            if args.terrain_cache and 'AUDIT shared terrain hits=32' not in output:
                raise RuntimeError('Inactive terrain cache')
            required = {x+'.class' for x in ('ChunkGenerator', 'SurfaceGeneratorOverworld',
                                              'DensityGeneratorOverworld', 'ChunkProviderThreaded')}
            if not args.legacy and not args.lookahead and len(os.sched_getaffinity(0)) >= 4:
                required.add('ChunkGeneratorPerlin.class')
                if 'AUDIT base terrain matches=32' not in output:
                    raise RuntimeError('No verified base terrain jobs')
            if 'AUDIT parallel density verified' not in output and len(os.sched_getaffinity(0)) >= 4:
                raise RuntimeError('Parallel density audit did not execute')
        elif not any('AUDIT recycled light updates=' in line and int(line.split('=')[-1]) > 0
                   for line in output.splitlines()):
            raise RuntimeError('Lighting pool inactive')
        if not args.overworld and ('AUDIT dirty passes=500' not in output or 'AUDIT identical uploads=' not in output):
            raise RuntimeError('Missing dirty-selection or upload audit')
        if not args.overworld:
            required.add('RenderList.class')
            required.update(x+'.class' for x in ['ChunkGenerator','Blocks','BlockLogic','SpawnerMobs','IconCoordinate'])
            if not args.legacy:
                for tag in ['ShortArrayTag','DoubleArrayTag']:
                    exported = game/f'.mixin.out/class/com/mojang/nbt/tags/{tag}.class'
                    if not exported.exists() or b'opt$encode' not in exported.read_bytes() or b'opt$decode' not in exported.read_bytes():
                        raise RuntimeError('Missing array hooks for ' + tag)
                passes = re.findall(r'AUDIT atlas decoded=(\d+) disk=(\d+) memory=(\d+)',output)
                if (len(passes) < 2 or int(passes[-1][1]) == 0 or int(passes[0][2]) == 0
                        or args.atlas_input and int(passes[0][1]) == 0):
                    raise RuntimeError('Atlas cache did not run')
                required.update({'FontRenderer.class','FontFile.class','FontMonospace.class','Entity.class','EntityItem.class','AtlasStitcher$Box.class','ChunkSection.class', 'LightingEngineLegacy$LightUpdate.class', 'CommandClone.class', 'Dispatcher.class',
                                 'CameraFrustum.class', 'EntityCamera.class'})
                for step in ('exact item models=1000', 'exact item queries=256', 'exact mixed queries=256', 'clone tag slots=128', 'indexed draw removals=8',
                             'negative portal chunks=64', 'distant portal chunks=32', 'exact sweep reads=50000', 'exact text widths=256', 'spawn corners=256', 'contiguous biome slices', 'contiguous region payload', 'borrowed light planes=64', 'region array reads=64', 'region array writes=64',
                             'animation copies=64', 'animation blends=64', 'fluid planes=256', 'path cells=10000', 'combined model lights=10000', 'model data=10000', 'buried cubes=1000', 'opaque halo active', 'ordered deadlines=1000', 'pending slot hits=64', 'fluid corners=256', 'fluid lights=256', 'section packets written=64', 'section packets read=64', 'exact light reads=10000', 'interior lighting=10000', 'exact neighbour requests=1000', 'exact frustum reuses=10000', 'bulk region decode verified'):
                    if 'AUDIT ' + step not in output:
                        raise RuntimeError('Missing audit ' + step)
            if not any(0 < int(a) <= int(b)//21 for a,b in re.findall(r'AUDIT mesh sections=.*?transfer=(\d+)/(\d+)',output)):
                raise RuntimeError('No compact face transfer observed')
            exported = game/'.mixin.out/class/org/useless/dragonfly/models/block/mojang/StaticBlockModelMojang.class'
            if not exported.exists() or b'btaopt$shape' not in exported.read_bytes():
                raise RuntimeError('Missing compiled model view')
            if (output.count('AUDIT rejected stale snapshots=7') != 2 or 'AUDIT mesh sections=32' not in output
                    or 'AUDIT ordered GPU comparisons=48' not in output
                    or (not args.legacy and 'AUDIT tick band skips=10000' not in output)):
                raise RuntimeError('Worker or tick band audit not exercised')
        if args.region_trial and 'AUDIT prepared region reads=33' not in output:
            raise RuntimeError('Read-ahead inactive')
        if not args.legacy and 'AUDIT cursor disabled across first wake' not in output:
            raise RuntimeError('No controlled first-wake check')
        if required - hooks:
            raise RuntimeError(f'Missing transformed targets: {required - hooks}')
    return game


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--native-replay',type=Path,help='diagnostic native Vulkan library built from src/native')
    p.add_argument('--renderer',choices=('direct','vulkan','interop','gl','zink'),help='request LWJGL Vulkan, resident GL or diagnostic Mesa Zink on B')
    p.add_argument('--directional',action='store_true',help='reject projected back-facing cube pairs on B')
    p.add_argument('--greedy',action='store_true',help='merge flat opaque rectangles on B')
    p.add_argument('--hiz',action='store_true',help='enable same-pass hierarchical depth on B')
    p.add_argument('--vk-packets',action='store_true',help='retain packed quads in the Vulkan terrain buffer on B')
    p.add_argument('--vk-swap',action='store_true',help='render directly into Vulkan presentation images on B')
    p.add_argument('--single-rebuild',action='store_true',help='disable extra dirty selection passes in renderer trials')
    p.add_argument('--stream-audit',action='store_true',help='trace tick, light and frame admission on a diagnostic travel run')
    p.add_argument('--frame-streaming',action='store_true',help='experiment with additional frame-based column adoption')
    p.add_argument('--vk-profile',action='store_true',help='measure fenced Vulkan timestamps separately from timing runs')
    p.add_argument('--vk-inline',action='store_true',help='diagnose per-list dispatches and barriers')
    p.add_argument('--vk-cull',action='store_true',help='generate packed Vulkan terrain commands with compute on B')
    p.add_argument('--all-effects',action='store_true',help='visible disposable desktop only, inspect resize, screenshots, all Photo Mode shaders, weather and motion')
    p.add_argument('--terrain-views',action='store_true',help='check visible cube pads, FOV, relink, edits and teleports')
    p.add_argument('--hud-trial',action='store_true',help='compare repeated HUD, live counter, font, sign and editor frames')
    p.add_argument('--dense-scene',action='store_true',help='live 96-sign and 12-boat renderer route')
    p.add_argument('--cargo',action='store_true',help='also save and verify one sign and boat in every edited chunk')
    p.add_argument('--early-present',action='store_true',help='submit uncapped world frames after the screenshot listener')
    p.add_argument('--stock-frame',action='store_true',help='keep the Vulkan backend but use the original BTA frame traversal')
    p.add_argument('--route-cycles',type=int,default=1,choices=(1,4,8),help='repeat the same 1024-frame turn with an equal stationary window')
    p.add_argument('--render-route',action='store_true',help='stationary and continuous moving windows after drain')
    p.add_argument('--render-profile',action='store_true',help='separate terrain CPU and GPU timer queries')
    p.add_argument('--jit-profile',action='store_true',help='separate JFR and HotSpot diagnostic launch')
    archive=p.add_mutually_exclusive_group()
    archive.add_argument('--cds-train',action='store_true',help='record a disposable Java 17 class archive at exit')
    archive.add_argument('--cds-source',type=Path,help='verify and map an identical CDS training run')
    p.add_argument('--cds-trace',action='store_true',help='count class loads from the mapped archive')
    p.add_argument('--candidate',type=Path,help='select a frozen build with the same renderer flags as B')
    p.add_argument('--packed-lights',action='store_true',help='test a packed cold lighting stack')
    p.add_argument('--immediate',action='store_true',help='test adjacent compatible triangle merging')
    p.add_argument('--baseline', type=Path, help='use a frozen earlier mod JAR as A for paired timing')
    p.add_argument('--native-spawn',action='store_true',help='keep the actual spawn or saved player coordinates')
    p.add_argument('--dimensions',action='store_true',help='visit the Nether and return in a disposable world')
    p.add_argument('--write-fault',action='store_true',help='inject a failed timestamp write in the disposable final queue')
    p.add_argument('--exit-at-menu',action='store_true',help='shut down at the first presented menu after quit')
    p.add_argument('--lifecycle',action='store_true',help='observe presented menu, terrain and committed saves')
    p.add_argument('--travel', action='store_true', help='five fully drained overworld stops at RD 4')
    p.add_argument('--rd', type=int, default=8)
    p.add_argument('--order', default='A', help='A = control, B = mod')
    p.add_argument('--cross', action='store_true', help='reopen with the opposite build')
    p.add_argument('--reopen', action='store_true')
    p.add_argument('--overworld', action='store_true')
    p.add_argument('--verify', action='store_true')
    p.add_argument('--density', action='store_true', help='time serial and parallel noise on a private generator')
    p.add_argument('--steady', type=Path, help='replay an existing disposable run folder')
    p.add_argument('--after-create', action='store_true', help='sample steady frames at native spawn after the first drain')
    p.add_argument('--moving-replay',action='store_true',help='enter fresh columns twice in the long RD8 replay')
    p.add_argument('--steady-frames', type=int, default=4096, choices=[4096, 16384])
    p.add_argument('--angles',action='store_true',help='compare eight deterministic camera turns with edited terrain')
    p.add_argument('--ordered', action='store_true', help='fix JVM identity hashing for cross-process vertex order tests')
    p.add_argument('--lookahead', action='store_true', help='prepare the next queued pair of density fields')
    p.add_argument('--pipeline', action='store_true', help='overlap NBT serialization with compression')
    p.add_argument('--population', action='store_true', help='check ordered decoration in a remote 5x5 area')
    p.add_argument('--gl41', action='store_true', help='exercise the CPU fallback with Mesa limited to OpenGL 4.1')
    p.add_argument('--gpu-terrain',action='store_true',help='verify GL base interpolation on the private worker')
    p.add_argument('--terrain-fault',action='store_true',help='corrupt one private GPU result during verification')
    p.add_argument('--probes',action='store_true',help='test single-lookup tick and light admission')
    p.add_argument('--visibility',action='store_true',help='test shared frustum parents and stock billboard clipping')
    p.add_argument('--pace-uploads',action='store_true',help='use CPU expansion while the prior compute upload is busy')
    p.add_argument('--gpu-upload', action='store_true', help='use GL 4.3 expansion of compressed CPU mesh records')
    p.add_argument('--transfer-trial', action='store_true', help='alternate CPU and GPU expansion of identical mesh records')
    p.add_argument('--cursor', action='store_true', help='test local section probes and empty tile snapshots in B')
    p.add_argument('--uniforms', action='store_true', help='reuse unchanged built-in program values in B')
    p.add_argument('--indirect', action='store_true', help='use ordered resident terrain draw commands in B')
    p.add_argument('--admit', action='store_true', help='let the final save enqueue under one uncontested lock')
    p.add_argument('--batch', action='store_true', help='compress adjacent plain chunks during final drain in B')
    p.add_argument('--save-trial', choices=['sync','async'], help='time region saves, then verify files and reloads')
    p.add_argument('--region-trial', type=Path, help='time FIFO loading of copied region files')
    p.add_argument('--read-ahead', action='store_true', help='allow one speculative saved-sector read in B')
    p.add_argument('--terrain-trial', action='store_true', help='time four batches of private full chunks')
    p.add_argument('--repeat-terrain', action='store_true', help='repeat eight positions within each terrain trial')
    p.add_argument('--terrain-cache', action='store_true', help='allow eight private unlit terrain results per generator in B')
    p.add_argument('--light-bounds',action='store_true',help='reject disjoint lighting queue candidates in B')
    p.add_argument('--short-world', action='store_true', help='use the 128-block default generator')
    p.add_argument('--seed', type=int, default=12345)
    p.add_argument('--packs', action='store_true', help='test generated packs under --verify')
    p.add_argument('--atlas-trial', action='store_true', help='measure four atlas reloads after startup')
    p.add_argument('--atlas-source', type=Path, help='seed the cache from a previous disposable run')
    p.add_argument('--view-trial', action='store_true', help='time culling in a stationary view')
    p.add_argument('--portal-trial', action='store_true', help='time seven portal cases in flat terrain')
    p.add_argument('--quit-trial', action='store_true', help='time pause input through the title swap and verify 81 edits')
    p.add_argument('--close-trial', action='store_true', help='save and reopen the same world three times')
    p.add_argument('--mesh', action='store_true', help='explicitly enable the supported section worker')
    p.add_argument('--bands', action='store_true', help='explicitly enable the random tick index')
    p.add_argument('--adaptive',action='store_true',help='adapt section work to exposed surface counts')
    p.add_argument('--adaptive-trial',action='store_true',help='compare fixed and surface-weighted splits')
    p.add_argument('--mesh-trial', action='store_true')
    p.add_argument('--frame-trial', action='store_true', help='time CPU animation frame copies and blends')
    p.add_argument('--path-trial', action='store_true', help='test live Java path searches across heterogeneous columns')
    p.add_argument('--mixed-trial', action='store_true', help='measure dense sections requiring general model rendering')
    p.add_argument('--deadline-trial', action='store_true', help='time scheduled ticks with duplicates and callback reentry')
    p.add_argument('--pending-trial', action='store_true', help='measure pending and disk slot probes')
    p.add_argument('--fluid-trial', action='store_true', help='rebuild mixed fluid surfaces through GPU completion')
    p.add_argument('--packet-trial', action='store_true', help='measure whole section packet writes and reads')
    p.add_argument('--section-trial', action='store_true', help='measure empty section probes and tile snapshots')
    p.add_argument('--sweep-trial', action='store_true', help='measure block and entity collision sweeps')
    p.add_argument('--font-trial', action='store_true', help='measure recurring and changing HUD label widths')
    p.add_argument('--biome-trial', action='store_true', help='time creating exact overworld biome tables')
    p.add_argument('--light-trial', action='store_true', help='measure propagation and final rebuilds')
    p.add_argument('--drop-trial', action='store_true', help='time ordered item queries with moves in a dense section')
    p.add_argument('--packed-trial', action='store_true', help='compare two mesh worker representations')
    p.add_argument('--upload-trial', action='store_true', help='alternate upload caching on one running client')
    p.add_argument('--pipeline-trace', action='store_true', help='diagnostic dirty-to-first-draw ages and bytes')
    p.add_argument('--trace', action='store_true', help='trace the first 4096 intervals after first clear')
    p.add_argument('--ablate', choices=GROUPS, help='disable one patch group in mod runs')
    p.add_argument('--legacy', action='store_true')
    p.add_argument('--recorder', type=Path)
    p.add_argument('--long-replay',action='store_true',help='Five-minute watchdog for slow RD8 saved replays. All drain and frame gates stay active.')
    args = p.parse_args()
    if args.long_replay and (not args.steady or args.rd!=8 or args.upload_trial):
        p.error('--long-replay requires an ordinary RD8 --steady replay')
    if (args.vk_packets or args.vk_swap) and args.renderer not in ('vulkan','direct'):
        p.error('--vk-packets and --vk-swap require the standalone Vulkan client')
    if args.vk_cull and (not args.vk_packets or args.greedy):
        p.error('--vk-cull requires --vk-packets without --greedy')
    if args.renderer in ('vulkan','direct','interop') and (args.greedy and not args.vk_packets or args.hiz and not args.vk_cull or args.directional):
        p.error('Vulkan uses its own pass layout')
    if args.native_replay:
        args.native_replay=args.native_replay.resolve(strict=True)
        if args.renderer!='gl' or args.greedy or args.hiz or args.directional or args.gl41 or args.legacy:
            p.error('native replay requires the unmodified --renderer gl oracle')
    if args.all_effects:
        if not os.environ.get('XDG_RUNTIME_DIR','').startswith(f'/run/user/{os.getuid()}/agent-gui-'):
            p.error('Use the isolated desktop for the visible window check')
        args.terrain_views=True
    if args.terrain_views: args.angles=True
    if args.hud_trial and not args.all_effects:
        p.error('Use --hud-trial with --all-effects')
    if args.route_cycles!=1 and not args.render_route:
        p.error('Use --route-cycles with --render-route')
    if args.dense_scene and not args.render_route:
        p.error('Use --dense-scene with --render-route')
    if args.cargo and (not args.quit_trial or args.write_fault):
        p.error('Use --cargo with an ordinary quit trial')
    if args.early_present and (not args.vk_swap or args.stock_frame):
        p.error('Use early submission with the Vulkan frame renderer and --vk-swap')
    if args.stock_frame and args.renderer!='vulkan':
        p.error('Use --stock-frame with Vulkan')
    if args.render_route and (args.verify or args.angles or args.steady or args.trace or args.travel):
        p.error('run terrain route separately from verification, replay or travel')
    if args.renderer in ('vulkan','direct') and (args.legacy or args.gl41 or args.gpu_terrain or args.visibility or args.uniforms):
        p.error('Direct Vulkan requires a pinned standalone client without GL-only experiments')
    if args.renderer and (args.indirect or args.gpu_upload or args.pace_uploads):
        p.error('resident submission replaces the earlier transfer and indirect experiments')
    if (args.hiz or args.greedy or args.directional) and not args.renderer:
        p.error('select --renderer for depth or greedy trials')
    if args.pipeline_trace and (args.verify or args.angles or args.indirect or args.close_trial or args.quit_trial):
        p.error('Use --pipeline-trace with ordinary direct-draw runs')
    if args.angles:
        args.ordered=args.verify=True
    if args.pace_uploads:
        args.gpu_upload=True
    if args.admit:
        args.batch=True
    if args.terrain_fault and not (args.verify and args.gpu_terrain and not args.gl41):
        p.error('Use --terrain-fault with --verify --gpu-terrain')
    if args.gpu_terrain and (not args.overworld or args.legacy or args.lookahead or args.terrain_cache):
        p.error('Use --gpu-terrain in a clean overworld without speculative or shared pages')
    if args.visibility and args.legacy:
        p.error('Use --visibility on a clean stack')
    if args.gl41 and (not args.verify or (args.overworld and not args.gpu_terrain) or args.legacy or args.gpu_upload or args.transfer_trial):
        p.error('Use --gl41 with --verify on a clean flat world or with --gpu-terrain')
    if args.adaptive_trial:
        if args.packed_trial or args.gpu_upload or args.transfer_trial or args.legacy:
            p.error('Use --adaptive-trial on a clean CPU mesher')
        args.mesh=args.mesh_trial=True
    if args.transfer_trial:
        if args.pace_uploads:
            p.error('Transfer trials require all eligible GPU dispatches')
        if args.packed_trial or args.legacy:
            p.error('Use --transfer-trial without --packed-trial or --legacy')
        args.gpu_upload=args.mesh=args.mesh_trial=True
    if args.packed_trial:
        args.mesh = args.mesh_trial = True
    if args.cds_trace and not args.cds_source:
        p.error('Use --cds-trace with --cds-source')
    if (args.cds_train or args.cds_source) and (args.order!='B' or args.cross or args.reopen
            or args.exit_at_menu or args.write_fault or args.verify or args.jit_profile):
        p.error('Use one ordinary B launch for class sharing diagnostics')
    if args.candidate:
        candidate=args.candidate.resolve()
        if candidate.name!=MOD.name or not candidate.is_file():
            p.error('Expected a frozen bta-optimisations build with its original filename')
        MOD=candidate
    if args.baseline:
        args.baseline = args.baseline.resolve()
        if (args.verify or args.cross or args.reopen or args.mesh_trial or args.upload_trial or args.density
                or args.trace or args.baseline.name != MOD.name or args.baseline == MOD or not args.baseline.is_file()):
            p.error('Use an independent earlier build of the same JAR for timing only')
    if args.save_trial and (not args.overworld or args.terrain_trial or args.trace or args.mesh_trial or args.density
                            or args.view_trial or args.close_trial or args.cross or args.reopen or args.steady or args.region_trial):
        p.error('Save trials require a fresh overworld')
    if args.region_trial and (not args.overworld or args.terrain_trial or args.trace or args.mesh_trial or args.density
                              or args.view_trial or args.close_trial or args.cross or args.reopen or args.steady):
        p.error('Region trials require a fresh overworld and a disposable saved source')
    args.region_data = saved_input(args.region_trial) if args.region_trial else None
    if args.terrain_trial and (not args.overworld or args.verify or args.trace or args.mesh_trial or args.density
                               or args.view_trial or args.close_trial or args.cross or args.reopen or args.steady):
        p.error('Terrain trials require a fresh overworld')
    if args.population and not (args.verify and args.overworld):
        p.error('Population trace requires overworld verification')
    if args.repeat_terrain and not args.terrain_trial:
        p.error('Repeated terrain requires --terrain-trial')
    if args.light_bounds and args.legacy:
        p.error('The light candidate trial requires a clean client')
    if args.terrain_cache and (not args.overworld or args.legacy or args.lookahead or len(os.sched_getaffinity(0))<4):
        p.error('Terrain cache requires the clean overworld base worker with four CPUs')
    if (args.short_world or args.seed != 12345) and not (args.overworld and (args.verify or args.terrain_trial)):
        p.error('Only generation checks or terrain trials accept alternative worlds')
    if not -(1 << 63) <= args.seed < (1 << 63) or args.seed == 0:
        p.error('Choose a non-zero Java long seed')
    if args.packs and (not args.verify or args.overworld):
        p.error('Use --packs with flat verification')
    if args.atlas_trial and (args.verify or args.overworld or args.legacy or args.trace or args.upload_trial
                             or args.view_trial or args.close_trial or args.portal_trial or args.mesh_trial
                             or args.cross or args.reopen or args.steady):
        p.error('Use --atlas-trial in an ordinary flat run')
    args.prepared = {}
    args.atlas_input = None
    if args.atlas_source:
        if not (args.atlas_trial or args.verify or args.lifecycle):
            p.error('Only atlas trials and verification accept cached input')
        folder = args.atlas_source.resolve()
        saved_input(folder)
        cache = folder/'.bta-optimisations'/'atlas-v1.bin'
        if cache.resolve() != cache or not cache.is_file() or not 0 < cache.stat().st_size <= 16 << 20:
            p.error('Expected an unlinked atlas cache in a fixture')
        args.atlas_source = cache
        args.atlas_input = digest(cache)
        if args.lifecycle:
            for blob in cache.parent.glob('*.bin'):
                if re.fullmatch(r'(?:stage-(?:[0-9]|[1-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-5])|pcm-[0-7]|menu-(?:[0-9]|[12][0-9]|3[01]))[.]bin',blob.name):
                    if blob.resolve()!=blob or not blob.is_file() or blob.stat().st_size>(12<<20)+44:
                        p.error('Invalid prepared file')
                    args.prepared[blob.name] = digest(blob)
    if args.ordered and (not args.verify or args.overworld):
        p.error('Use --ordered only for flat verification')
    tests = sum(getattr(args, name+'_trial') for name in FLAT_TRIALS)
    if tests > 1:
        p.error('Measure one scenario at a time')
    if tests and (args.overworld or args.verify or args.mesh_trial or args.trace or args.legacy
                  or args.atlas_trial or args.view_trial or args.portal_trial or args.close_trial
                  or args.reopen or args.cross or args.steady):
        p.error('These trials require fresh flat runs')
    if args.view_trial and (args.order != 'B' or args.portal_trial or args.close_trial or args.verify
                            or args.trace or args.cross or args.reopen or args.steady or args.mesh_trial
                            or args.density or args.legacy or args.baseline):
        p.error('View trial requires a standalone --order B run')
    if args.portal_trial and (args.close_trial or args.verify or args.trace or args.cross or args.reopen
                              or args.steady or args.mesh_trial or args.upload_trial or args.overworld or args.legacy):
        p.error('Portal trials require ordinary flat runs')
    args.check_exit=False
    if args.native_spawn and (not args.lifecycle or not args.overworld or args.verify or args.travel or args.moving_replay):
        p.error('Use --native-spawn with ordinary overworld lifecycle launches')
    if (args.write_fault or args.exit_at_menu) and (not args.quit_trial or not args.lifecycle
            or args.write_fault and (args.exit_at_menu or args.order!='B')):
        p.error('Use a lifecycle quit run and inject a write fault only on a single B run')
    if args.dimensions and (args.quit_trial or args.verify or args.steady or args.travel):
        p.error('Use a standalone dimension check')
    if args.quit_trial and (args.rd!=4 or args.overworld or args.verify or args.trace or args.cross or args.reopen
                            or args.close_trial or args.atlas_trial or args.portal_trial or args.mesh_trial
                            or args.legacy or args.view_trial or args.steady or tests):
        p.error('Use --quit-trial on fresh RD 4 flat worlds')
    if args.close_trial and (args.verify or args.trace or args.cross or args.reopen or args.steady
                             or args.density or args.mesh_trial or args.overworld):
        p.error('Use --close-trial on a fresh flat world')
    if args.mesh_trial and (not args.mesh or args.order != 'B' or args.verify or args.overworld):
        p.error('Use --mesh-trial with --mesh --order B on a flat world')
    if args.upload_trial and (not args.steady or args.order != 'B'):
        p.error('Use --upload-trial with --order B and --steady')
    if args.ablate and not (args.trace or args.steady):
        p.error('Ablations require --trace or --steady')
    if args.stream_audit and (not args.travel or not args.lifecycle or args.order!='B'):
        p.error('Use --stream-audit with --travel --lifecycle --order B')
    if args.travel and (not args.overworld or args.rd!=4 or args.trace or args.reopen or args.cross
                        or args.verify or args.steady or args.terrain_trial or args.save_trial or args.density
                        or args.region_trial or args.atlas_trial or args.legacy or tests):
        p.error('Use --travel with --overworld --rd 4 on a fresh world')
    if args.trace and (args.verify or args.density or args.steady or args.reopen or args.cross):
        p.error('Trace only fresh processes')
    if args.steady and (args.verify or args.cross or args.reopen or args.density or not args.overworld):
        p.error('Use --steady only with --overworld and fresh measurement processes')
    if args.moving_replay and (not args.steady or args.steady_frames!=16384 or args.rd!=8 or args.upload_trial):
        p.error('Use --moving-replay with --steady at RD8 for 16384 intervals')
    if args.after_create and (not args.native_spawn or args.steady or args.trace or args.cross or args.reopen
                              or args.dimensions or args.density or args.save_trial or args.terrain_trial):
        p.error('Use --after-create with a fresh --native-spawn lifecycle launch')
    if args.steady_frames != 4096 and (not (args.steady or args.after_create) or args.upload_trial):
        p.error('Extended windows require --steady or --after-create without --upload-trial')
    args.snapshot = saved_input(args.steady) if args.steady else None
    if args.steady:
        origin = json.loads((args.steady/'run.json').read_text())
        if not origin['overworld'] or origin['rd'] != args.rd or origin['verify']:
            p.error('Use an ordinary overworld save at the same render distance')
    if args.density and (args.verify or args.order != 'B' or not args.overworld):
        p.error('Use --density with --overworld --order B and no audit')
    if not args.order or set(args.order) - set('AB') or not 2 <= args.rd <= 32:
        p.error('Use an A/B order and render distance between 2 and 32')
    for variant in args.order:
        fresh = run(args, variant == 'B', args.steady)
        if args.cds_train:
            receipt=fresh/'run.json'
            metadata=json.loads(receipt.read_text())
            metadata['cds_hash']=digest(fresh/'client.jsa')
            receipt.write_text(json.dumps(metadata,indent=2))
        if args.exit_at_menu:
            check = argparse.Namespace(**vars(args))
            check.quit_trial=check.exit_at_menu=False
            check.check_exit=True
            check.baseline=None
            run(check,False,fresh)
        elif args.reopen or args.cross:
            run(args, (variant == 'B') != args.cross, fresh)

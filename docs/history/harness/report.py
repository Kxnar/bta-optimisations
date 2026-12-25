#!/usr/bin/env python3
"""Summarise fresh-process pairs, rejecting incomplete or mismatched runs."""
import argparse
import csv
from contextlib import redirect_stdout
from io import StringIO
import hashlib
import json
import math
from pathlib import Path
import re
import zlib
from statistics import median


def terrain_dispatch(meta,log):
    rows=re.findall(r'GPUTERRAIN calls=(\d+) matched=(\d+) rejected=(\d+) bytes=(\d+)/(\d+) ns=(\d+) released=(true|false)',log)
    if len(rows)!=1:
        raise ValueError('Missing compute shutdown')
    n,matched,rejected,posted,received,elapsed=map(int,rows[0][:6])
    if meta.get('gl41'):
        if any((n,matched,rejected,posted,received,elapsed)) or rows[0][-1]!='false':
            raise ValueError('Unexpected compute context on GL 4.1')
        return
    if rows[0][-1]!='true' or n!=matched+rejected or 'GPU terrain disabled' in log:
        raise ValueError('Incomplete GPU generation')
    if meta.get('terrain_fault'):
        if (n,matched,rejected)!=(1,0,1) or 'GPU terrain mismatch' not in log:
            raise ValueError('Injected mismatch not rejected')
    elif rejected or 'GPU terrain mismatch' in log or (not meta.get('source') and matched<1):
        raise ValueError('Missing or mismatched GPU generation')
    height=128 if meta.get('short_world') else 256
    if posted!=n*(32+25*(height//8+1)*8) or received!=n*height*256*(12 if meta.get('verify') else 4):
        raise ValueError('Incomplete GPU transfers')


def vulkan_trace(folder):
    initialized=(folder/'init.log').read_text()
    classes=set(re.findall(r"Initializing 'org/lwjgl/opengl/([^']+)'",initialized))
    allowed={'Display','DisplayMode','EventQueue','GlobalLock'}
    if 'Display' not in classes or classes-allowed:
        raise ValueError(f'Incomplete trace or unexpected OpenGL initialization: {sorted(classes)}')


def resident(meta,log):
    backend=meta.get('renderer')
    if not backend:
        return
    if backend in ('vulkan','direct'):
        exits=re.findall(r'VULKAN_EXIT presents=(\d+) draws=(\d+) terrain=(\d+) indexed=(\d+) first=(\d+) '
                         r'upload=(\d+) peak=(\d+) remaining=(\d+) waits_ns=\d+ readbacks=(\d+) pipelines=(\d+)',log)
        first=re.findall(r'VULKAN_TERRAIN first=(\d+) commands=[1-9]\d*',log)
        if (log.count('VULKAN_ONLY api=none')!=1 or 'RESIDENT backend=' in log or 'VK_LIVE ' in log
                or not re.search(r'VK_SWAPCHAIN \d+x\d+ images=[1-9]\d*',log)
                or not re.search(r'VULKAN_FIRST draws=[1-9]\d*',log)
                or len(exits)!=1 or first!=[exits[0][4]] or 'Validation Error' in log or 'VUID-' in log):
            raise ValueError('Missing direct Vulkan client coverage')
        presents,draws,terrain,indexed,start,upload,peak,remaining,reads,pipelines=map(int,exits[0])
        if (presents<=start or draws<terrain or indexed>terrain or remaining
                or not min(terrain,upload,peak,pipelines) or meta.get('terrain_views') and not reads):
            raise ValueError('Incomplete Vulkan work or leaked allocation')
        frames=re.findall(r'GAME_FRAME frames=(\d+) worlds=(\d+) materials=(\d+)([^\n]*)',log)
        if frames:
            if len(frames)!=1:
                raise ValueError('Duplicate frame renderer records')
            n,worlds,materials,rest=frames[0]
            if meta.get('stock_frame'):
                if any(map(int,(n,worlds,materials))):
                    raise ValueError('Stock traversal requested but frame renderer ran')
            elif not int(n) or not int(worlds):
                raise ValueError('Inactive frame renderer')
            counters=dict(re.findall(r'(\w+)=(\d+)',rest))
            if meta.get('early_present') and 'early' in counters and not int(counters['early']):
                raise ValueError('Inactive early presentation')
            if meta.get('hud_trial') and not meta.get('stock_frame') and 'hud' in counters:
                if not all(int(counters.get(k,0)) for k in ('hud','glyph_reuse','glyph_rebuild')):
                    raise ValueError('Incomplete live HUD coverage')
        elif meta.get('stock_frame'):
            raise ValueError('Missing traversal witness')
        if 'FRAME_EFFECTS ' in log:
            passes=re.findall(r'FRAME_EFFECTS hand=(\d+) overlay=(\d+) world=(\d+) final=(\d+) '
                              r'weather=(\d+) sky=(\d+) clouds=(\d+) aurora=(\d+)',log)
            if len(passes)!=1 or len(frames)!=1:
                raise ValueError('Missing or duplicate pass controller')
            hand,overlay,post,final,weather,sky,clouds,aurora=map(int,passes[0])
            if meta.get('stock_frame'):
                if any(map(int,passes[0])):
                    raise ValueError('Stock traversal executed a replacement pass')
            elif (hand!=int(frames[0][1]) or post<hand or not final
                    or max(overlay,weather,sky,clouds,aurora)>hand):
                raise ValueError('Incomplete world or composite traversal')
            extra=re.findall(r'FRAME_EFFECTS [^\n]* models=(\d+) tiles=(\d+)([^\n]*)',log)
            if extra:
                models,tiles,rest=extra[0]
                features=dict(re.findall(r'(\w+)=(\d+)',rest))
                if meta.get('stock_frame'):
                    if int(models) or int(tiles) or any(map(int,features.values())):
                        raise ValueError('Stock traversal used the replacement actor or HUD path')
                else:
                    if meta.get('dense_scene') and (not int(models) or not int(tiles)):
                        raise ValueError('Missing sign or boat callbacks')
                    if 'HUD_ATLAS ' in log and (not all(int(features.get(k,0)) for k in ('atlas','debug','reference_hud'))
                            or not re.search(r'HUD_ATLAS rgba=[1-9]\d* matched=true',log)):
                        raise ValueError('Missing HUD inspection pass')
                    if meta.get('all_effects') and (not weather or not clouds or meta.get('rd',0)>4 and not sky):
                        raise ValueError('Missing environment pass')
        # Earlier archived clients predate these counters. Once emitted,
        # the graphics stream and its GPU/readback totals must reconcile.
        if 'SCENE_PACKETS ' in log or 'SCENE_VISIBILITY ' in log:
            packets=re.findall(r'SCENE_PACKETS draws=(\d+) merged=(\d+) worker_draws=(\d+) pages=(\d+)',log)
            visibility=re.findall(r'SCENE_VISIBILITY models=(\d+) skin=(\d+) text=(\d+) particles=(\d+) '
                                  r'dispatches=(\d+) cpu=(\d+) checked=(\d+) culled=(\d+)',log)
            if len(packets)!=1 or len(visibility)!=1:
                raise ValueError('Missing or duplicate scene records')
            recorded,merged,worker,pages=map(int,packets[0])
            if (recorded not in (0,draws) or merged>recorded or worker>recorded or pages>worker
                    or bool(worker)!=bool(pages)):
                raise ValueError('Incomplete graphics snapshot')
            model,skin,text,fx,dispatch,cpu,checked,culled=map(int,visibility[0])
            total=model+skin+text+fx
            if (total>recorded or culled>checked or checked+cpu>total or dispatch>total-cpu
                    or meta.get('vk_profile') and checked+cpu!=total
                    or meta.get('dense_scene') and meta.get('vk_cull') and recorded
                    and not min(model,skin,text,dispatch)):
                raise ValueError('Incomplete GPU scene commands')
        if 'FRAME_FLIGHT ' in log:
            delivery=re.findall(r'FRAME_FLIGHT delivered=(\d+) ready=(\d+)',log)
            if len(delivery)!=1 or not frames:
                raise ValueError('Missing frame receipt')
            delivered,ready=map(int,delivery[0])
            early=dict(re.findall(r'(\w+)=(\d+)',frames[0][3])).get('early')
            if ready>delivered or early!=str(delivered):
                raise ValueError('Incomplete frame receipt')
        jobs=re.findall(r'jobs=(\d+) used=(\d+) cancelled=(\d+) peak=(\d+) pending=(\d+)',log)
        for row in jobs:
            submitted,used,cancelled,high,pending=map(int,row)
            if pending or high>6 or submitted!=used+cancelled:
                raise ValueError('Incomplete Vulkan mesh batch')
        if meta.get('vk_swap'):
            evidence=re.findall(r' direct=(\d+) stale=(\d+)',log)
            if len(evidence)!=1 or int(evidence[0][0])!=presents or (not meta.get('verify') and int(evidence[0][1])):
                raise ValueError('Incomplete direct swapchain rendering')
        if meta.get('vk_packets'):
            packed=re.findall(r'packets=(\d+)/(\d+)/(\d+) compressed=(\d+)/(\d+) raw=(\d+) merged=(\d+) restored=(\d+)',log)
            if len(packed)!=1:
                raise ValueError('Missing Vulkan packet accounting')
            cubes,mixed,literal,kept,total,raw,merged,restored=map(int,packed[0])
            if (cubes+mixed+literal==0 or kept==0 or kept+raw>=total
                    or meta.get('terrain_views') and not restored or meta.get('greedy') and not merged):
                raise ValueError('Inactive Vulkan packet path')
        if meta.get('vk_cull'):
            counters=re.findall(r'dispatches=(\d+) pyramids=(\d+) checked=(\d+) rejected=(\d+)',log)
            if len(counters)!=1:
                raise ValueError('Missing Vulkan draw generation counters')
            dispatches,pyramids,checked,rejected=map(int,counters[0])
            if (not dispatches or meta.get('hiz') and not pyramids or rejected>checked
                    or meta.get('verify') and checked<dispatches):
                raise ValueError('Incomplete Vulkan draw generation')
        return
    if meta.get('native_replay'):
        if not re.search(r'VULKAN_NATIVE device=.* draws=[1-9]\d* changed=[1-9]\d* ',log) or 'VULKAN_COMPARE pixels=' not in log:
            raise ValueError('Missing native Vulkan replay')
    drivers=re.findall(r'RESIDENT backend=(\w+) driver=(.*)',log)
    rows=re.findall(r'RESIDENT draws=(\d+) dispatches=(\d+) cubes=(\d+) other=(\d+) merged=(\d+) bytes=(\d+)/(\d+) commands=(\d+) restored=(\d+) jobs=(\d+) used=(\d+) cancelled=(\d+) peak=(\d+) pending=(\d+)',log)
    if meta.get('gl41') or meta.get('legacy'):
        if drivers or rows:
            raise ValueError('Unexpected resident renderer on unsupported configuration')
        return
    if backend=='interop':
        batches=re.findall(r'VK_LIVE device=.+ draws=(\d+) commands=(\d+) presents=(\d+) dispatches=(\d+) checked=(\d+) batches=(\d+) opaque=(\d+) translucent=(\d+) skipped=(\d+)',log)
        if (not batches or 'VK_SWAPCHAIN ' not in log or 'uuid=matched' not in log
                or not any(int(r[0]) and int(r[2]) for r in batches)):
            raise ValueError('Missing Vulkan terrain or swapchain presentation')
        for row in batches:
            draws,commands,presents,dispatches,checked,passes,opaque,alpha,skipped=map(int,row)
            if (draws!=dispatches or draws!=opaque+alpha or skipped or commands<draws or passes>draws
                    or draws and not passes or meta.get('verify') and checked<16*commands):
                raise ValueError('Incomplete Vulkan coverage')
        if any('zink' in driver.lower() for _,driver in drivers) or 'VK_FAILURE' in log:
            raise ValueError('Unexpected driver or Vulkan fallback')
    if not drivers or len(drivers)!=len(rows) or any(name!=backend or
            backend=='zink' and 'zink Vulkan' not in driver for name,driver in drivers):
        raise ValueError('Unverified terrain backend or missing release')
    if not any(int(row[0])>0 and int(row[1])>0 and int(row[5])>0 for row in rows):
        raise ValueError('No resident indirect draws')
    if any(int(r[-1]) or int(r[-2])>6 for r in rows):
        raise ValueError('Unbounded or unfinished mesh batch')
    if meta.get('greedy') and not any(int(r[4]) for r in rows):
        raise ValueError('No retained rectangles')
    if meta.get('hiz') and not any(int(n)>0 for n in re.findall(r'HIZ passes=(\d+)',log)):
        raise ValueError('Inactive depth hierarchy')
    if meta.get('terrain_views') and not any(int(r[8]) for r in rows):
        raise ValueError('Missing live VBO reconstruction')


def verify_stream_audit(path, log, enabled):
    """Verify the tick trace against the frame publisher's own close count."""
    receipts=re.findall(r'BTA stream frame_columns=(\d+)',log)
    totals=re.findall(r'STREAM_AUDIT ticks=(\d+) lights=(\d+) joins=(\d+) calls=(\d+) '
                      r'resident_changes=(\d+) population_changes=(\d+) light_changes=(\d+) random_changes=(\d+)',log)
    if len(totals)!=1:
        raise ValueError('Missing stream audit')
    ticks,lights,joins,calls,*changes=map(int,totals[0])
    if not ticks or not lights or enabled!=(calls>0) or receipts!=([str(calls)] if enabled else []):
        raise ValueError('Incomplete frame publisher trace')
    with path.open() as source:
        rows=iter(csv.DictReader(source))
        clock=admitted=stages=clears=0
        columns=['residents','populated','light_pending','world_random']
        seen=[0]*len(columns)
        for row in rows:
            if row['event']=='tick':
                clock+=1
                if int(row['tick'])!=clock or int(row['light_steps'])>lights or int(row['joins'])>joins:
                    raise ValueError('Invalid stream clock')
                continue
            end=next(rows,None)
            if row['event'] in ('stage','clear'):
                stage=row['event']=='stage'
                if (not end or end['event']!=('staged' if stage else 'cleared') or int(row['tick'])!=clock
                        or any(row[k]!=end[k] for k in row if k!='event')):
                    raise ValueError('Frame preparation changed the live world')
                if stage: stages+=1
                else: clears+=1
                continue
            if (row['event']!='before' or not end or end['event']!='after' or int(row['tick'])!=clock
                    or any(row[k]!=end[k] for k in ('tick','x','z'))):
                raise ValueError('Unpaired admission')
            admitted+=1
            for i,k in enumerate(columns):
                seen[i]+=row[k]!=end[k]
        checked=re.findall(r'STAGING_AUDIT pairs=(\d+)',log)
        if checked or stages:
            counts=re.findall(r'COLUMN_STAGE staged=(\d+)',log)
            if checked!=[str(stages)] or counts and counts!=checked or enabled and stages:
                raise ValueError('Incomplete staged column coverage')
        clear_pairs=re.findall(r'CLEAR_AUDIT pairs=(\d+)',log)
        clear_totals=re.findall(r'STREAM_PROVIDER [^\n]*?clear_meshes=(\d+)',log)
        if clears or clear_pairs or clear_totals:
            if clear_pairs!=[str(clears)] or (clears or clear_totals) and clear_pairs!=clear_totals:
                raise ValueError('Incomplete empty rebuild coverage')
        if (clock,admitted,seen)!=(ticks,calls,changes):
            raise ValueError('Stream totals disagree with rows')


def travel_windows(frames, log):
    """Use the last quiet swap at stop zero as the start of movement."""
    route=re.findall(r'TRAVEL stop=(\d+) x=(-?\d+) z=(-?\d+) frame=(\d+) ns=(\d+) ticks=(\d+)',log)
    points=[tuple(map(int,pt)) for pt in route]
    expected=[(0,0,0),(1,-3,0),(2,-3,3),(3,0,3),(4,0,0)]
    if [p[:3] for p in points]!=expected or points[-1][3]!=len(frames):
        raise ValueError('Incomplete travel route')
    values={}
    last=0
    for step,x,z,n,ns,ticks in points:
        if n<last+180 or n>len(frames) or frames[n-1]!=ns:
            raise ValueError('Unverified travel boundary')
        if step:
            values[f'leg{step}_ms']=(ns-frames[last-1])/1e6
        last=n
    split=points[0][3]-1
    values['travel_ms']=(frames[-1]-frames[split])/1e6
    # Each interval belongs to exactly one window. Include all four moves,
    # their first interval and every quiet interval required by the fixture.
    for name,start,end in [('entry',0,split),('travel',split,len(frames)-1)]:
        dt=sorted(frames[i]-frames[i-1] for i in range(start+1,end+1))
        values[name+'_frames']=len(dt)
        values[name+'_fps']=len(dt)*1e9/(frames[end]-frames[start])
        values[name+'_p99_ms']=dt[math.ceil(.99*len(dt))-1]/1e6
        values[name+'_worst_ms']=dt[-1]/1e6
        values[name+'_over_60hz']=sum(ns*60>1_000_000_000 for ns in dt)
        values[name+'_over_30hz']=sum(ns*30>1_000_000_000 for ns in dt)
    return values


def read_run(folder):
    meta = json.loads((folder/'run.json').read_text())
    log = (folder/'game.log').read_text(errors='replace')
    resident(meta,log)
    if meta.get('verify') and meta.get('renderer') in ('direct','vulkan'):
        vulkan_trace(folder)
    if meta.get('render_profile') and 'TERRAIN_TIMERS opaque=' not in log:
        raise ValueError('Missing terrain timer samples')
    if meta.get('protocol',1)>=2 and 'FIXTURE idle generation=parked writes=0 pending=0' not in log:
        raise ValueError(f'Missing idle confirmation: {folder}')
    if meta['enabled'] and meta.get('gpu_terrain'):
        terrain_dispatch(meta,log)
    if meta.get('moving_replay'):
        if (not meta.get('snapshot') or meta.get('steady_frames')!=16384 or meta['rd']!=8
                or re.findall(r'ROUTE covered=361 frame=(\d+)',log)!=['512','8192','16384']):
            raise ValueError('Incomplete moving replay')
        if meta.get('gpu_terrain') and meta['enabled'] and 'GPUTERRAIN calls=0 ' in log:
            raise ValueError('No generation in moving replay')
    if meta.get('legacy_clock') and 'CHECK legacyhud-3 ' not in log:
        raise ValueError('Missing LegacyUI fade comparisons')
    if meta.get('pipeline_trace') and 'PIPELINE first_ns=' not in log:
        raise ValueError('Missing pipeline trace')
    if meta.get('protocol',1)>=12 and meta.get('verify') and not meta.get('overworld'):
        if 'CHECK pcm-' not in log or meta['enabled'] and 'AUDIT PCM bytes=' not in log:
            raise ValueError('Missing preload verification')
    if meta.get('verify') and meta['enabled']:
        if meta.get('terrain_cache') and 'AUDIT shared terrain hits=32' not in log:
            raise ValueError('Missing shared terrain jobs')
        if meta.get('light_bounds') and 'AUDIT disjoint light updates=10000' not in log:
            raise ValueError('Missing light merge audit')
    if meta.get('protocol',1)>=10 and meta.get('population'):
        counts=re.findall(r'FIXTURE population writes=(\d+) overwrites=(\d+) reads=(\d+) sections=(\d+)',log)
        if len(counts)!=1 or not all(int(n)>=minimum for n,minimum in zip(counts[0],(100,0,10,2))):
            raise ValueError('Missing population overlay')
    if any(message in log for message in ('java.lang.AssertionError', 'Unhandled exception when updating lighting!',
           'Error in chunk gen thread!', 'Exception while attempting to save chunk',
           'Failed to fully write data', 'Uncaught exception in thread')):
        raise ValueError(f'Caught failure during fixture: {folder}')
    fallback=('RESIDENT unsupported, stock terrain' if meta.get('renderer')
              else 'GPUUPLOAD draws=0 bytes=0/0 checked=0 released=false')
    if meta.get('gl41') and ('FIXTURE OpenGL43=false' not in log or meta['enabled'] and fallback not in log):
        raise ValueError('Missing OpenGL 4.1 fallback')
    if meta.get('gpu_upload') and meta['enabled']:
        uploads=re.findall(r'GPUUPLOAD draws=(\d+) bytes=(\d+)/(\d+) checked=(\d+) released=true',log)
        if not any(int(n)>=16 and int(full)>int(sent)>0 and (not meta.get('verify') or checks==n)
                   for n,sent,full,checks in uploads):
            raise ValueError('Missing compact GPU uploads, readbacks or buffer cleanup')
    if meta.get('uniforms') and meta['enabled'] and meta.get('verify'):
        reads=re.findall(r'AUDIT uniforms hits=(\d+) checks=(\d+) matrices=(\d+)',log)
        if not any(int(c)>=512 and int(m)>0 for _,c,m in reads):
            raise ValueError('Missing GPU uniform audit')
    if meta.get('indirect') and meta['enabled']:
        batches = re.findall(r'INDIRECT draws=(\d+) uploads=(\d+) freed=(\d+)', log)
        if not any(int(n)>int(u)>0 and 0<int(f)<=24 for n,u,f in batches):
            raise ValueError('No indirect reuse and release')
    if 'Minecraft has crashed' in log or 'Shutting Down' not in log:
        raise ValueError(f'Unclean exit: {folder}')
    frames = list(map(int, (folder/'frames.txt').read_text().splitlines()))
    end = re.search(r'FIXTURE complete frames=(\d+) quiet=(\d+)', log)
    expected = (2*meta['rd'] + 3)**2
    clean = re.findall(r'FIXTURE drained Loaded: (\d+), Queued: (\d+), Undecorated: (\d+)', log)
    if (not end or len(frames) != int(end[1]) or (int(end[2]) < 180 if meta.get('trace') else int(end[2]) != 180) or not clean
            or clean[-1] != (str(expected), '0', '0') or any(b <= a for a, b in zip(frames, frames[1:]))):
        raise ValueError(f'Backlog or wrong footprint: {folder}')
    active = meta['enabled'] or bool(meta.get('baseline'))
    if (active != ('dev.kxnar.bta.Requests save=dev.kxnar.bta.SaveQueue' in log)
            or (active and meta.get('ablate') != 'render') != ('class dev.kxnar.bta.DirtyList' in log)):
        raise ValueError(f'Wrong patch state: {folder}')
    capture = folder/'capture/manifest.json'
    if any(name.startswith('bta-timing-') for name in meta['hashes']) and not capture.is_file():
        raise ValueError(f'Missing recorder manifest: {folder}')
    if capture.exists():
        r = json.loads(capture.read_text())
        if not (r['buffer_complete'] and r['export_reached_shutdown_hook'] and not r['rebuild_overlap']
                and r['rebuild_entries'] == r['rebuild_calls_returned'] and r['rebuild_true']):
            raise ValueError(f'Invalid capture: {folder}')
    # First of 180 consecutive clean samples. Skip first 120 frames for the streaming tail only.
    elapsed = frames[-180]
    samples = sorted((b-a)/1e6 for a, b in zip(frames[119:-180], frames[120:-179]))
    values = dict(title_ms=int(re.search(r'FIXTURE title ms=(\d+)', log)[1]),
                  drain_ms=elapsed/1e6, p99_ms=samples[math.ceil(.99*len(samples))-1],
                  settled_fps=179e9/(frames[-1]-elapsed), main_MB=int(re.search(
                      r'FIXTURE threadBytes=(\d+)', log)[1])/1e6, process_s=meta['elapsed'])
    if meta.get('travel'):
        values.update(travel_windows(frames,log))
    if meta.get('after_create') and (not meta.get('native_spawn') or not meta.get('lifecycle')
                                      or meta.get('snapshot') or meta.get('source')):
        raise ValueError('Expected a fresh world at native spawn')
    if (meta.get('snapshot') or meta.get('after_create')) and not meta.get('upload_trial'):
        marker = re.search(r'STABLE start=(\d+)', log)
        start = int(marker[1]) if marker else 0
        details = re.search(r'STABLE ticks=(\d+) dirty=(\d+)', log)
        length = meta.get('steady_frames', 4096)
        measured = re.search(r'STABLE start=\d+ length=(\d+)', log)
        if length not in (4096, 16384) or length != (int(measured[1]) if measured else 4096):
            raise ValueError('Wrong replay duration')
        if not details or start < 180 or start + length + 180 > len(frames):
            raise ValueError('Incomplete stationary window or missing final drain')
        window = frames[start-1:start+length]
        ms = sorted((b-a)/1e6 for a,b in zip(window, window[1:]))
        values = dict(fps=length*1e9/(window[-1]-window[0]), p50_ms=median(ms), p99_ms=ms[math.ceil(.99*length)-1],
                      ticks=int(details[1]), dirty_samples=int(details[2]))
        if meta.get("lifecycle"):
            if meta.get("after_create"):
                values['first_drain_fps'] = 179e9/(frames[start-1]-frames[start-180])
            quarter=length//4
            for q in (0,3):
                begin=q*quarter
                values[f"q{q}_ms"]=(window[begin+quarter]-window[begin])/(quarter*1e6)
    if meta.get('render_route'):
        rows=re.findall(r'RENDER_ROUTE (stationary|moving) n=(\d+) start=(\d+) ticks=(\d+) ns=(\d+) p50=(\d+) p95=(\d+) p99=(\d+) worst=(\d+)',log)
        cycles=meta.get('route_cycles',1)
        if cycles not in (1,4,8):
            raise ValueError('Unexpected number of turns')
        length=1024*cycles
        if [row[0] for row in rows]!=['stationary','moving'] or int(rows[1][2])-int(rows[0][2])!=length:
            raise ValueError('Missing matched route windows')
        values=dict(title_ms=values['title_ms'],process_s=values['process_s'],
                    first_ms=frames[0]/1e6,drain_ms=frames[int(rows[0][2])-180]/1e6)
        for name,*row in rows:
            n,start,ticks,total,*tails=map(int,row)
            window=frames[start-1:start+n]
            dt=sorted(b-a for a,b in zip(window,window[1:]))
            if (n!=length or start<180 or ticks<1 or len(dt)!=n or sum(dt)!=total
                    or [dt[n//2],dt[math.ceil(.95*n)-1],dt[math.ceil(.99*n)-1],dt[-1]]!=tails):
                raise ValueError('Unverified frame intervals')
            values[name+'_fps']=n*1e9/total
            for suffix,ns in zip(('p50','p95','p99','max'),tails):
                values[name+'_'+suffix+'_ms']=ns/1e6
    return meta, values


def cross(paths):
    if not paths or len(paths) % 2:
        raise ValueError('Need a fresh world and a reopen per pair')
    mods, controls = set(), set()
    for i in range(0, len(paths), 2):
        fresh, reopen = paths[i:i+2]
        a, b = (read_run(path)[0] for path in (fresh, reopen))
        if (a['source'] is not None or b['source'] != fresh.name or a['enabled'] == b['enabled']
                or not (fresh/'saves/Trial').is_dir() or not (reopen/'saves/Trial').is_dir()):
            raise ValueError('Invalid cross-build save sequence')
        for meta in (a, b):
            jars = meta['hashes'].copy()
            if meta['enabled']:
                name, = [n for n in jars if n.startswith('bta-optimisations-')]
                mods.add(jars.pop(name))
            controls.add((tuple(sorted(jars.items())), meta['rd'], meta.get('overworld')))
        print(('Mod to control' if a['enabled'] else 'Control to mod'), 'reopened and drained')
    if len(mods) != 1 or len(controls) != 1:
        raise ValueError('Mixed builds or workloads')


def density(folder):
    meta, _ = read_run(folder)
    log = (folder/'game.log').read_text(errors='replace')
    rows = re.findall(r'DENSITY ([AB]) (\d+) ([0-9a-f]{64})', log)
    if (not meta['enabled'] or not meta.get('density') or meta.get('verify')
            or ''.join(row[0] for row in rows) != 'ABABBAABBAAB' or len({row[2] for row in rows}) != 1):
        raise ValueError('Invalid serial/parallel trial or different maps')
    print('serial_ms,parallel_ms')
    diffs = []
    for i in range(2, len(rows), 2):
        a, b = sorted(rows[i:i+2])
        print(f'{int(a[1])/1e6:.4f},{int(b[1])/1e6:.4f}')
        diffs.append(100*(int(b[1])/int(a[1])-1))
    print(f'Median change {median(diffs):+.2f}% [{min(diffs):+.2f}, {max(diffs):+.2f}]')


def views(folder):
    meta, _ = read_run(folder)
    log = (folder/'game.log').read_text(errors='replace')
    rows = re.findall(r'VIEW-TRIAL ([AB]) (\d+) (\d+) (\d+)', log)
    if (not meta.get('view_trial') or not meta['enabled']
            or ''.join(r[0] for r in rows) != 'ABABBAABBAAB'
            or len({r[2:] for r in rows}) != 1 or int(rows[0][2]) == 0):
        raise ValueError('Empty or different view, or incomplete trial')
    print('mode,elapsed_ns,active,visible')
    for row in rows:
        print(*row, sep=',')
    pairs = [sorted(rows[i:i+2]) for i in range(2,len(rows),2)]
    changes = [100*(int(b[1])/int(a[1])-1) for a,b in pairs]
    print(f'Median change {median(changes):+.2f}% [{min(changes):+.2f}, {max(changes):+.2f}]')


def meshes(folder):
    meta, _ = read_run(folder)
    log = (folder/'game.log').read_text(errors='replace')
    rows = re.findall(r'MESH-TRIAL ([AB]) (\d+) (\d+) (\d+)', log)
    transfer=bool(meta.get('transfer_trial'))
    if transfer:
        actual=re.findall(r'TRANSFER accepted=(\d+)',log)
        if (not meta.get('gpu_upload') or actual!=[r[3] if r[0]=='B' else '0' for r in rows]
                or any(not 160<=int(r[3])<=192 for r in rows)):
            raise ValueError('Incomplete GPU upload comparison')
    adaptive=bool(meta.get('adaptive_trial'))
    if adaptive:
        decisions=re.findall(r'SPLIT decisions=192 adaptive=(true|false)',log)
        if decisions!=['true' if r[0]=='B' else 'false' for r in rows] or any(int(r[3])!=192 for r in rows):
            raise ValueError('Incomplete split comparison')
    compact = bool(meta.get('packed_trial'))
    if compact:
        decisions = re.findall(r'PACKED decisions=192 compact=(true|false)', log)
        if decisions != ['true' if r[0]=='B' else 'false' for r in rows] or any(not 160 <= int(r[3]) <= 192 for r in rows):
            raise ValueError('Incomplete compact comparison')
    if (not meta.get('mesh_trial') or not meta.get('mesh') or not meta['enabled']
            or ''.join(r[0] for r in rows) != 'ABABBAABBAAB'
            or len({r[2] for r in rows}) != 1 or int(rows[0][2]) == 0
            or any((adaptive or compact or transfer or r[0] == 'B') != (int(r[3]) > 0) for r in rows)):
        raise ValueError('Worker inactive, unequal upload sizes or incomplete pair')
    print('mode,elapsed_ns,bytes,worker_sections')
    for row in rows:
        print(*row, sep=',')
    changes = []
    for i in range(2, len(rows), 2):
        a,b = sorted(rows[i:i+2])
        changes.append((int(b[1])/int(a[1])-1)*100)
    print(f'Median change {median(changes):+.2f}% [{min(changes):+.2f}, {max(changes):+.2f}]')


def closes(paths):
    print('variant,cycle,close_ms,reopen_ms')
    for folder in paths:
        meta, _ = read_run(folder)
        log = (folder/'game.log').read_text(errors='replace')
        rows = re.findall(r'REOPEN (\d+) (\d+) (\d+)', log)
        if not meta.get('close_trial') or [row[0] for row in rows] != ['0','1','2']:
            raise ValueError('Missing same-save reopen')
        for cycle, close, reopen in rows:
            print('B' if meta['enabled'] else 'A', cycle, f'{int(close)/1e6:.4f}', f'{int(reopen)/1e6:.4f}', sep=',')


def uploads(folder):
    meta, _ = read_run(folder)
    log = (folder/'game.log').read_text(errors='replace')
    rows = re.findall(r'UPLOAD ([AB]) (\d+) (\d+) (\d+) (\d+)', log)
    if (not meta.get('upload_trial') or not meta.get('snapshot') or not meta['enabled']
            or ''.join(r[0] for r in rows) != 'ABABBAABBAAB' or any(int(r[2]) == 0 for r in rows)):
        raise ValueError('Incomplete GPU trial')
    print('mode,elapsed_ns,calls,dirty,ticks,fps')
    for mode, t, calls, dirty, ticks in rows:
        print(mode, t, calls, dirty, ticks, f'{768e9/int(t):.4f}', sep=',')
    changes = []
    for i in range(2, len(rows), 2):
        a,b = sorted(rows[i:i+2])
        changes.append((int(a[1])/int(b[1])-1)*100)
    print(f'Median FPS change {median(changes):+.2f}% [{min(changes):+.2f}, {max(changes):+.2f}]')


def trace(paths):
    from collections import Counter
    found, workloads = set(), set()
    print('group,first_ms,first_179_fps,quiet_179_fps,next_4096_fps,p99_ms,interruptions,before_stable,grass,fire,fluid,moss,falling,other')
    for folder in paths:
        meta, _ = read_run(folder)
        if not meta.get('trace') or meta.get('source') or meta.get('verify'):
            raise ValueError('Expected a fresh trace')
        jars = meta['hashes'].copy()
        if meta['enabled']:
            mod, = [name for name in jars if name.startswith('bta-optimisations-')]
            found.add(jars.pop(mod))
        workloads.add((meta['rd'], meta.get('overworld'), tuple(sorted(jars.items()))))
        if len(found) > 1 or len(workloads) > 1:
            raise ValueError('Mixed builds or workloads')
        frames = [int(t) for t in (folder/'frames.txt').read_text().splitlines()]
        log = (folder/'game.log').read_text(errors='replace')
        marker = re.search(r'TRACE first=(\d+) stable=(\d+) interruptions=(\d+)', log)
        if not marker:
            raise ValueError('Missing trace markers')
        start, stable, count = map(int, marker.groups())
        reasons = (folder/'interruptions.csv').read_text().splitlines()
        if (not start or stable < start+179 or start+4096 > len(frames) or stable > len(frames)
                or count != len(reasons)):
            raise ValueError('Incomplete trace')
        totals = Counter()
        for row in reasons:
            frame, tick, dirty, light, requests, caller = row.split(',', 5)
            if int(frame) <= stable:
                totals['before'] += 1
            cause = next((label for label in ('Grass','Fire','Fluid','Moss','FallingBlock')
                          if label in caller), 'other')
            totals[cause] += 1
        intervals = sorted((b-a)/1e6 for a,b in zip(frames[start-1:start+4095], frames[start:start+4096]))
        def fps(first, length):
            return length * 1e9 / (frames[first-1+length] - frames[first-1])
        print(meta.get('ablate') or ('full' if meta['enabled'] else 'stock'),
              f'{frames[start-1]/1e6:.3f}', f'{fps(start,179):.2f}', f'{fps(stable-179,179):.2f}',
              f'{fps(start,4096):.2f}', f'{intervals[math.ceil(.99*4096)-1]:.4f}', count,
              *(totals[name] for name in ('before','Grass','Fire','Fluid','Moss','FallingBlock','other')), sep=',')


def pipeline(paths):
    keys = ('first_ns frame built retry priority build_p95_ns build_max_ns submitted '
            'draw_p95_ns draw_max_ns reset superseded undrawn bytes max_stage max_frame '
            'requests request_age_ns prepared prepared_age_ns').split()
    if not paths:
        raise ValueError('No pipeline samples')
    print('variant', *keys, sep=',')
    for folder in paths:
        meta, _ = read_run(folder)
        log = (folder/'game.log').read_text(errors='replace')
        rows = re.findall(r'PIPELINE (.+)', log)
        if not meta.get('pipeline_trace') or len(rows) != 1:
            raise ValueError('Expected one pipeline summary')
        values = dict((k,int(v)) for k,v in re.findall(r'([a-z_0-9]+)=(\d+)', rows[0]))
        if (list(values) != keys or not all(values[k] for k in ('first_ns','frame','built','submitted','bytes'))
                or values['max_stage'] > values['max_frame'] or values['max_frame'] > values['bytes']
                or values['build_p95_ns'] > values['build_max_ns'] or values['draw_p95_ns'] > values['draw_max_ns']):
            raise ValueError('Incomplete pipeline summary')
        print('B' if meta['enabled'] else 'A', *values.values(), sep=',')


def phases(paths):
    # A living world can go quiet briefly and then dirty more terrain. Count every
    # transition and retain both tick counters without treating either as wall time.
    print('variant,clear_starts,first_tick,stable_tick,frames_to_stable,median_ms,over_50ms')
    for folder in paths:
        meta, _ = read_run(folder)
        if meta.get('verify') or meta.get('density'):
            raise ValueError('Expected an uninstrumented workload')
        log = (folder/'game.log').read_text(errors='replace')
        clean = re.findall(r'FIXTURE drained [^\n]*? ticks=(\d+)', log)
        frames = list(map(int, (folder/'frames.txt').read_text().splitlines()))
        intervals = [(b-a)/1e6 for a, b in zip(frames[119:-180], frames[120:-179])]
        print('B' if meta['enabled'] else 'A', len(clean), clean[0], clean[-1], len(frames)-179,
              f'{median(intervals):.4f}', sum(t > 50 for t in intervals), sep=',')


TRIALS = {
    'terrain': ('terrain_trial', 'TERRAIN'),
    'regions': ('region_data', 'REGIONS'),
    'frames': ('frame_trial','FRAMES'),
    'paths': ('path_trial','PATHS'),
    'mixed': ('mixed_trial','MIXED'),
    'deadlines': ('deadline_trial','DEADLINES'),
    'pending': ('pending_trial','PENDING'),
    'fluids': ('fluid_trial','FLUIDS'),
    'packets': ('packet_trial','PACKETS'),
    'sections': ('section_trial','SECTIONS'),
    'sweeps': ('sweep_trial', 'SWEEPS'),
    'fonts': ('font_trial', 'TEXT'),
    'biomes': ('biome_trial', 'BIOMES'),
    'light-work': ('light_trial', 'LIGHTWORK'),
    'drops': ('drop_trial', 'DROPS'),
}


def process_samples(path, folders):
    """Match the sidecar by disposable directory, never by partial launch order."""
    observations = {folder.name: [] for folder in folders}
    if len(observations) != len(folders):
        raise ValueError('Duplicate run folder')
    with path.open(newline='') as stream:
        for row in csv.DictReader(stream):
            name = row['folder']
            if name not in observations:
                raise ValueError('Foreign process samples')
            seconds, rss, peak = float(row['seconds']), int(row['jvm_rss_kib']), int(row['jvm_hwm_kib'])
            series = observations[name]
            if (not math.isfinite(seconds) or seconds < 0 or rss <= 0 or peak <= 0
                    or series and seconds <= series[-1][0]):
                raise ValueError('Invalid process sample')
            series.append((seconds, rss, peak))
    if any(len(series)<2 for series in observations.values()):
        raise ValueError('Missing process samples')
    return observations


def memory(folder, meta, values, samples):
    # Linux high-water observations include native and mapped pages. A sample
    # cannot detect further growth after the last observation before exit.
    if samples[-1][0] < meta['elapsed'] - 2:
        raise ValueError('Truncated process sampling')
    values['hwm_MiB'] = max(peak for _,_,peak in samples) / 1024
    if not meta.get('snapshot'):
        return
    log = (folder/'game.log').read_text(errors='replace')
    def timestamp(marker):
        match = re.search(r'^\[(\d+):(\d+):(\d+)\].*?'+marker+r'(\d+)', log, re.M)
        if not match:
            raise ValueError('Missing replay time')
        h,m,s,n = map(int,match.groups())
        return 3600*h + 60*m + s, n
    title, uptime = timestamp('FIXTURE title ms=')
    replay, _ = timestamp('STABLE start=')
    begin = uptime/1000 + (replay-title)%86400
    duration = meta['steady_frames']/values['fps']
    # Whole-second log clock and first sample up to half a second after launch.
    middle = [rss for t,rss,_ in samples if begin+3 <= t <= begin+duration-3]
    if not middle:
        raise ValueError('No interior replay samples')
    values['replay_MiB'] = median(middle)/1024


def quit_values(meta, log):
    idle=r'(?:true|false)' if meta.get('lifecycle') else 'true'
    result = re.findall(rf'QUIT open=(\d+) click=(\d+) return=(\d+) idleReturn={idle} idleTitle={idle} reopen=(\d+) edits=81',log)
    if len(result)!=1:
        raise ValueError('Missing title swap, unfinished writes or incomplete reopen')
    opened,click,returned,reopen = map(int,result[0])
    if not (opened>=click>=returned>0 and reopen>0):
        raise ValueError('Invalid transition timestamps')
    return dict(pause_title_ms=opened/1e6,click_title_ms=click/1e6,handler_ms=returned/1e6,reopen_ms=reopen/1e6)


def lifecycle_values(meta, values, log, *, include_force=False):
    if any(meta.get(k) for k in ('dimensions','write_fault','exit_at_menu','cds','stream_audit')) or 'Picked up JAVA_TOOL_OPTIONS' in log:
        raise ValueError('Separate storage checks and diagnostic launches from lifecycle timing')
    titles=re.findall(r'LIFE title_ms=(\d+)',log)
    records=re.findall(r'LIFE first_ns=(\d+) near_ns=(\d+) settle_ns=(\d+) swaps=(\d+) missing_3x3=(\d+) no_draw=(\d+)',log)
    if len(titles)!=1 or len(records)!=1:
        raise ValueError('Missing menu or world presentation')
    first,near,settle,frames,holes,empty=map(int,records[0])
    if not (0<first<=near<=settle and 0<=holes<frames and 0<=empty<frames):
        raise ValueError('Impossible lifecycle evidence')
    values.update(title_ms=int(titles[0]),first_ms=first/1e6,near_ms=near/1e6,
                  settle_ms=settle/1e6,missing_3x3=holes,no_draw=empty,process_s=meta['elapsed'])
    meshes=re.findall(r'no_draw=\d+ incomplete_mesh=(\d+)',log)
    if meshes:
        values['incomplete_mesh']=int(meshes[0])
    if meta.get('quit_trial'):
        records=re.findall(r'LIFE last_write_ns=(\d+) click_reopened_ns=(\d+)',log)
        if len(records)!=1:
            raise ValueError('Missing commit or immediate reopen')
        write,total=map(int,records[0])
        if not 0<write<=total or total/1e6<values['click_title_ms']+values['reopen_ms']:
            raise ValueError('Invalid write or reopen ordering')
        values.update(last_write_ms=write/1e6,click_reopened_ms=total/1e6)
        phases=re.findall(r'LIFE menu_begin_ns=(\d+) menu_end_ns=(\d+) earlier_swaps=(\d+)',log)
        if phases:
            begin,end,swaps=map(int,phases[0])
            if len(phases)!=1 or not values['handler_ms']<=begin/1e6<=end/1e6<=values['click_title_ms']:
                raise ValueError('Invalid menu presentation order')
            values.update(menu_begin_ms=begin/1e6,menu_end_ms=end/1e6,earlier_swaps=swaps)
        force=re.findall(r'LIFE force_ns=(\d+)',log)
        if force:
            if len(force)!=1 or not write<=int(force[0])<=total:
                raise ValueError('Invalid force receipt')
            if include_force:
                values['force_ms']=int(force[0])/1e6


def exit_pair(fresh, reopened):
    meta, _ = read_run(fresh)
    check, _ = read_run(reopened)
    if (not meta.get('exit_at_menu') or not meta.get('quit_trial') or meta.get('source')
            or not meta.get('lifecycle') or meta.get('write_fault') or check.get('enabled')
            or check.get('baseline') or check.get('source') != fresh.name
            or check['rd'] != meta['rd'] or not check.get('lifecycle')
            or check['hashes'] != {k:v for k,v in meta['hashes'].items() if not k.startswith('bta-optimisations-')}):
        raise ValueError('Expected a menu shutdown followed by the same save in stock')
    log = (fresh/'game.log').read_text(errors='replace')
    marker = re.findall(r'FIXTURE shutdown from menu click_ns=(\d+) menu_ns=(\d+)', log)
    after = (reopened/'game.log').read_text(errors='replace')
    if (len(marker) != 1 or 'Picked up JAVA_TOOL_OPTIONS' in log
            or after.count('FIXTURE stock exit edits=81') != 1):
        raise ValueError('Missing unprofiled exit or stock marker checks')
    clicked, menu = map(int, marker[0])
    total, tail = meta['click_exit_ms'], meta['menu_exit_ms']
    if not (0 < tail < total < 1000*meta['elapsed'] and math.isclose(total-tail, (menu-clicked)/1e6)):
        raise ValueError('Invalid exit timing')
    return meta, dict(click_title_ms=total-tail, menu_exit_ms=tail, click_exit_ms=total, process_s=meta['elapsed'])


def compare(paths, portals=False, atlas=False, saves=False, trial=None, quits=False, samples=None, exits=False):
    if trial is not None and trial not in TRIALS:
        raise ValueError('Unknown trial')
    if exits:
        if not paths or len(paths)%4:
            raise ValueError('Need complete pairs with stock reopens')
        return paired([exit_pair(a, b) for a, b in zip(paths[::2], paths[1::2])])
    rows = [read_run(folder) for folder in paths]
    reference = None
    for folder, (meta, values) in zip(paths, rows):
        if bool(meta.get('quit_trial')) != quits:
            raise ValueError('Use --quits only for menu transitions')
        if quits:
            log = (folder/'game.log').read_text(errors='replace')
            values.clear()
            values.update(quit_values(meta,log))
        if meta.get('lifecycle'):
            lifecycle_values(meta,values,(folder/'game.log').read_text(errors='replace'))
        if bool(meta.get('save_trial')) != saves:
            raise ValueError('Use --saves only for save trials')
        if saves:
            log = (folder/'game.log').read_text(errors='replace')
            series = re.findall(r'SAVES (\d+) (\d+) (\d+) (\d+) ([0-9a-f]{64}) ([0-9a-f]{64})',log)
            if meta.get('batch') and meta['enabled'] and meta['save_trial']=='async':
                groups = re.findall(r'AUDIT grouped close chunks=(\d+)',log)
                if len(groups)<4 or any(int(n)<48 for n in groups[:4]):
                    raise ValueError('Inactive grouped drain')
            records = [t[3:] for t in series]
            if ([t[0] for t in series] != ['0','1','2','3'] or len(set(t[4] for t in series)) != 4
                    or any(min(map(int,t[1:4]))<=0 for t in series)
                    or 'Exception while attempting to save' in log or 'Failed to fully write data' in log
                    or reference is not None and reference != records):
                raise ValueError('Incomplete or different region writes')
            reference = records
            values.clear()
            values['median_ms'] = median(int(t[1])/1e6 for t in series[1:])
            values['writer_MB'] = median(int(t[2])/1e6 for t in series[1:])
            for t in series:
                values['pass_' + t[0] + '_ms'] = int(t[1])/1e6
        for name, (field, _) in TRIALS.items():
            if bool(meta.get(field)) != (name == trial):
                raise ValueError(f'Use --{name} only for matching workloads')
        if trial:
            log = (folder/'game.log').read_text(errors='replace')
            kind = TRIALS[trial][1]
            if trial == 'light-work':
                passes=re.findall(r'LIGHTWORK .*? rebuildPasses=(\d+)',log)
                if len(passes)!=4 or len(set(passes))!=1 or int(passes[0])<1:
                    raise ValueError('Mismatched light rebuild passes')
            series = re.findall(kind + r' (\d+) (\d+) ([0-9a-f]{64})',log)
            digests = {r[2] for r in series}
            if trial == 'light-work':
                digests={(d,passes[0]) for d in digests}
            if (len(digests) != 1 or any(int(t[1])<=0 for t in series) or [t[0] for t in series] != ['0','1','2','3']
                    or reference is not None and reference != digests):
                raise ValueError('Incomplete or different '+kind+' trial')
            reference = digests
            title = values['title_ms']
            values.clear()
            if trial in ('sections','packets'):
                allocations=re.findall(kind + r' .*? allocated=(\d+)',log)
                if len(allocations)!=4 or min(map(int,allocations))<=0:
                    raise ValueError('Missing section allocations')
                values['main_MB']=median(int(n)/1e6 for n in allocations[1:])
            if trial == 'biomes':
                values['title_ms'] = title
            values['median_ms'] = median(int(t)/1e6 for n,t,d in series[1:])
            for n,t,d in series:
                values['pass_' + n + '_ms'] = int(t)/1e6
        if bool(meta.get('atlas_trial')) != atlas:
            raise ValueError('Use --atlases only for atlas trials')
        if atlas:
            log = (folder/'game.log').read_text(errors='replace')
            digests = re.findall(r'CHECK atlas-(\d+) ([0-9a-f]{64})', log)
            times = re.findall(r'ATLAS-TRIAL (\d+) (\d+) (\d+)', log)
            if (len(digests) != 5 or len(set(digests)) != 1 or int(digests[0][0]) < 1
                    or (reference is not None and digests != reference)
                    or [t[0] for t in times] != ['0','1','2','3']):
                raise ValueError('Incomplete or different atlas')
            reference = digests
            title = values['title_ms']
            values.clear()
            values.update(title_ms=title, reload_ms=median(int(t[1])/1e6 for t in times[1:]),
                          reload_MB=median(int(t[2])/1e6 for t in times[1:]))
            for n,t,allocated in times:
                values['pass_' + n + '_ms'] = int(t)/1e6
        if bool(meta.get('portal_trial')) != portals:
            raise ValueError('Use --portals only for portal trials')
        if portals:
            log = (folder/'game.log').read_text(errors='replace')
            digest = re.findall(r'CHECK portals-7 ([0-9a-f]{64})', log)
            times = re.findall(r'PORTALS (\d+) (\d+)', log)
            if (len(digest) != 1 or (reference is not None and digest != reference)
                    or [n for n, _ in times] != ['0', '1', '2', '3']):
                raise ValueError('Missing or divergent portal results')
            reference = digest
            values.clear()
            values['median_ms'] = median(int(t)/1e6 for n,t in times[1:])
            for n,t in times:
                values['pass_' + n + '_ms'] = int(t)/1e6
    if samples:
        observations = process_samples(samples, paths)
        for folder, (meta, values) in zip(paths, rows):
            memory(folder, meta, values, observations[folder.name])
    paired(rows)


def paired(rows):
    if len(rows) % 2 or not rows:
        raise ValueError('Need complete pairs')
    mods = set()
    controls = set()
    experiments={(m.get('renderer'),bool(m.get('greedy')),bool(m.get('directional')),bool(m.get('hiz')))
                 for m,v in rows if m['enabled']}
    if len(experiments)>1:
        raise ValueError('Mixed renderer settings')
    omissions = {m.get('ablate') for m, v in rows if m['enabled']}
    if len(omissions) != 1 or any(m.get('ablate') for m, v in rows if not m['enabled']):
        raise ValueError('Mixed disabled groups')
    for m, v in rows:
        if m.get('stream_audit'):
            raise ValueError('Stream diagnostic in timing results')
        deps = m['hashes'].copy()
        if m['enabled']:
            name, = [name for name in deps if name.startswith('bta-optimisations-')]
            mods.add(deps.pop(name))
        elif m.get('baseline'):
            name, = [name for name in deps if name.startswith('bta-optimisations-')]
            if deps.pop(name) != m['baseline']:
                raise ValueError('Wrong baseline JAR')
        if any(m.get(k) for k in ('jit_profile','render_profile','native_replay','cds','vk_profile','vk_inline')):
            raise ValueError('Diagnostic launches excluded from timing')
        if m.get('pipeline_trace') or m.get('verify') or m.get('view_trial') or m.get('density') or m.get('trace') or m.get('mesh_trial') or m.get('upload_trial') or m.get('close_trial'):
            raise ValueError('Verification runs include extra work')
        controls.add((tuple(sorted(deps.items())), bool(m.get('lifecycle')), bool(m.get('native_spawn')), bool(m.get('after_create')),
                      tuple(sorted(m.get('prepared',{}).items())), bool(m.get('render_route')), bool(m.get('long_replay')), m['rd'], bool(m['source']), m.get('overworld'), m.get('snapshot'), m.get('steady_frames',4096), m.get('atlas_input'),
                      m.get('short_world',False), m.get('seed',12345), m.get('read_ahead',False), m.get('region_data'), m.get('save_trial'), m.get('batch',False), m.get('cursor',False), m.get('gpu_upload',False), m.get('uniforms',False), m.get('indirect',False), m.get('admit',False),
                      bool(m.get('moving_replay')), bool(m.get('adaptive')), bool(m.get('probes')), bool(m.get('gpu_terrain')), bool(m.get('visibility')), bool(m.get('pipeline_trace')), bool(m.get('pace_uploads')), bool(m.get('travel')), bool(m.get('mesh')), bool(m.get('bands')), bool(m.get('pipeline')), bool(m.get('lookahead')),
                      bool(m.get('hud_trial')),bool(m.get('early_present')),bool(m.get('dense_scene')),bool(m.get('stock_frame')),bool(m.get('cargo')),bool(m.get('frame_streaming')),bool(m.get('packed_lights')),bool(m.get('immediate')),bool(m.get('single_rebuild')),
                      bool(m.get('terrain_cache')), bool(m.get('repeat_terrain')),bool(m.get('light_bounds')), m.get('baseline')))
    if len(mods) != 1 or len(controls) != 1:
        raise ValueError('Mixed builds or workloads')
    pairs = []
    if rows[0][0].get('baseline'):
        print('baseline', rows[0][0]['baseline'])
    print('artifact', mods.pop())
    if omissions != {None}:
        print('disabled', omissions.pop())
    print('variant,' + ','.join(rows[0][1]))
    for m, v in rows:
        print(('B' if m['enabled'] else 'A') + ',' + ','.join(f'{x:.4f}' for x in v.values()))
    for i in range(0, len(rows), 2):
        a, b = sorted(rows[i:i+2], key=lambda row: row[0]['enabled'])
        if a[0]['enabled'] or not b[0]['enabled']:
            raise ValueError('Expected AB or BA')
        pairs.append((a[1], b[1]))
    for key in rows[0][1]:
        if any(a[key] == 0 for a,b in pairs):
            print(f'{key}: {median(a[key] for a,b in pairs):.3f} -> {median(b[key] for a,b in pairs):.3f}')
            continue
        diffs = [100*(b[key]/a[key]-1) for a,b in pairs]
        print(f'{key}: {median(a[key] for a,b in pairs):.3f} -> {median(b[key] for a,b in pairs):.3f}, '
              f'paired {median(diffs):+.2f}% [{min(diffs):+.2f}, {max(diffs):+.2f}]')


def lighting_trial(paths):
    """Three orders of the same save. A is the baseline. B and C differ by one mixin."""
    rows = [read_run(p) for p in paths]
    variants = []
    hashes = set()
    for meta, values in rows:
        if (not meta.get('snapshot') or not meta.get('baseline') or not meta.get('overworld')
                or meta.get('ablate') not in (None, 'light') or 'ticks' not in values):
            raise ValueError('Expected matched saved worlds and a light-only ablation')
        if meta['enabled']:
            hashes.add(tuple(sorted(meta['hashes'].items())))
            variants.append('C' if meta.get('ablate') else 'B')
        else:
            variants.append('A')
    if ''.join(variants) != 'ABCBCACAB' or len(hashes) != 1:
        raise ValueError('Expected ABC BCA CAB with one candidate')
    # Apply the usual binary, workload and baseline checks to both comparisons.
    for omit in 'BC':
        with redirect_stdout(StringIO()):
            compare([p for p, label in zip(paths, variants) if label != omit])
    print('round,variant,' + ','.join(rows[0][1]))
    for i, ((_, values), label) in enumerate(zip(rows, variants)):
        print(i//3+1, label, *(f'{v:.4f}' for v in values.values()), sep=',')
    rounds = [dict(zip(variants[i:i+3], [v for m,v in rows[i:i+3]])) for i in range(0,9,3)]
    for base, test in ('AB','AC','BC'):
        for key in ('fps','p50_ms','p99_ms'):
            changes = [100*(group[test][key]/group[base][key]-1) for group in rounds]
            print(f'{test} vs {base} {key}: {median(changes):+.2f}% [{min(changes):+.2f}, {max(changes):+.2f}]')


def population_save(folder):
    """Read the 25 decorated-area slots after shutdown, including all tag bytes."""
    path = folder/'saves/Trial/dimensions/0/region/r.-20.13.mcr'
    digest = hashlib.sha256()
    occupied = {0, 1}
    with path.open('rb') as region:
        header = region.read(8192)
        if len(header) != 8192:
            raise ValueError('Missing population region header')
        for x in range(-615, -610):
            for z in range(425, 430):
                slot = 4*((z%32)*32 + x%32)
                start = int.from_bytes(header[slot:slot+3], 'big')
                sectors = header[slot+3]
                locations = range(start, start+sectors)
                if not sectors or not occupied.isdisjoint(locations):
                    raise ValueError('Invalid or overlapping population slot')
                occupied.update(locations)
                region.seek(start*4096)
                raw = region.read(sectors*4096)
                n = int.from_bytes(raw[:4], 'big')
                if len(raw)!=sectors*4096 or n<2 or n+4>len(raw) or raw[4]!=2:
                    raise ValueError('Incomplete population slot')
                inflater = zlib.decompressobj()
                payload = inflater.decompress(raw[5:4+n], 4*1024*1024)
                if not payload or not inflater.eof or inflater.unused_data:
                    raise ValueError('Incomplete or excessive population NBT')
                digest.update(len(payload).to_bytes(4,'big'))
                digest.update(payload)
    return digest.hexdigest()


def exact(control, mod):
    variants = []
    settings = set()
    for folder in (control, mod):
        meta, _ = read_run(folder)
        hashes = {k:v for k,v in meta['hashes'].items() if not k.startswith('bta-optimisations-')}
        settings.add((meta['rd'], meta.get('overworld'), tuple(sorted(hashes.items())), bool(meta.get('ordered')), bool(meta.get('packs')), meta.get('atlas_input'),
                      bool(meta.get('population')), bool(meta.get('short_world')), meta.get('seed',12345), meta.get('protocol',1),
                      bool(meta.get('angles')), bool(meta.get('gl41')), bool(meta.get('terrain_cache')),
                      bool(meta.get('light_bounds')),bool(meta.get('all_effects')),bool(meta.get('terrain_views'))))
        if not meta.get('verify') or meta.get('source'):
            raise ValueError('Expected fresh verification runs')
        variants.append(meta['enabled'])
    if set(variants) != {True, False} or len(settings) != 1:
        raise ValueError('Expected a control and a modded build with identical dependencies and distance')

    overworld = next(iter(settings))[1]

    def digests(folder):
        log = (folder/'game.log').read_text(errors='replace')
        records = re.findall(r'CHECK ([\w-]+) ([0-9a-f]{64})', log)
        labels = {key.split('-')[0] for key, _ in records}
        if overworld:
            expected = ['generation-64']
            if next(iter(settings))[9]>=2 or 'parallel-32' in {key for key,_ in records}:
                expected.append('parallel-32')
            if next(iter(settings))[9]>=9:
                expected.append('reuse-73')
            if next(iter(settings))[9]>=13:
                expected.extend(('rivers-90','boundary-30'))
            if next(iter(settings))[6]:
                if next(iter(settings))[9]>=10:
                    expected.append('overlay-writes')
                expected.append('population-25')
            if [key for key,_ in records] != expected:
                raise ValueError('Missing overworld digest')
            if json.loads((folder/'run.json').read_text()).get('population_save'):
                draws = re.findall(r'FIXTURE population item draws=(\d+)', log)
                if len(draws)!=1 or int(draws[0])%4:
                    raise ValueError('Missing item random trace')
                records.append(('saved-25-draws-'+draws[0], population_save(folder)))
            return records
        required = {'atlas', 'region', 'terrain', 'columns', 'vbo', 'seams', 'biomes', 'sound', 'ticks',
                    'readers', 'entities', 'craft', 'uploads', 'weather', 'lighting', 'propagation', 'particles', 'guide',
                    'collision', 'bands', 'tables', 'meshes', 'saves', 'spawning', 'items', 'clone', 'portals'}
        if next(iter(settings))[9]>=14:
            required.add('worldreads')
        if next(iter(settings))[9]>=2:
            required.update(('glyphs','sweeps','drops'))
        if next(iter(settings))[9]>=11:
            required.add('frames')
        if next(iter(settings))[9]>=8:
            required.add('paths')
        if next(iter(settings))[9]>=7:
            required.add('mixed')
        if next(iter(settings))[9]>=6:
            required.add('mixer')
        if next(iter(settings))[9]>=5:
            required.add('deadlines')
        if next(iter(settings))[9]>=4:
            required.add('pending')
            if 'FIXTURE ordered pending writes=129' not in log:
                raise ValueError('Missing ordered pending writes')
        if next(iter(settings))[9]>=3:
            required.update(('packets','fluids'))
            if 'FIXTURE sign added retained removed' not in log:
                raise ValueError('Missing tile visibility transitions')
        if required - labels or 'FIXTURE complete' not in log or 'Shutting Down' not in log:
            raise ValueError(f'Missing comparison probes or unclean exit: {required - labels}')
        if next(iter(settings))[10]:
            if next(iter(settings))[9]>=13 and 'billboards' not in labels:
                raise ValueError('Missing billboard frames')
            if next(iter(settings))[9]>=8:
                turns=[(k,v) for k,v in records if k.startswith('turnframes-')]
                if ([k for k,_ in turns]!=[f'turnframes-{i*45}' for i in range(8)]
                        or len(set(v for _,v in turns))!=8 or sum(k=='pan-48' for k,_ in records)!=1
                        or sum(k=='animation-48' for k,_ in records)!=1):
                    raise ValueError('Missing instantaneous turns or moving frames')
            if next(iter(settings))[9]>=7:
                views=[(k,v) for k,v in records if k.startswith('container-')]
                if ([k for k,_ in views]!=['container-0','container-1','container-2']
                        or views[0][1]!=views[2][1] or views[0][1]==views[1][1]):
                    raise ValueError('Missing inventory change or restoration')
            angles=[(k,v) for k,v in records if k.startswith('angle-')]
            if [k for k,_ in angles]!=[f'angle-{i*45}' for i in range(8)] or len(set(v for _,v in angles))!=8:
                raise ValueError('Incomplete turn coverage')
        atlases = [v for k,v in records if k.startswith('atlas-')]
        if len(atlases) != 2 or atlases[0] != atlases[1]:
            raise ValueError('Atlas changed across restitch')
        if next(iter(settings))[4]:
            if next(iter(settings))[9]>=5 and 'languages' not in labels:
                raise ValueError('Missing language transitions')
            packs = [v for k,v in records if k.startswith('pack-')]
            if (len(packs) != 7 or len(set(packs[:3] + [atlases[0]])) != 4
                    or packs[3:] != [packs[1], packs[2], atlases[0], atlases[0]]):
                raise ValueError('Missing pack transition or unexpected atlas reuse')
        if next(iter(settings))[-1]:
            if [k for k,v in records if k.startswith('pad-')]!=[f'pad-{i}-{j}' for i in range(6) for j in (0,16)]:
                raise ValueError('Incomplete pad frame checks')
            photos=[v for k,v in records if k.startswith('photo-')]
            if next(iter(settings))[-2]:
                if len(photos)!=11 or len(set(photos))!=11 or len([k for k,_ in records if k.startswith('weather-view-')])!=4:
                    raise ValueError('Incomplete effects comparison')
                if 'FIXTURE screenshot matched=409920' not in log:
                    raise ValueError('Missing screenshot comparison')
            elif len(photos)!=2 or photos[0]==photos[1]:
                raise ValueError('Missing or identical Photo Mode effects')
        records.append(('scene', hashlib.sha256((folder/'scene.png').read_bytes()).hexdigest()))
        return records
    a, b = digests(control), digests(mod)
    for label, value in a:
        print(label, value, 'pass' if (label, value) in b else 'DIFFERENT')
    if a != b:
        raise SystemExit('Exact comparison failed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('log', type=Path, help='redirected stdout of run.py')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--samples', type=Path, help='include matching Linux sidecar samples')
    mode.add_argument('--exact', action='store_true')
    mode.add_argument('--density', action='store_true')
    mode.add_argument('--cross', action='store_true')
    mode.add_argument('--pipeline', action='store_true')
    mode.add_argument('--phases', action='store_true')
    mode.add_argument('--meshes', action='store_true')
    mode.add_argument('--quits', action='store_true')
    mode.add_argument('--exits', action='store_true', help='measure quit to process exit with stock reopens')
    mode.add_argument('--closes', action='store_true')
    mode.add_argument('--uploads', action='store_true')
    mode.add_argument('--trace', action='store_true')
    mode.add_argument('--portals', action='store_true')
    mode.add_argument('--saves', action='store_true')
    for name in TRIALS:
        mode.add_argument('--'+name, dest='trial', action='store_const', const=name)
    mode.add_argument('--atlases', action='store_true')
    mode.add_argument('--views', action='store_true')
    mode.add_argument('--lighting-trial', action='store_true')
    args = parser.parse_args()
    paths = [Path(line) for line in args.log.read_text().splitlines() if line.startswith('/')]
    if args.lighting_trial:
        lighting_trial(paths)
    elif args.views:
        views(*paths)
    elif args.meshes:
        meshes(*paths)
    elif args.closes:
        closes(paths)
    elif args.uploads:
        uploads(*paths)
    elif args.trace:
        trace(paths)
    elif args.pipeline:
        pipeline(paths)
    elif args.phases:
        phases(paths)
    elif args.cross:
        cross(paths)
    elif args.density:
        density(*paths)
    elif args.exact:
        exact(*paths)
    else:
        compare(paths, args.portals, args.atlases, args.saves, args.trial, args.quits, args.samples, args.exits)

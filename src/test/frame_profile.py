"""Export phased Vulkan diagnostics from isolated --vk-profile run directories.

The latency clock starts at BTA mouse sampling and ends when vkQueuePresentKHR
returns. GPU intervals are differences of adjacent bottom-of-pipe timestamps.
Do not use a profiled launch in render_matrix.py.
"""
import csv
import json
import re
import sys
from pathlib import Path


def records(log, name):
    for line in log.splitlines():
        if ' '+name+' ' in line:
            yield dict(re.findall(r'(\w+)=([\w.-]+)',line.split(' '+name+' ',1)[1]))


def rows(folder):
    meta=json.loads((folder/'run.json').read_text())
    log=(folder/'game.log').read_text()
    if not meta.get('vk_profile') or not meta.get('enabled') or not meta.get('vk_swap'):
        raise ValueError('Expected a direct Vulkan diagnostic')
    if not ('VULKAN_ONLY api=none' in log and 'remaining=0 ' in log and 'Shutting Down' in log):
        raise ValueError('Incomplete Vulkan session')
    jar,=[v for k,v in meta['hashes'].items() if k.startswith('bta-optimisations-')]
    frame,=records(log,'GAME_FRAME')
    if int(frame['worlds'])<=0:
        raise ValueError('Frame renderer was bypassed')
    profile=list(records(log,'FRAME_WINDOW'))
    phases=[d['phase'] for d in profile]
    if meta.get('render_route') and phases!=['1','2'] or not phases or len(set(phases))!=len(phases):
        raise ValueError('Missing or duplicated window')
    passes=list(records(log,'FRAME_PASS'))
    for window in profile:
        phase=window['phase']
        n=int(window['frames'])
        if n<1 or meta.get('render_route') and n!=1024*meta.get('route_cycles',1):
            raise ValueError('Invalid window length')
        common=dict(jar=jar,probe=meta['hashes']['probe.jar'],rd=meta['rd'],frames=n,
                    scene='travel' if meta.get('travel') else 'dense' if meta.get('dense_scene')
                    else 'saved' if meta.get('snapshot') else 'flat',
                    window='stream' if meta.get('travel') else 'stationary' if phase=='1' else 'moving',
                    early=int(frame.get('early',0))>0)
        stages=[p for p in passes if p['phase']==phase]
        seen={p['stage'] for p in stages}
        if len(seen)!=len(stages) or not {'setup','visibility','rebuild','opaque','tiles','hud','post'}<=seen:
            raise ValueError('Missing or duplicate stage')
        for stage in stages:
            yield dict(common,stage=stage['stage'],draws=int(stage['draws']),cpu_ns=int(stage['cpu_ns']),
                       gpu_ns=int(stage['gpu_ns']),slow_ns=stage.get('slow_ns',''))
        for key in ('wait','acquire','submit','present'):
            yield dict(common,stage=key,cpu_ns=int(window[key+'_ns']))
        yield dict(common,stage='whole_gpu',gpu_ns=int(window['gpu_ns']))
        for latency in records(log,'FRAME_LATENCY'):
            if latency['phase']!=phase:
                continue
            if int(latency['samples'])!=n:
                raise ValueError('Incomplete input-to-present trace')
            yield dict(common,stage='input_to_present',cpu_ns=int(latency['input_present_ns']),
                       p99_ns=int(latency['p99_ns']))


if __name__=='__main__':
    data=[row for folder in sys.argv[1:] for row in rows(Path(folder))]
    if not data:
        raise SystemExit('Pass one or more --vk-profile run directories')
    out=csv.DictWriter(sys.stdout,dict.fromkeys(k for row in data for k in row),lineterminator='\n')
    out.writeheader()
    out.writerows(data)

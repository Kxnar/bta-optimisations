"""Validate per-process Vulkan / stock / resident GL timing logs and emit CSV.

Only pass the run.py output files, in launch order. Add a line of the form
'peak_rss_kb= <integer>' to each from RUSAGE_CHILDREN of its own fresh launcher.
"""
import argparse
import csv
import math
import json
import re
import sys
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[2]))
from report import read_run, lifecycle_values, quit_values
from statistics import median


def engine_scene(m, values, log, deps, jar, vk, rss):
    # Hold every recorded switch fixed across the four launches. Only the mod,
    # launch directory and process duration may differ.
    if m.get('source') or m.get('baseline'):
        raise ValueError('Expected disposable, unprofiled worlds')
    controls={k:v for k,v in m.items() if k not in ('elapsed','hashes')}
    # Old protocol 14 runs predate these switches and use their false defaults.
    controls.setdefault('route_cycles',1)
    for flag in ('stock_frame','early_present','cargo','dense_scene'):
        controls.setdefault(flag,False)
    counters=dict(re.findall(r'([a-z_]+)=(\d+)',vk))
    row=dict(backend='vulkan',rd=m['rd'],jar=jar,probe=deps['probe.jar'],
             snapshot=m.get('snapshot') or '',rss_mib=round(rss/1024,2),
             main_mb=round(values.pop('main_MB'),2))
    for field,key in [('presentations','presents'),('staged_bytes','upload'),('dispatches','dispatches'),
                      ('wait_ns','waits_ns'),('compiled_stages','compiled_stages'),('cached_stages','cached_stages')]:
        row[field]=counters.get(key,'')
    if m.get('drop_trial'):
        passes=re.findall(r'DROPS (\d+) (\d+) ([0-9a-f]{64})',log)
        if ([int(n) for n,t,d in passes]!=list(range(4)) or len({d for n,t,d in passes})!=1
                or any(int(t)<=0 for n,t,d in passes)):
            raise ValueError('Incomplete or inconsistent dense query results')
        controls['query_digest']=row['query_digest']=passes[0][2]
        values['drop_ms']=median(int(t) for n,t,d in passes[1:])/1e6
    if m.get('lifecycle'):
        if m.get('quit_trial'):
            values.update(quit_values(m,log))
        lifecycle_values(m,values,log,include_force=True)
    row.update({k:round(v,4) for k,v in values.items()})
    key=(tuple(sorted(deps.items())),json.dumps(controls,sort_keys=True))
    return key,[row]


def process(path, *, vulkan_pair=False):
    raw=path.read_text()
    folder,=[Path(p) for p in raw.splitlines() if p.startswith('/')]
    m,values=read_run(folder)
    log=(folder/'game.log').read_text()
    engine=vulkan_pair and (m.get('lifecycle') or m.get('drop_trial'))
    if ('Picked up JAVA_TOOL_OPTIONS' in log
            or m.get('travel') and not engine or 'Traceback (most recent call last)' in raw):
        raise ValueError('Unexpected replay or launch flags')
    if any(m.get(k) for k in ('verify','render_profile','jit_profile','native_replay','stream_audit',
                              'cds','vk_profile','vk_inline','pipeline_trace','trace','gl41','ablate','ordered','legacy','visibility',
                              'gpu_terrain','lookahead','bands','batch','pipeline','probes',
                              'density','population','directional','indirect','mesh','gpu_upload')):
        raise ValueError('Diagnostic process in performance matrix')
    deps=m['hashes'].copy()
    jars=[deps.pop(k) for k in list(deps) if k.startswith('bta-optimisations-')]
    vk=re.findall(r'VULKAN_EXIT (.*)',log)
    gl=re.findall(r'RESIDENT draws=([1-9]\d*)',log)
    backend='stock'
    if m['enabled']:
        if not (len(vk)==1 and not gl and m['renderer'] in ('vulkan','direct')
                and len(jars)==1 and 'VULKAN_ONLY api=none' in log):
            raise ValueError('Missing Vulkan client')
        backend='vulkan'
        if 'remaining=0 ' not in vk[0] or 'readbacks=0 ' not in vk[0]:
            raise ValueError('Leaked allocation or unexpected Vulkan readback')
    elif m['baseline']:
        if (not gl or vk or jars!=[m['baseline']] or 'RESIDENT backend=gl' not in log):
            raise ValueError('Missing resident baseline')
        backend='resident'
    elif gl or vk or jars:
        raise ValueError('Wrong stock control')
    if re.search(r'recentres=[1-9]',log):
        raise ValueError('Unexpected correction')
    rss,=map(int,re.findall(r'^peak_rss_kb=\s*(\d+)',raw,re.M))
    if engine:
        if backend!='vulkan' or m.get('render_route') or m.get('moving_replay'):
            raise ValueError('Expected Vulkan lifecycle or query launches')
        return engine_scene(m,values,log,deps,jars[0],vk[0],rss)
    times=list(map(int,(folder/'frames.txt').read_text().splitlines()))
    if m['render_route']:
        workload='dense' if m.get('dense_scene') else 'flat'
        windows=re.findall(r'RENDER_ROUTE (stationary|moving) n=(\d+) start=(\d+) ticks=(\d+)',log)
        if len(windows)!=2 or 'FIXTURE route mode=creative' not in log:
            raise ValueError('Missing route')
    else:
        workload='survival'
        i,n=re.search(r'STABLE start=(\d+) length=(\d+)',log).groups()
        ticks=re.search(r'STABLE ticks=(\d+)',log)[1]
        windows=[('moving' if m['moving_replay'] else 'stationary',n,i,ticks)]
    common=dict(backend=backend,rd=m['rd'],scene=workload,jar=jars[0] if jars else 'stock',
                probe=deps['probe.jar'],snapshot=m.get('snapshot') or '',peak_rss_kib=rss,
                title_ms=int(re.search(r'FIXTURE title ms=(\d+)',log)[1]),
                first_ms=round(times[0]/1e6,4),drain_ms=round(times[int(windows[0][2])-180]/1e6,4),
                process_s=round(m['elapsed'],4))
    for key in ('presents','draws','terrain','indexed','upload','peak','waits_ns','direct','stale',
                'reused','cmd_bytes','dispatches','pyramids'):
        match=re.search(r'\b'+key+r'=(\d+)',vk[0]) if vk else None
        common['vk_'+key]=match[1] if match else ''
    for key in ('vk_packets','greedy','vk_swap','vk_cull','hiz'):
        common[key]=int(bool(m.get(key)))
    packed=re.search(r'(?:compressed|bytes)=(\d+)/(\d+)',vk[0] if vk else
                     (re.search(r'RESIDENT draws=.*',log)[0] if gl else ''))
    common['packed_bytes']=packed[1] if packed else ''
    common['logical_bytes']=packed[2] if packed else ''
    jobs=re.search(r'jobs=(\d+) used=(\d+) cancelled=(\d+) peak=(\d+) pending=(\d+)',log)
    for i,key in enumerate(('jobs','used','cancelled','max_pending','pending')):
        common[key]=jobs[i+1] if jobs else ''
    key=(tuple(sorted(deps.items())),m['rd'],m.get('snapshot'),m.get('seed'),m.get('overworld'),m.get('long_replay'),
         tuple(bool(m.get(k)) for k in ('frame_streaming','packed_lights','immediate','single_rebuild','lifecycle','dense_scene','stock_frame','cargo','early_present')),
         m.get('atlas_input'),tuple(sorted(m.get('prepared',{}).items())),
         tuple((win[0],win[1]) for win in windows))
    if vulkan_pair:
        common['main_bytes']=int(re.search(r'FIXTURE threadBytes=(\d+)',log)[1])
        for field in ('groups','batched','ring_flush','syncs','reuse_bytes','table','ring_peak',
                      'compiled_stages','cached_stages'):
            match=re.search(r'\b'+field+r'=(\d+)',vk[0]) if vk else None
            common['vk_'+field]=match[1] if match else ''
    rows=[]
    for label,n,start,ticks in windows:
        n=int(n)
        start=int(start)-1
        dt=sorted(b-a for a,b in zip(times[start:start+n],times[start+1:start+1+n]))
        if len(dt)!=n or start<179 or start+n+180>=len(times):
            raise ValueError('Truncated window')
        rows.append(dict(**common,window=label,n=n,ticks=int(ticks),fps=round(n*1e9/sum(dt),4),
                         p50_ms=dt[n//2]/1e6,p95_ms=dt[math.ceil(.95*n)-1]/1e6,
                         p99_ms=dt[math.ceil(.99*n)-1]/1e6,worst_ms=dt[-1]/1e6,
                         over_33ms=sum(x>1e9/30 for x in dt),over_50ms=sum(x>50000000 for x in dt)))
    return key,rows


def main(args):
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--vulkan-pair',action='store_true',
                        help='check four Vulkan processes in opposite pair order with identical driver options')
    parser.add_argument('--diagnostic-series',action='store_true',
                        help='emit individual clean launches without claiming matched controls')
    parser.add_argument('logs',nargs='+',type=Path)
    options=parser.parse_args(args)
    if options.vulkan_pair and (options.diagnostic_series or len(options.logs)!=4):
        raise SystemExit('Expected exactly four Vulkan launches')
    if not options.diagnostic_series and not options.vulkan_pair and len(options.logs)!=6:
        raise SystemExit('Expected two opposite-order triples')
    rows=[]
    order=[]
    controls=set()
    hashes=[]
    builds=set()
    seen=set()
    for i,path in enumerate(options.logs):
        folder,=[Path(line).resolve() for line in path.read_text().splitlines() if line.startswith('/')]
        if folder in seen:
            raise ValueError('Same process reused')
        seen.add(folder)
        key,launch=process(path,vulkan_pair=options.vulkan_pair)
        controls.add(key)
        hashes.append(launch[0]["jar"])
        order.append(launch[0]['backend'])
        builds.add(tuple(launch[0].get(k) for k in ('jar','backend','vk_packets','greedy','vk_swap','vk_cull','hiz')))
        rows.extend(dict(order=i+1,**row) for row in launch)
    if options.vulkan_pair:
        if (len(controls)!=1 or order!=['vulkan']*4 or hashes!=hashes[::-1] or hashes[0]==hashes[1]
                or len({b[1:] for b in builds})!=1):
            raise ValueError('Expected two different Vulkan builds in ABBA order on matched inputs')
    elif not options.diagnostic_series and (len(controls)!=1 or len(builds)!=3
                                         or len(set(order[:3]))!=3 or order[:3]!=order[3:][::-1]):
        raise ValueError('Unmatched controls, builds or order')
    out=csv.DictWriter(sys.stdout,dict.fromkeys(k for row in rows for k in row),lineterminator='\n')
    out.writeheader()
    out.writerows(rows)


if __name__=='__main__':
    main(sys.argv[1:])

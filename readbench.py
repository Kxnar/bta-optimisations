#!/usr/bin/env python3
"""Compare decoding of the same in-memory sectors from one disposable game."""
import argparse
import os
from pathlib import Path
import struct
import subprocess
from build import OUT, MOD, DEPS, verify
from run import saved_input


def sectors(folder):
    for file in sorted((folder/'saves/Trial').rglob('*.mcr')):
        region = file.read_bytes()
        if len(region) < 8192:
            raise ValueError('Short region header')
        for pos in range(0, 4096, 4):
            offset = int.from_bytes(region[pos:pos+3], 'big') * 4096
            if not offset:
                continue
            length, codec = struct.unpack_from('>IB', region, offset)
            if (codec != 2 or length < 2 or length + 4 > region[pos+3] * 4096
                    or offset + 4 + length > len(region)):
                raise ValueError('Expected complete zlib sectors')
            yield region[offset+5:offset+4+length]


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('folder', type=Path)
    p.add_argument('--connectivity', action='store_true', help='check section reachability on a rectangular overworld replay')
    args = p.parse_args()
    print('snapshot', saved_input(args.folder), flush=True)
    cp = [OUT/'test.jar', MOD, *DEPS]
    verify(cp)
    chunks = bytearray()
    for data in sectors(args.folder):
        chunks.extend(struct.pack('>I', len(data)))
        chunks.extend(data)
    subprocess.run(['java', '-Xms512m', '-Xmx2g', '-cp', os.pathsep.join(map(str, cp)),
                    'dev.kxnar.bta.SectionGraphCheck' if args.connectivity else 'dev.kxnar.bta.ReadBench'], input=chunks, check=True)

#!/usr/bin/env python3
"""make_photos_docx.py <out.docx> [count] [MB each] - audit/web-probe: a short .docx carrying many large pictures
(incompressible PNGs, like phone photos in a report), to measure x2t's memory on a 32-bit WebView renderer, where
the converter's heap, the input file, its media and the editors share one 32-bit address space."""
import os
import struct
import sys
import zlib

from docx import Document
from docx.shared import Cm


def png(path, mb):
    # an RGB PNG of random bytes: ~mb MB on disk whatever the compressor does
    w = 1024
    h = max(1, int(mb * 1024 * 1024 / (w * 3)))
    raw = b''.join(b'\x00' + os.urandom(w * 3) for _ in range(h))

    def chunk(t, d):
        return struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d) & 0xffffffff)

    with open(path, 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0))
                + chunk(b'IDAT', zlib.compress(raw, 1)) + chunk(b'IEND', b''))


out = sys.argv[1]
count = int(sys.argv[2]) if len(sys.argv) > 2 else 40
mb = float(sys.argv[3]) if len(sys.argv) > 3 else 2.0
d = Document()
d.add_paragraph('تقرير مصور - Photo report')
tmp = out + '.png'
for i in range(count):
    png(tmp, mb)
    d.add_paragraph('صورة %d - picture %d' % (i + 1, i + 1))
    d.add_picture(tmp, width=Cm(15))
os.remove(tmp)
d.save(out)
print('wrote', out, os.path.getsize(out), 'bytes')

"""Offline Windows OCR smoke test. Pass the bundled Service/windows-x64 directory."""
from collections import Counter
from pathlib import Path
import os
import re
import subprocess
import sys


def key(text):
    return re.sub('[^a-z]', '', text.lower())


def verify(bin_dir, size, background, layers):
    filters = []
    for text, font, color, x, y in layers:
        filters.append(f"drawtext=fontfile={font}.ttf:text='{text}':fontcolor={color}:"
                       f"fontsize=h/24:x={x}:y={y}")
    filters.append("scale=w='if(gte(dar,1),1920,1440)':h='if(gte(dar,1),1440,1920)':"
                   "force_original_aspect_ratio=decrease:flags=fast_bilinear")
    frames = subprocess.check_output([
        bin_dir/'ffmpeg.exe', '-nostdin', '-v', 'error', '-f', 'lavfi', '-i',
        f'color=c={background}:s={size}:r=4:d=1', '-vf', ','.join(filters),
        '-pix_fmt', 'rgb24', '-c:v', 'ppm', '-f', 'image2pipe', 'pipe:1'
    ], cwd=Path(os.environ['WINDIR'])/'Fonts', timeout=20)
    result = subprocess.check_output([bin_dir/'caption-reader.exe', 'PRECISE'],
                                     input=frames, timeout=20).decode('utf-8')
    rows = Counter(key(line.split('\t')[-1]) for line in result.splitlines() if line.startswith('R\t'))
    for text, *_ in layers:
        if not key(text):  # The second language should not obscure the English line.
            continue
        assert rows[key(text)] >= 2, (size, text, rows)
    print(size, 'OK', len(layers))


if __name__ == '__main__':
    binaries = Path(sys.argv[1]).resolve()
    verify(binaries, '1280x720', '0x263744', [
        ('Look at the stars', 'arial', 'white', 'w/12', 'h/12')])
    verify(binaries, '720x1280', 'white', [
        ('Wait for me', 'arialbd', 'black', '(w-tw)/2', 'h/2')])
    verify(binaries, '1080x1080', '0x19283a', [
        ('Once upon a time', 'timesi', 'yellow', '(w-tw)/2', 'h*3/4'),
        ('in a distant land', 'timesi', 'yellow', '(w-tw)/2', 'h*3/4+h/16')])
    verify(binaries, '1920x800', 'black', [
        ('Please follow the signs', 'arialbd', '0x82ffbc', 'w-tw-w/12', 'h/3')])
    if (Path(os.environ['WINDIR'])/'Fonts/simhei.ttf').exists():
        for upper, lower in [('h/6', 'h/4'), ('h*4/5', 'h*7/10')]:
            verify(binaries, '1280x720', '0x303340', [
                ('The bridge is open', 'arial', 'white', '(w-tw)/2', upper),
                ('桥已经开通了', 'simhei', 'yellow', '(w-tw)/2', lower)])

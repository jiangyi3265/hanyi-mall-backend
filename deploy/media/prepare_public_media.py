"""Build display copies for public catalogue media. The source uploads stay intact."""
import argparse
from collections import Counter
import fcntl
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import urllib.parse
import urllib.request

UPLOAD = Path('/srv/yanzhiyaji/uploads/upload')
CACHE = Path('/var/cache/hanyi-public-media')
LOCAL = 'http://127.0.0.1:38081/app/'
FILE = re.compile(r'[0-9]{4}/[0-9]{2}/[0-9]{2}/[\w ().（）-]{1,180}\.(png|jpe?g|webp|mp4)', re.I)
PRESENTATION = re.compile(r'presentations/[0-9]{4}/[0-9]{2}/[0-9]{2}/[0-9a-f]{32}\.mp4', re.I)
SIZES = (320, 720, 1280)
MAX_CACHE = 4 * 1024**3
FFMPEG = '/usr/local/bin/ffmpeg'
VIDEO_VERSION = 'h264-aac-faststart-v2'

def media_paths(value):
    if isinstance(value, dict):
        for part in value.values():
            yield from media_paths(part)
    elif isinstance(value, list):
        for part in value:
            yield from media_paths(part)
    elif isinstance(value, str):
        if value.startswith('/profile/upload/'):
            name = urllib.parse.unquote(value[len('/profile/upload/'):])
            if FILE.fullmatch(name) or PRESENTATION.fullmatch(name):
                yield name
        elif value.startswith('[') and len(value) < 100000:
            try:
                nested = json.loads(value)
            except ValueError:
                return
            if isinstance(nested, list):
                yield from media_paths(nested)

def api(route):
    with urllib.request.urlopen(LOCAL + route, timeout=12) as resp:
        data = json.load(resp)
    if data.get('code') != 200:
        raise ValueError('public catalogue read failed')
    return data['data']

def catalogue():
    home, goods, rooms = api('home'), api('goods?limit=100'), api('live/rooms')
    yield from media_paths([home, goods, rooms])
    page, seen = 1, 0
    while True:
        experts = api('live/experts?pageNum=%d' % page)
        rows = experts['rows']
        yield from media_paths(rows)
        seen += len(rows)
        if not rows or seen >= experts['total']:
            break
        page += 1
    for item in goods:
        yield from media_paths(api('goods/%d' % int(item['goodsId'])))
    for room in rooms:
        view = api('live/rooms/%d' % int(room['id']))
        yield from media_paths([view.get(k) for k in ('room','decoration','products','lots','shopItem','presentation')])

def recent_requests():
    # Only the media path is consumed. Ignore headers, identities and query strings.
    log = Path('/www/wwwlogs/hanyi-production.access.log')
    with log.open('rb') as stream:
        stream.seek(max(0, log.stat().st_size - 4 * 1024**2))
        for match in re.finditer(rb'"(?:GET|HEAD) /media-preview/(320|720|1280|video)/([^? "\r\n]+)', stream.read()):
            name = urllib.parse.unquote(match[2].decode('utf-8','replace'))
            if match[1] != b'video' and name.endswith('.webp'):
                name = name[:-5]
            if FILE.fullmatch(name) or PRESENTATION.fullmatch(name):
                yield name

def static_image(source):
    # Skipping animation retains all original frames. Parse only chunk headers.
    end = source.stat().st_size
    with source.open('rb') as f:
        header = f.read(12)
        if header.startswith(b'\xff\xd8\xff'):
            return True
        png = header.startswith(b'\x89PNG\r\n\x1a\n')
        if not png and not (header[:4] == b'RIFF' and header[8:] == b'WEBP'):
            return False
        f.seek(8 if png else 12)
        while f.tell()+8 <= end:
            chunk = f.read(8)
            size, tag = struct.unpack('>I4s',chunk) if png else struct.unpack('<4sI',chunk)[::-1]
            if tag in (b'acTL', b'ANIM', b'ANMF'):
                return False
            if tag in (b'IDAT', b'VP8 ', b'VP8L'):
                return True
            f.seek(size + (4 if png else size % 2), 1)
    return False

def mp4_layout(source):
    # Return the first media/index atom without reading any video samples.
    size = source.stat().st_size
    with source.open('rb') as f:
        while f.tell()+8 <= size:
            pos = f.tell()
            length, kind = struct.unpack('>I4s', f.read(8))
            if kind in (b'moov',b'mdat'):
                return kind
            if length == 1:
                ext = f.read(8)
                if len(ext) != 8:
                    break
                length = struct.unpack('>Q', ext)[0]
            if length < f.tell()-pos or length > size-pos:
                break
            f.seek(pos+length)
    return None

def playback_codecs(source):
    # The deployed static FFmpeg binary also works on hosts without ffprobe.
    result = subprocess.run([FFMPEG, '-hide_banner', '-nostdin', '-protocol_whitelist', 'file',
                             '-max_alloc', '268435456', '-threads', '1', '-f', 'mov', '-i', str(source)],
                            stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, stdin=subprocess.DEVNULL,
                            timeout=30)
    streams = re.findall(r'^\s*Stream #0:\d+[^:\n]*: (Video|Audio): ([^\r\n]+)',
                         result.stderr.decode('utf-8', 'replace'), re.MULTILINE)
    video = next((info for kind, info in streams if kind == 'Video' and '(attached pic)' not in info), None)
    if video is None:
        raise ValueError('no video track')
    audio = next((info for kind, info in streams if kind == 'Audio'), None)
    video_ok = video.startswith('h264 ') and re.search(r'\byuvj?420p\b', video) is not None
    audio_ok = audio is None or audio.startswith('aac (LC)')
    return video_ok, audio_ok


def make_copy(source, dest, width=None, codecs=None):
    dest.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=str(dest.parent),prefix='.encoding-',suffix=dest.suffix,delete=False) as f:
        staging = Path(f.name)
    try:
        args=[FFMPEG,'-hide_banner','-v','error','-nostdin','-y','-protocol_whitelist','file','-threads','1','-max_alloc','268435456']
        timeout = 90
        if width:
            limit = {320:1280,720:2880,1280:8192}[width]
            args += ['-max_pixels','56000000','-i',str(source),'-map','0:v:0','-frames:v','1','-filter_threads','1',
                     '-vf',"scale=w='min(iw,%d)':h='min(ih,%d)':force_original_aspect_ratio=decrease" % (width,limit),
                     '-an','-c:v','libwebp','-threads','1','-quality','82','-compression_level','4']
        else:
            video_ok, audio_ok = codecs
            args += ['-f', 'mov', '-i', str(source), '-map', '0:V:0', '-map', '0:a:0?']
            if video_ok:
                args += ['-c:v', 'copy']
            else:
                args += ['-filter_threads', '1', '-vf',
                         "scale=w='min(1280,iw)':h='min(1280,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2",
                         '-c:v', 'libx264', '-threads:v', '1', '-preset', 'veryfast', '-crf', '24',
                         '-maxrate', '1800k', '-bufsize', '3600k', '-pix_fmt', 'yuv420p']
            if audio_ok:
                args += ['-c:a', 'copy']
            else:
                args += ['-c:a', 'aac', '-threads:a', '1', '-b:a', '128k', '-ac', '2']
            args += ['-tag:v', 'avc1', '-movflags', '+faststart']
            if not (video_ok and audio_ok):
                timeout = 1200
        subprocess.run(args+[str(staging)],check=True,timeout=timeout,stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        if width:
            with staging.open('rb') as f:
                if f.read(12)[8:] != b'WEBP':
                    raise ValueError('invalid WebP output')
            if staging.stat().st_size >= source.stat().st_size:
                return False
        elif mp4_layout(staging) != b'moov':
            raise ValueError('missing leading MP4 index')
        staging.chmod(0o644)
        staging.replace(dest)
        return True
    finally:
        if staging.exists():
            staging.unlink()

def update(name, previous, counters):
    src = UPLOAD / name
    if not src.is_file() or src.resolve() != src:
        return
    stat = src.stat()
    is_video = name.lower().endswith('.mp4')
    if stat.st_size > (250 if is_video else 40)*1024**2:
        return
    signature = [stat.st_mtime_ns,stat.st_size]
    if is_video:
        signature.append(VIDEO_VERSION)
    if previous.get(name) == signature:
        return
    widths = ('video',) if is_video else SIZES
    codecs = playback_codecs(src) if is_video else None
    supported = (not all(codecs) or mp4_layout(src)==b'mdat') if is_video else static_image(src)
    for width in widths:
        dest = CACHE/'media-preview'/str(width)/(name if is_video else name+'.webp')
        try:
            if supported and make_copy(src,dest,None if is_video else width,codecs):
                counters[str(width)] += 1
            elif dest.is_file():
                dest.unlink()
        except (OSError, ValueError, subprocess.SubprocessError):
            if is_video and dest.is_file():
                dest.unlink()
            raise
    final_stat = src.stat()
    if signature[:2] == [final_stat.st_mtime_ns,final_stat.st_size]:
        previous[name] = signature

def main():
    argparse.ArgumentParser(description=__doc__).parse_args()
    with (CACHE/'worker.lock').open('a') as lock:
        try:
            fcntl.flock(lock.fileno(),fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        state = CACHE/'processed.json'
        previous = json.loads(state.read_text()) if state.exists() else {}
        stats = Counter()
        names = set(recent_requests())
        try:
            names.update(catalogue())
        except (OSError,ValueError,KeyError) as e:
            print('Public catalogue unavailable:',type(e).__name__,flush=True)
        used = sum(f.stat().st_size for f in (CACHE/'media-preview').rglob('*') if f.is_file())
        used_before = shutil.disk_usage(str(CACHE)).free
        for name in sorted(names,key=lambda n:n.lower().endswith('.mp4')):
            free = shutil.disk_usage(str(CACHE)).free
            if free < 3*1024**3 or used+used_before-free > MAX_CACHE:
                stats['capacityLimit'] += 1
                break
            try:
                update(name,previous,stats)
            except (OSError,ValueError,subprocess.SubprocessError) as e:
                stats['failed'] += 1
                print('Preview deferred',name,type(e).__name__,str(getattr(e,'stderr',b''))[-240:],flush=True)
        temp=state.with_suffix('.new')
        temp.write_text(json.dumps(previous,ensure_ascii=True))
        temp.replace(state)
        print(json.dumps(dict(stats,catalogueFiles=len(names))),flush=True)

if __name__ == '__main__':
    main()

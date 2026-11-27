#!/usr/bin/env python3
"""Build the delivered production scope and write a new versioned release directory."""
import argparse
import datetime
import gzip
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT.parent / '拍卖'
ADMIN = ROOT.parent / 'RuoYi-Vue3'

def compress_static_files(web_root):
    """Keep gzip_static responses in sync with every shipped text asset."""
    extensions = {'.html', '.js', '.css', '.json', '.svg', '.txt', '.xml'}
    for source in sorted(web_root.rglob('*')):
        if source.is_file() and source.suffix.lower() in extensions:
            original = source.read_bytes()
            compressed = gzip.compress(original, compresslevel=9, mtime=0)
            source.with_name(source.name + '.gz').write_bytes(compressed)
            if gzip.decompress(compressed) != original:
                raise RuntimeError('Compressed asset does not match: ' + str(source))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--npm', default='npm.cmd' if os.name == 'nt' else 'npm')
    parser.add_argument('--maven', default='mvn.cmd' if os.name == 'nt' else 'mvn')
    args = parser.parse_args()
    for directory in (APP, ADMIN):
        subprocess.run([args.npm, 'ci', '--no-audit', '--no-fund'], cwd=directory, check=True)
    subprocess.run([args.npm, 'run', 'test:delivery'], cwd=APP, check=True)
    subprocess.run([args.npm, 'run', 'build'], cwd=APP, check=True)
    subprocess.run([args.npm, 'run', 'build:prod'], cwd=ADMIN, check=True)
    subprocess.run([args.maven, '-B', '-DskipTests', 'package'], cwd=ROOT, check=True)
    release = ROOT / 'release' / datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    release.mkdir(parents=True, exist_ok=False)
    shutil.copytree(APP / 'dist', release / 'web')
    shutil.copytree(ADMIN / 'dist', release / 'web/admin')
    compress_static_files(release / 'web')
    shutil.copy2(ROOT / 'ruoyi-admin/target/ruoyi-admin.jar', release / 'ruoyi-admin.jar')
    shutil.copy2(ROOT / 'scripts/paypal-rate-refresh.py', release / 'paypal-rate-refresh.py')
    manifest = {p.relative_to(release).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                for p in sorted(release.rglob('*')) if p.is_file()}
    (release / 'sha256.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding='utf-8')
    print('Release output:', release)
    print('Deployment configuration: deploy/. Private configuration and live data must be supplied separately.')

if __name__ == '__main__':
    main()

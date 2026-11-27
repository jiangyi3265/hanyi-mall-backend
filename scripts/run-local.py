"""Start/status/stop this workspace's local deployment; never connects to production."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
LOCAL = ROOT / 'runtime/local-deploy'
STATE = LOCAL / 'processes.json'
BUILT_JAR = ROOT / 'ruoyi-admin/target/ruoyi-admin.jar'
WEB_SERVER = ROOT / 'scripts/serve-local.mjs'


def db_ports(config):
    match = re.fullmatch(r'jdbc:mysql://(?:127\.0\.0\.1|localhost):(\d+)/hanyi_local(?:\?[^#]*)?', config['DB_URL'])
    if not match or config['REDIS_HOST'] not in ('127.0.0.1', 'localhost'):
        raise RuntimeError('The local launcher requires loopback MySQL (hanyi_local) and Redis.')
    return int(match.group(1)), int(config['REDIS_PORT'])


def artifact(current, legacy):
    for candidate in (current, legacy):
        if candidate.is_file():
            return candidate
    raise RuntimeError(f'Missing {current}. Build the project first.')


def owned_process(name, item):
    import psutil
    try:
        process = psutil.Process(item['pid'])
        arguments = {os.path.normcase(os.path.normpath(arg)) for arg in process.cmdline()}
        paths = {'backend': (BUILT_JAR, LOCAL / 'ruoyi-admin.jar'), 'web': (WEB_SERVER,)}
        if any(os.path.normcase(str(path)) in arguments for path in paths[name]):
            return process
    except psutil.NoSuchProcess:
        pass
    return None

def listening(port):
    with socket.socket() as s:
        s.settimeout(.5)
        return s.connect_ex(('127.0.0.1', port)) == 0

def start():
    path = LOCAL / 'environment.json'
    if not path.is_file():
        raise RuntimeError('First create an empty local hanyi_local database and run python scripts/run-local.py init (see README).')
    config = json.loads(path.read_text(encoding='utf-8'))
    mysql_port, redis_port = db_ports(config)
    if not listening(mysql_port) or not listening(redis_port):
        raise RuntimeError(f'Start your local MySQL on port {mysql_port} and Redis on port {redis_port}.')
    (LOCAL / 'logs').mkdir(exist_ok=True)
    (LOCAL / 'uploads').mkdir(exist_ok=True)
    state = json.loads(STATE.read_text()) if STATE.exists() else {}
    env = os.environ.copy()
    # External integrations are explicitly disabled in this isolated environment.
    env.update(config)
    env['LOCAL_H5_ROOT'] = str(artifact(ROOT.parent/'拍卖/dist/index.html', LOCAL/'web/index.html').parent)
    env['LOCAL_ADMIN_ROOT'] = str(artifact(ROOT.parent/'RuoYi-Vue3/dist/index.html', LOCAL/'web/admin/index.html').parent)
    jar = artifact(BUILT_JAR, LOCAL / 'ruoyi-admin.jar')
    if not shutil.which('node') or not shutil.which('java'):
        raise RuntimeError('Install JDK 17 and Node.js, then add java and node to PATH.')
    backend = [shutil.which('java'), '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
        '-jar', str(jar), '--server.address=127.0.0.1',
        '--auction.wechat.enabled=false', '--auction.wechat.h5-enabled=false', '--auction.wechat.jsapi-enabled=false',
        '--auction.live.media.ffmpeg=' + config['LOCAL_FFMPEG']]
    commands = {'backend':(38081,backend), 'web':(5188,[shutil.which('node'),str(WEB_SERVER)])}
    for name,(port,cmd) in commands.items():
        if listening(port):
            if name not in state or not owned_process(name, state[name]):
                raise RuntimeError(f'Port {port} is occupied by an unrecorded service')
            continue
        with (LOCAL/'logs'/f'{name}.log').open('a',encoding='utf-8') as log:
            proc = subprocess.Popen(cmd,cwd=LOCAL,env=env,stdout=log,stderr=subprocess.STDOUT,
                creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
        state[name]={'pid':proc.pid,'port':port}
        STATE.write_text(json.dumps(state,indent=2),encoding='utf-8')
        deadline=time.monotonic()+60
        while not listening(port) and proc.poll() is None and time.monotonic()<deadline: time.sleep(.4)
        if not listening(port): raise RuntimeError(f'{name} failed; see runtime/local-deploy/logs/{name}.log')
    status()

def status():
    path = LOCAL / 'environment.json'
    ports = db_ports(json.loads(path.read_text(encoding='utf-8'))) if path.exists() else (3306, 6379)
    result = {'mysql':listening(ports[0]),'redis':listening(ports[1]),'backend':listening(38081),'web':listening(5188)}
    for label,url in [('webHealth','http://127.0.0.1:5188/__local_health'),('backendHealth','http://127.0.0.1:5188/prod-api/captchaImage')]:
        try:
            with urllib.request.urlopen(url,timeout=5) as response: result[label]=response.status
        except Exception: result[label]='unavailable'
    print(json.dumps(result))
    print('H5: http://127.0.0.1:5188/  Admin: http://127.0.0.1:5188/admin/')

def stop():
    if not STATE.exists(): return
    state=json.loads(STATE.read_text())
    # Validate command ownership before stopping recorded PIDs (which may have been reused).
    import psutil
    for name, item in state.items():
        try:
            process = owned_process(name, item)
            if process:
                process.terminate();process.wait(timeout=15)
        except psutil.NoSuchProcess: pass
    STATE.unlink()
    print('Local web/backend stopped; shared MySQL and Redis left running.')

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['init','start','status','stop'],nargs='?',default='start')
    parser.add_argument('--mysql-port', type=int, default=3306, help='Local MySQL port for init')
    parser.add_argument('--redis-port', type=int, default=6379, help='Local Redis port for init')
    parser.add_argument('--db-user', default='hanyi_local_app', help='Existing account for the empty hanyi_local database')
    args=parser.parse_args()
    try:
        if args.action == 'init':
            from init_local import initialize
            if not all(0 < port <= 65535 for port in (args.mysql_port, args.redis_port)):
                parser.error('Ports must be 1 through 65535.')
            initialize(ROOT, LOCAL, args)
        else:
            globals()[args.action]()
    except (OSError, RuntimeError, subprocess.CalledProcessError, ImportError) as exc:
        sys.exit(str(exc))

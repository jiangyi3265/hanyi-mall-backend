"""Exercise the packaged application's real Spring Security/MVC chain on loopback only.

Clones the schema of hanyi_live_test on port 33628 into a disposable database. Never contacts a
payment provider, uses real customer tokens, or runs against a production database.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import time
import wave

import requests


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--mysql', required=True)
    p.add_argument('--mysqldump', required=True)
    p.add_argument('--redis', required=True)
    p.add_argument('--java', default='java')
    args = p.parse_args()
    root = Path(__file__).resolve().parents[1]
    folder = root / 'runtime/image-appraisal-http'
    folder.mkdir(parents=True, exist_ok=True)
    jar = root / 'ruoyi-admin/target/ruoyi-admin.jar'
    common = ['--no-defaults', '--host=127.0.0.1', '--port=33628', '--user=root']
    mysql = [args.mysql] + common + ['--default-character-set=utf8mb4', '--batch', '--skip-column-names']
    database = 'hanyi_image_http_' + secrets.token_hex(6)
    assert re.fullmatch(r'hanyi_image_http_[a-f0-9]{12}', database)
    def sql(statement, db=None):
        r = subprocess.run(mysql + ([db] if db else []), input=statement.encode(), capture_output=True, check=True)
        return r.stdout.decode().strip()
    def port():
        with socket.socket() as s:
            s.bind(('127.0.0.1', 0))
            return s.getsockname()[1]
    processes, handles = [], []
    flags = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0
    checks = []
    try:
        sql('CREATE DATABASE ' + database + ' CHARACTER SET utf8mb4')
        dump = subprocess.run([args.mysqldump] + common + ['--no-data', '--skip-triggers', '--set-gtid-purged=OFF', 'hanyi_live_test'], capture_output=True, check=True)
        subprocess.run(mysql + [database], input=dump.stdout, capture_output=True, check=True)
        def user():
            token = secrets.token_hex(32)
            uid = sql("INSERT INTO auc_user(phone,password_hash,nickname) VALUES('test:" + secrets.token_hex(7) + "','disabled-test-login','HTTP auth fixture'); SELECT LAST_INSERT_ID()", database)
            sql("INSERT INTO auc_user_token(user_id,token_hash,expires_at) VALUES(" + uid + ",'" + hashlib.sha256(token.encode()).hexdigest() + "',DATE_ADD(NOW(),INTERVAL 1 HOUR))", database)
            return uid, token
        uid, token = user()
        owner_id, owner_token = user()
        expert_id, expert_token = user()
        room = sql("INSERT INTO live_room(title,host_user_id,status) VALUES('HTTP auth fixture'," + uid + ",'preview'); SELECT LAST_INSERT_ID()", database)
        sql("INSERT INTO auc_feature_config(id,payload) VALUES(1,'{}')", database)
        entry = sql("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds) VALUES(" + room + "," + owner_id + ",'image','http-security-fixture','draft',0); SELECT LAST_INSERT_ID()", database)
        sql("INSERT INTO live_image_appraisal(entry_id,expert_user_id,urgency,response_seconds) VALUES(" + entry + "," + expert_id + ",'normal',86400)", database)
        audio = io.BytesIO()
        with wave.open(audio, 'wb') as wav:
            wav.setnchannels(1); wav.setsampwidth(2); wav.setframerate(8000)
            wav.writeframes(b'\x00\x00' * 800)
        audio_bytes = audio.getvalue()
        sql("INSERT INTO live_image_appraisal_voice(entry_id,duration_ms,voice_bytes) VALUES(" + entry + ",100,X'" + audio_bytes.hex() + "')", database)
        redis_port, backend_port = port(), port()
        redis_log = open(folder / 'redis.log', 'wb'); handles.append(redis_log)
        processes.append(subprocess.Popen([args.redis, '--bind', '127.0.0.1', '--port', str(redis_port), '--save', '', '--appendonly', 'no', '--dir', str(folder)], stdout=redis_log, stderr=subprocess.STDOUT, creationflags=flags))
        env = dict(os.environ)
        env.update(DB_URL=f'jdbc:mysql://127.0.0.1:33628/{database}?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai', DB_USERNAME='root', DB_PASSWORD='', REDIS_HOST='127.0.0.1', REDIS_PORT=str(redis_port), REDIS_PASSWORD='', RUOYI_TOKEN_SECRET=secrets.token_hex(32), SERVER_PORT=str(backend_port), RUOYI_UPLOAD_PATH=str(folder / 'uploads'), LIVE_ENABLED='true', LIVE_MEDIA_READY='false', PAYPAL_ENABLED='false', SQB_ENABLED='false', ALIPAY_ENABLED='false', WECHAT_PAY_ENABLED='false')
        log = open(folder / 'backend.log', 'wb'); handles.append(log)
        processes.append(subprocess.Popen([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8', '-jar', str(jar), '--server.address=127.0.0.1'], env=env, stdout=log, stderr=subprocess.STDOUT, creationflags=flags))
        base = f'http://127.0.0.1:{backend_port}'
        for _ in range(100):
            try:
                if requests.get(base + '/captchaImage', timeout=1).status_code == 200:
                    break
            except requests.RequestException:
                pass
            if processes[-1].poll() is not None:
                raise RuntimeError('Backend exited; inspect runtime/image-appraisal-http/backend.log')
            time.sleep(1)
        else:
            raise RuntimeError('Isolated backend readiness timeout')
        def request(method, path, headers=None, **kw):
            response = requests.request(method, base + path, headers=headers, timeout=15, **kw)
            data = response.json()
            return response, data
        r, data = request('GET', '/app/live/image-appraisals/options?roomId=' + room)
        assert r.status_code == 200 and data.get('code') == 200 and data['data']['enabled'] is False, data
        assert 'no-store' in r.headers.get('Cache-Control', '')
        checks.append('Public options use storefront controller through real security filter chain')
        for role in ('client', 'expert'):
            r, data = request('GET', '/app/live/image-appraisals?role=' + role, {'X-App-Token': token})
            assert r.status_code == 200 and data.get('code') == 200, data
            assert data['data']['rows'] == [] and data['data']['total'] == 0
            assert 'no-store' in r.headers.get('Cache-Control', '')
        checks.append('Valid synthetic storefront token can read only its empty client/expert records')
        paths = [('GET', ''), ('GET', '?role=expert'), ('GET', '/1'), ('GET', '/1/voice'), ('POST', '?roomId=' + room), ('POST', '/1/checkout'), ('POST', '/1/claim'), ('POST', '/1/cancel'), ('DELETE', '/1/voice')]
        for headers in ({}, {'X-App-Token': 'invalid-http-test-token'}):
            for method, suffix in paths:
                r, data = request(method, '/app/live/image-appraisals' + suffix, headers, **({'json': {}} if method == 'POST' else {}))
                assert data.get('code') == 401 and not data.get('data'), (method, suffix, data)
            r, data = request('POST', '/app/live/image-appraisals/1/voice', headers, files={'file': ('empty.wav', b'bad', 'audio/wav')})
            assert data.get('code') == 401 and not data.get('data'), data
        checks.append('Missing/invalid tokens denied on list, detail, checkout, claim, cancel and voice upload/read/delete')
        # Existing private drafts must remain inaccessible to unrelated members,
        # including a replacement room host and the not-yet-paid assigned expert.
        for private_token in (token, expert_token):
            for method, suffix in [('GET', ''), ('GET', '/voice'), ('DELETE', '/voice'), ('POST', '/checkout'), ('POST', '/cancel')]:
                r, data = request(method, '/app/live/image-appraisals/' + entry + suffix, {'X-App-Token': private_token}, **({'json': {}} if method == 'POST' else {}))
                assert data.get('code') == 400 and not data.get('data'), (method, suffix, data)
            r, data = request('POST', '/app/live/image-appraisals/' + entry + '/voice', {'X-App-Token': private_token}, files={'file': ('empty.wav', b'bad', 'audio/wav')})
            assert data.get('code') == 400 and not data.get('data'), data
        checks.append('Unrelated room host and unpaid assigned expert cannot read, edit or cancel another client draft/voice')
        r = requests.get(base + '/app/live/image-appraisals/' + entry + '/voice', headers={'X-App-Token': owner_token}, timeout=15)
        assert r.status_code == 200 and r.content == audio_bytes
        assert r.headers['Content-Type'].startswith('audio/wav') and 'no-store' in r.headers.get('Cache-Control', '')
        assert sql("SELECT status FROM live_entry WHERE id=" + entry, database) == 'draft'
        assert sql("SELECT SHA2(voice_bytes,256) FROM live_image_appraisal_voice WHERE entry_id=" + entry, database) == hashlib.sha256(audio_bytes).hexdigest()
        assert sql("SELECT COUNT(*) FROM auc_order", database) == '0'
        checks.append('Owner alone retrieves exact private audio; rejected operations leave draft/voice unchanged and create no orders')
        r, data = request('GET', '/auction/admin/live/feature-config', {'X-App-Token': token})
        assert data.get('code') == 401 and not data.get('data'), data
        checks.append('Storefront token cannot access administrator configuration')
        r, data = request('GET', '/app/wechat/config?mode=H5')
        assert data.get('code') == 200 and data['data']['ready'] is False and data['data']['eligible'] is False, data
        assert 'no-store' in r.headers.get('Cache-Control', '')
        for endpoint in ('create', 'authorize', 'close', 'authorize/complete'):
            r, data = request('POST', '/app/orders/1/wechat/' + endpoint, {'X-App-Token': 'invalid-http-test-token'}, json={'mode': 'H5'})
            assert data.get('code') == 401 and not data.get('data'), (endpoint, data)
        r, data = request('POST', '/app/orders/1/wechat/create', {'X-App-Token': token}, json={'mode': 'H5'})
        assert data.get('code') != 200 and not data.get('data'), data
        assert sql("SELECT COUNT(*) FROM auc_wechat_payment", database) == '0'
        r = requests.post(base + '/app/wechat/notify', json={'forged': True}, timeout=15)
        assert r.status_code == 400
        r = requests.get(base + '/app/wechat/oauth/callback', params={'state': 'forged', 'code': 'forged'}, allow_redirects=False, timeout=15)
        assert r.status_code == 400 and 'Location' not in r.headers
        assert sql("SELECT COUNT(*) FROM auc_payment", database) == '0'
        checks.append('WeChat config disabled/no-store; invalid auth rejected; disabled create reserves nothing; forged webhook/OAuth cannot mark paid or redirect')
        result = {'status': 'PASS', 'jarSha256': hashlib.sha256(jar.read_bytes()).hexdigest(), 'checks': checks, 'productionAccess': False, 'providerRequests': 0}
        (folder / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
        print(json.dumps(result, ensure_ascii=False))
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill(); process.wait(timeout=10)
        for handle in handles:
            handle.close()
        sql('DROP DATABASE IF EXISTS ' + database)


if __name__ == '__main__':
    main()
